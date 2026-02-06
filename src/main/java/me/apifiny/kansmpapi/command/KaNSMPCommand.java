package me.apifiny.kansmpapi.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import me.apifiny.kansmpapi.addon.AddonManager;
import me.apifiny.kansmpapi.addon.KaNSMPAddon;
import me.apifiny.kansmpapi.addon.bloodlines.BloodlineState;
import me.apifiny.kansmpapi.addon.bloodlines.BloodlineType;
import me.apifiny.kansmpapi.config.ConfigManager;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.Locale;
import java.util.UUID;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class KaNSMPCommand {

    private KaNSMPCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            registerInternal(dispatcher);
        });
    }

    private static void registerInternal(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(
            literal("kansmp")
                .executes(ctx -> { sendHelp(ctx.getSource()); return 1; })

                .then(literal("help")
                    .executes(ctx -> { sendHelp(ctx.getSource()); return 1; })
                )

                .then(literal("reload")
                    .requires(source -> true) // lock later if you want
                    .executes(ctx -> {
                        ConfigManager.load();
                        AddonManager.reload();
                        ctx.getSource().sendFeedback(() -> Text.literal("KaNSMP API reloaded."), false);
                        return 1;
                    })
                )

                .then(literal("addons")
                    .executes(ctx -> {
                        sendAddonList(ctx.getSource());
                        return 1;
                    })
                )

                .then(literal("enable")
                    .requires(source -> true)
                    .then(argument("id", StringArgumentType.word())
                        .executes(ctx -> toggleAddon(ctx.getSource(), StringArgumentType.getString(ctx, "id"), true))
                    )
                )

                .then(literal("disable")
                    .requires(source -> true)
                    .then(argument("id", StringArgumentType.word())
                        .executes(ctx -> toggleAddon(ctx.getSource(), StringArgumentType.getString(ctx, "id"), false))
                    )
                )

                // ----------------------------
                // Bloodlines commands
                // ----------------------------
                .then(literal("bloodline")
                    // /kansmp bloodline
                    .executes(ctx -> {
                        sendBloodlineHelp(ctx.getSource());
                        return 1;
                    })

                    .then(literal("help")
                        .executes(ctx -> { sendBloodlineHelp(ctx.getSource()); return 1; })
                    )

                    // /kansmp bloodline get [player]
                    .then(literal("get")
                        // get your own bloodline (player only)
                        .executes(ctx -> {
                            ServerCommandSource src = ctx.getSource();
                            ServerPlayerEntity self;
                            try {
                                self = src.getPlayer();
                            } catch (Exception e) {
                                src.sendFeedback(() -> Text.literal("Console usage: /kansmp bloodline get <player>"), false);
                                return 0;
                            }
                            return bloodlineGet(src, self);
                        })
                        // get another player's bloodline (perm-gated)
                        .then(argument("player", EntityArgumentType.player())
                            .requires(CommandManager.requirePermissionLevel(CommandManager.GAMEMASTERS_CHECK))
                            .executes(ctx -> {
                                ServerCommandSource src = ctx.getSource();
                                ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");
                                return bloodlineGet(src, target);
                            })
                        )
                    )

                    // /kansmp bloodline set <player> <type>
                    .then(literal("set")
                        .requires(CommandManager.requirePermissionLevel(CommandManager.GAMEMASTERS_CHECK))
                        .then(argument("player", EntityArgumentType.player())
                            .then(argument("type", StringArgumentType.word())
                                .executes(ctx -> {
                                    ServerCommandSource src = ctx.getSource();
                                    ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");
                                    String rawType = StringArgumentType.getString(ctx, "type");

                                    BloodlineType type = BloodlineType.fromString(rawType);
                                    if (type == null) {
                                        src.sendFeedback(() -> Text.literal("Unknown bloodline: " + rawType + " (use: vampire, werewolf, human)"), false);
                                        return 0;
                                    }

                                    return bloodlineSet(src, target, type);
                                })
                            )
                        )
                    )

                    // /kansmp bloodline clear <player>
                    .then(literal("clear")
                        .requires(CommandManager.requirePermissionLevel(CommandManager.GAMEMASTERS_CHECK))
                        .then(argument("player", EntityArgumentType.player())
                            .executes(ctx -> {
                                ServerCommandSource src = ctx.getSource();
                                ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");
                                return bloodlineClear(src, target);
                            })
                        )
                    )
                )
        );
    }

    private static void sendHelp(ServerCommandSource source) {
        source.sendFeedback(() -> Text.literal("KaNSMP API Commands:"), false);
        source.sendFeedback(() -> Text.literal("/kansmp reload                    - Reload config + re-apply addons"), false);
        source.sendFeedback(() -> Text.literal("/kansmp addons                    - List addons + enabled/disabled"), false);
        source.sendFeedback(() -> Text.literal("/kansmp enable <id>               - Enable an addon"), false);
        source.sendFeedback(() -> Text.literal("/kansmp disable <id>              - Disable an addon"), false);
        source.sendFeedback(() -> Text.literal("/kansmp bloodline help            - Bloodlines commands"), false);

        var cfg = ConfigManager.get();

        source.sendFeedback(() -> Text.literal(""), false);
        source.sendFeedback(() -> Text.literal("Villager settings:"), false);
        source.sendFeedback(() -> Text.literal("match: \"" + cfg.villagerNameMatch + "\""), false);
        source.sendFeedback(() -> Text.literal("mode: " + safe(cfg.villagerMode)), false);

        source.sendFeedback(() -> Text.literal("Modes:"), false);
        source.sendFeedback(() -> Text.literal("  freeze  - freezes movement/pathing; trading + restocking still work"), false);
        source.sendFeedback(() -> Text.literal("  disable - disables AI entirely; best performance but may break trade/restock"), false);
        source.sendFeedback(() -> Text.literal("  statue  - freeze + vendor-like behavior (we’ll keep improving this)"), false);
    }

    private static void sendBloodlineHelp(ServerCommandSource source) {
        source.sendFeedback(() -> Text.literal("Bloodlines Commands:"), false);
        source.sendFeedback(() -> Text.literal("/kansmp bloodline get                     - Show your bloodline"), false);
        source.sendFeedback(() -> Text.literal("/kansmp bloodline get <player>            - Show a player's bloodline (perm 2)"), false);
        source.sendFeedback(() -> Text.literal("/kansmp bloodline set <player> <type>     - Set bloodline (perm 2)"), false);
        source.sendFeedback(() -> Text.literal("/kansmp bloodline clear <player>          - Clear bloodline (perm 2)"), false);
        source.sendFeedback(() -> Text.literal("Types: vampire, werewolf, human"), false);
        source.sendFeedback(() -> Text.literal("Note: works from command blocks (perm-based)."), false);
    }

    private static int bloodlineGet(ServerCommandSource source, ServerPlayerEntity target) {
        if (source.getServer() == null) return 0;

        UUID uuid = target.getUuid();
        BloodlineType type = BloodlineState.get(source.getServer()).get(uuid);

        if (type == null) {
            source.sendFeedback(() -> Text.literal(target.getName().getString() + " has no bloodline set."), false);
            return 1;
        }

        source.sendFeedback(() -> Text.literal(target.getName().getString() + " is a " + type.asString() + "."), false);
        return 1;
    }

    private static int bloodlineSet(ServerCommandSource source, ServerPlayerEntity target, BloodlineType type) {
        if (source.getServer() == null) return 0;

        BloodlineState.get(source.getServer()).set(target.getUuid(), type);

        source.sendFeedback(() -> Text.literal("Set " + target.getName().getString() + " to " + type.asString() + "."), false);
        target.sendMessage(Text.literal("Your bloodline is now: " + type.asString()), false);

        return 1;
    }

    private static int bloodlineClear(ServerCommandSource source, ServerPlayerEntity target) {
        if (source.getServer() == null) return 0;

        BloodlineState.get(source.getServer()).clear(target.getUuid());

        source.sendFeedback(() -> Text.literal("Cleared bloodline for " + target.getName().getString() + "."), false);
        target.sendMessage(Text.literal("Your bloodline has been cleared."), false);

        return 1;
    }

    private static void sendAddonList(ServerCommandSource source) {
        source.sendFeedback(() -> Text.literal("KaNSMP Addons:"), false);

        for (KaNSMPAddon addon : AddonManager.all()) {
            String id = addon.id().toLowerCase(Locale.ROOT);
            boolean enabled = ConfigManager.get().addonsEnabled.getOrDefault(id, true);

            final String line = "- " + addon.name() + " (" + id + ") : " + (enabled ? "ENABLED" : "DISABLED");
            source.sendFeedback(() -> Text.literal(line), false);
        }

        source.sendFeedback(() -> Text.literal("Tip: /kansmp enable <id> or /kansmp disable <id>"), false);
    }

    private static int toggleAddon(ServerCommandSource source, String rawId, boolean enabled) {
        String id = rawId.toLowerCase(Locale.ROOT).trim();

        KaNSMPAddon found = null;
        for (KaNSMPAddon a : AddonManager.all()) {
            if (a.id().equalsIgnoreCase(id)) {
                found = a;
                break;
            }
        }

        if (found == null) {
            final String msg1 = "Unknown addon id: " + id;
            final String msg2 = "Tip: use /kansmp addons to see valid ids.";
            source.sendFeedback(() -> Text.literal(msg1), false);
            source.sendFeedback(() -> Text.literal(msg2), false);
            return 0;
        }

        ConfigManager.get().addonsEnabled.put(found.id().toLowerCase(Locale.ROOT), enabled);
        AddonManager.reload();

        final String msg = (enabled ? "Enabled" : "Disabled") + " addon: " + found.name() + " (" + found.id() + ")";
        source.sendFeedback(() -> Text.literal(msg), false);
        source.sendFeedback(() -> Text.literal("Note: this change is saved the next time config is written (e.g. on reload or restart)."), false);

        return 1;
    }

    private static String safe(String s) {
        return (s == null || s.isBlank()) ? "<unset>" : s;
    }
}
