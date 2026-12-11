package com.friendlyfire.roulette;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Locale;
import java.util.UUID;

/**
 * Every call that touches a vanilla API whose name or signature has been changing between
 * Minecraft versions lives here. If the build breaks after a Minecraft update, the fix
 * is almost always in this one file.
 */
public final class McCompat {

    private McCompat() {
    }

    // ------------------------------------------------------------------ players / levels

    public static ServerLevel level(ServerPlayer p) {
        return (ServerLevel) p.level();
    }

    public static List<ServerPlayer> players(MinecraftServer server) {
        return server.getPlayerList().getPlayers();
    }

    public static String name(ServerPlayer p) {
        return p.getName().getString();
    }

    // ------------------------------------------------------------------ messages

    public static void title(ServerPlayer p, Component title, Component subtitle, int fadeIn, int stay, int fadeOut) {
        p.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
        p.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
        p.connection.send(new ClientboundSetTitleTextPacket(title));
    }

    public static void actionBar(ServerPlayer p, Component text) {
        p.sendSystemMessage(text, true);
    }

    /** A normal chat line only this player sees. */
    public static void chat(ServerPlayer p, Component text) {
        p.sendSystemMessage(text);
    }

    // ------------------------------------------------------------------ sounds (heard only by that player)

    public static void sound(ServerPlayer p, SoundEvent event, float volume, float pitch) {
        sound(p, Holder.direct(event), volume, pitch);
    }

    public static void sound(ServerPlayer p, Holder<SoundEvent> event, float volume, float pitch) {
        p.connection.send(new ClientboundSoundPacket(event, SoundSource.MASTER,
                p.getX(), p.getY(), p.getZ(), volume, pitch, p.getRandom().nextLong()));
    }

    /** Sound heard by everybody near a spot. */
    public static void worldSound(ServerLevel level, double x, double y, double z, SoundEvent event,
                                  float volume, float pitch) {
        level.playSound(null, x, y, z, event, SoundSource.PLAYERS, volume, pitch);
    }

    // ------------------------------------------------------------------ world effects

    public static void particles(ServerLevel level, ParticleOptions type, double x, double y, double z,
                                 int count, double dx, double dy, double dz, double speed) {
        level.sendParticles(type, x, y, z, count, dx, dy, dz, speed);
    }

    public static void explode(ServerLevel level, double x, double y, double z, float power, boolean breakBlocks) {
        level.explode((Entity) null, x, y, z, power,
                breakBlocks ? Level.ExplosionInteraction.BLOCK : Level.ExplosionInteraction.NONE);
    }

    public static boolean isSolid(BlockState state) {
        return state.isSolid();
    }

    // ------------------------------------------------------------------ movement

    /** Sets upward speed and tells the client (the old hurtMarked flag is gone in 26.x). */
    public static void launch(ServerPlayer p, double verticalSpeed) {
        Vec3 v = p.getDeltaMovement();
        p.setDeltaMovement(v.x, verticalSpeed, v.z);
        p.connection.send(new ClientboundSetEntityMotionPacket(p));
    }

    /** Sets the full velocity and tells the client. */
    public static void setMotion(ServerPlayer p, double x, double y, double z) {
        p.setDeltaMovement(x, y, z);
        p.connection.send(new ClientboundSetEntityMotionPacket(p));
    }

    /** Pushes any living entity: players get a velocity packet, mobs just get the new motion. */
    public static void pushEntity(LivingEntity e, double x, double y, double z) {
        if (e instanceof ServerPlayer sp) {
            setMotion(sp, x, y, z);
        } else {
            e.setDeltaMovement(x, y, z);
            e.hasImpulse = true;
        }
    }

    /** Spawns an item that flies out with the given velocity. */
    public static void tossItem(ServerLevel level, double x, double y, double z, ItemStack stack,
                                double vx, double vy, double vz, int pickupDelay) {
        if (stack.isEmpty()) {
            return;
        }
        ItemEntity item = new ItemEntity(level, x, y, z, stack);
        item.setPickUpDelay(pickupDelay);
        item.setDeltaMovement(vx, vy, vz);
        level.addFreshEntity(item);
    }

