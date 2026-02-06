package me.apifiny.kansmpapi;

import me.apifiny.kansmpapi.addon.AddonManager;
import me.apifiny.kansmpapi.command.KaNSMPCommand;
import me.apifiny.kansmpapi.config.ConfigManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class KaNSMPApiMod implements ModInitializer {

    public static final String MOD_ID = "kansmpapi";
    public static final Logger LOGGER = LoggerFactory.getLogger("KaNSMP API");

    @Override
    public void onInitialize() {
        LOGGER.info("KaNSMP API starting up...");

        // Register commands ASAP
        KaNSMPCommand.register();
        LOGGER.info("Registered KaNSMP commands.");

        // Load config
        ConfigManager.load();

        // Register + enable addons
        AddonManager.bootstrap();

        // Server lifecycle hooks (server-side)
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            LOGGER.info("Server started -> notifying addons...");
            AddonManager.onServerStart(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            LOGGER.info("Server stopping -> notifying addons...");
            AddonManager.onServerStop(server);
        });

        // Global tick hook (fast path: only ticking addons)
        ServerTickEvents.END_SERVER_TICK.register(AddonManager::onServerTick);

        LOGGER.info("KaNSMP API ready.");
    }
}
