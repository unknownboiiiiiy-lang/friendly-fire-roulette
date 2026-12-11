package com.friendlyfire.roulette;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * All the actual gameplay effects. The manager decides WHO has WHICH rule,
 * this class makes the rules do things.
 */
public final class RuleEffects {

    private static final Identifier GLASS_ID = McCompat.id("glass_cannon");
    private static final Identifier SUDDEN_ID = McCompat.id("sudden_death");
    private static final Identifier SMALL_ID = McCompat.id("small");
    private static final Identifier FATTY_ID = McCompat.id("fatty");

    private final RouletteConfig cfg;
    private final RouletteManager manager;
    private final Random random = new Random();

    // Hot Potato (global event: ends for everybody after the first explosion)
    private boolean hotOver; // the potato went off: event over for everyone until the next round
    private UUID hotIt;
    private int hotSeconds;
    private long hotAssignedTick = -1;

    // Inventory Swap
    private int invCountdown;

    // Shared Health (world-link)
    private boolean sharedLink;
    private double pool = -1;
    private final Map<UUID, Float> poolLast = new HashMap<>();

    // Vampiric natural-regen guard
    private final Map<UUID, Float> lastHealth = new HashMap<>();

    // Magma Floor
    private record MagmaKey(ResourceKey<Level> dimension, BlockPos pos) {
    }

    private final Map<MagmaKey, BlockState> pendingMagma = new HashMap<>();
    private final Set<MagmaKey> armedMagma = new HashSet<>();

    // Anti-Gravity
    private final Map<UUID, Long> antiGravityReady = new HashMap<>();
    private final Set<UUID> sneaking = new HashSet<>();
    /** UUID -> tick when launched. Fall immunity lasts until the player lands. */
    private final Map<UUID, Long> noFall = new HashMap<>();

    // Swap Places
    private final Map<UUID, Long> swapReady = new HashMap<>();

    // Glass Cannon damage re-entry guard
    private boolean amplifying;

    // Damage Roulette re-entry guard (stops two holders bouncing damage back and forth)
    private boolean redirecting;

    // Pacifist Pact / Pickpocket Punch
    private record PairKey(UUID a, UUID b) {
    }

    private final Map<UUID, Long> pacifistReady = new HashMap<>();
    private final Map<PairKey, Long> pickpocketReady = new HashMap<>();

    // Personal Space: holder -> (other player -> tick they first came within range)
    private final Map<UUID, Map<UUID, Long>> closeSince = new HashMap<>();
    /** Players we currently have levitating (so we can lift it the moment the pair separates). */
    private final Set<UUID> spaceLevitated = new HashSet<>();

    // Magnet
    private final Map<UUID, Integer> magnetTimers = new HashMap<>();

    // Butterfingers
    private final Map<UUID, Long> butterReady = new HashMap<>();

    // Explosive Mining
    private final Map<UUID, Integer> blocksMined = new HashMap<>();

    // Sudden Blindness / Bungee Leash / Blink Hiccup
    private int blindCountdown = -1;
    private final Map<UUID, Long> leashCue = new HashMap<>();
    private final Map<UUID, Integer> eatRemaining = new HashMap<>();

    // Pinata / Fatty
    private final Map<UUID, Long> pinataReady = new HashMap<>();
    private boolean fattyApplied;

    // Anvil Rain / Clumsy Hands
    private long anvilNext = -1;
    private final Map<UUID, Integer> clumsyTimers = new HashMap<>();

    RuleEffects(RouletteConfig cfg, RouletteManager manager) {
        this.cfg = cfg;
        this.manager = manager;
    }

    // ------------------------------------------------------------------ lifecycle

    void start() {
        invCountdown = cfg.i("rules.inventory-swap.interval-seconds", 20);
        blindCountdown = -1; // -1 = blind everyone as soon as the event is active
    }

    void shutdown() {
        for (MagmaKey key : new ArrayList<>(pendingMagma.keySet())) {
            restoreMagma(key);
        }
        pendingMagma.clear();
        armedMagma.clear();

        if (manager.server() != null) {
            for (ServerPlayer p : McCompat.players(manager.server())) {
                McCompat.setGlowing(p, false);
                clearGlass(p);
                removeMaxHealth(p, SUDDEN_ID);
                removeAttribute(p, Attributes.SCALE, SMALL_ID);
                removeAttribute(p, Attributes.JUMP_STRENGTH, FATTY_ID);
                if (spaceLevitated.contains(p.getUUID())) {
                    McCompat.clearLevitation(p);
                }
            }
        }
        spaceLevitated.clear();
        leashCue.clear();
        eatRemaining.clear();
        sharedLink = false;
        hotOver = false;
        hotIt = null;
        hotAssignedTick = -1;
        pool = -1;
        poolLast.clear();
        lastHealth.clear();
        antiGravityReady.clear();
        sneaking.clear();
        noFall.clear();
        swapReady.clear();
        pacifistReady.clear();
        pickpocketReady.clear();
        closeSince.clear();
        magnetTimers.clear();
        butterReady.clear();
        blocksMined.clear();
        clumsyTimers.clear();
        pinataReady.clear();
        fattyApplied = false;
        anvilNext = -1;
        redirecting = false;
        amplifying = false;
    }

    /** Called when a player is given a rule. */
    void activate(ServerPlayer p, RuleType rule) {
        switch (rule) {
            case GLASS_CANNON -> applyGlass(p);
            case VAMPIRIC -> lastHealth.put(p.getUUID(), p.getHealth());
            case MAGNET -> magnetTimers.put(p.getUUID(), cfg.i("rules.magnet.interval-seconds", 5));
            case CLUMSY_HANDS -> clumsyTimers.put(p.getUUID(), clumsyDelay());
            case SMALL -> setAttribute(p, Attributes.SCALE, SMALL_ID, cfg.d("rules.small.scale", 0.4));
            case EXPLOSIVE_MINING -> blocksMined.put(p.getUUID(), 0);
            case SUDDEN_DEATH -> startSuddenDeath(p);
            default -> {
            }
        }
    }

    /** Called when a player loses a rule. */
    void deactivate(ServerPlayer p, RuleType rule) {
        switch (rule) {
            case GLASS_CANNON -> clearGlass(p);
            case HOT_POTATO -> {
                if (p.getUUID().equals(hotIt)) {
                    McCompat.setGlowing(p, false);
                    hotIt = null;
                }
            }
            case SHARED_HEALTH -> poolLast.remove(p.getUUID());
            case BLINK_HICCUP -> eatRemaining.remove(p.getUUID());
            case VAMPIRIC -> lastHealth.remove(p.getUUID());
            case MAGNET -> magnetTimers.remove(p.getUUID());
            case EXPLOSIVE_MINING -> blocksMined.remove(p.getUUID());
            case PERSONAL_SPACE -> closeSince.remove(p.getUUID());
            case SUDDEN_DEATH -> removeMaxHealth(p, SUDDEN_ID);
            case CLUMSY_HANDS -> clumsyTimers.remove(p.getUUID());
            case SMALL -> removeAttribute(p, Attributes.SCALE, SMALL_ID);
            case ANTI_GRAVITY -> sneaking.remove(p.getUUID());
            default -> {
            }
        }
    }

    /** Drops all per-player bookkeeping (player left the server). */
    void forget(UUID id) {
        poolLast.remove(id);
        lastHealth.remove(id);
        leashCue.remove(id);
        eatRemaining.remove(id);
        spaceLevitated.remove(id);
        antiGravityReady.remove(id);
        sneaking.remove(id);
        noFall.remove(id);
        swapReady.remove(id);
        pacifistReady.remove(id);
        pickpocketReady.keySet().removeIf(k -> k.a().equals(id) || k.b().equals(id));
        closeSince.remove(id);
        magnetTimers.remove(id);
        butterReady.remove(id);
        blocksMined.remove(id);
        clumsyTimers.remove(id);
        pinataReady.remove(id);
        if (id.equals(hotIt)) {
            hotIt = null;
        }
    }

    /** Re-checks rules that depend on who else holds a rule. */
    void reconcile() {
        reconcileHotPotato();
    }

