package me.apifiny.kansmpapi.addon;

import net.minecraft.server.MinecraftServer;

public interface KaNSMPAddon {
    String id();       // unique e.g. "speed_paths"
    String name();     // pretty e.g. "Speed Paths"

    void onEnable();   // called when enabled

    default void onDisable() {
        // optional: addons can override to unregister events, cancel tasks, etc.
    }

    /**
     * Called when the Minecraft server instance is fully started.
     * Only called if the addon is enabled.
     */
    default void onServerStart(MinecraftServer server) {
    }

    /**
     * Called when the Minecraft server is stopping.
     * Only called if the addon is enabled.
     */
    default void onServerStop(MinecraftServer server) {
    }

    /**
     * Called after config reload.
     * Only called if the addon is enabled at the time of invocation.
     */
    default void onReload() {
    }

    /**
     * If true, the addon will be included in the global tick loop.
     * Keep this false for non-ticking addons (zero overhead).
     */
    default boolean shouldTick() {
        return false;
    }

    /**
     * Called every server tick for addons where shouldTick() == true.
     * Runs on the server thread.
     */
    default void onTick(MinecraftServer server) {
    }
}
