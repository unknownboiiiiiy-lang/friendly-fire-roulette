package com.friendlyfire.roulette;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Decides who holds which rule, runs the countdown and shows the boss bars.
 * Everything here runs on the server thread (called from Fabric events / the server tick).
 */
public final class RouletteManager {

    private final RouletteConfig config;
    private final RuleEffects effects;
    private final Random random = new Random();

    private MinecraftServer server;
    private long tick;

    private final Map<UUID, RuleType> assignments = new HashMap<>();
    private final Map<UUID, RuleType> lastRules = new HashMap<>();
    private final Map<UUID, ServerBossEvent> bars = new HashMap<>();
    private RuleType lastGlobal;
    /** The global event taking over the current round (null when players have their own rules). */
    private RuleType activeGlobal;

    private boolean running;
    private int remaining;

    private record Task(long due, Runnable action) {
    }

    private final List<Task> tasks = new ArrayList<>();

    RouletteManager(RouletteConfig config) {
        this.config = config;
        this.effects = new RuleEffects(config, this);
    }

    RuleEffects effects() {
        return effects;
    }

    RouletteConfig config() {
        return config;
    }

    // ------------------------------------------------------------------ server / scheduling

    void setServer(MinecraftServer server) {
        this.server = server;
    }

    MinecraftServer server() {
        return server;
    }

    long tickCount() {
        return tick;
    }

    void schedule(int delayTicks, Runnable action) {
        tasks.add(new Task(tick + Math.max(0, delayTicks), action));
    }

    ServerPlayer player(UUID id) {
        return server == null ? null : server.getPlayerList().getPlayer(id);
    }

    private List<ServerPlayer> online() {
        return server == null ? List.of() : McCompat.players(server);
    }

    // ------------------------------------------------------------------ state queries

    public boolean isRunning() {
        return running;
    }

    public int getInterval() {
        return Math.max(15, config.i("timer-seconds", 300));
    }

    public int getRemaining() {
        return remaining;
    }

    /** Creative and spectator players never get rules. */
    public static boolean isEligible(ServerPlayer p) {
        return !p.isSpectator() && !p.isCreative() && !p.isRemoved();
    }

