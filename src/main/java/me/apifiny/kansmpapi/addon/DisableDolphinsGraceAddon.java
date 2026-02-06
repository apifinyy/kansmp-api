package me.apifiny.kansmpapi.addon;

import me.apifiny.kansmpapi.KaNSMPApiMod;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

public final class DisableDolphinsGraceAddon implements KaNSMPAddon {

    private boolean enabled = false;

    @Override
    public String id() {
        return "disable_dolphins_grace";
    }

    @Override
    public String name() {
        return "Disable Dolphin's Grace";
    }

    @Override
    public void onEnable() {
        if (enabled) return;
        enabled = true;

        ServerTickEvents.START_SERVER_TICK.register(this::onServerTick);

        KaNSMPApiMod.LOGGER.info("Disable Dolphin's Grace enabled.");
    }

    @Override
    public void onDisable() {
        if (!enabled) return;
        enabled = false;

        KaNSMPApiMod.LOGGER.info("Disable Dolphin's Grace disabled.");
    }

    private void onServerTick(MinecraftServer server) {
        if (!enabled) return;

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            StatusEffectInstance eff = player.getStatusEffect(StatusEffects.DOLPHINS_GRACE);
            if (eff != null) {
                player.removeStatusEffect(StatusEffects.DOLPHINS_GRACE);
            }
        }
    }
}
