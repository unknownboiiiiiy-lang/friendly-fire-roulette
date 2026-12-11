package com.friendlyfire.roulette;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * config/friendly-fire-roulette.json - same keys, toggles and weights as the old config.yml.
 * Missing keys are filled with defaults and written back, so the file always shows every option.
 */
public final class RouletteConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final String DEFAULTS_JSON = """
            {
              "_help": "Every rule has 'enabled' and 'weight' (higher = more often). Use /roulette reload after editing.",
              "timer-seconds": 300,
              "warning-seconds": 10,
              "same-rule-for-everyone": false,
              "avoid-repeats": true,
              "command-access": "auto",
              "rules": {
                "medic-mode": { "enabled": true, "weight": 1, "heal-hearts": 2 },
                "vampiric": { "enabled": true, "weight": 1, "heal-hearts-per-kill": 1, "block-natural-regen": true },
                "glass-cannon": { "enabled": true, "weight": 1, "max-hearts": 5, "damage-multiplier": 2.0 },
                "block-tax": { "enabled": true, "weight": 1, "damage-hearts": 0.5 },
                "anti-gravity": {
                  "enabled": true, "weight": 1, "launch-height-blocks": 10, "cooldown-seconds": 3,
                  "pick-from-nearest": 3, "no-fall-damage": false
                },
                "hot-potato": {
                  "enabled": true, "weight": 1, "seconds-to-punch": 20,
                  "explosion-power": 2.5, "explosion-breaks-blocks": false
                },
                "swap-places": { "enabled": true, "weight": 1, "cooldown-seconds": 2 },
                "shared-health": { "enabled": true, "weight": 1 },
                "magma-floor": { "enabled": true, "weight": 1, "duration-ticks": 50, "delay-ticks": 20, "check-ticks": 2 },
                "inventory-swap": { "enabled": true, "weight": 1, "interval-seconds": 20 },
                "damage-roulette": { "enabled": true, "weight": 1 },
                "pacifist-pact": { "enabled": true, "weight": 1, "knockback-blocks": 6.0, "hop-speed": 0.4, "cooldown-seconds": 0.5 },
                "personal-space": {
                  "enabled": true, "weight": 1, "radius-blocks": 10.0, "delay-seconds": 2,
                  "levitation-seconds": 2, "levitation-amplifier": 1
                },
                "magnet": { "enabled": true, "weight": 1, "interval-seconds": 5, "radius-blocks": 20.0, "pull-blocks": 5.0 },
                "pickpocket-punch": { "enabled": true, "weight": 1, "cooldown-seconds": 2 },
                "butterfingers": {
                  "enabled": true, "weight": 1, "drop-count": 3, "cooldown-seconds": 1, "pickup-delay-ticks": 30
                },
                "explosive-mining": {
                  "enabled": true, "weight": 1, "blocks-per-explosion": 10, "ignite-creeper": false,
                  "fuse-ticks": 30, "harmless-launch-only": false, "explosion-power": 3.0
                },
                "blink-hiccup": { "enabled": true, "weight": 1, "min-blocks": 5, "max-blocks": 12, "attempts": 12 },
                "sudden-death": { "enabled": true, "weight": 1, "max-hearts": 1.0 },
                "sudden-blindness": { "enabled": true, "weight": 1, "duration-seconds": 10, "min-gap-seconds": 15, "max-gap-seconds": 30 },
                "anvil-rain": { "enabled": true, "weight": 1, "min-interval-seconds": 5, "max-interval-seconds": 20, "drop-height": 12 },
                "mob-frenzy": { "enabled": true, "weight": 1, "radius-blocks": 50.0, "speed-amplifier": 9, "effect-ticks": 40, "check-ticks": 10 },
                "clumsy-hands": { "enabled": true, "weight": 1, "min-interval-seconds": 5, "max-interval-seconds": 20, "fling-blocks": 5.0, "pickup-delay-ticks": 30 },
                "pinata": { "enabled": true, "weight": 1, "drop-count": 4, "cooldown-seconds": 1.0, "pickup-delay-ticks": 20 },
                "fatty": { "enabled": true, "weight": 1 },
                "reverse-knockback": { "enabled": true, "weight": 1, "pull-strength": 0.6, "hop": 0.2 },
                "small": { "enabled": true, "weight": 1, "scale": 0.4 },
                "mystery-drops": { "enabled": true, "weight": 1 },
                "bungee-leash": { "enabled": true, "weight": 1, "max-distance-blocks": 12.0, "check-ticks": 2 }
              }
            }
            """;

    private final Path file;
    private JsonObject root;

    public RouletteConfig() {
        this.file = FabricLoader.getInstance().getConfigDir().resolve("friendly-fire-roulette.json");
        this.root = defaults();
    }

    private static JsonObject defaults() {
        return JsonParser.parseString(DEFAULTS_JSON).getAsJsonObject();
    }

    /**
     * Loads the file (creating it if needed).
     *
     * @return null on success, or an error message. On error the previous settings are kept.
     */
    public String load() {
        JsonObject merged = defaults();
        boolean needsWrite = true;
        if (Files.exists(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                JsonElement parsed = JsonParser.parseReader(r);
                if (!parsed.isJsonObject()) {
                    return "config/friendly-fire-roulette.json must contain a JSON object.";
                }
                JsonObject user = parsed.getAsJsonObject();
                needsWrite = merge(merged, user);
            } catch (Exception e) {
                return "Could not read config/friendly-fire-roulette.json: " + e.getMessage();
            }
        }
        root = merged;
        if (needsWrite) {
            save();
        }
        return null;
    }

    /** Copies user values over the defaults. Returns true if the file is missing any default key. */
    private static boolean merge(JsonObject base, JsonObject user) {
        boolean missing = false;
        for (String key : base.keySet()) {
            if (!user.has(key)) {
                missing = true;
            }
        }
        for (String key : user.keySet()) {
            JsonElement u = user.get(key);
            JsonElement b = base.get(key);
            if (b != null && b.isJsonObject() && u.isJsonObject()) {
                if (merge(b.getAsJsonObject(), u.getAsJsonObject())) {
                    missing = true;
                }
            } else if (b != null) {
                base.add(key, u);
            }
            // keys that aren't known defaults are ignored
        }
        return missing;
    }

    public void save() {
        try {
            Files.createDirectories(file.getParent());
            try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(root, w);
            }
        } catch (IOException e) {
            FriendlyFireRouletteMod.LOGGER.warn("Could not save {}", file, e);
        }
    }

    // ------------------------------------------------------------------ accessors

    private JsonElement find(String path) {
        JsonElement cur = root;
        for (String part : path.split("\\.")) {
            if (cur == null || !cur.isJsonObject()) {
                return null;
            }
            cur = cur.getAsJsonObject().get(part);
        }
        return cur;
    }

    public double d(String path, double def) {
        try {
            JsonElement e = find(path);
            return e == null || e.isJsonNull() ? def : e.getAsDouble();
        } catch (RuntimeException ex) {
            return def;
        }
    }

    public int i(String path, int def) {
        return (int) Math.round(d(path, def));
    }

    public boolean b(String path, boolean def) {
        try {
            JsonElement e = find(path);
            return e == null || e.isJsonNull() ? def : e.getAsBoolean();
        } catch (RuntimeException ex) {
            return def;
        }
    }

    public String s(String path, String def) {
        try {
            JsonElement e = find(path);
            return e == null || e.isJsonNull() ? def : e.getAsString();
        } catch (RuntimeException ex) {
            return def;
        }
    }

    public boolean ruleEnabled(RuleType r) {
        return b("rules." + r.id() + ".enabled", true);
    }

    public double ruleWeight(RuleType r) {
        return d("rules." + r.id() + ".weight", 1.0);
    }

    public void setTimerSeconds(int seconds) {
        root.addProperty("timer-seconds", seconds);
        save();
    }
}
