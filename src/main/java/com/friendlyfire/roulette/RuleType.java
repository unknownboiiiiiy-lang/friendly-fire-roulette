package com.friendlyfire.roulette;

import net.minecraft.ChatFormatting;

import java.util.Locale;

public enum RuleType {
    MEDIC_MODE("medic-mode", "Medic Mode", ChatFormatting.GREEN, "GREEN", false),
    VAMPIRIC("vampiric", "Vampiric", ChatFormatting.DARK_RED, "PURPLE", false),
    GLASS_CANNON("glass-cannon", "Glass Cannon", ChatFormatting.AQUA, "WHITE", false),
    BLOCK_TAX("block-tax", "Block Tax", ChatFormatting.GOLD, "YELLOW", false),
    ANTI_GRAVITY("anti-gravity", "Anti-Gravity Crouch", ChatFormatting.BLUE, "BLUE", false),
    HOT_POTATO("hot-potato", "Hot Potato", ChatFormatting.RED, "RED", true),
    SWAP_PLACES("swap-places", "Swap Places", ChatFormatting.LIGHT_PURPLE, "PINK", false),
    SHARED_HEALTH("shared-health", "Shared Health Pool", ChatFormatting.DARK_GREEN, "GREEN", true),
    LAVA_FLOOR("lava-floor", "Lava Floor Pulse", ChatFormatting.YELLOW, "YELLOW", false),
    INVENTORY_SWAP("inventory-swap", "Inventory Swap", ChatFormatting.DARK_AQUA, "BLUE", true),
    DAMAGE_ROULETTE("damage-roulette", "Damage Roulette", ChatFormatting.DARK_PURPLE, "PURPLE", false),
    PACIFIST_PACT("pacifist-pact", "Pacifist Pact", ChatFormatting.WHITE, "WHITE", false),
    PERSONAL_SPACE("personal-space", "Personal Space", ChatFormatting.GRAY, "WHITE", false),
    MAGNET("magnet", "Magnet", ChatFormatting.DARK_BLUE, "BLUE", false),
    PICKPOCKET_PUNCH("pickpocket-punch", "Pickpocket Punch", ChatFormatting.DARK_GRAY, "PURPLE", false),
    BUTTERFINGERS("butterfingers", "Butterfingers", ChatFormatting.GOLD, "YELLOW", false),
    EXPLOSIVE_MINING("explosive-mining", "Explosive Mining", ChatFormatting.RED, "PINK", false),
    SUDDEN_DEATH("sudden-death", "Sudden Death", ChatFormatting.DARK_RED, "RED", false);

    private final String id;
    private final String display;
    private final ChatFormatting textColor;
    private final String barColor;
    private final boolean team;

    RuleType(String id, String display, ChatFormatting textColor, String barColor, boolean team) {
        this.id = id;
        this.display = display;
        this.textColor = textColor;
        this.barColor = barColor;
        this.team = team;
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

    public static RuleType fromInput(String input) {
        if (input == null) {
            return null;
        }
        String s = input.toLowerCase(Locale.ROOT).replace('_', '-').replace(' ', '-');
        for (RuleType r : values()) {
            if (r.id.equals(s)) {
                return r;
            }
        }
        return null;
    }
}