    public List<ServerPlayer> eligiblePlayers() {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : online()) {
            if (isEligible(p)) {
                out.add(p);
            }
        }
        return out;
    }

    public RuleType ruleOf(ServerPlayer p) {
        return assignments.get(p.getUUID());
    }

    public boolean has(ServerPlayer p, RuleType rule) {
        return running && p != null && assignments.get(p.getUUID()) == rule && isEligible(p);
    }

    public List<ServerPlayer> holders(RuleType rule) {
        List<ServerPlayer> out = new ArrayList<>();
        if (!running) {
            return out;
        }
        for (ServerPlayer p : online()) {
            if (assignments.get(p.getUUID()) == rule && isEligible(p) && p.isAlive()) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * World-link rules: as soon as ONE alive player holds the rule, every alive eligible player
     * is affected by it. Empty when nobody holds it.
     */
    public List<ServerPlayer> linkMembers(RuleType rule) {
        List<ServerPlayer> out = new ArrayList<>();
        if (holders(rule).isEmpty()) {
            return out;
        }
        for (ServerPlayer p : eligiblePlayers()) {
            if (p.isAlive()) {
                out.add(p);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ control

    public boolean start() {
        if (running) {
            return false;
        }
        running = true;
        remaining = getInterval();
        effects.start();
        rotate();
        return true;
    }

    public boolean stop() {
        if (!running) {
            return false;
        }
        shutdown();
        return true;
    }

    /** Stops everything and cleans up. Safe to call any time. */
    public void shutdown() {
        running = false;
        for (ServerPlayer p : online()) {
            apply(p, null);
        }
        for (ServerBossEvent bar : bars.values()) {
            bar.removeAllPlayers();
        }
        assignments.clear();
        bars.clear();
        activeGlobal = null;
        effects.shutdown();
        tasks.clear();
    }

    public void skip() {
        if (!running) {
            return;
        }
        rotate();
        remaining = getInterval();
    }

    public void setInterval(int seconds) {
        config.setTimerSeconds(seconds);
        if (running) {
            remaining = seconds;
            refreshBars();
        }
    }

    /** Called after /roulette reload. */
    public void onConfigReloaded() {
        if (running) {
            remaining = Math.min(remaining, getInterval());
            refreshBars();
        }
    }

    /** Gives the given rule to the given players right now (for retakes). */
    public int forceRule(RuleType rule, Collection<ServerPlayer> targets) {
        int count = 0;
        if (rule.isGlobal()) {
            // a global event always takes over the whole round, whoever it was aimed at
            effects.beginRound();
            activeGlobal = rule;
            targets = eligiblePlayers();
        }
        for (ServerPlayer p : targets) {
            if (!isEligible(p)) {
                continue;
            }
            apply(p, rule);
            announce(p, rule);
            count++;
        }
        effects.reconcile();
        announceWorldLink();
        refreshBars();
        return count;
    }

    // ------------------------------------------------------------------ ticking

    void onServerTick(MinecraftServer srv) {
        this.server = srv;
        tick++;

        if (!tasks.isEmpty()) {
            List<Task> due = new ArrayList<>();
            for (Task t : tasks) {
                if (t.due() <= tick) {
                    due.add(t);
                }
            }
            tasks.removeAll(due);
            for (Task t : due) {
                try {
                    t.action().run();
                } catch (RuntimeException e) {
                    FriendlyFireRouletteMod.LOGGER.warn("Scheduled roulette task failed", e);
                }
            }
        }

        if (!running) {
            return;
        }
        effects.tickEveryTick();

        if (tick % 20 == 0) {
            secondTick();
        }
    }

    private void secondTick() {
        remaining--;
        int warning = config.i("warning-seconds", 10);
        if (remaining <= 0) {
            rotate();
            remaining = getInterval();
        } else if (remaining <= warning) {
            float pitch = remaining <= 3 ? 1.8f : 1.2f;
            for (ServerPlayer p : eligiblePlayers()) {
                McCompat.sound(p, SoundEvents.NOTE_BLOCK_HAT, 0.6f, pitch);
            }
        }
        syncEligibility();
        effects.tickSecond();
        refreshBars();
    }

    /** Picks up players who left creative/spectator (and drops those who entered it). */
    private void syncEligibility() {
        boolean changed = false;
        for (ServerPlayer p : online()) {
            boolean has = assignments.containsKey(p.getUUID());
            if (isEligible(p) && !has) {
                assignNew(p);
                changed = true;
            } else if (!isEligible(p) && has) {
                apply(p, null);
                McCompat.setGlowing(p, false);
                changed = true;
            }
        }
        if (changed) {
            effects.reconcile();
        }
    }

    // ------------------------------------------------------------------ rotation

    public void rotate() {
        List<ServerPlayer> eligible = eligiblePlayers();
        boolean sameRule = config.b("same-rule-for-everyone", false);
        boolean avoid = config.b("avoid-repeats", true);
        boolean allowGlobal = eligible.size() >= 2; // global events need company

        effects.beginRound();
        activeGlobal = null;

        Map<UUID, RuleType> next = new HashMap<>();
        if (!eligible.isEmpty()) {
            if (sameRule) {
                RuleType r = pickRule(avoid ? lastGlobal : null, eligible.size(), allowGlobal);
                lastGlobal = r;
                if (r != null) {
                    for (ServerPlayer p : eligible) {
                        next.put(p.getUUID(), r);
                    }
                }
            } else {
                for (ServerPlayer p : eligible) {
                    RuleType r = pickRule(avoid ? lastRules.get(p.getUUID()) : null, eligible.size(), allowGlobal);
                    if (r != null) {
                        next.put(p.getUUID(), r);
                    }
                }
            }
            // If anybody rolled a global event, one of the rolled ones takes over everybody.
            List<RuleType> rolledGlobals = new ArrayList<>();
            for (RuleType r : next.values()) {
                if (r.isGlobal()) {
                    rolledGlobals.add(r);
                }
            }
            if (!rolledGlobals.isEmpty() && allowGlobal) {
                activeGlobal = rolledGlobals.get(random.nextInt(rolledGlobals.size()));
                for (ServerPlayer p : eligible) {
                    next.put(p.getUUID(), activeGlobal);
                }
            } else {
                ensureTeamSizes(eligible, next);
            }
        }
        if (next.isEmpty() && !eligible.isEmpty()) {
            FriendlyFireRouletteMod.LOGGER.warn("No rules are enabled in the config - nobody got a rule.");
        }

        for (ServerPlayer p : online()) {
            RuleType r = next.get(p.getUUID());
            apply(p, r);
            if (r != null) {
                announce(p, r);
            }
        }
        effects.reconcile();
        announceWorldLink();
        refreshBars();
    }

    /** World-link rules affect everybody: tell the players who didn't roll them that they're in too. */
    private void announceWorldLink() {
        for (RuleType rule : RuleType.values()) {
            if (!rule.isWorldLink() || holders(rule).isEmpty()) {
                continue;
            }
            for (ServerPlayer p : eligiblePlayers()) {
                if (assignments.get(p.getUUID()) != rule) {
                    McCompat.chat(p, Component.literal("[" + rule.display() + "] Someone rolled it - " + linkNotice(rule))
                            .withStyle(rule.textColor()));
                    McCompat.actionBar(p, Component.literal(rule.display() + ": " + linkNotice(rule))
                            .withStyle(rule.textColor()));
                }
            }
        }
    }

    private static String linkNotice(RuleType rule) {
        return switch (rule) {
            case SHARED_HEALTH -> "everyone shares one health bar this round!";
            case INVENTORY_SWAP -> "everyone's inventories rotate this round!";
            case ANVIL_RAIN -> "anvils will fall on everyone at random moments!";
            case MOB_FRENZY -> "every hostile mob near you is hyper-fast this round!";
            case MYSTERY_DROPS -> "every block anyone breaks drops a random block!";
            case FATTY -> "nobody can jump this round - find the stairs!";
            case REVERSE_KNOCKBACK -> "hits pull victims toward the attacker this round!";
            default -> "it affects everyone this round!";
        };
    }

    private static String linkTag(RuleType rule) {
        return switch (rule) {
            case SHARED_HEALTH -> "[Health linked]";
            case INVENTORY_SWAP -> "[Inv Linked]";
            case ANVIL_RAIN -> "[Anvil Rain]";
            case MOB_FRENZY -> "[Mob Frenzy]";
            case MYSTERY_DROPS -> "[Mystery Drops]";
            case FATTY -> "[Fatty]";
            case REVERSE_KNOCKBACK -> "[Reverse KB]";
            default -> "[linked]";
        };
    }

    /** Team rules (inventory swap) need at least two holders. */
    private void ensureTeamSizes(List<ServerPlayer> eligible, Map<UUID, RuleType> next) {
        if (eligible.size() < 2) {
            return;
        }
        for (RuleType team : RuleType.values()) {
            if (!team.isTeam()) {
                continue;
            }
            List<UUID> holders = new ArrayList<>();
            for (Map.Entry<UUID, RuleType> e : next.entrySet()) {
                if (e.getValue() == team) {
                    holders.add(e.getKey());
                }
            }
            if (holders.size() == 1) {
                List<ServerPlayer> others = new ArrayList<>();
                for (ServerPlayer p : eligible) {
                    if (!p.getUUID().equals(holders.get(0))) {
                        others.add(p);
                    }
                }
                if (!others.isEmpty()) {
                    next.put(others.get(random.nextInt(others.size())).getUUID(), team);
                }
            }
        }
    }

    private RuleType pickRule(RuleType exclude, int eligibleCount, boolean allowGlobal) {
        List<RuleType> pool = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        for (RuleType r : RuleType.values()) {
            if (!config.ruleEnabled(r)) {
                continue;
            }
            double w = config.ruleWeight(r);
            if (w <= 0) {
                continue;
            }
            if (r.isTeam() && eligibleCount < 2) {
                continue;
            }
            if (r == RuleType.INVENTORY_SWAP && eligibleCount < 2) {
                continue; // nothing to swap with
            }
            if (r.isGlobal() && (!allowGlobal || eligibleCount < 2)) {
                continue;
            }
            pool.add(r);
            weights.add(w);
        }
        if (pool.isEmpty()) {
            return null;
        }
        if (exclude != null && pool.size() > 1) {
            int idx = pool.indexOf(exclude);
            if (idx >= 0) {
                pool.remove(idx);
                weights.remove(idx);
            }
        }
        double total = 0;
        for (double w : weights) {
            total += w;
        }
        double roll = random.nextDouble() * total;
        double acc = 0;
        for (int i = 0; i < pool.size(); i++) {
            acc += weights.get(i);
            if (roll < acc) {
                return pool.get(i);
            }
        }
        return pool.get(pool.size() - 1);
    }

    private void apply(ServerPlayer p, RuleType rule) {
        UUID id = p.getUUID();
        RuleType old = assignments.get(id);
        if (old != null) {
            effects.deactivate(p, old);
        }
        if (rule == null) {
            assignments.remove(id);
            ServerBossEvent bar = bars.remove(id);
            if (bar != null) {
                bar.removePlayer(p);
            }
            return;
        }
        assignments.put(id, rule);
        lastRules.put(id, rule);
        effects.activate(p, rule);
    }

    private void announce(ServerPlayer p, RuleType rule) {
        McCompat.title(p,
                Component.literal(rule.display()).withStyle(rule.textColor(), ChatFormatting.BOLD),
                Component.literal(describe(p, rule)).withStyle(ChatFormatting.WHITE),
                6, 60, 12);
        McCompat.sound(p, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    // ------------------------------------------------------------------ boss bars

    private void refreshBars() {
        for (ServerPlayer p : online()) {
            if (assignments.containsKey(p.getUUID()) && isEligible(p)) {
                updateBar(p);
            }
        }
    }

    private void updateBar(ServerPlayer p) {
        UUID id = p.getUUID();
        RuleType rule = assignments.get(id);
        if (rule == null) {
            return;
        }
        ServerBossEvent bar = bars.get(id);
        if (bar == null) {
            bar = McCompat.newBar(Component.empty(), rule.barColor());
            bars.put(id, bar);
            bar.addPlayer(p);
        }
        int warning = config.i("warning-seconds", 10);
        boolean warn = remaining <= warning;

        Component name;
        if (warn) {
            name = Component.literal("Rule change in " + remaining + "s!")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
                    .append(Component.literal("  (now: " + rule.display() + ")").withStyle(ChatFormatting.GRAY));
        } else {
            name = Component.literal(rule.display()).withStyle(rule.textColor(), ChatFormatting.BOLD)
                    .append(Component.literal(" - " + describe(p, rule)).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal("   " + formatTime(remaining)).withStyle(ChatFormatting.GRAY));
            for (RuleType link : RuleType.values()) {
                if (link.isWorldLink() && link != rule && !holders(link).isEmpty()) {
                    name = name.copy().append(Component.literal("  " + linkTag(link))
                            .withStyle(link.textColor()));
                }
            }
        }
        bar.setName(name);
        McCompat.setBarColor(bar, warn ? "RED" : rule.barColor());
        bar.setProgress(Math.max(0f, Math.min(1f, remaining / (float) getInterval())));
    }

    private static String formatTime(int seconds) {
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private static String num(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static String hearts(double v) {
        return v == 1.0 ? "1 heart" : num(v) + " hearts";
    }

    String describe(ServerPlayer p, RuleType rule) {
        RouletteConfig c = config;
        return switch (rule) {
            case MEDIC_MODE -> "Bare-hand punches heal players for "
                    + hearts(c.d("rules.medic-mode.heal-hearts", 2));
            case VAMPIRIC -> "Kill a mob to heal "
                    + hearts(c.d("rules.vampiric.heal-hearts-per-kill", 1))
                    + (c.b("rules.vampiric.block-natural-regen", true) ? " (no natural regen)" : "");
            case GLASS_CANNON -> "Only " + hearts(c.d("rules.glass-cannon.max-hearts", 5))
                    + " total, but " + num(c.d("rules.glass-cannon.damage-multiplier", 2.0)) + "x damage";
            case BLOCK_TAX -> "GLOBAL: every block anyone places hurts a random player for "
                    + hearts(c.d("rules.block-tax.damage-hearts", 0.5));
            case ANTI_GRAVITY -> "Crouch to launch a nearby player "
                    + num(c.d("rules.anti-gravity.launch-height-blocks", 10)) + " blocks up";
            case HOT_POTATO -> effects.isHotPotatoOver()
                    ? "The potato exploded - event over until the next round"
                    : effects.isIt(p)
                    ? "GLOBAL: YOU ARE IT! Punch someone in " + effects.hotSecondsLeft() + "s"
                    : "GLOBAL: one player is IT - the first explosion ends it for everyone";
            case SWAP_PLACES -> "Take damage and you swap places with a random player";
            case SHARED_HEALTH -> "WORLD-LINK: everyone shares your one health bar (own rules stay)";
            case MAGMA_FLOOR -> "Blocks you stand on turn to magma after "
                    + num(c.i("rules.magma-floor.delay-ticks", 20) / 20.0) + "s - keep moving";
            case INVENTORY_SWAP -> "WORLD-LINK: everyone's inventories rotate every "
                    + c.i("rules.inventory-swap.interval-seconds", 20) + "s";
            case ANVIL_RAIN -> "WORLD-LINK: anvils fall on everyone every "
                    + c.i("rules.anvil-rain.min-interval-seconds", 5) + "-"
                    + c.i("rules.anvil-rain.max-interval-seconds", 20) + "s, no warning";
            case MOB_FRENZY -> "WORLD-LINK: hostile mobs within "
                    + num(c.d("rules.mob-frenzy.radius-blocks", 50.0)) + " blocks get Speed "
                    + (c.i("rules.mob-frenzy.speed-amplifier", 9) + 1);
            case CLUMSY_HANDS -> "Every " + c.i("rules.clumsy-hands.min-interval-seconds", 5) + "-"
                    + c.i("rules.clumsy-hands.max-interval-seconds", 20) + "s (random) you fling whatever you're holding";
            case PINATA -> "Whenever you take damage you burst out "
                    + c.i("rules.pinata.drop-count", 4) + " random blocks";
            case FATTY -> "WORLD-LINK: nobody can jump - use stairs and slabs";
            case REVERSE_KNOCKBACK -> "WORLD-LINK: hits pull the victim toward the attacker instead of pushing them away";
            case SMALL -> "GLOBAL: everyone shrinks to " + num(c.d("rules.small.scale", 0.4)) + "x size";
            case MYSTERY_DROPS -> "WORLD-LINK: every block anyone breaks drops a random block";
            case DAMAGE_ROULETTE -> "Any damage you take lands on a random other player instead";
            case PACIFIST_PACT -> "Your punches do no damage, but launch you and your victim apart";
            case PERSONAL_SPACE -> "Stay within " + num(c.d("rules.personal-space.radius-blocks", 10.0))
                    + " blocks of someone for " + num(c.d("rules.personal-space.delay-seconds", 2))
                    + "s and you both float away";
            case MAGNET -> "Every " + c.i("rules.magnet.interval-seconds", 5)
                    + "s you pull players within " + num(c.d("rules.magnet.radius-blocks", 20.0))
                    + " blocks " + num(c.d("rules.magnet.pull-blocks", 5.0)) + " blocks toward you";
            case PICKPOCKET_PUNCH -> "Your punches do no damage - they steal the item in your victim's hand";
            case BUTTERFINGERS -> "Take damage and you drop up to "
                    + c.i("rules.butterfingers.drop-count", 3) + " hotbar items";
            case EXPLOSIVE_MINING -> "Every " + c.i("rules.explosive-mining.blocks-per-explosion", 10)
                    + "th block you break "
                    + (c.b("rules.explosive-mining.harmless-launch-only", false)
                    ? "triggers a harmless launch blast" : "spawns a charged creeper");
            case BLINK_HICCUP -> "Finish eating and you blink "
                    + c.i("rules.blink-hiccup.min-blocks", 5) + "-" + c.i("rules.blink-hiccup.max-blocks", 12)
                    + " blocks in a random direction";
            case SUDDEN_DEATH -> "GLOBAL: everyone drops to "
                    + hearts(c.d("rules.sudden-death.max-hearts", 1.0))
                    + " max health until the round ends";
            case SUDDEN_BLINDNESS -> "GLOBAL: everyone goes blind for "
                    + c.i("rules.sudden-blindness.duration-seconds", 10) + "s, then sees again for "
                    + c.i("rules.sudden-blindness.min-gap-seconds", 15) + "-"
                    + c.i("rules.sudden-blindness.max-gap-seconds", 30) + "s, over and over";
            case BUNGEE_LEASH -> "GLOBAL: stay within "
                    + num(c.d("rules.bungee-leash.max-distance-blocks", 12.0)) + " blocks of each other or get yanked back";
        };
    }

    // ------------------------------------------------------------------ player events

    public void onJoin(ServerPlayer p) {
        schedule(10, () -> {
            if (p.isRemoved()) {
                return;
            }
            if (!running) {
                McCompat.setGlowing(p, false); // clear any leftover Hot Potato glow
                return;
            }
            if (!assignments.containsKey(p.getUUID())) {
                assignNew(p);
            }
        });
    }

    public void onLeave(ServerPlayer p) {
        apply(p, null);
        McCompat.setGlowing(p, false);
        effects.forget(p.getUUID());
        if (running) {
            effects.reconcile();
        }
    }

    /** A death respawn creates a brand new ServerPlayer object; carry the rule across. */
    public void onRespawn(ServerPlayer oldPlayer, ServerPlayer newPlayer) {
        if (!running) {
            return;
        }
        UUID id = newPlayer.getUUID();
        ServerBossEvent bar = bars.get(id);
        if (bar != null) {
            bar.removePlayer(oldPlayer);
            bar.addPlayer(newPlayer);
        }
        RuleType r = assignments.get(id);
        if (r != null) {
            effects.activate(newPlayer, r); // transient effects (max health) are lost on death
        }
        effects.reconcile();
    }

    public void onDeath(ServerPlayer p) {
        if (!running) {
            return;
        }
        effects.onPlayerDeath(p);
        schedule(1, effects::reconcile);
    }

    private void assignNew(ServerPlayer p) {
        if (!isEligible(p)) {
            return;
        }
        RuleType r = activeGlobal != null
                ? activeGlobal
                : pickRule(null, eligiblePlayers().size(), false); // late joiners never start a global event
        if (r == null) {
            return;
        }
        apply(p, r);
        announce(p, r);
        effects.reconcile();
        updateBar(p);
    }

    // ------------------------------------------------------------------ status

    public List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        lines.add("Running: " + running + " | timer: " + getInterval() + "s"
                + (running ? " | next change in " + formatTime(remaining) : ""));
        for (ServerPlayer p : online()) {
            RuleType r = assignments.get(p.getUUID());
            lines.add(" - " + McCompat.name(p) + ": " + (r == null ? "(none)" : r.display()));
        }
        return lines;
    }
}
