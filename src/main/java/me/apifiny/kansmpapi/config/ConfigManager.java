package me.apifiny.kansmpapi.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import me.apifiny.kansmpapi.KaNSMPApiMod;
import me.apifiny.kansmpapi.addon.AddonManager;
import me.apifiny.kansmpapi.addon.KaNSMPAddon;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ConfigManager {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final Path CONFIG_DIR =
            FabricLoader.getInstance().getConfigDir().resolve("kansmp-api");

    private static final Path CONFIG_FILE =
            CONFIG_DIR.resolve("config.json");

    private static ApiConfig config = ApiConfig.defaults();

    private ConfigManager() {}

    public static ApiConfig get() {
        return config;
    }

    public static void load() {
        try {
            Files.createDirectories(CONFIG_DIR);

            if (!Files.exists(CONFIG_FILE)) {
                config = ApiConfig.defaults();
                save();
                KaNSMPApiMod.LOGGER.info("Created default config at {}", CONFIG_FILE);
                return;
            }

            String json = Files.readString(CONFIG_FILE, StandardCharsets.UTF_8);
            ApiConfig loaded = GSON.fromJson(json, ApiConfig.class);

            if (loaded == null) {
                loaded = ApiConfig.defaults();
            }

            config = loaded;

            // --- MIGRATION / AUTO-FILL DEFAULTS ---
            boolean changed = false;

            ApiConfig defaults = ApiConfig.defaults();

            // 1) Ensure the map exists
            if (config.addonsEnabled == null) {
                config.addonsEnabled = defaults.addonsEnabled;
                changed = true;
            }

            // 2) Add any missing addon keys from defaults (safe baseline)
            for (var entry : defaults.addonsEnabled.entrySet()) {
                if (!config.addonsEnabled.containsKey(entry.getKey())) {
                    config.addonsEnabled.put(entry.getKey(), entry.getValue());
                    changed = true;
                }
            }

            // 3) Add toggles for *every registered addon* (so you never forget to add IDs)
            // NOTE: This assumes AddonManager.bootstrap() registers all addons before ConfigManager.load()
            // In your mod, load() happens before bootstrap() currently; so we only do this when addons are already registered.
            // We'll handle that by letting this run during /kansmp reload (after bootstrap), and by also re-saving on reload.
            try {
                for (KaNSMPAddon addon : AddonManager.all()) {
                    String id = addon.id().toLowerCase();
                    if (!config.addonsEnabled.containsKey(id)) {
                        config.addonsEnabled.put(id, true); // default enable
                        changed = true;
                    }
                }
            } catch (Throwable ignored) {
                // AddonManager may not be bootstrapped yet during first load; that's okay.
            }

            // 4) villagerMode default
            if (config.villagerMode == null || config.villagerMode.trim().isEmpty()) {
                config.villagerMode = defaults.villagerMode;
                changed = true;
            }

            if (changed) {
                try {
                    save();
                    KaNSMPApiMod.LOGGER.info("Updated config with new default fields.");
                } catch (Exception e) {
                    KaNSMPApiMod.LOGGER.error("Failed to save migrated config.", e);
                }
            }

            KaNSMPApiMod.LOGGER.info("Loaded config from {}", CONFIG_FILE);

        } catch (Exception e) {
            KaNSMPApiMod.LOGGER.error("Failed to load config, using defaults.", e);
            config = ApiConfig.defaults();
        }
    }

    public static void saveNow() {
        try {
            save();
        } catch (Exception e) {
            KaNSMPApiMod.LOGGER.error("Failed to save config.", e);
        }
    }

    private static void save() throws Exception {
        String json = GSON.toJson(config);
        Files.writeString(CONFIG_FILE, json, StandardCharsets.UTF_8);
    }
}