    public static void levitate(ServerPlayer p, int ticks, int amplifier) {
        p.addEffect(new MobEffectInstance(MobEffects.LEVITATION, ticks, amplifier, false, true));
    }

    public static void clearLevitation(ServerPlayer p) {
        p.removeEffect(MobEffects.LEVITATION);
    }

    public static void blind(ServerPlayer p, int ticks) {
        p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, ticks, 0, false, true));
    }

    // ------------------------------------------------------------------ eating / world queries

    /** True while the player is in the middle of eating something with a food component. */
    public static boolean isEatingFood(ServerPlayer p) {
        return p.isUsingItem() && p.getUseItem().has(DataComponents.FOOD);
    }

    public static int useRemaining(ServerPlayer p) {
        return p.getUseItemRemainingTicks();
    }

    public static boolean isLoaded(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos);
    }

    public static int minY(ServerLevel level) {
        return level.getMinY();
    }

    public static int maxY(ServerLevel level) {
        return level.getMaxY();
    }

    /** Nothing to collide with here (air, grass, water...) and not lava. */
    public static boolean isPassable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty() && !state.is(Blocks.LAVA);
    }

    // ------------------------------------------------------------------ items / entities

    /** Drops a stack as an item entity with a pickup delay and a small random toss. */
    public static void dropItem(ServerLevel level, double x, double y, double z, ItemStack stack, int pickupDelay) {
        if (stack.isEmpty()) {
            return;
        }
        ItemEntity item = new ItemEntity(level, x, y, z, stack);
        item.setPickUpDelay(pickupDelay);
        item.setDeltaMovement((Math.random() - 0.5) * 0.2, 0.2, (Math.random() - 0.5) * 0.2);
        level.addFreshEntity(item);
    }

    /** Takes the stack out of the player's main hand and returns it (empty if they held nothing). */
    public static ItemStack takeMainHand(ServerPlayer p) {
        ItemStack held = p.getMainHandItem();
        if (held.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack copy = held.copy();
        p.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        return copy;
    }

    /** Throws a stack from the player's eyes along their look direction (about {@code blocks} far). */
    public static void flingItem(ServerPlayer p, ItemStack stack, double blocks, int pickupDelay) {
        ServerLevel level = level(p);
        ItemEntity item = new ItemEntity(level, p.getX(), p.getEyeY() - 0.3, p.getZ(), stack);
        item.setPickUpDelay(pickupDelay);
        Vec3 look = p.getLookAngle();
        double v = blocks / 11.0; // an item flies roughly 11 ticks before it lands
        item.setDeltaMovement(look.x * v, look.y * v + 0.15, look.z * v);
        level.addFreshEntity(item);
    }

    /** One tick of wear on the held tool, like a normal block break. */
    public static void damageMainHand(ServerPlayer p) {
        ItemStack held = p.getMainHandItem();
        if (!held.isEmpty() && held.isDamageableItem()) {
            held.hurtAndBreak(1, p, EquipmentSlot.MAINHAND);
        }
    }

    public static void spawnFallingAnvil(ServerLevel level, BlockPos pos) {
        FallingBlockEntity anvil = FallingBlockEntity.fall(level, pos, Blocks.ANVIL.defaultBlockState());
        anvil.setHurtsEntities(2.0f, 40); // same as a vanilla falling anvil
    }

    /** Hostile mobs ("Enemy" - zombies, skeletons, creepers, slimes...) within a radius of a point. */
    public static List<Mob> hostilesNear(ServerLevel level, Entity centre, double radius) {
        List<Mob> out = new ArrayList<>();
        double r2 = radius * radius;
        for (Mob m : level.getEntitiesOfClass(Mob.class, centre.getBoundingBox().inflate(radius))) {
            if (m instanceof net.minecraft.world.entity.monster.Enemy && m.isAlive() && m.distanceToSqr(centre) <= r2) {
                out.add(m);
            }
        }
        return out;
    }

    public static void speedBoost(Mob mob, int ticks, int amplifier) {
        mob.addEffect(new MobEffectInstance(MobEffects.SPEED, ticks, amplifier, false, false));
    }

    private static List<Item> blockItems;

    /** A random placeable block item (no bedrock, barriers, command blocks and other unbreakables). */
    public static ItemStack randomBlockItem(Random random) {
        if (blockItems == null) {
            List<Item> list = new ArrayList<>();
            for (Item item : BuiltInRegistries.ITEM) {
                if (item instanceof BlockItem bi
                        && bi.getBlock().defaultBlockState().getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) >= 0) {
                    list.add(item);
                }
            }
            blockItems = list;
        }
        return new ItemStack(blockItems.get(random.nextInt(blockItems.size())));
    }

    /**
     * Spawns a charged (powered) creeper. Done through the vanilla /summon command so the
     * "powered" flag is set the same way the game itself does it, whatever the entity API looks like.
     * With ignite=true it also starts swelling immediately and blows after fuseTicks.
     */
    public static void spawnChargedCreeper(ServerLevel level, double x, double y, double z,
                                           boolean ignite, int fuseTicks) {
        MinecraftServer server = level.getServer();
        String nbt = ignite ? "{powered:1b,ignited:1b,Fuse:" + fuseTicks + "s}" : "{powered:1b}";
        String command = String.format(Locale.ROOT, "summon minecraft:creeper %.2f %.2f %.2f %s", x, y, z, nbt);
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level).withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, command);
    }

    /** Teleport inside the player's current dimension. */
    public static void teleportSameLevel(ServerPlayer p, double x, double y, double z, float yRot, float xRot) {
        p.connection.teleport(x, y, z, yRot, xRot);
    }

    // ------------------------------------------------------------------ damage / health

    public static boolean hurt(LivingEntity target, ServerLevel level, DamageSource source, float amount) {
        return target.hurtServer(level, source, amount);
    }

    /**
     * Magic damage that does NOT touch the victim's invulnerability frames.
     * Non-lethal hits subtract health directly (absorption first); lethal hits go through the
     * normal damage path so totems, death messages and the death event all behave.
     */
    public static void magicDamageKeepIFrames(ServerPlayer victim, float amount) {
        ServerLevel level = level(victim);
        float remaining = amount;
        float absorption = victim.getAbsorptionAmount();
        if (absorption > 0) {
            float taken = Math.min(absorption, remaining);
            victim.setAbsorptionAmount(absorption - taken);
            remaining -= taken;
        }
        if (remaining <= 0) {
            flinch(victim);
            return;
        }
        float health = victim.getHealth();
        if (health - remaining <= 0) {
            victim.hurtServer(level, level.damageSources().magic(), Float.MAX_VALUE);
        } else {
            victim.setHealth(health - remaining);
            flinch(victim);
        }
    }

    /**
     * Makes a hit that bypassed the normal damage path still look and feel like one: the damage
     * event (hurt sound + red flash for everybody nearby), the hurt-animation packet (camera tilt
     * for the victim) and a tiny upward hop.
     */
    public static void flinch(ServerPlayer victim) {
        ServerLevel level = level(victim);
        level.broadcastDamageEvent(victim, level.damageSources().magic());
        victim.connection.send(new ClientboundHurtAnimationPacket(victim));
        Vec3 v = victim.getDeltaMovement();
        setMotion(victim, v.x, Math.max(v.y, 0.2), v.z);
    }

    public static void kill(ServerPlayer p) {
        ServerLevel level = level(p);
        p.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE);
    }

    public static boolean hasRegenerationEffect(ServerPlayer p) {
        return p.hasEffect(MobEffects.REGENERATION);
    }

    public static void setGlowing(ServerPlayer p, boolean glowing) {
        p.setGlowingTag(glowing);
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("friendly-fire-roulette", path);
    }

    // ------------------------------------------------------------------ boss bars

    public static ServerBossEvent newBar(Component name, String color) {
        return new ServerBossEvent(UUID.randomUUID(), name, BossEvent.BossBarColor.valueOf(color),
                BossEvent.BossBarOverlay.PROGRESS);
    }

    public static void setBarColor(ServerBossEvent bar, String color) {
        bar.setColor(BossEvent.BossBarColor.valueOf(color));
    }

    // ------------------------------------------------------------------ permissions

    public static boolean hasGamemasterPermission(CommandSourceStack source) {
        return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }
}