    void onPlayerDeath(ServerPlayer dead) {
        if (sharedLink && RouletteManager.isEligible(dead)) {
            killPool(dead);
        }
        noFall.remove(dead.getUUID());
    }

    /** Runs every server tick while the roulette is running. */
    void tickEveryTick() {
        syncSharedHealth();
        pollSneaking();
        tickLanding();
        guardNaturalRegen();
        tickPersonalSpace();
        tickAnvilRain();
        tickFatty();
        tickMobFrenzy();
        tickMagmaFloor();
        tickBungeeLeash();
        tickBlinkHiccup();
    }

    /** Runs once per second while the roulette is running. */
    void tickSecond() {
        tickHotPotato();
        tickInventorySwap();
        tickMagnet();
        tickSuddenBlindness();
        tickClumsyHands();
    }

    // ------------------------------------------------------------------ helpers

    private List<ServerPlayer> aliveEligible() {
        return manager.eligiblePlayers().stream().filter(ServerPlayer::isAlive).collect(Collectors.toList());
    }

    /** Heals a player. Also tells the Vampiric regen guard so it doesn't undo it. */
    void heal(ServerPlayer p, double amount) {
        p.setHealth((float) Math.min(p.getMaxHealth(), p.getHealth() + amount));
        if (lastHealth.containsKey(p.getUUID())) {
            lastHealth.put(p.getUUID(), p.getHealth());
        }
        McCompat.particles(McCompat.level(p), ParticleTypes.HEART, p.getX(), p.getY() + 1.5, p.getZ(),
                5, 0.3, 0.3, 0.3, 0);
    }

    // ------------------------------------------------------------------ Medic Mode

    /** @return true if the punch was turned into a heal (so the attack must be cancelled). */
    boolean medicPunch(ServerPlayer attacker, ServerPlayer victim) {
        if (!manager.has(attacker, RuleType.MEDIC_MODE) || !attacker.getMainHandItem().isEmpty()) {
            return false;
        }
        heal(victim, cfg.d("rules.medic-mode.heal-hearts", 2) * 2.0);
        return true;
    }

    // ------------------------------------------------------------------ Vampiric

    void mobKilledBy(ServerPlayer killer) {
        if (manager.has(killer, RuleType.VAMPIRIC)) {
            heal(killer, cfg.d("rules.vampiric.heal-hearts-per-kill", 1) * 2.0);
        }
    }

    /**
     * There is no "natural regen" event in Fabric, so undo small, unexplained health gains
     * (food-based regen heals 1 HP or less per pulse). Golden apples, potions, our own heals
     * and the Regeneration effect are left alone.
     */
    private void guardNaturalRegen() {
        if (!cfg.b("rules.vampiric.block-natural-regen", true)) {
            lastHealth.clear();
            return;
        }
        Set<UUID> seen = new HashSet<>();
        for (ServerPlayer p : manager.holders(RuleType.VAMPIRIC)) {
            UUID id = p.getUUID();
            seen.add(id);
            float now = p.getHealth();
            Float last = lastHealth.get(id);
            if (last != null && now > last && now - last <= 1.0001f
                    && p.getFoodData().getFoodLevel() >= 18
                    && !McCompat.hasRegenerationEffect(p)) {
                p.setHealth(last);
                now = last;
            }
            lastHealth.put(id, now);
        }
        lastHealth.keySet().retainAll(seen);
    }

    // ------------------------------------------------------------------ Glass Cannon

    private void applyGlass(ServerPlayer p) {
        AttributeInstance inst = p.getAttribute(Attributes.MAX_HEALTH);
        if (inst == null) {
            return;
        }
        inst.removeModifier(GLASS_ID);
        double target = cfg.d("rules.glass-cannon.max-hearts", 5.0) * 2.0;
        double amount = target - inst.getBaseValue();
        inst.addTransientModifier(new AttributeModifier(GLASS_ID, amount, AttributeModifier.Operation.ADD_VALUE));
        if (p.getHealth() > p.getMaxHealth()) {
            p.setHealth(p.getMaxHealth());
        }
    }

    private void clearGlass(ServerPlayer p) {
        AttributeInstance inst = p.getAttribute(Attributes.MAX_HEALTH);
        if (inst != null) {
            inst.removeModifier(GLASS_ID);
            if (p.getHealth() > p.getMaxHealth()) {
                p.setHealth(p.getMaxHealth());
            }
        }
    }

    /**
     * Fabric's ALLOW_DAMAGE can't change the amount, so a Glass Cannon hit is cancelled and
     * dealt again at the multiplied amount. The guard stops that second hit from looping.
     *
     * @return true if the original damage should be cancelled
     */
    boolean amplifyDamage(net.minecraft.world.entity.LivingEntity victim,
                          net.minecraft.world.damagesource.DamageSource source, float amount) {
        if (amplifying || !(source.getEntity() instanceof ServerPlayer attacker)
                || !manager.has(attacker, RuleType.GLASS_CANNON)) {
            return false;
        }
        double mult = cfg.d("rules.glass-cannon.damage-multiplier", 2.0);
        if (mult == 1.0 || !(victim.level() instanceof ServerLevel level)) {
            return false;
        }
        amplifying = true;
        try {
            McCompat.hurt(victim, level, source, (float) (amount * mult));
        } finally {
            amplifying = false;
        }
        return true;
    }

    // ------------------------------------------------------------------ Block Tax

    void blockTax() {
        List<ServerPlayer> targets = aliveEligible();
        if (targets.isEmpty()) {
            return;
        }
        ServerPlayer victim = targets.get(random.nextInt(targets.size()));
        if (manager.has(victim, RuleType.DAMAGE_ROULETTE)) { // Damage Roulette bounces the tax too
            ServerPlayer other = randomOther(victim);
            if (other != null) {
                victim = other;
            }
        }
        float dmg = (float) (cfg.d("rules.block-tax.damage-hearts", 0.5) * 2.0);
        // BUGFIX 1: never touches the victim's invulnerability frames (see McCompat).
        McCompat.magicDamageKeepIFrames(victim, dmg);
        onDamaged(victim);
    }

    // ------------------------------------------------------------------ Anti-Gravity Crouch

    /** Fabric has no sneak event, so watch for the moment a holder starts crouching. */
    private void pollSneaking() {
        Set<UUID> current = new HashSet<>();
        for (ServerPlayer p : manager.holders(RuleType.ANTI_GRAVITY)) {
            UUID id = p.getUUID();
            if (p.isShiftKeyDown()) {
                current.add(id);
                if (!sneaking.contains(id)) {
                    antiGravity(p);
                }
            }
        }
        sneaking.clear();
        sneaking.addAll(current);
    }

    private void antiGravity(ServerPlayer sneaker) {
        long now = manager.tickCount();
        if (now < antiGravityReady.getOrDefault(sneaker.getUUID(), 0L)) {
            return;
        }
        ServerLevel level = McCompat.level(sneaker);
        List<ServerPlayer> candidates = aliveEligible().stream()
                .filter(o -> o != sneaker && McCompat.level(o) == level)
                .sorted(Comparator.comparingDouble(sneaker::distanceToSqr))
                .collect(Collectors.toList());
        if (candidates.isEmpty()) {
            return;
        }
        int pickFrom = Math.max(1, cfg.i("rules.anti-gravity.pick-from-nearest", 3));
        List<ServerPlayer> pickList = candidates.subList(0, Math.min(pickFrom, candidates.size()));
        ServerPlayer target = pickList.get(random.nextInt(pickList.size()));

        antiGravityReady.put(sneaker.getUUID(),
                now + (long) (cfg.d("rules.anti-gravity.cooldown-seconds", 3) * 20.0));

        McCompat.launch(target, velocityForHeight(cfg.d("rules.anti-gravity.launch-height-blocks", 10)));
        if (cfg.b("rules.anti-gravity.no-fall-damage", false)) {
            noFall.put(target.getUUID(), now);
        }
        McCompat.worldSound(level, target.getX(), target.getY(), target.getZ(),
                SoundEvents.FIREWORK_ROCKET_LAUNCH, 1f, 1f);
        McCompat.particles(level, ParticleTypes.CLOUD, target.getX(), target.getY(), target.getZ(),
                20, 0.3, 0.1, 0.3, 0.05);
        McCompat.actionBar(sneaker,
                Component.literal("Launched " + McCompat.name(target) + "!").withStyle(ChatFormatting.BLUE));
    }

