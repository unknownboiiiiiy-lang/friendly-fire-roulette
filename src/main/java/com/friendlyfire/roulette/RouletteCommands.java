package com.friendlyfire.roulette;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** /roulette start | stop | skip | timer <time> | set <rule> [player] | status | reload */
public final class RouletteCommands {

    private RouletteCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, RouletteManager manager,
                                RouletteConfig config) {
        dispatcher.register(Commands.literal("roulette")
                .requires(source -> allowed(source, config, manager))
                .executes(ctx -> {
                    info(ctx, "Usage: /roulette <start|stop|skip|timer <time>|set <rule> [player]|status|reload>");
                    return 1;
                })
                .then(Commands.literal("start").executes(ctx -> {
                    if (manager.start()) {
                        ok(ctx, "Roulette started! New rules every " + manager.getInterval() + "s.");
                        return 1;
                    }
                    return fail(ctx, "Already running.");
                }))
                .then(Commands.literal("stop").executes(ctx -> {
                    if (manager.stop()) {
                        ok(ctx, "Roulette stopped. All rules removed.");
                        return 1;
                    }
                    return fail(ctx, "Not running.");
                }))
                .then(Commands.literal("skip").executes(ctx -> {
                    if (!manager.isRunning()) {
                        return fail(ctx, "Not running. Use /roulette start first.");
                    }
                    manager.skip();
                    ok(ctx, "Skipped - everyone got a new rule.");
                    return 1;
                }))
                .then(Commands.literal("timer")
                        .executes(ctx -> {
                            info(ctx, "Timer is " + manager.getInterval() + "s. Example: /roulette timer 180s");
                            return 1;
                        })
                        .then(Commands.argument("time", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        List.of("60s", "180s", "300s", "5m"), builder))
                                .executes(ctx -> {
                                    int seconds = parseSeconds(StringArgumentType.getString(ctx, "time"));
                                    if (seconds < 15) {
                                        return fail(ctx, "Use a time of at least 15s, like 180s, 5m or 2m30s.");
                                    }
                                    manager.setInterval(seconds);
                                    ok(ctx, "Timer set to " + seconds + "s"
                                            + (manager.isRunning() ? " (countdown restarted)." : "."));
                                    return 1;
                                })))
                .then(Commands.literal("set")
                        .then(Commands.argument("rule", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ruleIds(), builder))
                                .executes(ctx -> setRule(ctx, manager, null))
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(ctx -> setRule(ctx, manager,
                                                EntityArgument.getPlayer(ctx, "player"))))))
                .then(Commands.literal("status").executes(ctx -> {
                    for (String line : manager.statusLines()) {
                        info(ctx, line);
                    }
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    String error = config.load();
                    if (error != null) {
                        return fail(ctx, error + " Keeping the previous settings.");
                    }
                    manager.onConfigReloaded();
                    ok(ctx, "Config reloaded.");
                    return 1;
                })));
    }

    // ------------------------------------------------------------------ permissions

    /**
     * command-access in the config:
     * "auto"     = operators on a dedicated server; everyone in singleplayer / LAN (no cheats needed)
     * "ops"      = operators only
     * "everyone" = anybody
     */
    private static boolean allowed(CommandSourceStack source, RouletteConfig config, RouletteManager manager) {
        String mode = config.s("command-access", "auto").toLowerCase(Locale.ROOT);
        if (mode.equals("everyone")) {
            return true;
        }
        if (McCompat.hasGamemasterPermission(source)) {
            return true;
        }
        // The command tree is also built for ClientboundCommandsPacket when a player joins,
        // where the source may have no server attached. Fall back to the manager's server and
        // never dereference null.
        var server = source.getServer() != null ? source.getServer() : manager.server();
        return mode.equals("auto") && server != null && !server.isDedicatedServer();
    }

    // ------------------------------------------------------------------ handlers

    private static int setRule(CommandContext<CommandSourceStack> ctx, RouletteManager manager, ServerPlayer target) {
        if (!manager.isRunning()) {
            return fail(ctx, "Not running. Use /roulette start first.");
        }
        RuleType rule = RuleType.fromInput(StringArgumentType.getString(ctx, "rule"));
        if (rule == null) {
            return fail(ctx, "Unknown rule. Options: " + String.join(", ", ruleIds()));
        }
        List<ServerPlayer> targets = new ArrayList<>();
        if (target != null) {
            targets.add(target);
        } else {
            targets.addAll(manager.eligiblePlayers());
        }
        int n = manager.forceRule(rule, targets);
        ok(ctx, "Gave " + rule.display() + " to " + n + " player(s).");
        return n;
    }

    private static List<String> ruleIds() {
        List<String> ids = new ArrayList<>();
        for (RuleType r : RuleType.values()) {
            ids.add(r.id());
        }
        return ids;
    }

    // ------------------------------------------------------------------ replies

    private static Component prefix(String text, ChatFormatting color) {
        return Component.literal("[Roulette] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(text).withStyle(color));
    }

    private static void ok(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendSuccess(() -> prefix(text, ChatFormatting.GREEN), true);
    }

    private static void info(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendSuccess(() -> prefix(text, ChatFormatting.YELLOW), false);
    }

    private static int fail(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendFailure(prefix(text, ChatFormatting.RED));
        return 0;
    }

    // ------------------------------------------------------------------ time parsing

    /** Accepts "180", "180s", "5m", "2m30s", "1h". Returns -1 if it can't be read. */
    static int parseSeconds(String input) {
        String s = input.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return -1;
        }
        try {
            if (s.chars().allMatch(Character::isDigit)) {
                return Integer.parseInt(s);
            }
            Matcher m = Pattern.compile("(\\d+)([hms])").matcher(s);
            int pos = 0;
            long total = 0;
            while (m.find()) {
                if (m.start() != pos) {
                    return -1;
                }
                long v = Long.parseLong(m.group(1));
                total += switch (m.group(2).charAt(0)) {
                    case 'h' -> v * 3600;
                    case 'm' -> v * 60;
                    default -> v;
                };
                pos = m.end();
            }
            if (pos != s.length() || total <= 0 || total > 86_400) {
                return -1;
            }
            return (int) total;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }
}
