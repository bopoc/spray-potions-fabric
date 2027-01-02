package com.combatexpanded.entity;

import com.combatexpanded.CombatExpanded;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractCandleBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A flying puff of coloured potion smoke. One spray launches a small fan of them
 * (see {@link #spray}).
 *
 * <p>Each puff briefly shoots forward, slows down, hangs in the air and then quietly sinks under
 * gravity until it settles on the ground. A puff has no lifetime timer of its own: it waits on the
 * ground for a couple of seconds after every puff of the same spray has descended, and then all
 * of them vanish at the same moment. While alive it keeps a steady cloud of coloured smoke around
 * itself and applies the stored potion's effects to any living entity it touches.</p>
 */
public class SprayCloudEntity extends Entity {
    /** Bounding box size, must match the dimensions passed to the entity type. */
    public static final float WIDTH = 1.0F;
    public static final float HEIGHT = 1.0F;

    /**
     * Launch pattern of the puffs of one spray: <code>{sideways slope, vertical lift}</code>.
     * The slope is the lateral offset per block of forward travel – the puffs fan out to the left
     * and right of the view direction – and the lift shifts the spawn point up or down. Every puff
     * keeps the vertical velocity of the view direction, so the whole burst hangs and sinks
     * together: one centre puff, an upper inner pair and a lower outer pair.
     */
    public static final double[][] PUFF_FAN = {
        {0.00, 0.00},
        {0.08, 0.08},
        {-0.08, 0.08},
        {0.16, -0.08},
        {-0.16, -0.08},
    };
    /** How many puffs one spray launches (the number of rows in {@link #PUFF_FAN}). */
    public static final int CLOUD_COUNT = PUFF_FAN.length;
    /** Initial launch speed in blocks per tick. */
    public static final double INITIAL_SPEED = 0.85;
    /** Downward acceleration per tick – very gentle, so the puff floats and sinks quietly. */
    public static final double GRAVITY = 0.003;
    /** Drag applied to horizontal velocity every tick – the puff flies ~3 blocks and slows to a stop. */
    public static final double HORIZONTAL_DRAG = 0.73;
    /** Drag applied to vertical velocity every tick – keeps the fall slow and steady. */
    public static final double VERTICAL_DRAG = 0.90;
    /** Restitution for hitting a wall or a ceiling. */
    public static final double WALL_BOUNCE = 0.50;
    /** Bounce speeds below this are treated as zero so the bounce just dies out. */
    public static final double MIN_BOUNCE = 0.035;
    /** Potion effect duration multiplier, same as a lingering potion. */
    public static final float POTION_DURATION_SCALE = 0.5F;
    /** Visual/effect radius when the puff is fully grown. */
    public static final float MAX_RADIUS = 0.8F;
    /**
     * How long (in ticks) the puffs of one spray stay on the ground after all of them have
     * descended, before vanishing together (2 seconds).
     */
    public static final int LINGER_TICKS = 40;

    private static final float START_RADIUS = 0.5F;
    private static final int GROW_TICKS = 8;
    /**
     * How often the puff checks for entities to affect. Unlike a lingering cloud the puff can be
     * moving, so it checks every tick; the {@link #victims} map prevents re-applying too often.
     */
    private static final int EFFECT_CHECK_INTERVAL = 1;
    private static final int REAPPLICATION_DELAY = 20;
    /** The shooter cannot be affected during the first few ticks, while the puff is still leaving the nozzle. */
    private static final int OWNER_GRACE_TICKS = 5;
    /** Distance in front of the eyes where the puff is created. */
    private static final double SPAWN_OFFSET = 0.9;
    private static final double COLLISION_EPSILON = 1.0E-3;

    private PotionContents potionContents = PotionContents.EMPTY;
    private @Nullable EntityReference<LivingEntity> owner;
    /** Centre of the cloud at the last smoke emission, used to stretch particles along the flight path. */
    private @Nullable Vec3 lastSmokeCenter;
    /**
     * Entities already hit, mapped to the game time (in ticks) at which they may be hit again.
     * Puffs launched by the same spray share one map, so an entity touched by several puffs of
     * one burst (including instantaneous effects) is still only affected once per
     * {@link #REAPPLICATION_DELAY} ticks.
     */
    private Map<Entity, Long> victims = new HashMap<>();
    /** Own age counter; kept separately so it is easy to save and to drive growth. */
    private int age;
    /** True while the puff is resting on the ground (refreshed every tick by the physics step). */
    private boolean landed;
    /**
     * Puffs launched by the same spray share one group, which makes them vanish together after
     * all of them have landed. Not saved: puffs reloaded from disk simply form a group of their
     * own.
     */
    private SprayGroup group = new SprayGroup();

    public SprayCloudEntity(EntityType<? extends SprayCloudEntity> type, Level level) {
        super(type, level);
        // Gravity is applied by this class, step by step, so vanilla gravity must stay off.
        this.setNoGravity(true);
        this.group.add(this);
    }

    /** Creates a puff that is already positioned and carries the given potion. */
    public SprayCloudEntity(ServerLevel level, double x, double y, double z, PotionContents contents) {
        this(CombatExpanded.SPRAY_CLOUD, level);
        this.setPos(x, y, z);
        this.setPotionContents(contents);
    }

    /**
     * Launches a small fan of spray puffs from the player's eyes in the direction they are
     * looking. The pattern is described by {@link #PUFF_FAN}: {@link #CLOUD_COUNT} puffs, spread
     * sideways across a narrow fan and staggered slightly in height. All puffs of one burst share
     * the re-application cooldown (so a victim is not hit several times by the same spray at once)
     * and one {@link SprayGroup} (so they vanish together once all of them have descended).
     *
     * @return the number of puffs that were spawned (0 if the world refused to add any)
     */
    public static int spray(ServerLevel level, Player player, PotionContents contents) {
        Vec3 look = player.getViewVector(1.0F);
        if (look.lengthSqr() < 1.0E-6) {
            look = Vec3.directionFromRotation(player.getXRot(), player.getYRot());
        }
        look = look.normalize();

        // A basis perpendicular to the view so the fan pattern stays stable however the player aims.
        Vec3 right = look.cross(new Vec3(0.0, 1.0, 0.0));
        if (right.lengthSqr() < 1.0E-4) {
            // Looking straight up or down: take "right" from the player's yaw instead.
            double yaw = Math.toRadians(player.getYRot());
            right = new Vec3(-Math.cos(yaw), 0.0, -Math.sin(yaw));
        }
        right = right.normalize();
        Vec3 up = right.cross(look).normalize();

        Vec3 eye = player.getEyePosition();
        Map<Entity, Long> sharedVictims = new HashMap<>();
        SprayGroup sharedGroup = new SprayGroup();
        int spawned = 0;

        for (double[] pattern : PUFF_FAN) {
            double sideways = pattern[0];
            double lift = pattern[1];
            // Sideways fan only: every puff keeps the vertical part of the view direction, so the
            // whole burst falls as one instead of some puffs diving and others floating away.
            Vec3 dir = look.add(right.scale(sideways)).normalize();

            // Do not spawn inside a wall: shorten this puff's launch ray to the first obstacle.
            Vec3 target = eye.add(dir.scale(SPAWN_OFFSET)).add(up.scale(lift));
            BlockHitResult hit = level.clip(new ClipContext(
                eye, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
            Vec3 center = hit.getType() == HitResult.Type.MISS
                ? target
                : hit.getLocation().subtract(dir.scale(0.2));

            // The entity position is the bottom-centre of its bounding box.
            double x = center.x;
            double z = center.z;
            double y = Math.max(center.y - HEIGHT * 0.5, player.getY() + 0.05);

            SprayCloudEntity cloud = new SprayCloudEntity(level, x, y, z, contents);
            cloud.setOwner(player);
            cloud.victims = sharedVictims;
            cloud.joinGroup(sharedGroup);
            for (int n = 0; n < 4 && !level.noCollision(cloud); n++) {
                cloud.setPos(x, cloud.getY() + 0.25, z);
            }

            // Fly along the view direction with the fan offset, plus a tiny wobble so sprays differ.
            Vec3 wobble = new Vec3(
                (cloud.random.nextDouble() - 0.5) * 0.03,
                (cloud.random.nextDouble() - 0.5) * 0.03,
                (cloud.random.nextDouble() - 0.5) * 0.03);
            cloud.setDeltaMovement(dir.add(wobble).normalize().scale(INITIAL_SPEED));

            if (level.addFreshEntity(cloud)) {
                cloud.emitInitialBurst(level);
                spawned++;
            } else {
                // A rejected puff must not stay in the shared group as a phantom member that never
                // lands, otherwise the puffs that did spawn would never get their vanish countdown.
                cloud.discard();
            }
        }

        if (spawned > 0) {
            Vec3 soundPos = eye.add(look.scale(SPAWN_OFFSET));
            level.playSound(null, soundPos.x, soundPos.y, soundPos.z,
                SoundEvents.BREEZE_SHOOT, SoundSource.PLAYERS, 0.9F, 1.35F);
        }
        return spawned;
    }

    public PotionContents getPotionContents() {
        return this.potionContents;
    }

    public void setPotionContents(PotionContents contents) {
        this.potionContents = contents;
    }

    public void setOwner(@Nullable LivingEntity owner) {
        this.owner = EntityReference.of(owner);
    }

    public @Nullable LivingEntity getOwner() {
        return EntityReference.getLivingEntity(this.owner, this.level());
    }

    /**
     * Current visual and effect radius. It grows after launch and then stays at
     * {@link #MAX_RADIUS} for the whole life of the puff - no shrinking and no fade-out, so the
     * cloud never blinks or melts away before its time.
     */
    public float getCloudRadius() {
        return this.age < GROW_TICKS
            ? Mth.lerp((float) this.age / (float) GROW_TICKS, START_RADIUS, MAX_RADIUS)
            : MAX_RADIUS;
    }

    /** {@code true} while the puff is resting on the ground (it has finished descending). */
    public boolean isLanded() {
        return this.landed;
    }

    /** Joins the group of puffs that were launched by the same spray. */
    private void joinGroup(SprayGroup newGroup) {
        this.group = newGroup;
        newGroup.add(this);
    }

    /** Puffs of smoke are intangible and cannot be attacked. */
    @Override
    public final boolean hurtServer(ServerLevel level, DamageSource source, float damage) {
        return false;
    }

    // ------------------------------------------------------------------------------------------
    // Synched data / saving
    // ------------------------------------------------------------------------------------------

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // The puff is invisible (rendered purely through particles sent from the server),
        // so there is no client-visible state to synchronise.
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        this.age = input.getIntOr("Age", 0);
        this.potionContents = input.read("potion_contents", PotionContents.CODEC).orElse(PotionContents.EMPTY);
        this.owner = EntityReference.read(input, "Owner");
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        output.putInt("Age", this.age);
        output.store("potion_contents", PotionContents.CODEC, this.potionContents);
        EntityReference.store(this.owner, output, "Owner");
    }

    // ------------------------------------------------------------------------------------------
    // Tick: physics + effect application + smoke particles
    // ------------------------------------------------------------------------------------------

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide()) {
            return;
        }

        ServerLevel serverLevel = (ServerLevel) this.level();

        // Safety net for puffs that sink over a bottomless void: once they fall out of the
        // world they count as finished (no lifetime timer is involved).
        if (this.getY() < serverLevel.getMinY() - 64.0) {
            this.discard();
            return;
        }

        // No lifetime timer and no melting: the puff stays at full size while it flies, sinks and
        // rests on the ground. The group only starts its short countdown once EVERY puff of the
        // spray has descended, and then all of them vanish on the same tick.
        boolean bounced = this.applyPhysics();
        long now = serverLevel.getGameTime();
        this.group.update(now);
        if (this.group.shouldVanish(now)) {
            this.discard();
            return;
        }

        this.applyPotionEffects(serverLevel);
        this.emitSmoke(serverLevel, bounced);
        this.age++;
    }

    /**
     * Primitive rigid-body step: gentle gravity, axis-separated movement with block collision, a
     * bounce off walls and ceilings, and drag. When the puff reaches the ground its downward
     * motion simply stops and it rests there ({@link #landed}); walls and ceilings still bounce.
     *
     * @return {@code true} if the puff visibly bounced this tick
     */
    private boolean applyPhysics() {
        Vec3 velocity = this.getDeltaMovement();
        velocity = velocity.add(0.0, -GRAVITY, 0.0);
        boolean realBounce = false;
        boolean touchedFloor = false;

        // --- X axis ---
        double dx = velocity.x;
        if (dx != 0.0) {
            double before = this.getX();
            this.move(MoverType.SELF, new Vec3(dx, 0.0, 0.0));
            double moved = this.getX() - before;
            if (Math.abs(moved - dx) > COLLISION_EPSILON) {
                double reflected = -dx * WALL_BOUNCE;
                if (Math.abs(reflected) < MIN_BOUNCE) {
                    reflected = 0.0;
                } else {
                    realBounce = true;
                }
                velocity = new Vec3(reflected, velocity.y, velocity.z);
            }
        }

        // --- Z axis ---
        double dz = velocity.z;
        if (dz != 0.0) {
            double before = this.getZ();
            this.move(MoverType.SELF, new Vec3(0.0, 0.0, dz));
            double moved = this.getZ() - before;
            if (Math.abs(moved - dz) > COLLISION_EPSILON) {
                double reflected = -dz * WALL_BOUNCE;
                if (Math.abs(reflected) < MIN_BOUNCE) {
                    reflected = 0.0;
                } else {
                    realBounce = true;
                }
                velocity = new Vec3(velocity.x, velocity.y, reflected);
            }
        }

        // --- Y axis (ceiling bounces; the floor simply stops the puff and it rests there) ---
        double dy = velocity.y;
        if (dy != 0.0) {
            double before = this.getY();
            this.move(MoverType.SELF, new Vec3(0.0, dy, 0.0));
            double moved = this.getY() - before;
            if (Math.abs(moved - dy) > COLLISION_EPSILON) {
                double reflected = 0.0;
                if (dy > 0.0) {
                    // Hitting the ceiling: bounce back down.
                    reflected = -dy * WALL_BOUNCE;
                    if (reflected < MIN_BOUNCE) {
                        reflected = 0.0;
                    } else {
                        realBounce = true;
                    }
                } else {
                    // dy < 0: reached the ground; vertical motion stops and the puff rests here.
                    touchedFloor = true;
                }
                velocity = new Vec3(velocity.x, reflected, velocity.z);
            }
        }

        velocity = new Vec3(
            velocity.x * HORIZONTAL_DRAG,
            velocity.y * VERTICAL_DRAG,
            velocity.z * HORIZONTAL_DRAG);
        this.setDeltaMovement(velocity);
        this.landed = touchedFloor;
        return realBounce;
    }

    /** Applies the potion's effects (and water dousing) to entities touching the puff. */
    private void applyPotionEffects(ServerLevel level) {
        if (this.age % EFFECT_CHECK_INTERVAL != 0) {
            return;
        }
        // The map is shared by all puffs of one spray and keyed by game time, so pruning it is
        // always in sync no matter which puff gets here first.
        long now = level.getGameTime();
        this.victims.entrySet().removeIf(entry -> now >= entry.getValue());

        float radius = this.getCloudRadius();
        if (radius <= 0.05F) {
            return;
        }

        List<MobEffectInstance> effects = new ArrayList<>();
        this.potionContents.forEachEffect(effects::add, POTION_DURATION_SCALE);
        boolean isWater = this.potionContents.is(Potions.WATER);
        if (effects.isEmpty() && !isWater) {
            return;
        }

        LivingEntity ownerEntity = this.getOwner();
        AABB searchBox = this.getBoundingBox().inflate(MAX_RADIUS + 1.2, 0.5, MAX_RADIUS + 1.2);
        AABB puffBox = this.getBoundingBox();

        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, searchBox,
            e -> e.isAlive() && !this.victims.containsKey(e))) {

            // The shooter is ignored while the puff is still leaving the nozzle.
            if (entity == ownerEntity && this.age < OWNER_GRACE_TICKS) {
                continue;
            }

            // Touch check: horizontal circle around the puff plus vertical overlap.
            double dx = entity.getX() - this.getX();
            double dz = entity.getZ() - this.getZ();
            double reach = radius + entity.getBbWidth() * 0.5F;
            if (dx * dx + dz * dz > reach * reach) {
                continue;
            }
            AABB entityBox = entity.getBoundingBox();
            if (entityBox.maxY < puffBox.minY - 0.2 || entityBox.minY > puffBox.maxY + 0.2) {
                continue;
            }

            boolean applied = false;

            if (isWater) {
                boolean doused = false;
                if (entity.isSensitiveToWater()) {
                    entity.hurtServer(level, level.damageSources().indirectMagic(this, ownerEntity), 1.0F);
                    doused = true;
                }
                if (entity.isAlive() && entity.isOnFire()) {
                    entity.extinguishFire();
                    doused = true;
                }
                if (entity instanceof Axolotl axolotl) {
                    axolotl.rehydrate();
                    doused = true;
                }
                applied = doused;
            }

            if (!effects.isEmpty() && entity.isAffectedByPotions()
                && !effects.stream().noneMatch(entity::canBeAffected)) {
                for (MobEffectInstance effect : effects) {
                    if (effect.getEffect().value().isInstantaneous()) {
                        effect.getEffect().value().applyInstantaneousEffect(
                            level, this, ownerEntity, entity, effect.getAmplifier(), 0.5);
                    } else {
                        entity.addEffect(new MobEffectInstance(effect), this);
                    }
                }
                applied = true;
            }

            if (applied) {
                this.victims.put(entity, now + REAPPLICATION_DELAY);
            }
        }

        // Water also puts out open flames the cloud touches, just like a vanilla water splash
        // potion: fire and soul fire blocks, lit candles and lit campfires.
        if (isWater) {
            this.douseFireBlocks(level);
        }
    }

    /**
     * Puts out every fire block, lit candle and lit campfire inside the puff's footprint (the
     * same things a vanilla water splash potion douses). Uses the current cloud radius and the
     * puff's vertical extent, so a water spray clears flames along its flight, while sinking and
     * while resting on the ground.
     */
    private void douseFireBlocks(ServerLevel level) {
        float radius = this.getCloudRadius();
        AABB box = this.getBoundingBox();
        int minX = Mth.floor(this.getX() - radius);
        int maxX = Mth.floor(this.getX() + radius);
        int minZ = Mth.floor(this.getZ() - radius);
        int maxZ = Mth.floor(this.getZ() + radius);
        int minY = Mth.floor(box.minY);
        int maxY = Mth.floor(box.maxY - 1.0E-4);

        for (BlockPos cursor : BlockPos.betweenClosed(minX, minY, minZ, maxX, maxY, maxZ)) {
            BlockPos pos = cursor.immutable();
            BlockState state = level.getBlockState(pos);
            if (state.is(BlockTags.FIRE)) {
                // Break the flame itself (with the usual break particles), never the block below it.
                level.destroyBlock(pos, false, this, 3);
            } else if (AbstractCandleBlock.isLit(state)) {
                AbstractCandleBlock.extinguish(null, state, level, pos);
            } else if (CampfireBlock.isLitCampfire(state)) {
                level.levelEvent(null, 1009, pos, 0);
                CampfireBlock.dowse(this.getOwner(), level, pos, state);
                level.setBlockAndUpdate(pos, state.setValue(CampfireBlock.LIT, false));
            }
        }
    }

    /**
     * Emits coloured campfire-style smoke along the path travelled since the previous tick. The
     * particles hover where they appear and only sink slowly (see the client-side particle), so
     * the plume stays behind in the air as the cloud flies on. The emission is steady for the
     * whole life of the puff - full size, same rate while hovering, sinking or resting on the
     * ground - so the cloud never thins out or flickers before it vanishes. A bounce adds an extra
     * burst.
     */
    private void emitSmoke(ServerLevel level, boolean bounced) {
        float radius = this.getCloudRadius();
        Vec3 center = this.cloudCenter();
        Vec3 from = this.lastSmokeCenter == null ? center : this.lastSmokeCenter;
        this.lastSmokeCenter = center;

        // Emit around the middle of this tick's path, with spread covering the whole segment.
        double halfDx = Math.abs(center.x - from.x) * 0.5;
        double halfDy = Math.abs(center.y - from.y) * 0.5;
        double halfDz = Math.abs(center.z - from.z) * 0.5;
        double midX = (center.x + from.x) * 0.5;
        double midY = (center.y + from.y) * 0.5;
        double midZ = (center.z + from.z) * 0.5;

        boolean moving = center.distanceToSqr(from) > 0.0036; // more than ~0.06 blocks per tick
        int color = ARGB.opaque(this.potionContents.getColor());
        ColorParticleOption smoke = ColorParticleOption.create(CombatExpanded.SPRAY_SMOKE, color);

        // Counts are per puff: one spray launches several puffs, so each one emits a moderate
        // amount at a constant rate (faster while moving, steady while hovering or resting).
        int count = bounced ? 4 : (moving ? 2 : 1);
        double spread = radius * 0.42;
        level.sendParticles(smoke, midX, midY, midZ, count,
            halfDx + spread, halfDy + spread * 0.5, halfDz + spread, 0.012);

        if (bounced) {
            level.sendParticles(ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, color),
                center.x, center.y, center.z, 2, spread * 0.5, 0.1, spread * 0.5, 0.02);
        }
    }

    /** One-time puff when the cloud is created (several of these overlap into the spray burst). */
    private void emitInitialBurst(ServerLevel level) {
        Vec3 center = this.cloudCenter();
        int color = ARGB.opaque(this.potionContents.getColor());
        ColorParticleOption smoke = ColorParticleOption.create(CombatExpanded.SPRAY_SMOKE, color);
        level.sendParticles(smoke, center.x, center.y, center.z, 4, 0.26, 0.18, 0.26, 0.012);
        level.sendParticles(ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, color),
            center.x, center.y, center.z, 1, 0.18, 0.12, 0.18, 0.02);
        this.lastSmokeCenter = center;
    }

    private Vec3 cloudCenter() {
        return new Vec3(this.getX(), this.getY() + HEIGHT * 0.5, this.getZ());
    }

    /**
     * Shared state of all puffs launched by one spray. A puff never vanishes on its own: the
     * countdown of {@link #LINGER_TICKS} only starts when every puff of the group has reached the
     * ground (or is already gone), and when it runs out the whole group vanishes on one tick.
     * If a puff somehow starts falling again, the countdown is cancelled until it is back on the
     * ground.
     */
    public static final class SprayGroup {
        private final List<SprayCloudEntity> members = new ArrayList<>();
        /** Game time at which the whole group vanishes, or -1 while someone is still descending. */
        private long vanishAt = -1L;

        void add(SprayCloudEntity cloud) {
            this.members.add(cloud);
        }

        private boolean allLanded() {
            // Puffs that are gone (vanished, killed or unloaded) no longer take part in the group and
            // are dropped so a long-lived group never keeps discarded puffs in memory.
            this.members.removeIf(SprayCloudEntity::isRemoved);
            for (SprayCloudEntity cloud : this.members) {
                if (!cloud.landed) {
                    return false;
                }
            }
            return true;
        }

        void update(long now) {
            if (!this.allLanded()) {
                this.vanishAt = -1L;
                return;
            }
            if (this.vanishAt < 0L) {
                this.vanishAt = now + LINGER_TICKS;
            }
        }

        boolean shouldVanish(long now) {
            return this.vanishAt >= 0L && now >= this.vanishAt;
        }
    }
}