    boolean hasFallImmunity(ServerPlayer p) {
        return noFall.containsKey(p.getUUID());
    }

    /**
     * BUGFIX 2: fall immunity ends the moment the launched player touches down (or lands in
     * water), instead of lasting a flat 15 seconds. The fall damage is cancelled earlier in the
     * same tick, so clearing it at the end of the tick is safe.
     */
    private void tickLanding() {
        if (noFall.isEmpty()) {
            return;
        }
        long now = manager.tickCount();
        List<UUID> done = new ArrayList<>();
        for (Map.Entry<UUID, Long> e : noFall.entrySet()) {
            ServerPlayer p = manager.player(e.getKey());
            long age = now - e.getValue();
            if (p == null || !p.isAlive()) {
                done.add(e.getKey());
            } else if (age > 5 && (p.onGround() || p.isInWater() || p.isPassenger())) {
                done.add(e.getKey());
            } else if (age > 20 * 60) { // safety net, e.g. launched into an elytra flight
                done.add(e.getKey());
            }
        }
        done.forEach(noFall::remove);
    }

    /** Initial upward speed (blocks/tick) that peaks at about the given height. */
    static double velocityForHeight(double blocks) {
        for (double v = 0.5; v < 4.0; v += 0.005) {
            double y = 0;
            double vy = v;
            for (int i = 0; i < 400 && vy > 0; i++) {
                y += vy;
                vy = (vy - 0.08) * 0.98;
            }
            if (y >= blocks) {
                return v;
            }
        }
        return 3.9;
    }

    // ------------------------------------------------------------------ Swap Places

    /** Call whenever a player actually took damage (Swap Places, Butterfingers). */
    void onDamaged(ServerPlayer victim) {
        swapOnDamage(victim);
        butterfingers(victim);
        pinata(victim);
    }

    // ------------------------------------------------------------------ Pinata

    private void pinata(ServerPlayer p) {
        if (!manager.has(p, RuleType.PINATA)) {
            return;
        }
        long now = manager.tickCount();
        if (now < pinataReady.getOrDefault(p.getUUID(), 0L)) {
            return;
        }
        pinataReady.put(p.getUUID(), now + (long) (cfg.d("rules.pinata.cooldown-seconds", 1.0) * 20.0));
        ServerLevel level = McCompat.level(p);
        int count = Math.max(1, cfg.i("rules.pinata.drop-count", 4));
        int delay = Math.max(0, cfg.i("rules.pinata.pickup-delay-ticks", 20));
        for (int i = 0; i < count; i++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double speed = 0.15 + random.nextDouble() * 0.25;
            McCompat.tossItem(level, p.getX(), p.getY() + 1.0, p.getZ(), McCompat.randomBlockItem(random),
                    Math.cos(angle) * speed, 0.25 + random.nextDouble() * 0.2, Math.sin(angle) * speed, delay);
        }
        McCompat.sound(p, SoundEvents.ITEM_PICKUP, 1f, 0.5f);
    }

    // ------------------------------------------------------------------ Fatty (world-link)

    /** Everyone's jump strength is zeroed while anyone holds Fatty; fixes respawns/joins/rotations too. */
    private void tickFatty() {
        if (manager.tickCount() % 5 != 0) {
            return;
        }
        Set<UUID> members = new HashSet<>();
        for (ServerPlayer p : manager.linkMembers(RuleType.FATTY)) {
            members.add(p.getUUID());
        }
        if (members.isEmpty() && !fattyApplied) {
            return;
        }
        if (manager.server() == null) {
            return;
        }
        for (ServerPlayer p : McCompat.players(manager.server())) {
            AttributeInstance inst = p.getAttribute(Attributes.JUMP_STRENGTH);
            if (inst == null) {
                continue;
            }
            if (members.contains(p.getUUID())) {
                if (!inst.hasModifier(FATTY_ID)) {
                    setAttribute(p, Attributes.JUMP_STRENGTH, FATTY_ID, 0.0);
                }
            } else {
                removeAttribute(p, Attributes.JUMP_STRENGTH, FATTY_ID);
            }
        }
        fattyApplied = !members.isEmpty();
    }

    // ------------------------------------------------------------------ Reverse Knockback (world-link)

