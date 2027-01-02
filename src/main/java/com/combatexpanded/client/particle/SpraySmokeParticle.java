package com.combatexpanded.client.particle;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

/**
 * A campfire-style puff of coloured smoke.
 *
 * <p>The look is built on the vanilla campfire smoke sprites ({@code minecraft:big_smoke_*}),
 * tinted with the potion colour. Puffs hang in the air where they were emitted and only sink
 * very slowly, then thin out after a short life, so a sprayed cloud reads as a floating coloured
 * mist rather than a fast-moving streak.</p>
 */
public class SpraySmokeParticle extends SingleQuadParticle {
    /**
     * Lifetime (1.2-2.0 s). Long enough that consecutive puffs overlap into one steady cloud
     * instead of visibly blinking in and out.
     */
    private static final int MIN_LIFETIME = 24;
    private static final int MAX_LIFETIME = 40;
    /** Same visual scale as vanilla campfire smoke (quad size 0.3-0.6 blocks). */
    private static final float SIZE_SCALE = 3.0F;
    /** Downward pull (0.04 * gravity per tick) - low enough that puffs hover and barely sink. */
    private static final float SINK_GRAVITY = 0.012F;
    /** Fraction of the incoming particle packet velocity that is kept (almost none - smoke hovers). */
    private static final double INHERITED_VELOCITY = 0.05D;
    /** Alpha during the steady part of the puff's life. */
    private static final float MAX_ALPHA = 0.85F;

    private final float spin;

    protected SpraySmokeParticle(ClientLevel level, double x, double y, double z,
                                 double xd, double yd, double zd,
                                 ColorParticleOption option, SpriteSet sprites, RandomSource random) {
        super(level, x, y, z, xd, yd, zd, sprites.get(random));

        this.lifetime = MIN_LIFETIME + random.nextInt(MAX_LIFETIME - MIN_LIFETIME + 1);
        // scale() multiplies the random 0.1-0.2 quad size and sets the bounding box; the box is
        // then set to the same 0.25 used by vanilla campfire smoke.
        this.scale(SIZE_SCALE);
        this.setSize(0.25F, 0.25F);
        this.gravity = SINK_GRAVITY;
        this.friction = 0.985F;
        this.hasPhysics = false;

        // Hover: keep only a tiny part of the packet velocity and add a faint random drift.
        this.xd = xd * INHERITED_VELOCITY + (random.nextDouble() - 0.5D) * 0.010D;
        this.yd = yd * INHERITED_VELOCITY + (random.nextDouble() - 0.5D) * 0.008D;
        this.zd = zd * INHERITED_VELOCITY + (random.nextDouble() - 0.5D) * 0.010D;

        this.setColor(option.getRed(), option.getGreen(), option.getBlue());
        this.alpha = 0.0F;

        // A very slow tumble so the puffs feel alive without looking like spinning sprites.
        this.roll = (random.nextFloat() - 0.5F) * 0.5F;
        this.oRoll = this.roll;
        this.spin = (random.nextFloat() - 0.5F) * 0.006F;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.removed) {
            return;
        }

        float progress = (float) this.age / (float) this.lifetime;
        // Fade in quickly, stay dense for most of the life, then dissolve smoothly at the very end.
        float fadeIn = Mth.clamp((float) this.age / 1.5F, 0.0F, 1.0F);
        float fadeOut = 1.0F - smoothstep(0.65F, 1.0F, progress);
        this.alpha = MAX_ALPHA * fadeIn * fadeOut;

        this.oRoll = this.roll;
        this.roll += this.spin;
    }

    @Override
    public float getQuadSize(float partialTick) {
        float progress = Mth.clamp(((float) this.age + partialTick) / (float) this.lifetime, 0.0F, 1.0F);
        // Swell slightly as the smoke drifts apart, like real smoke.
        return this.quadSize * (0.85F + 0.35F * progress);
    }

    @Override
    protected Layer getLayer() {
        return Layer.TRANSLUCENT;
    }

    private static float smoothstep(float edge0, float edge1, float value) {
        float t = Mth.clamp((value - edge0) / (edge1 - edge0), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    /** Creates coloured campfire-style smoke particles for {@code combatexpanded:spray_smoke}. */
    public static final class Provider implements ParticleProvider<ColorParticleOption> {
        private final SpriteSet sprites;

        public Provider(SpriteSet sprites) {
            this.sprites = sprites;
        }

        @Override
        public Particle createParticle(ColorParticleOption option, ClientLevel level,
                                       double x, double y, double z,
                                       double xd, double yd, double zd,
                                       RandomSource random) {
            return new SpraySmokeParticle(level, x, y, z, xd, yd, zd, option, this.sprites, random);
        }
    }
}
