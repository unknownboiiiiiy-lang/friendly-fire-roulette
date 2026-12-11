package com.friendlyfire.roulette;

import net.minecraft.ChatFormatting;

import java.util.Locale;

public enum RuleType {
    // ---- personal rules: every player rolls their own
    MEDIC_MODE("medic-mode", "Medic Mode", ChatFormatting.GREEN, "GREEN", false, false, false),
    VAMPIRIC("vampiric", "Vampiric", ChatFormatting.DARK_RED, "PURPLE", false, false, false),
    GLASS_CANNON("glass-cannon", "Glass Cannon", ChatFormatting.AQUA, "WHITE", false, false, false),
    BLOCK_TAX("block-tax", "Block Tax", ChatFormatting.GOLD, "YELLOW", false, true, false),
    ANTI_GRAVITY("anti-gravity", "Anti-Gravity Crouch", ChatFormatting.BLUE, "BLUE", false, false, false),
    SWAP_PLACES("swap-places", "Swap Places", ChatFormatting.LIGHT_PURPLE, "PINK", false, false, false),
    MAGMA_FLOOR("magma-floor", "Magma Floor", ChatFormatting.YELLOW, "YELLOW", false, false, false),
    DAMAGE_ROULETTE("damage-roulette", "Damage Roulette", ChatFormatting.DARK_PURPLE, "PURPLE", false, false, false),
    PACIFIST_PACT("pacifist-pact", "Pacifist Pact", ChatFormatting.WHITE, "WHITE", false, false, false),
    PERSONAL_SPACE("personal-space", "Personal Space", ChatFormatting.GRAY, "WHITE", false, false, false),
    MAGNET("magnet", "Magnet", ChatFormatting.DARK_BLUE, "BLUE", false, false, false),
    PICKPOCKET_PUNCH("pickpocket-punch", "Pickpocket Punch", ChatFormatting.DARK_GRAY, "PURPLE", false, false, false),
    BUTTERFINGERS("butterfingers", "Butterfingers", ChatFormatting.GOLD, "YELLOW", false, false, false),
    EXPLOSIVE_MINING("explosive-mining", "Explosive Mining", ChatFormatting.RED, "PINK", false, false, false),
    BLINK_HICCUP("blink-hiccup", "Blink Hiccup", ChatFormatting.LIGHT_PURPLE, "PINK", false, false, false),
    CLUMSY_HANDS("clumsy-hands", "Clumsy Hands", ChatFormatting.YELLOW, "YELLOW", false, false, false),
    PINATA("pinata", "Pinata", ChatFormatting.LIGHT_PURPLE, "PINK", false, false, false),

    // ---- world-link rules: ONE player rolls it, EVERYONE is affected, and everybody keeps their
    //      own personal rule (these are not global events)
    INVENTORY_SWAP("inventory-swap", "Inventory Swap", ChatFormatting.DARK_AQUA, "BLUE", false, false, true),

    SHARED_HEALTH("shared-health", "Shared Health Pool", ChatFormatting.DARK_GREEN, "GREEN", false, false, true),
    ANVIL_RAIN("anvil-rain", "Anvil Rain", ChatFormatting.GRAY, "WHITE", false, false, true),
    MOB_FRENZY("mob-frenzy", "Mob Frenzy", ChatFormatting.DARK_GREEN, "GREEN", false, false, true),
    MYSTERY_DROPS("mystery-drops", "Mystery Drops", ChatFormatting.LIGHT_PURPLE, "PINK", false, false, true),
    FATTY("fatty", "Fatty", ChatFormatting.GOLD, "YELLOW", false, false, true),
    REVERSE_KNOCKBACK("reverse-knockback", "Reverse Knockback", ChatFormatting.DARK_AQUA, "BLUE", false, false, true),

    // ---- global events: if anyone rolls one, it takes over the whole round for every player
    HOT_POTATO("hot-potato", "Hot Potato", ChatFormatting.RED, "RED", false, true, false),
    SUDDEN_DEATH("sudden-death", "Sudden Death", ChatFormatting.DARK_RED, "RED", false, true, false),
    SUDDEN_BLINDNESS("sudden-blindness", "Sudden Blindness", ChatFormatting.DARK_GRAY, "PURPLE", false, true, false),
    BUNGEE_LEASH("bungee-leash", "Bungee Leash", ChatFormatting.AQUA, "BLUE", false, true, false),
    SMALL("small", "Small", ChatFormatting.GREEN, "GREEN", false, true, false);

    private final String id;
    private final String display;
    private final ChatFormatting textColor;
    private final String barColor;
    private final boolean team;
    private final boolean global;
    private final boolean worldLink;

    RuleType(String id, String display, ChatFormatting textColor, String barColor,
             boolean team, boolean global, boolean worldLink) {
        this.worldLink = worldLink;
        this.id = id;
        this.display = display;
        this.textColor = textColor;
        this.barColor = barColor;
        this.team = team;
        this.global = global;
    }

    public String id() {
        return id;
    }

    public String display() {
        return display;
    }

    public ChatFormatting textColor() {
        return textColor;
    }

    /** Name of a BossEvent.BossBarColor constant (resolved in McCompat). */
    public String barColor() {
        return barColor;
    }

    /** Team rules only make sense with 2+ players holding them. */
    public boolean isTeam() {
        return team;
    }

    /** Global events take over the entire round: every eligible player gets this one rule. */
    public boolean isGlobal() {
        return global;
    }

    /** World-link rules: one holder is enough, the effect covers every eligible player. */
    public boolean isWorldLink() {
        return worldLink;
    }

    public static RuleType fromInput(String input) {
        if (input == null) {
            return null;
        }
        String s = input.toLowerCase(Locale.ROOT).replace('_', '-').replace(' ', '-');
        if (s.equals("lava-floor") || s.equals("lava-floor-pulse")) { // old name
            return MAGMA_FLOOR;
        }
        for (RuleType r : values()) {
            if (r.id.equals(s)) {
                return r;
            }
        }
        return null;
    }
}
