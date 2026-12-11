package com.friendlyfire.roulette;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Mob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Friendly Fire Roulette - fully server-side, so it works in singleplayer, LAN and on dedicated
 * servers. Players on a dedicated server do not need the mod installed.
 */
public final class FriendlyFireRouletteMod implements ModInitializer {

    public static final String MOD_ID = "friendly-fire-roulette";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static RouletteConfig config;
    private static RouletteManager manager;

    @Override
    public void onInitialize() {
        config = new RouletteConfig();
        String error = config.load();
        if (error != null) {
            LOGGER.error("{} - using default settings until it is fixed.", error);
        }
        manager = new RouletteManager(config);
        RuleEffects effects = manager.effects();

        // ---- lifecycle & timing
        ServerLifecycleEvents.SERVER_STARTED.register(manager::setServer);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> manager.shutdown());
        ServerTickEvents.END_SERVER_TICK.register(manager::onServerTick);

        // ---- players
        ServerPlayerEvents.JOIN.register(manager::onJoin);
        ServerPlayerEvents.LEAVE.register(manager::onLeave);
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> manager.onRespawn(oldPlayer, newPlayer));

        // ---- damage
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!manager.isRunning()) {
                return true;
            }
            // Fall immunity (Anti-Gravity), Pacifist shield, Damage Roulette, Glass Cannon
            return effects.allowDamage(entity, source, amount);
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) -> {
            if (!manager.isRunning() || blocked || damageTaken <= 0) {
                return;
            }
            if (entity instanceof ServerPlayer p) {
                effects.onDamaged(p); // Swap Places, Butterfingers, Pinata
            }
            // Reverse Knockback: only direct melee hits by a player
            if (source.getEntity() instanceof ServerPlayer attacker && source.getDirectEntity() == attacker) {
                effects.reverseKnockback(attacker, entity);
            }
        });

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!manager.isRunning()) {
                return;
            }
            if (entity instanceof ServerPlayer p) {
                manager.onDeath(p); // Shared Health Pool, Hot Potato clean-up
            } else if (entity instanceof Mob && source.getEntity() instanceof ServerPlayer killer) {
                effects.mobKilledBy(killer); // Vampiric
            }
        });

        // ---- punching: Medic Mode + Hot Potato
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (!manager.isRunning() || !(player instanceof ServerPlayer attacker)
                    || !(entity instanceof ServerPlayer victim)) {
                return InteractionResult.PASS;
            }
            // Medic heals, Pacifist launches, Pickpocket steals - all cancel the normal hit
            if (effects.medicPunch(attacker, victim)
                    || effects.pacifistPunch(attacker, victim)
                    || effects.pickpocketPunch(attacker, victim)) {
                return InteractionResult.SUCCESS;
            }
            effects.hotPotatoPunch(attacker, victim);
            return InteractionResult.PASS;
        });

        // ---- Mystery Drops: take over the break (returning false cancels vanilla's own break)
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
            if (manager.isRunning() && player instanceof ServerPlayer sp && level instanceof ServerLevel serverLevel
                    && effects.mysteryBreak(sp, serverLevel, pos, state)) {
                return false;
            }
            return true;
        });

        // ---- Explosive Mining (no mixin needed)
        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (manager.isRunning() && player instanceof ServerPlayer sp && level instanceof ServerLevel serverLevel) {
                effects.onBlockBroken(sp, serverLevel, pos);
            }
        });

        // ---- commands
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                RouletteCommands.register(dispatcher, manager, config));

        LOGGER.info("Friendly Fire Roulette loaded. Use /roulette start to begin.");
    }

    /** Called by BlockItemMixin after a player successfully places a block (Block Tax). */
    public static void onBlockPlaced(ServerPlayer player) {
        RouletteManager m = manager;
        if (m != null && m.has(player, RuleType.BLOCK_TAX)) {
            m.effects().blockTax();
        }
    }
}