    /** Called after a player damages something: the victim is pulled TOWARD the attacker. */
    void reverseKnockback(ServerPlayer attacker, LivingEntity victim) {
        if (victim == attacker || !RouletteManager.isEligible(attacker)
                || manager.holders(RuleType.REVERSE_KNOCKBACK).isEmpty()) {
            return;
        }
        double dx = attacker.getX() - victim.getX();
        double dz = attacker.getZ() - victim.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 1.0E-3) {
            return;
        }
        double strength = cfg.d("rules.reverse-knockback.pull-strength", 0.6);
        double hop = cfg.d("rules.reverse-knockback.hop", 0.2);
        McCompat.pushEntity(victim, dx / dist * strength, hop, dz / dist * strength);
    }

    private void swapOnDamage(ServerPlayer victim) {
        if (!manager.has(victim, RuleType.SWAP_PLACES)) {
            return;
        }
        long now = manager.tickCount();
        if (now < swapReady.getOrDefault(victim.getUUID(), 0L)) {
            return;
        }
        swapReady.put(victim.getUUID(),
                now + (long) (cfg.d("rules.swap-places.cooldown-seconds", 2) * 20.0));

        // Next tick, so we never teleport in the middle of damage handling.
        manager.schedule(1, () -> swapPlaces(victim));
    }

    private void swapPlaces(ServerPlayer damaged) {
        if (damaged.isRemoved() || !damaged.isAlive()) {
            return;
        }
        ServerLevel level = McCompat.level(damaged);
        // Same-dimension swaps only.
        List<ServerPlayer> others = aliveEligible().stream()
                .filter(o -> o != damaged && McCompat.level(o) == level)
                .collect(Collectors.toList());
        if (others.isEmpty()) {
            return;
        }
        ServerPlayer other = others.get(random.nextInt(others.size()));

        double ax = damaged.getX(), ay = damaged.getY(), az = damaged.getZ();
        float ayaw = damaged.getYRot(), apitch = damaged.getXRot();
        double bx = other.getX(), by = other.getY(), bz = other.getZ();
        float byaw = other.getYRot(), bpitch = other.getXRot();

        // Each player keeps their own camera direction.
        McCompat.teleportSameLevel(damaged, bx, by, bz, ayaw, apitch);
        McCompat.teleportSameLevel(other, ax, ay, az, byaw, bpitch);

        McCompat.sound(damaged, SoundEvents.ENDERMAN_TELEPORT, 1f, 1f);
        McCompat.sound(other, SoundEvents.ENDERMAN_TELEPORT, 1f, 1f);
        McCompat.actionBar(damaged, Component.literal("Swapped with " + McCompat.name(other) + "!")
                .withStyle(ChatFormatting.LIGHT_PURPLE));
        McCompat.actionBar(other, Component.literal("Swapped with " + McCompat.name(damaged) + "!")
                .withStyle(ChatFormatting.LIGHT_PURPLE));
    }

    // ------------------------------------------------------------------ Hot Potato

    boolean isIt(ServerPlayer p) {
        return p != null && p.getUUID().equals(hotIt);
    }

    int hotSecondsLeft() {
        return hotSeconds;
    }

    /** True once the potato has gone off this round (nobody is IT until the next round). */
    boolean isHotPotatoOver() {
        return hotOver;
    }

    /** Called by the manager at the start of every round / forced global event. */
    void beginRound() {
        hotOver = false;
    }

    private void reconcileHotPotato() {
        if (hotOver) {
            return;
        }
        List<ServerPlayer> holders = manager.holders(RuleType.HOT_POTATO);
        ServerPlayer it = hotIt == null ? null : manager.player(hotIt);
        if (it != null && !holders.contains(it)) {
            McCompat.setGlowing(it, false);
            it = null;
        }
        if (it == null) {
            hotIt = null;
            if (!holders.isEmpty()) {
                setIt(holders.get(random.nextInt(holders.size())));
            }
        } else {
            McCompat.setGlowing(it, true);
        }
    }

    private void setIt(ServerPlayer p) {
        if (hotIt != null) {
            ServerPlayer old = manager.player(hotIt);
            if (old != null && old != p) {
                McCompat.setGlowing(old, false);
            }
        }
        hotIt = p.getUUID();
        hotSeconds = cfg.i("rules.hot-potato.seconds-to-punch", 20);
        // BUGFIX 3: remember the tick the potato was handed out so the once-a-second
        // countdown doesn't immediately shave a second off (20s really means 20s).
        hotAssignedTick = manager.tickCount();
        McCompat.setGlowing(p, true);
        McCompat.title(p,
                Component.literal("YOU'RE IT!").withStyle(ChatFormatting.RED, ChatFormatting.BOLD),
                Component.literal("Punch another player within " + hotSeconds + "s or explode!")
                        .withStyle(ChatFormatting.YELLOW),
                4, 40, 8);
        McCompat.sound(p, SoundEvents.NOTE_BLOCK_PLING, 1f, 0.7f);
    }

    void hotPotatoPunch(ServerPlayer attacker, ServerPlayer victim) {
        if (hotIt == null || !attacker.getUUID().equals(hotIt) || attacker == victim) {
            return;
        }
        if (manager.has(victim, RuleType.HOT_POTATO) && victim.isAlive()) {
            setIt(victim); // pass the potato
            McCompat.actionBar(attacker, Component.literal("Potato passed!").withStyle(ChatFormatting.GREEN));
        } else {
            hotSeconds = cfg.i("rules.hot-potato.seconds-to-punch", 20);
            hotAssignedTick = manager.tickCount();
            McCompat.actionBar(attacker,
                    Component.literal("Safe for now - timer reset").withStyle(ChatFormatting.GREEN));
        }
    }

    private void tickHotPotato() {
        if (hotIt == null) {
            return;
        }
        ServerPlayer it = manager.player(hotIt);
        if (it == null || !it.isAlive() || !manager.has(it, RuleType.HOT_POTATO)) {
            reconcileHotPotato();
            return;
        }
        if (hotAssignedTick != manager.tickCount()) { // BUGFIX 3: no tick-down on the assignment tick
            hotSeconds--;
        }
        McCompat.actionBar(it, Component.literal("YOU'RE IT - punch someone! " + Math.max(hotSeconds, 0) + "s")
                .withStyle(ChatFormatting.RED));
        if (hotSeconds > 0 && hotSeconds <= 3) {
            McCompat.sound(it, SoundEvents.NOTE_BLOCK_PLING, 1f, 1.6f);
        }
        if (hotSeconds <= 0) {
            explode(it);
        }
    }

    private void explode(ServerPlayer it) {
        float power = (float) cfg.d("rules.hot-potato.explosion-power", 2.5);
        boolean breaks = cfg.b("rules.hot-potato.explosion-breaks-blocks", false);
        // The event ends for everyone: nobody is IT and no new potato is handed out until the next round.
        hotOver = true;
        hotIt = null;
        McCompat.setGlowing(it, false);
        for (ServerPlayer p : manager.holders(RuleType.HOT_POTATO)) {
            McCompat.setGlowing(p, false);
        }
        McCompat.explode(McCompat.level(it), it.getX(), it.getY(), it.getZ(), power, breaks);
        for (ServerPlayer p : manager.holders(RuleType.HOT_POTATO)) {
            McCompat.actionBar(p, Component.literal("The potato exploded - Hot Potato is over!")
                    .withStyle(ChatFormatting.RED));
        }
    }

    // ------------------------------------------------------------------ Magma Floor

    /**
     * Every few ticks, each solid block a holder stands on is "armed": delay-ticks later (1s) it
     * turns into magma, and duration-ticks after that it goes back to normal. Keep moving and you
     * outrun it; stand still and you get burned.
     */
    private void tickMagmaFloor() {
        int every = Math.max(1, cfg.i("rules.magma-floor.check-ticks", 2));
        if (manager.tickCount() % every != 0) {
            return;
        }
        for (ServerPlayer p : manager.holders(RuleType.MAGMA_FLOOR)) {
            if (p.isAlive() && p.onGround()) {
                armFloor(p);
            }
        }
    }

    private void armFloor(ServerPlayer p) {
        ServerLevel level = McCompat.level(p);
        // Check the blocks under all four corners of the hitbox so edges count as "standing on".
        double half = p.getBbWidth() / 2.0 - 0.01;
        double y = p.getY() - 0.1;
        Set<BlockPos> seen = new HashSet<>();
        for (double dx : new double[]{-half, half}) {
            for (double dz : new double[]{-half, half}) {
                BlockPos pos = BlockPos.containing(p.getX() + dx, y, p.getZ() + dz);
                if (seen.add(pos)) {
                    armBlock(level, pos);
                }
            }
        }
    }

    private void armBlock(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!canTurnToMagma(level, pos, state)) {
            return;
        }
        MagmaKey key = new MagmaKey(level.dimension(), pos.immutable());
        if (pendingMagma.containsKey(key) || !armedMagma.add(key)) {
            return; // already counting down or already magma
        }
        manager.schedule(Math.max(1, cfg.i("rules.magma-floor.delay-ticks", 20)), () -> igniteMagma(key, level));
    }

    private void igniteMagma(MagmaKey key, ServerLevel level) {
        armedMagma.remove(key);
        if (!manager.isRunning()) {
            return;
        }
        BlockState state = level.getBlockState(key.pos());
        if (!canTurnToMagma(level, key.pos(), state) || pendingMagma.containsKey(key)) {
            return;
        }
        pendingMagma.put(key, state);
        level.setBlock(key.pos(), Blocks.MAGMA_BLOCK.defaultBlockState(), 2);
        manager.schedule(Math.max(1, cfg.i("rules.magma-floor.duration-ticks", 50)), () -> restoreMagma(key));
    }

    private static boolean canTurnToMagma(ServerLevel level, BlockPos pos, BlockState state) {
        return !state.isAir()
                && McCompat.isSolid(state)
                && !state.is(Blocks.MAGMA_BLOCK)
                && state.getDestroySpeed(level, pos) >= 0
                && level.getBlockEntity(pos) == null;
    }

    private void restoreMagma(MagmaKey key) {
        BlockState original = pendingMagma.remove(key);
        if (original == null || manager.server() == null) {
            return;
        }
        ServerLevel level = manager.server().getLevel(key.dimension());
        if (level != null && level.getBlockState(key.pos()).is(Blocks.MAGMA_BLOCK)) {
            level.setBlock(key.pos(), original, 2);
        }
    }

    // ------------------------------------------------------------------ Inventory Swap

    private void tickInventorySwap() {
        int interval = cfg.i("rules.inventory-swap.interval-seconds", 20);
        List<ServerPlayer> holders = manager.linkMembers(RuleType.INVENTORY_SWAP);
        if (holders.size() < 2) {
            invCountdown = interval;
            return;
        }
        invCountdown--;
        if (invCountdown > 0 && invCountdown <= 3) {
            for (ServerPlayer p : holders) {
                McCompat.actionBar(p, Component.literal("Inventory swap in " + invCountdown + "...")
                        .withStyle(ChatFormatting.DARK_AQUA));
                McCompat.sound(p, SoundEvents.NOTE_BLOCK_HAT, 1f, 1.4f);
            }
        }
        if (invCountdown <= 0) {
            rotateInventories(holders);
            invCountdown = interval;
        }
    }

    /** Armor and offhand are part of the same container, so whole loadouts move together. */
    private void rotateInventories(List<ServerPlayer> holders) {
        List<ServerPlayer> list = new ArrayList<>(holders);
        Collections.shuffle(list, random);
        int n = list.size();
        List<List<ItemStack>> snapshot = new ArrayList<>();
        for (ServerPlayer p : list) {
            int size = p.getInventory().getContainerSize();
            List<ItemStack> copy = new ArrayList<>(size);
            for (int j = 0; j < size; j++) {
                copy.add(p.getInventory().getItem(j).copy());
            }
            snapshot.add(copy);
        }
        for (int i = 0; i < n; i++) {
            ServerPlayer p = list.get(i);
            List<ItemStack> incoming = snapshot.get((i + n - 1) % n);
            int size = Math.min(p.getInventory().getContainerSize(), incoming.size());
            for (int j = 0; j < size; j++) {
                p.getInventory().setItem(j, incoming.get(j).copy());
            }
            McCompat.sound(p, SoundEvents.ENDERMAN_TELEPORT, 1f, 1.5f);
            McCompat.title(p,
                    Component.literal("Inventory Swap!").withStyle(ChatFormatting.DARK_AQUA, ChatFormatting.BOLD),
                    Component.literal("Check your new stuff").withStyle(ChatFormatting.WHITE),
                    4, 30, 8);
        }
    }

    // ------------------------------------------------------------------ shared helpers for the newer rules

    /** A random alive, eligible player in the same dimension, or null if there is nobody. */
    private ServerPlayer randomOther(ServerPlayer p) {
        ServerLevel level = McCompat.level(p);
        List<ServerPlayer> others = aliveEligible().stream()
                .filter(o -> o != p && McCompat.level(o) == level)
                .collect(Collectors.toList());
        return others.isEmpty() ? null : others.get(random.nextInt(others.size()));
    }

    /** Roughly how fast to push a player (blocks/tick) so they travel about this far with a small hop. */
    private static double speedFor(double blocks) {
        return blocks / 8.0;
    }

    private void setMaxHealth(ServerPlayer p, Identifier id, double targetMax) {
        AttributeInstance inst = p.getAttribute(Attributes.MAX_HEALTH);
        if (inst == null) {
            return;
        }
        inst.removeModifier(id);
        inst.addTransientModifier(new AttributeModifier(id, targetMax - inst.getBaseValue(),
                AttributeModifier.Operation.ADD_VALUE));
        if (p.getHealth() > p.getMaxHealth()) {
            p.setHealth(p.getMaxHealth());
        }
    }

    /** Sets an attribute to {@code target} with a transient modifier (so it vanishes on restart/death). */
    private void setAttribute(ServerPlayer p, Holder<Attribute> attribute, Identifier id, double target) {
        AttributeInstance inst = p.getAttribute(attribute);
        if (inst == null) {
            return;
        }
        inst.removeModifier(id);
        inst.addTransientModifier(new AttributeModifier(id, target - inst.getBaseValue(),
                AttributeModifier.Operation.ADD_VALUE));
    }

    private void removeAttribute(ServerPlayer p, Holder<Attribute> attribute, Identifier id) {
        AttributeInstance inst = p.getAttribute(attribute);
        if (inst != null) {
            inst.removeModifier(id);
        }
    }

    private void removeMaxHealth(ServerPlayer p, Identifier id) {
        AttributeInstance inst = p.getAttribute(Attributes.MAX_HEALTH);
        if (inst != null) {
            inst.removeModifier(id);
            if (p.getHealth() > p.getMaxHealth()) {
                p.setHealth(p.getMaxHealth());
            }
        }
    }

    // ------------------------------------------------------------------ damage filter

    /**
     * Single entry point for Fabric's ALLOW_DAMAGE. Order: fall immunity, Pacifist Pact shield,
     * Damage Roulette redirect, Glass Cannon amplification.
     *
     * @return false to cancel the original damage
     */
    boolean allowDamage(LivingEntity entity, DamageSource source, float amount) {
        if (entity instanceof ServerPlayer p) {
            if (source.is(DamageTypeTags.IS_FALL) && hasFallImmunity(p)) {
                return false;
            }
            if (source.getEntity() instanceof ServerPlayer attacker && attacker != p
                    && manager.has(p, RuleType.PACIFIST_PACT)) {
                return false; // Pacifist Pact: no PvP damage taken
            }
            if (redirectDamage(p, source, amount)) {
                return false;
            }
        }
        return !amplifyDamage(entity, source, amount);
    }

    // ------------------------------------------------------------------ Damage Roulette

    /**
     * Damage Roulette: damage aimed at the holder lands on a random other player instead.
     * Void damage and /kill (bypasses-invulnerability) are not redirected. With nobody else around
     * the holder takes the damage normally. The guard stops redirected damage from being
     * redirected again, so two holders can't ping-pong a hit forever.
     */
    private boolean redirectDamage(ServerPlayer victim, DamageSource source, float amount) {
        if (redirecting || !manager.has(victim, RuleType.DAMAGE_ROULETTE)
                || source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return false;
        }
        ServerPlayer target = randomOther(victim);
        if (target == null) {
            return false;
        }
        redirecting = true;
        try {
            McCompat.hurt(target, McCompat.level(target), source, amount);
        } finally {
            redirecting = false;
        }
        McCompat.actionBar(victim, Component.literal("Your damage went to " + McCompat.name(target) + "!")
                .withStyle(ChatFormatting.DARK_PURPLE));
        return true;
    }

    // ------------------------------------------------------------------ Pacifist Pact

    /** @return true if the punch must be cancelled (deals 0 damage). */
    boolean pacifistPunch(ServerPlayer attacker, ServerPlayer victim) {
        if (!manager.has(attacker, RuleType.PACIFIST_PACT) || !victim.isAlive() || victim.isSpectator()) {
            return false;
        }
        long now = manager.tickCount();
        if (now < pacifistReady.getOrDefault(attacker.getUUID(), 0L)) {
            return true; // still no damage, just no extra launch
        }
        pacifistReady.put(attacker.getUUID(), now + (long) (cfg.d("rules.pacifist-pact.cooldown-seconds", 0.5) * 20.0));

        // Direction pointing from the victim toward the attacker.
        double dx = attacker.getX() - victim.getX();
        double dz = attacker.getZ() - victim.getZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1.0E-3) {
            Vec3 look = attacker.getLookAngle();
            dx = -look.x;
            dz = -look.z;
            len = Math.sqrt(dx * dx + dz * dz);
        }
        if (len < 1.0E-3) {
            dx = 1.0;
            dz = 0.0;
            len = 1.0;
        }
        dx /= len;
        dz /= len;

        double speed = speedFor(cfg.d("rules.pacifist-pact.knockback-blocks", 6.0));
        double hop = cfg.d("rules.pacifist-pact.hop-speed", 0.4);
        McCompat.setMotion(attacker, dx * speed, hop, dz * speed);
        McCompat.setMotion(victim, -dx * speed, hop, -dz * speed);

        ServerLevel level = McCompat.level(attacker);
        McCompat.worldSound(level, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.ENDERMAN_TELEPORT, 1f, 1.4f);
        McCompat.particles(level, ParticleTypes.CLOUD, victim.getX(), victim.getY() + 1, victim.getZ(),
                12, 0.3, 0.3, 0.3, 0.05);
        return true;
    }

    // ------------------------------------------------------------------ Personal Space

    /** Checked 4 times a second. Close for longer than the delay = both players levitate. */
    private void tickPersonalSpace() {
        if (manager.tickCount() % 5 != 0) {
            return;
        }
        List<ServerPlayer> holders = manager.holders(RuleType.PERSONAL_SPACE);
        Set<UUID> holderIds = holders.stream().map(ServerPlayer::getUUID).collect(Collectors.toSet());
        closeSince.keySet().retainAll(holderIds);
        if (holders.isEmpty()) {
            endLevitation(new HashSet<>());
            return;
        }
        double radius = cfg.d("rules.personal-space.radius-blocks", 10.0);
        double r2 = radius * radius;
        long delay = (long) (cfg.d("rules.personal-space.delay-seconds", 2) * 20.0);
        int levTicks = Math.max(1, cfg.i("rules.personal-space.levitation-seconds", 2)) * 20;
        int amp = Math.max(0, cfg.i("rules.personal-space.levitation-amplifier", 1));
        long now = manager.tickCount();
        List<ServerPlayer> everyone = aliveEligible();
        Set<UUID> levitatedNow = new HashSet<>();

        for (ServerPlayer h : holders) {
            Map<UUID, Long> map = closeSince.computeIfAbsent(h.getUUID(), k -> new HashMap<>());
            Set<UUID> near = new HashSet<>();
            for (ServerPlayer o : everyone) {
                if (o == h || McCompat.level(o) != McCompat.level(h) || h.distanceToSqr(o) > r2) {
                    continue;
                }
                near.add(o.getUUID());
                long since = map.computeIfAbsent(o.getUUID(), k -> now);
                if (now - since >= delay) {
                    McCompat.levitate(h, levTicks, amp); // refreshed while they stay close
                    McCompat.levitate(o, levTicks, amp);
                    levitatedNow.add(h.getUUID());
                    levitatedNow.add(o.getUUID());
                }
            }
            map.keySet().retainAll(near);
        }
        // Anyone we levitated earlier who is no longer in a close pair falls back down right away.
        endLevitation(levitatedNow);
    }

    /** Removes our Levitation from everyone we levitated who is not in {@code keep}. */
    private void endLevitation(Set<UUID> keep) {
        for (UUID id : new ArrayList<>(spaceLevitated)) {
            if (!keep.contains(id)) {
                spaceLevitated.remove(id);
                ServerPlayer p = manager.player(id);
                if (p != null) {
                    McCompat.clearLevitation(p);
                }
            }
        }
        spaceLevitated.addAll(keep);
    }

    // ------------------------------------------------------------------ Magnet

    private void tickMagnet() {
        int interval = Math.max(1, cfg.i("rules.magnet.interval-seconds", 5));
        for (ServerPlayer m : manager.holders(RuleType.MAGNET)) {
            int t = magnetTimers.getOrDefault(m.getUUID(), interval) - 1;
            if (t <= 0) {
                pull(m);
                t = interval;
            }
            magnetTimers.put(m.getUUID(), t);
        }
    }

    private void pull(ServerPlayer magnet) {
        ServerLevel level = McCompat.level(magnet);
        double pullBlocks = cfg.d("rules.magnet.pull-blocks", 5.0);
        double radius = cfg.d("rules.magnet.radius-blocks", 20.0);
        double radius2 = radius * radius;
        McCompat.worldSound(level, magnet.getX(), magnet.getY(), magnet.getZ(), SoundEvents.ENDERMAN_TELEPORT, 1f, 0.5f);
        McCompat.particles(level, ParticleTypes.PORTAL, magnet.getX(), magnet.getY() + 1, magnet.getZ(),
                40, 0.5, 0.8, 0.5, 0.5);
        McCompat.actionBar(magnet, Component.literal("Magnet pulse!").withStyle(ChatFormatting.DARK_BLUE));

        for (ServerPlayer o : aliveEligible()) {
            if (o == magnet || McCompat.level(o) != level || o.distanceToSqr(magnet) > radius2) {
                continue; // only players within radius-blocks get pulled
            }
            double dx = magnet.getX() - o.getX();
            double dz = magnet.getZ() - o.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            // never pull someone past the magnet
            double blocks = Math.min(pullBlocks, dist - 1.0);
            if (blocks < 0.25) {
                continue;
            }
            // strong yank: a hop breaks ground friction, and the speed is well above a gentle nudge
            double speed = Math.max(0.85, blocks * 0.35);
            double vy = o.onGround() ? 0.38 : o.getDeltaMovement().y;
            McCompat.setMotion(o, dx / dist * speed, vy, dz / dist * speed);
            McCompat.particles(level, ParticleTypes.PORTAL, o.getX(), o.getY() + 1, o.getZ(), 20, 0.3, 0.5, 0.3, 0.3);
            McCompat.actionBar(o, Component.literal("Pulled by " + McCompat.name(magnet) + "!")
                    .withStyle(ChatFormatting.DARK_BLUE));
        }
    }

    // ------------------------------------------------------------------ Pickpocket Punch

    /** @return true if the punch must be cancelled (deals 0 damage). */
    boolean pickpocketPunch(ServerPlayer thief, ServerPlayer victim) {
        if (!manager.has(thief, RuleType.PICKPOCKET_PUNCH) || !victim.isAlive() || victim.isSpectator()) {
            return false;
        }
        long now = manager.tickCount();
        PairKey key = new PairKey(thief.getUUID(), victim.getUUID());
        if (now < pickpocketReady.getOrDefault(key, 0L)) {
            return true;
        }
        ItemStack held = victim.getMainHandItem();
        if (held.isEmpty()) {
            McCompat.actionBar(thief, Component.literal("Nothing in " + McCompat.name(victim) + "'s hand")
                    .withStyle(ChatFormatting.GRAY));
            return true;
        }
        pickpocketReady.put(key, now + (long) (cfg.d("rules.pickpocket-punch.cooldown-seconds", 2) * 20.0));

        Component itemName = held.getHoverName();
        ItemStack stolen = held.copy();
        victim.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        if (thief.getMainHandItem().isEmpty()) {
            thief.setItemInHand(InteractionHand.MAIN_HAND, stolen);
        } else if (!thief.getInventory().add(stolen)) {
            // inventory full: whatever didn't fit lands at the thief's feet
            McCompat.dropItem(McCompat.level(thief), thief.getX(), thief.getY() + 0.5, thief.getZ(), stolen, 20);
        }
        McCompat.sound(thief, SoundEvents.ENDERMAN_TELEPORT, 0.6f, 1.8f);
        McCompat.actionBar(thief, Component.literal("Stole ").withStyle(ChatFormatting.GREEN)
                .append(itemName).append(Component.literal(" from " + McCompat.name(victim) + "!")));
        McCompat.actionBar(victim, Component.literal(McCompat.name(thief) + " stole your ")
                .withStyle(ChatFormatting.RED).append(itemName));
        return true;
    }

    // ------------------------------------------------------------------ Butterfingers

    private void butterfingers(ServerPlayer p) {
        if (!manager.has(p, RuleType.BUTTERFINGERS)) {
            return;
        }
        long now = manager.tickCount();
        if (now < butterReady.getOrDefault(p.getUUID(), 0L)) {
            return;
        }
        butterReady.put(p.getUUID(), now + (long) (cfg.d("rules.butterfingers.cooldown-seconds", 1) * 20.0));

        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < 9; i++) { // hotbar
            if (!p.getInventory().getItem(i).isEmpty()) {
                slots.add(i);
            }
        }
        if (slots.isEmpty()) {
            return;
        }
        Collections.shuffle(slots, random);
        int count = Math.min(Math.max(0, cfg.i("rules.butterfingers.drop-count", 3)), slots.size());
        int delay = Math.max(0, cfg.i("rules.butterfingers.pickup-delay-ticks", 30));
        ServerLevel level = McCompat.level(p);
        for (int k = 0; k < count; k++) {
            int slot = slots.get(k);
            ItemStack stack = p.getInventory().getItem(slot).copy();
            p.getInventory().setItem(slot, ItemStack.EMPTY);
            McCompat.dropItem(level, p.getX(), p.getEyeY() - 0.3, p.getZ(), stack, delay);
        }
        if (count > 0) {
            McCompat.actionBar(p, Component.literal("Butterfingers! Dropped " + count + " item" + (count == 1 ? "" : "s"))
                    .withStyle(ChatFormatting.GOLD));
        }
    }

    // ------------------------------------------------------------------ Explosive Mining

    /** Called from PlayerBlockBreakEvents.AFTER. */
    void onBlockBroken(ServerPlayer p, ServerLevel level, BlockPos pos) {
        if (!manager.has(p, RuleType.EXPLOSIVE_MINING)) {
            return;
        }
        int needed = Math.max(1, cfg.i("rules.explosive-mining.blocks-per-explosion", 10));
        int count = blocksMined.merge(p.getUUID(), 1, Integer::sum);
        if (count < needed) {
            return;
        }
        blocksMined.put(p.getUUID(), 0);

        double x = pos.getX() + 0.5;
        double y = pos.getY() + 0.5;
        double z = pos.getZ() + 0.5;
        if (cfg.b("rules.explosive-mining.harmless-launch-only", false)) {
            // block-safe knockback blast: hurts/launches entities but never breaks blocks
            McCompat.explode(level, x, y, z, (float) cfg.d("rules.explosive-mining.explosion-power", 3.0), false);
        } else {
            // a charged creeper appears where the block was; it blows up when it decides to
            // (or right away with ignite-creeper)
            McCompat.spawnChargedCreeper(level, x, pos.getY(), z,
                    cfg.b("rules.explosive-mining.ignite-creeper", false),
                    Math.max(1, cfg.i("rules.explosive-mining.fuse-ticks", 30)));
        }
        McCompat.actionBar(p, Component.literal("Block #" + needed + " - charged creeper!")
                .withStyle(ChatFormatting.RED));
    }

    // ------------------------------------------------------------------ Sudden Death

    /** Max health stays low until the roulette rotates (deactivate restores it). */
    private void startSuddenDeath(ServerPlayer p) {
        setMaxHealth(p, SUDDEN_ID, cfg.d("rules.sudden-death.max-hearts", 1.0) * 2.0);
    }

    // ------------------------------------------------------------------ Anvil Rain (world-link)

    private void tickAnvilRain() {
        List<ServerPlayer> members = manager.linkMembers(RuleType.ANVIL_RAIN);
        if (members.isEmpty()) {
            anvilNext = -1;
            return;
        }
        long now = manager.tickCount();
        if (anvilNext < 0) {
            int min = Math.max(1, cfg.i("rules.anvil-rain.min-interval-seconds", 5));
            int max = Math.max(min, cfg.i("rules.anvil-rain.max-interval-seconds", 20));
            // random delay, never announced
            anvilNext = now + (min + random.nextInt(max - min + 1)) * 20L;
            return;
        }
        if (now < anvilNext) {
            return;
        }
        anvilNext = -1;
        int height = Math.max(2, cfg.i("rules.anvil-rain.drop-height", 12));
        for (ServerPlayer p : members) {
            dropAnvilOn(p, height);
        }
    }

    private void dropAnvilOn(ServerPlayer p, int height) {
        ServerLevel level = McCompat.level(p);
        int x = p.getBlockX();
        int z = p.getBlockZ();
        int top = Math.min(McCompat.maxY(level) - 1, p.getBlockY() + 1 + height);
        // clear the column above the head so nothing shields the player
        for (int y = p.getBlockY() + 1; y <= top; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (!state.isAir() && state.getDestroySpeed(level, pos) >= 0 && level.getBlockEntity(pos) == null) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            }
        }
        McCompat.sound(p, SoundEvents.ANVIL_PLACE, 1f, 0.5f);
        BlockPos spawn = new BlockPos(x, top, z);
        if (level.getBlockState(spawn).isAir()) {
            McCompat.spawnFallingAnvil(level, spawn);
        }
    }

    // ------------------------------------------------------------------ Mob Frenzy (world-link)

    private void tickMobFrenzy() {
        int every = Math.max(1, cfg.i("rules.mob-frenzy.check-ticks", 10));
        if (manager.tickCount() % every != 0) {
            return;
        }
        List<ServerPlayer> members = manager.linkMembers(RuleType.MOB_FRENZY);
        if (members.isEmpty()) {
            return;
        }
        double radius = cfg.d("rules.mob-frenzy.radius-blocks", 50.0);
        int amp = Math.max(0, cfg.i("rules.mob-frenzy.speed-amplifier", 9));
        int ticks = Math.max(1, cfg.i("rules.mob-frenzy.effect-ticks", 40));
        Set<UUID> done = new HashSet<>();
        for (ServerPlayer p : members) {
            for (net.minecraft.world.entity.Mob mob : McCompat.hostilesNear(McCompat.level(p), p, radius)) {
                if (done.add(mob.getUUID())) {
                    McCompat.speedBoost(mob, ticks, amp); // refreshed every pass
                }
            }
        }
    }

    // ------------------------------------------------------------------ Clumsy Hands

    /** Random seconds between min-interval-seconds and max-interval-seconds. */
    private int clumsyDelay() {
        int min = Math.max(1, cfg.i("rules.clumsy-hands.min-interval-seconds", 5));
        int max = Math.max(min, cfg.i("rules.clumsy-hands.max-interval-seconds", 20));
        return min + random.nextInt(max - min + 1);
    }

    private void tickClumsyHands() {
        for (ServerPlayer p : manager.holders(RuleType.CLUMSY_HANDS)) {
            int t = clumsyTimers.getOrDefault(p.getUUID(), clumsyDelay()) - 1;
            if (t <= 0) {
                t = clumsyDelay(); // a fresh random wait after every fling
                ItemStack held = McCompat.takeMainHand(p);
                if (!held.isEmpty()) {
                    McCompat.flingItem(p, held, cfg.d("rules.clumsy-hands.fling-blocks", 5.0),
                            Math.max(0, cfg.i("rules.clumsy-hands.pickup-delay-ticks", 30)));
                    McCompat.sound(p, SoundEvents.ITEM_PICKUP, 1f, 0.6f);
                    McCompat.actionBar(p, Component.literal("Butter hands! You flung your item.")
                            .withStyle(ChatFormatting.YELLOW));
                }
            }
            clumsyTimers.put(p.getUUID(), t);
        }
    }

    // ------------------------------------------------------------------ Mystery Drops (world-link)

    /**
     * Called from PlayerBlockBreakEvents.BEFORE.
     * @return true if we handled the break ourselves and vanilla must cancel its own.
     */
    boolean mysteryBreak(ServerPlayer p, ServerLevel level, BlockPos pos, BlockState state) {
        if (!RouletteManager.isEligible(p) || manager.holders(RuleType.MYSTERY_DROPS).isEmpty()) {
            return false;
        }
        if (state.isAir() || state.getDestroySpeed(level, pos) < 0) {
            return false;
        }
        level.destroyBlock(pos, false, p); // removes the block with its break effects, but no drops
        if (state.getDestroySpeed(level, pos) > 0) {
            McCompat.damageMainHand(p);
        }
        McCompat.dropItem(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                McCompat.randomBlockItem(random), 10);
        onBlockBroken(p, level, pos); // the vanilla AFTER event won't fire for a cancelled break
        return true;
    }

    // ------------------------------------------------------------------ Sudden Blindness (global event)

    private void tickSuddenBlindness() {
        List<ServerPlayer> holders = manager.holders(RuleType.SUDDEN_BLINDNESS);
        if (holders.isEmpty()) {
            blindCountdown = -1; // next time the event starts, blindness begins immediately
            return;
        }
        if (blindCountdown > 0) {
            blindCountdown--;
            if (blindCountdown > 0) {
                return;
            }
        }
        // Blind now; the next blindness comes duration + a random gap later (gap counts after it wears off).
        int duration = Math.max(1, cfg.i("rules.sudden-blindness.duration-seconds", 10));
        int minGap = Math.max(0, cfg.i("rules.sudden-blindness.min-gap-seconds", 15));
        int maxGap = Math.max(minGap, cfg.i("rules.sudden-blindness.max-gap-seconds", 30));
        blindCountdown = duration + minGap + random.nextInt(maxGap - minGap + 1);
        int ticks = duration * 20;
        for (ServerPlayer p : holders) {
            if (p.isAlive()) {
                McCompat.blind(p, ticks);
                McCompat.sound(p, SoundEvents.WARDEN_HEARTBEAT, 1f, 1f);
            }
        }
    }

    // ------------------------------------------------------------------ Bungee Leash (global event)

    /**
     * Everyone in a dimension is tied to the group's centre: nobody may be further than half the
     * max distance from it, which keeps every pair within max-distance-blocks. Anyone beyond that
     * gets yanked back with a velocity packet (not a teleport).
     */
    private void tickBungeeLeash() {
        int every = Math.max(1, cfg.i("rules.bungee-leash.check-ticks", 2));
        boolean move = manager.tickCount() % every == 0;
        boolean fx = manager.tickCount() % 4 == 0;
        if (!move && !fx) {
            return;
        }
        List<ServerPlayer> holders = manager.holders(RuleType.BUNGEE_LEASH);
        if (holders.size() < 2) {
            return;
        }
        double maxDist = Math.max(2.0, cfg.d("rules.bungee-leash.max-distance-blocks", 12.0));
        double allowed = maxDist / 2.0;
        Map<ServerLevel, List<ServerPlayer>> byLevel = new HashMap<>();
        for (ServerPlayer p : holders) {
            if (p.isAlive()) {
                byLevel.computeIfAbsent(McCompat.level(p), k -> new ArrayList<>()).add(p);
            }
        }
        long now = manager.tickCount();
        for (Map.Entry<ServerLevel, List<ServerPlayer>> e : byLevel.entrySet()) {
            List<ServerPlayer> group = e.getValue();
            if (group.size() < 2) {
                continue;
            }
            double cx = 0, cy = 0, cz = 0;
            for (ServerPlayer p : group) {
                cx += p.getX();
                cy += p.getY();
                cz += p.getZ();
            }
            cx /= group.size();
            cy /= group.size();
            cz /= group.size();
            if (fx) {
                for (ServerPlayer p : group) {
                    drawTether(e.getKey(), p.getX(), p.getY() + 1.0, p.getZ(), cx, cy + 1.0, cz);
                }
            }
            if (!move) {
                continue;
            }
            for (ServerPlayer p : group) {
                if (p.isPassenger()) {
                    continue;
                }
                double dx = cx - p.getX();
                double dy = cy - p.getY();
                double dz = cz - p.getZ();
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (dist <= allowed || dist < 1.0E-3) {
                    continue;
                }
                double over = dist - allowed;
                double speed = Math.min(1.6, 0.25 + over * 0.15); // stronger the further they strayed
                Vec3 cur = p.getDeltaMovement();
                double vy = dy / dist * speed;
                if (p.onGround()) {
                    vy = Math.max(vy, 0.2);
                }
                McCompat.setMotion(p, dx / dist * speed, Math.max(vy, Math.min(cur.y, 0.5)), dz / dist * speed);
                if (now >= leashCue.getOrDefault(p.getUUID(), 0L)) {
                    leashCue.put(p.getUUID(), now + 15);
                    McCompat.sound(p, SoundEvents.NOTE_BLOCK_BASS, 1f, 0.6f);
                    McCompat.actionBar(p, Component.literal("The leash yanks you back!")
                            .withStyle(ChatFormatting.AQUA));
                }
            }
        }
    }

    /** A visible line of sparks from a player to the group centre. */
    private void drawTether(ServerLevel level, double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x2 - x1, dy = y2 - y1, dz = z2 - z1;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.5) {
            return;
        }
        int steps = Math.min(40, Math.max(2, (int) (len / 0.6)));
        for (int i = 1; i < steps; i++) {
            double t = i / (double) steps;
            McCompat.particles(level, ParticleTypes.ELECTRIC_SPARK, x1 + dx * t, y1 + dy * t, z1 + dz * t,
                    1, 0, 0, 0, 0);
        }
    }

    // ------------------------------------------------------------------ Blink Hiccup

    /** Spots eating ending (the held item stops being "in use" while almost fully eaten). */
    private void tickBlinkHiccup() {
        Set<UUID> seen = new HashSet<>();
        for (ServerPlayer p : manager.holders(RuleType.BLINK_HICCUP)) {
            UUID id = p.getUUID();
            seen.add(id);
            if (!p.isAlive()) {
                eatRemaining.remove(id);
                continue;
            }
            if (McCompat.isEatingFood(p)) {
                eatRemaining.put(id, McCompat.useRemaining(p));
            } else {
                Integer last = eatRemaining.remove(id);
                if (last != null && last <= 2) { // ran all the way down = finished, not cancelled
                    blink(p);
                }
            }
        }
        eatRemaining.keySet().retainAll(seen);
    }

    private void blink(ServerPlayer p) {
        ServerLevel level = McCompat.level(p);
        double min = Math.max(0, cfg.d("rules.blink-hiccup.min-blocks", 5));
        double max = Math.max(min, cfg.d("rules.blink-hiccup.max-blocks", 12));
        int attempts = Math.max(1, cfg.i("rules.blink-hiccup.attempts", 12));
        int lo = McCompat.minY(level);
        int hi = McCompat.maxY(level);
        int baseY = p.getBlockY();

        for (int a = 0; a < attempts; a++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double dist = min + random.nextDouble() * (max - min);
            int bx = (int) Math.floor(p.getX() + Math.cos(angle) * dist);
            int bz = (int) Math.floor(p.getZ() + Math.sin(angle) * dist);
            // Nearest height first: same level, then 1 up, 1 down, 2 up ... No ground check on
            // purpose, so a blink can drop you off a cliff.
            for (int step = 0; step <= 16; step++) {
                int off = (step % 2 == 1) ? (step + 1) / 2 : -(step / 2);
                int y = baseY + off;
                if (y < lo || y + 1 >= hi) {
                    continue;
                }
                BlockPos feet = new BlockPos(bx, y, bz);
                BlockPos head = feet.above();
                if (!McCompat.isLoaded(level, feet)) {
                    break;
                }
                if (McCompat.isPassable(level, feet) && McCompat.isPassable(level, head)) {
                    McCompat.particles(level, ParticleTypes.PORTAL, p.getX(), p.getY() + 1, p.getZ(),
                            30, 0.3, 0.6, 0.3, 0.4);
                    McCompat.teleportSameLevel(p, bx + 0.5, y, bz + 0.5, p.getYRot(), p.getXRot());
                    McCompat.particles(level, ParticleTypes.PORTAL, bx + 0.5, y + 1, bz + 0.5,
                            30, 0.3, 0.6, 0.3, 0.4);
                    McCompat.sound(p, SoundEvents.CHORUS_FRUIT_TELEPORT, 1f, 1f);
                    McCompat.actionBar(p, Component.literal("Hiccup! You blinked away.")
                            .withStyle(ChatFormatting.LIGHT_PURPLE));
                    return;
                }
            }
        }
        McCompat.actionBar(p, Component.literal("Hiccup... but there was nowhere to blink to")
                .withStyle(ChatFormatting.GRAY));
    }

    // ------------------------------------------------------------------ Shared Health Pool

    /**
     * World-Link rule: as soon as ONE player holds Shared Health, every eligible player in the
     * world shares the single pool (each still keeps their own personal rule).
     */
    private List<ServerPlayer> sharedMembers() {
        return manager.linkMembers(RuleType.SHARED_HEALTH);
    }

    boolean isSharedLinkActive() {
        return sharedLink;
    }

    private void syncSharedHealth() {
        List<ServerPlayer> members = sharedMembers();
        sharedLink = !members.isEmpty();
        if (members.isEmpty()) {
            pool = -1;
            poolLast.clear();
            return;
        }
        Set<UUID> ids = members.stream().map(ServerPlayer::getUUID).collect(Collectors.toSet());
        poolLast.keySet().retainAll(ids);

        if (pool < 0) {
            pool = members.stream().mapToDouble(ServerPlayer::getHealth).average().orElse(20.0);
            poolLast.clear();
        }

        int n = members.size();
        double delta = 0;
        double max = Double.MAX_VALUE;
        for (ServerPlayer p : members) {
            max = Math.min(max, p.getMaxHealth());
            Float last = poolLast.get(p.getUUID());
            if (last != null) {
                double d = p.getHealth() - last;
                // Small gains are food regen: share them so the pool refills at normal speed.
                if (d > 0 && d <= 1.0001 && n > 1) {
                    d /= n;
                }
                delta += d;
            }
        }
        pool = Math.min(max, pool + delta);
        if (pool <= 0) {
            // Someone should already be dead; the death handler kills the rest.
            pool = -1;
            poolLast.clear();
            return;
        }
        for (ServerPlayer p : members) {
            p.setHealth((float) Math.min(pool, p.getMaxHealth()));
            poolLast.put(p.getUUID(), p.getHealth());
        }
    }

    /** One member died, so the whole pool dies. */
    private void killPool(ServerPlayer dead) {
        pool = -1;
        poolLast.clear();
        sharedLink = false; // stops the kills below from re-triggering this
        for (ServerPlayer o : aliveEligible()) {
            if (o != dead && o.isAlive()) {
                McCompat.kill(o);
            }
        }
    }
}
