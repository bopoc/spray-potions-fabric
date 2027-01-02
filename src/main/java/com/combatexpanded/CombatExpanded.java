package com.combatexpanded;

import com.combatexpanded.entity.SprayCloudEntity;
import com.combatexpanded.item.SprayingPotionItem;
import com.mojang.serialization.MapCodec;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CombatExpanded implements ModInitializer {
    public static final String MOD_ID = "combatexpanded";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    // ------------------------------------------------------------------------------------------
    // Items
    // ------------------------------------------------------------------------------------------

    public static final ResourceKey<Item> SPRAY_BOTTLE_KEY =
        ResourceKey.create(Registries.ITEM, id("spray_bottle"));
    public static final ResourceKey<Item> SPRAYING_POTION_KEY =
        ResourceKey.create(Registries.ITEM, id("spraying_potion"));

    /** Empty spray bottle — the crafting ingredient every spraying potion is made from. */
    public static final Item SPRAY_BOTTLE = Registry.register(
        BuiltInRegistries.ITEM,
        SPRAY_BOTTLE_KEY,
        new Item(new Item.Properties()
            .setId(SPRAY_BOTTLE_KEY)
            .stacksTo(16))
    );

    /**
     * Spraying potion — carries {@code minecraft:potion_contents} and has durability (number of sprays).
     *
     * <p>The default components are the same as a filled-in vanilla potion item:</p>
     * <ul>
     *   <li>{@code potion_contents} defaults to a water bottle, so a bare stack (for example from
     *       {@code /give} without components or from another mod's recipe) is a valid water spray
     *       instead of a bottle that sprays nothing;</li>
     *   <li>{@code potion_duration_scale} is {@link SprayCloudEntity#POTION_DURATION_SCALE}, so the
     *       effect durations shown in the item tooltip match what the cloud actually applies
     *       (vanilla does the same for lingering potions with 0.25 and tipped arrows with 0.125).</li>
     * </ul>
     */
    public static final SprayingPotionItem SPRAYING_POTION = Registry.register(
        BuiltInRegistries.ITEM,
        SPRAYING_POTION_KEY,
        new SprayingPotionItem(new Item.Properties()
            .setId(SPRAYING_POTION_KEY)
            .durability(SprayingPotionItem.MAX_DURABILITY)
            .component(DataComponents.POTION_CONTENTS, new PotionContents(Potions.WATER))
            .component(DataComponents.POTION_DURATION_SCALE, SprayCloudEntity.POTION_DURATION_SCALE))
    );

    // ------------------------------------------------------------------------------------------
    // Entity: the flying puff of potion smoke
    // ------------------------------------------------------------------------------------------

    public static final ResourceKey<EntityType<?>> SPRAY_CLOUD_KEY =
        ResourceKey.create(Registries.ENTITY_TYPE, id("spray_cloud"));

    public static final EntityType<SprayCloudEntity> SPRAY_CLOUD = Registry.register(
        BuiltInRegistries.ENTITY_TYPE,
        SPRAY_CLOUD_KEY,
        EntityType.Builder.<SprayCloudEntity>of(SprayCloudEntity::new, MobCategory.MISC)
            .sized(SprayCloudEntity.WIDTH, SprayCloudEntity.HEIGHT)
            .clientTrackingRange(8)
            .updateInterval(1)
            .alwaysUpdateVelocity(true)
            .noSummon()
            .fireImmune()
            .build(SPRAY_CLOUD_KEY)
    );

    // ------------------------------------------------------------------------------------------
    // Particle: tinted, soft smoke puffs (client provider is registered in CombatExpandedClient)
    // ------------------------------------------------------------------------------------------

    public static final ParticleType<ColorParticleOption> SPRAY_SMOKE = Registry.register(
        BuiltInRegistries.PARTICLE_TYPE,
        ResourceKey.create(Registries.PARTICLE_TYPE, id("spray_smoke")),
        new ParticleType<ColorParticleOption>(true) {
            @Override
            public MapCodec<ColorParticleOption> codec() {
                return ColorParticleOption.codec(this);
            }

            @Override
            public StreamCodec<? super RegistryFriendlyByteBuf, ColorParticleOption> streamCodec() {
                return ColorParticleOption.streamCodec(this);
            }
        }
    );

    public static ItemStack sprayingPotionOf(Holder<Potion> potion) {
        return PotionContents.createItemStack(SPRAYING_POTION, potion);
    }

    @Override
    public void onInitialize() {
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.INGREDIENTS)
            .register(output -> output.accept(SPRAY_BOTTLE));

        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.COMBAT)
            .register(output -> BuiltInRegistries.POTION.listElements()
                .forEach(potion -> output.accept(sprayingPotionOf(potion))));

        LOGGER.info("Combat Expanded initialized");
    }
}
