package me.apifiny.kansmpapi.addon;

import me.apifiny.kansmpapi.KaNSMPApiMod;
import me.apifiny.kansmpapi.addon.bloodlines.BloodlinesAddon;
import me.apifiny.kansmpapi.config.ConfigManager;
import net.minecraft.server.MinecraftServer;

import java.util.*;

public final class AddonManager {

    private static final Map<String, KaNSMPAddon> ADDONS = new LinkedHashMap<>();
    private static final Set<String> ENABLED = new HashSet<>();
    private static final List<KaNSMPAddon> TICKING = new ArrayList<>();
    private static boolean bootstrapped = false;

    // If the server is running, we keep a reference so newly-enabled addons
    // during /kansmp reload can receive onServerStart immediately.
    private static MinecraftServer CURRENT_SERVER = null;

    private AddonManager() {}

    public static void bootstrap() {
        if (bootstrapped) return;
        bootstrapped = true;

        // Register ALL built-in addons here (same jar, same mod)
        register(new HelloAddon());
        register(new SpeedPathsAddon());
        register(new NoVillagerAIAddon());
        register(new DisableDolphinsGraceAddon());
        register(new FarmingSimulatorAddon());
        register(new BloodlinesAddon());

        // Enable based on config
        enableConfigured();
        rebuildTickingList();
    }

    public static void register(KaNSMPAddon addon) {
        String id = addon.id().toLowerCase(Locale.ROOT).trim();
        if (id.isEmpty()) throw new IllegalArgumentException("Addon id cannot be empty");
        if (ADDONS.containsKey(id)) throw new IllegalStateException("Duplicate addon id: " + id);

        ADDONS.put(id, addon);
        KaNSMPApiMod.LOGGER.info("Registered addon: {} ({})", addon.name(), addon.id());
    }

    public static Collection<KaNSMPAddon> all() {
        return Collections.unmodifiableCollection(ADDONS.values());
    }

    public static void reload() {
        KaNSMPApiMod.LOGGER.info("Reloading KaNSMP addons (disable -> enable)...");
        disableNowDisabled();
        enableConfigured();
        rebuildTickingList();
        callReloadHooks();
    }

    public static void onServerStart(MinecraftServer server) {
        CURRENT_SERVER = server;

        for (String id : ENABLED) {
            KaNSMPAddon addon = ADDONS.get(id);
            if (addon == null) continue;

            try {
                addon.onServerStart(server);
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon onServerStart failed: " + id, t);
            }
        }
    }

    public static void onServerStop(MinecraftServer server) {
        for (String id : ENABLED) {
            KaNSMPAddon addon = ADDONS.get(id);
            if (addon == null) continue;

            try {
                addon.onServerStop(server);
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon onServerStop failed: " + id, t);
            }
        }

        CURRENT_SERVER = null;
        TICKING.clear();
    }

    public static void onServerTick(MinecraftServer server) {
        for (int i = 0; i < TICKING.size(); i++) {
            KaNSMPAddon addon = TICKING.get(i);
            try {
                addon.onTick(server);
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon tick failed: " + addon.id(), t);
            }
        }
    }

    private static void rebuildTickingList() {
        TICKING.clear();
        for (String id : ENABLED) {
            KaNSMPAddon addon = ADDONS.get(id);
            if (addon == null) continue;

            boolean shouldTick;
            try {
                shouldTick = addon.shouldTick();
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon shouldTick failed: " + id, t);
                continue;
            }

            if (shouldTick) {
                TICKING.add(addon);
            }
        }
    }

    private static void callReloadHooks() {
        for (String id : ENABLED) {
            KaNSMPAddon addon = ADDONS.get(id);
            if (addon == null) continue;

            try {
                addon.onReload();
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon onReload failed: " + id, t);
            }
        }
    }

    private static void enableConfigured() {
        for (KaNSMPAddon addon : ADDONS.values()) {
            String id = addon.id().toLowerCase(Locale.ROOT);

            boolean shouldBeEnabled = ConfigManager.get()
                    .addonsEnabled
                    .getOrDefault(id, false);

            if (!shouldBeEnabled) {
                KaNSMPApiMod.LOGGER.info("Addon '{}' is disabled in config, skipping.", addon.name());
                continue;
            }

            if (ENABLED.contains(id)) continue;

            try {
                KaNSMPApiMod.LOGGER.info("Enabling addon: {}", addon.name());
                addon.onEnable();
                ENABLED.add(id);

                if (CURRENT_SERVER != null) {
                    try {
                        addon.onServerStart(CURRENT_SERVER);
                    } catch (Throwable t) {
                        KaNSMPApiMod.LOGGER.error("Addon onServerStart failed after enable: " + id, t);
                    }
                }
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon failed to enable: " + addon.id(), t);
            }
        }
    }

    private static void disableNowDisabled() {
        Iterator<String> it = ENABLED.iterator();
        while (it.hasNext()) {
            String id = it.next();

            boolean shouldBeEnabled = ConfigManager.get()
                    .addonsEnabled
                    .getOrDefault(id, false);

            if (shouldBeEnabled) continue;

            KaNSMPAddon addon = ADDONS.get(id);
            if (addon == null) {
                it.remove();
                continue;
            }

            if (CURRENT_SERVER != null) {
                try {
                    addon.onServerStop(CURRENT_SERVER);
                } catch (Throwable t) {
                    KaNSMPApiMod.LOGGER.error("Addon onServerStop failed before disable: " + id, t);
                }
            }

            try {
                KaNSMPApiMod.LOGGER.info("Disabling addon: {}", addon.name());
                addon.onDisable();
            } catch (Throwable t) {
                KaNSMPApiMod.LOGGER.error("Addon failed to disable: " + addon.id(), t);
            }

            it.remove();
        }
    }
}
