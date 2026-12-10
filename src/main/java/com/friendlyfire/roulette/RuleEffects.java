package com.friendlyfire.roulette;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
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

    private final RouletteConfig cfg;
    private final RouletteManager manager;
    private final Random random = new Random();

    // Hot Potato
    private UUID hotIt;
    private int hotSeconds;
    private long hotAssignedTick = -1;

    // Inventory Swap
    private int invCountdown;

    // Shared Health
    private double pool = -1;
    private final Map<UUID, Float> poolLast = new HashMap<>();

    // Vampiric natural-regen guard
    private final Map<UUID, Float> lastHealth = new HashMap<>();

    // Lava Floor
    private record MagmaKey(ResourceKey<Level> dimension, BlockPos pos) {
    }

    private final Map<UUID, Integer> lavaTimers = new HashMap<>();
    private final Map<MagmaKey, BlockState> pendingMagma = new HashMap<>();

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

    // Magnet
    private final Map<UUID, Integer> magnetTimers = new HashMap<>();

    // Butterfingers
    private final Map<UUID, Long> butterReady = new HashMap<>();

    // Explosive Mining
    private final Map<UUID, Integer> blocksMined = new HashMap<>();

    // Sudden Death: expiry tick per player, and players whose burst has already ended
    private final Map<UUID, Long> suddenUntil = new HashMap<>();
    private final Set<UUID> suddenDone = new HashSet<>();

    RuleEffects(RouletteConfig cfg, RouletteManager manager) {
        this.cfg = cfg;
        this.manager = manager;
    }

    // ------------------------------------------------------------------ lifecycle

    void start() {
        invCountdown = cfg.i("rules.inventory-swap.interval-seconds", 20);
    }

    void shutdown() {
        for (MagmaKey key : new ArrayList<>(pendingMagma.keySet())) {
            restoreMagma(key);
        }
        pendingMagma.clear();

        if (manager.server() != null) {
            for (ServerPlayer p : McCompat.players(manager.server())) {
                McCompat.setGlowing(p, false);
                clearGlass(p);
                removeMaxHealth(p, SUDDEN_ID);
            }
        }
        hotIt = null;
        hotAssignedTick = -1;
        pool = -1;
        poolLast.clear();
        lastHealth.clear();
        lavaTimers.clear();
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
        suddenUntil.clear();
        suddenDone.clear();
        redirecting = false;
        amplifying = false;
    }

    /** Called when a player is given a rule. */
    void activate(ServerPlayer p, RuleType rule) {
        switch (rule) {
            case GLASS_CANNON -> applyGlass(p);
            case LAVA_FLOOR -> lavaTimers.put(p.getUUID(), cfg.i("rules.lava-floor.interval-seconds", 8));
            case VAMPIRIC -> lastHealth.put(p.getUUID(), p.getHealth());
            case MAGNET -> magnetTimers.put(p.getUUID(), cfg.i("rules.magnet.interval-seconds", 10));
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
            case LAVA_FLOOR -> lavaTimers.remove(p.getUUID());
            case VAMPIRIC -> lastHealth.remove(p.getUUID());
            case MAGNET -> magnetTimers.remove(p.getUUID());
            case EXPLOSIVE_MINING -> blocksMined.remove(p.getUUID());
            case PERSONAL_SPACE -> closeSince.remove(p.getUUID());
            case SUDDEN_DEATH -> {
                removeMaxHealth(p, SUDDEN_ID);
                suddenUntil.remove(p.getUUID());
                suddenDone.remove(p.getUUID());
            }
            case ANTI_GRAVITY -> sneaking.remove(p.getUUID());
            default -> {
            }
        }
    }

    /** Drops all per-player bookkeeping (player left the server). */
    void forget(UUID id) {
        poolLast.remove(id);
        lastHealth.remove(id);
        lavaTimers.remove(id);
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
        suddenUntil.remove(id);
        suddenDone.remove(id);
        if (id.equals(hotIt)) {
            hotIt = null;
        }
    }

    /** Re-checks rules that depend on who else holds a rule. */
    void reconcile() {
        reconcileHotPotato();
    }

    void onPlayerDeath(ServerPlayer dead) {
        if (manager.ruleOf(dead) == RuleType.SHARED_HEALTH) {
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
        tickSuddenDeath();
    }

    /** Runs once per second while the roulette is running. */
    void tickSecond() {
        tickHotPotato();
        tickLava();
        tickInventorySwap();
        tickMagnet();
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

    private void reconcileHotPotato() {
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
        McCompat.explode(McCompat.level(it), it.getX(), it.getY(), it.getZ(), power, breaks);

        hotSeconds = cfg.i("rules.hot-potato.seconds-to-punch", 20);
        hotAssignedTick = manager.tickCount();
        List<ServerPlayer> others = new ArrayList<>(manager.holders(RuleType.HOT_POTATO));
        others.remove(it);
        if (!others.isEmpty()) {
            setIt(others.get(random.nextInt(others.size())));
        }
    }

    // ------------------------------------------------------------------ Lava Floor Pulse

    private void tickLava() {
        int interval = cfg.i("rules.lava-floor.interval-seconds", 8);
        for (ServerPlayer p : manager.holders(RuleType.LAVA_FLOOR)) {
            int t = lavaTimers.getOrDefault(p.getUUID(), interval) - 1;
            if (t <= 0) {
                telegraphLava(p);
                t = interval;
            }
            lavaTimers.put(p.getUUID(), t);
        }
    }

    private void telegraphLava(ServerPlayer p) {
        ServerLevel level = McCompat.level(p);
        McCompat.worldSound(level, p.getX(), p.getY(), p.getZ(), SoundEvents.LAVA_POP, 1f, 0.8f);
        McCompat.particles(level, ParticleTypes.FLAME, p.getX(), p.getY() + 0.1, p.getZ(),
                25, 0.4, 0.05, 0.4, 0.02);
        manager.schedule(Math.max(1, cfg.i("rules.lava-floor.warn-ticks", 15)), () -> convertToMagma(p));
    }

    private void convertToMagma(ServerPlayer p) {
        if (p.isRemoved() || !p.isAlive() || !manager.has(p, RuleType.LAVA_FLOOR)) {
            return;
        }
        ServerLevel level = McCompat.level(p);
        BlockPos pos = BlockPos.containing(p.getX(), p.getY() - 0.1, p.getZ());
        BlockState state = level.getBlockState(pos);
        if (!canTurnToMagma(level, pos, state)) {
            return;
        }
        MagmaKey key = new MagmaKey(level.dimension(), pos.immutable());
        if (pendingMagma.containsKey(key)) {
            return;
        }
        pendingMagma.put(key, state);
        level.setBlock(pos, Blocks.MAGMA_BLOCK.defaultBlockState(), 2);
        manager.schedule(Math.max(1, cfg.i("rules.lava-floor.duration-ticks", 50)), () -> restoreMagma(key));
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
        List<ServerPlayer> holders = manager.holders(RuleType.INVENTORY_SWAP);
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
            return;
        }
        double radius = cfg.d("rules.personal-space.radius-blocks", 4.0);
        double r2 = radius * radius;
        long delay = (long) (cfg.d("rules.personal-space.delay-seconds", 2) * 20.0);
        int levTicks = Math.max(1, cfg.i("rules.personal-space.levitation-seconds", 2)) * 20;
        int amp = Math.max(0, cfg.i("rules.personal-space.levitation-amplifier", 1));
        long now = manager.tickCount();
        List<ServerPlayer> everyone = aliveEligible();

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
                }
            }
            map.keySet().retainAll(near);
        }
    }

    // ------------------------------------------------------------------ Magnet

    private void tickMagnet() {
        int interval = Math.max(1, cfg.i("rules.magnet.interval-seconds", 10));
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
        double pullBlocks = cfg.d("rules.magnet.pull-blocks", 3.0);
        McCompat.worldSound(level, magnet.getX(), magnet.getY(), magnet.getZ(), SoundEvents.ENDERMAN_TELEPORT, 1f, 0.5f);
        McCompat.particles(level, ParticleTypes.PORTAL, magnet.getX(), magnet.getY() + 1, magnet.getZ(),
                40, 0.5, 0.8, 0.5, 0.5);
        McCompat.actionBar(magnet, Component.literal("Magnet pulse!").withStyle(ChatFormatting.DARK_BLUE));

        for (ServerPlayer o : aliveEligible()) {
            if (o == magnet || McCompat.level(o) != level) {
                continue;
            }
            double dx = magnet.getX() - o.getX();
            double dz = magnet.getZ() - o.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            // never pull someone past the magnet
            double blocks = Math.min(pullBlocks, dist - 1.0);
            if (blocks < 0.25) {
                continue;
            }
            double speed = speedFor(blocks);
            double vy = o.onGround() ? 0.2 : o.getDeltaMovement().y;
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
            McCompat.spawnTnt(level, x, y, z, Math.max(1, cfg.i("rules.explosive-mining.fuse-ticks", 40)), p);
        }
        McCompat.actionBar(p, Component.literal("Block #" + needed + " - boom!").withStyle(ChatFormatting.RED));
    }

    // ------------------------------------------------------------------ Sudden Death

    private void startSuddenDeath(ServerPlayer p) {
        UUID id = p.getUUID();
        if (suddenDone.contains(id)) {
            return; // the burst already ended; a respawn must not restart it
        }
        // putIfAbsent: re-activation after a respawn keeps the original countdown
        suddenUntil.putIfAbsent(id, manager.tickCount() + (long) (cfg.d("rules.sudden-death.duration-seconds", 45) * 20.0));
        setMaxHealth(p, SUDDEN_ID, cfg.d("rules.sudden-death.max-hearts", 1.0) * 2.0);
    }

    /** Restores normal max health when the time is up, even if the roulette hasn't rotated yet. */
    private void tickSuddenDeath() {
        if (suddenUntil.isEmpty()) {
            return;
        }
        long now = manager.tickCount();
        List<UUID> expired = new ArrayList<>();
        for (Map.Entry<UUID, Long> e : suddenUntil.entrySet()) {
            if (now >= e.getValue()) {
                expired.add(e.getKey());
            }
        }
        for (UUID id : expired) {
            suddenUntil.remove(id);
            suddenDone.add(id);
            ServerPlayer p = manager.player(id);
            if (p != null) {
                removeMaxHealth(p, SUDDEN_ID);
                McCompat.actionBar(p, Component.literal("Sudden Death over - max health restored")
                        .withStyle(ChatFormatting.GREEN));
                McCompat.sound(p, SoundEvents.NOTE_BLOCK_PLING, 1f, 1.5f);
            }
        }
    }

    // ------------------------------------------------------------------ Shared Health Pool

    private void syncSharedHealth() {
        List<ServerPlayer> members = manager.holders(RuleType.SHARED_HEALTH);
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
        for (ServerPlayer o : manager.holders(RuleType.SHARED_HEALTH)) {
            if (o != dead && o.isAlive()) {
                McCompat.kill(o);
            }
        }
    }
}
