package com.combatexpanded.item;

import com.combatexpanded.entity.SprayCloudEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

import java.util.Set;
import java.util.function.Consumer;

/**
 * A potion that is sprayed instead of thrown or drunk.
 *
 * Using it launches a small fan of flying {@link SprayCloudEntity} puffs of coloured smoke in
 * the direction the player is looking. Every use costs one durability point; when the durability
 * runs out the bottle breaks.
 *
 * <p>The item only relies on the vanilla {@code minecraft:potion_contents} component, so potions
 * added by other mods (their potions, effects, colours and custom names) work exactly like
 * vanilla ones.</p>
 */
public class SprayingPotionItem extends Item {
    /** How many clouds one bottle can spray before it breaks. */
    public static final int MAX_DURABILITY = 16;
    /** Delay between two sprays (ticks). */
    public static final int USE_COOLDOWN_TICKS = 10;

    public SprayingPotionItem(Properties properties) {
        super(properties);
    }

    @Override
    public Component getName(ItemStack stack) {
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) {
            return super.getName(stack);
        }
        String name = potionName(contents);
        // Our own translations only exist for the vanilla potions. Anything else — a potion added
        // by another mod, a potion whose id has no registry namespace, or a custom name that is not
        // one of ours — goes through the localized "Spraying %s" / "Распыление: %s" wrapper with a
        // readable fallback, instead of showing a raw missing translation key.
        if (isModdedPotion(contents) || !VANILLA_POTION_NAMES.contains(name)) {
            return Component.translatable("item.combatexpanded.spraying_potion.modded", moddedPotionName(name));
        }
        return contents.getName(this.descriptionId + ".effect.");
    }

    /** Names of all potions that have their own entry in our language files. */
    private static final Set<String> VANILLA_POTION_NAMES = Set.of(
        "awkward", "empty", "fire_resistance", "harming", "healing", "infested", "invisibility",
        "leaping", "levitation", "luck", "mundane", "night_vision", "oozing", "poison",
        "regeneration", "slow_falling", "slowness", "strength", "swiftness", "thick",
        "turtle_master", "water", "water_breathing", "weakness", "weaving", "wind_charged");

    /** {@code true} if the potion comes from another mod (a registry namespace other than {@code minecraft}). */
    private static boolean isModdedPotion(PotionContents contents) {
        return contents.potion()
            .flatMap(Holder::unwrapKey)
            .map(key -> !key.identifier().getNamespace().equals("minecraft"))
            .orElse(false);
    }

    /**
     * The name suffix vanilla would build the translation key from: the custom name, otherwise the
     * potion's own name, otherwise {@code "empty"} (same rules as {@code PotionContents.getName}).
     * Blank custom names are ignored instead of producing an empty key.
     */
    private static String potionName(PotionContents contents) {
        return contents.customName()
            .filter(name -> !name.isBlank())
            .orElseGet(() -> contents.potion().map(holder -> holder.value().name()).orElse("empty"));
    }

    /**
     * Name of a potion that has no entry of its own. Uses the same translation key a vanilla potion
     * item would use for it ({@code item.minecraft.potion.effect.<name>}), so mods (or resource
     * packs) that localize their potions are shown in the player's language; if that key is missing
     * as well, a readable name is shown instead of a raw translation key.
     */
    private static Component moddedPotionName(String name) {
        return Component.translatableWithFallback(
            "item.minecraft.potion.effect." + name, prettifyPotionName(name));
    }

    /**
     * Turns an id-like potion name ({@code mana_brew}, {@code mana-brew} or {@code mana/brew}) into
     * readable words ({@code Mana Brew}).
     */
    private static String prettifyPotionName(String name) {
        StringBuilder result = new StringBuilder(name.length());
        boolean capitalize = true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_' || c == '/' || c == '-' || c == '.' || Character.isWhitespace(c)) {
                if (result.length() > 0 && result.charAt(result.length() - 1) != ' ') {
                    result.append(' ');
                }
                capitalize = true;
            } else if (capitalize) {
                result.append(Character.toUpperCase(c));
                capitalize = false;
            } else {
                result.append(c);
            }
        }
        int end = result.length();
        while (end > 0 && result.charAt(end - 1) == ' ') {
            end--;
        }
        return end == 0 ? name : result.substring(0, end);
    }

    @Override
    public int getBarColor(ItemStack stack) {
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        return contents != null ? contents.getColor() : super.getBarColor(stack);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, TooltipDisplay display,
                                Consumer<Component> builder, TooltipFlag flag) {
        int remaining = stack.getMaxDamage() - stack.getDamageValue();
        builder.accept(Component.translatable("tooltip.combatexpanded.sprays_left", remaining)
            .withStyle(ChatFormatting.GRAY));
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.getCooldowns().isOnCooldown(stack)) {
            return InteractionResult.FAIL;
        }

        if (level instanceof ServerLevel serverLevel) {
            PotionContents contents = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
            if (SprayCloudEntity.spray(serverLevel, player, contents) > 0) {
                player.awardStat(Stats.ITEM_USED.get(this));
                player.getCooldowns().addCooldown(stack, USE_COOLDOWN_TICKS);
                stack.hurtAndBreak(1, serverLevel,
                    player instanceof ServerPlayer serverPlayer ? serverPlayer : null,
                    broken -> serverLevel.playSound(null,
                        player.getX(), player.getY(), player.getZ(),
                        SoundEvents.GLASS_BREAK, SoundSource.PLAYERS, 0.9F, 1.3F));
            }
        }

        return InteractionResult.SUCCESS;
    }
}
