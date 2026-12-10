package com.friendlyfire.roulette;

import net.minecraft.ChatFormatting;

import java.util.Locale;

public enum RuleType {
    // ---- personal rules: every player rolls their own
    MEDIC_MODE("medic-mode", "Medic Mode", ChatFormatting.GREEN, "GREEN", false, false),
    VAMPIRIC("vampiric", "Vampiric", ChatFormatting.DARK_RED, "PURPLE", false, false),
    GLASS_CANNON("glass-cannon", "Glass Cannon", ChatFormatting.AQUA, "WHITE", false, false),
    BLOCK_TAX("block-tax", "Block Tax", ChatFormatting.GOLD, "YELLOW", false, false),
    ANTI_GRAVITY("anti-gravity", "Anti-Gravity Crouch", ChatFormatting.BLUE, "BLUE", false, false),
    SWAP_PLACES("swap-places", "Swap Places", ChatFormatting.LIGHT_PURPLE, "PINK", false, false),
    MAGMA_FLOOR("magma-floor", "Magma Floor", ChatFormatting.YELLOW, "YELLOW", false, false),
    DAMAGE_ROULETTE("damage-roulette", "Damage Roulette", ChatFormatting.DARK_PURPLE, "PURPLE", false, false),
    PACIFIST_PACT("pacifist-pact", "Pacifist Pact", ChatFormatting.WHITE, "WHITE", false, false),
    PERSONAL_SPACE("personal-space", "Personal Space", ChatFormatting.GRAY, "WHITE", false, false),
    MAGNET("magnet", "Magnet", ChatFormatting.DARK_BLUE, "BLUE", false, false),
    PICKPOCKET_PUNCH("pickpocket-punch", "Pickpocket Punch", ChatFormatting.DARK_GRAY, "PURPLE", false, false),
    BUTTERFINGERS("butterfingers", "Butterfingers", ChatFormatting.GOLD, "YELLOW", false, false),
    EXPLOSIVE_MINING("explosive-mining", "Explosive Mining", ChatFormatting.RED, "PINK", false, false),
    BLINK_HICCUP("blink-hiccup", "Blink Hiccup", ChatFormatting.LIGHT_PURPLE, "PINK", false, false),

    // ---- team rule: needs at least two holders to do anything
    INVENTORY_SWAP("inventory-swap", "Inventory Swap", ChatFormatting.DARK_AQUA, "BLUE", true, false),

    // ---- world-link rule: one player rolls it, EVERYONE shares the effect, but everybody keeps
    //      their own personal rule (it is not a global event)
    SHARED_HEALTH("shared-health", "Shared Health Pool", ChatFormatting.DARK_GREEN, "GREEN", false, false),

    // ---- global events: if anyone rolls one, it takes over the whole round for every player
    HOT_POTATO("hot-potato", "Hot Potato", ChatFormatting.RED, "RED", false, true),
    SUDDEN_DEATH("sudden-death", "Sudden Death", ChatFormatting.DARK_RED, "RED", false, true),
    SUDDEN_BLINDNESS("sudden-blindness", "Sudden Blindness", ChatFormatting.DARK_GRAY, "PURPLE", false, true),
    BUNGEE_LEASH("bungee-leash", "Bungee Leash", ChatFormatting.AQUA, "BLUE", false, true);

    private final String id;
    private final String display;
    private final ChatFormatting textColor;
    private final String barColor;
    private final boolean team;
    private final boolean global;

    RuleType(String id, String display, ChatFormatting textColor, String barColor, boolean team, boolean global) {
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
