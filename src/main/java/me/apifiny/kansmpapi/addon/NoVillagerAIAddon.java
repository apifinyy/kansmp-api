package me.apifiny.kansmpapi.addon;

import me.apifiny.kansmpapi.KaNSMPApiMod;
import me.apifiny.kansmpapi.config.ConfigManager;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.village.TradeOffer;
import net.minecraft.world.World;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;

public final class NoVillagerAIAddon implements KaNSMPAddon {

    private boolean enabled = false;

    // Cached config values (avoid reading config every tick)
    private String cachedMode = "freeze";
    private String cachedMatch = "KaNSMP";

    // Villagers we are managing (tag-matched)
    private final Set<VillagerEntity> managed =
            Collections.newSetFromMap(new WeakHashMap<>());

    // Reuse effect instance to avoid per-tick allocations
    private static final StatusEffectInstance FREEZE_SLOWNESS =
            new StatusEffectInstance(StatusEffects.SLOWNESS, 25, 10, true, false, false);

    @Override
    public String id() {
        return "no_villager_ai";
    }

    @Override
    public String name() {
        return "No Villager AI";
    }

    @Override
    public void onEnable() {
        if (enabled) return;
        enabled = true;

        // Cache config once on enable
        refreshConfigCache();

        // These are global event buses; we keep them registered and gate with `enabled`
        ServerEntityEvents.ENTITY_LOAD.register(this::onEntityLoad);
        UseEntityCallback.EVENT.register(this::onUseEntity);

        KaNSMPApiMod.LOGGER.info("No Villager AI enabled.");
    }

    @Override
    public void onDisable() {
        if (!enabled) return;
        enabled = false;

        for (VillagerEntity v : managed) {
            try {
                unfreeze(v);
                ((MobEntity) v).setAiDisabled(false);
            } catch (Throwable ignored) {}
        }
        managed.clear();

        KaNSMPApiMod.LOGGER.info("No Villager AI disabled.");
    }

    @Override
    public void onReload() {
        if (!enabled) return;
        refreshConfigCache();

        // Re-evaluate currently managed villagers after config changes
        // (mode changes apply naturally on next tick)
        Iterator<VillagerEntity> it = managed.iterator();
        while (it.hasNext()) {
            VillagerEntity v = it.next();
            if (v == null || !v.isAlive()) continue;

            if (!shouldManage(v, cachedMatch)) {
                it.remove();
                try {
                    unfreeze(v);
                    ((MobEntity) v).setAiDisabled(false);
                } catch (Throwable ignored) {}
            }
        }
    }

    @Override
    public boolean shouldTick() {
        return true;
    }

    @Override
    public void onTick(MinecraftServer server) {
        if (!enabled) return;

        final String mode = cachedMode;
        final String match = cachedMatch;

        for (VillagerEntity villager : managed) {
            if (villager == null || !villager.isAlive()) continue;

            // If name no longer matches, stop managing it
            if (!shouldManage(villager, match)) {
                unmanage(villager);
                continue;
            }

            if (mode.equals("disable")) {
                // Max performance, but can break trading/restocking
                try {
                    ((MobEntity) villager).setAiDisabled(true);
                } catch (Throwable ignored) {}
                continue;
            }

            // In freeze + statue we do NOT disable AI.
            // We freeze motion/pathing to cut the expensive wandering/pathfinding.
            try {
                ((MobEntity) villager).setAiDisabled(false);
            } catch (Throwable ignored) {}

            freezeTick(villager);

            if (mode.equals("statue")) {
                applyStatueRules(villager);
            }
        }
    }

    private void refreshConfigCache() {
        String mode = normalizeMode(ConfigManager.get().villagerMode);

        String match = (ConfigManager.get().villagerNameMatch == null || ConfigManager.get().villagerNameMatch.isBlank())
                ? "KaNSMP"
                : ConfigManager.get().villagerNameMatch;

        this.cachedMode = mode;
        this.cachedMatch = match;
    }

    private void onEntityLoad(Entity entity, ServerWorld world) {
        if (!enabled) return;
        if (entity instanceof VillagerEntity villager) {
            applyRule(villager);
        }
    }

    private ActionResult onUseEntity(net.minecraft.entity.player.PlayerEntity player, World world, Hand hand, Entity entity, net.minecraft.util.hit.EntityHitResult hitResult) {
        if (!enabled) return ActionResult.PASS;
        if (world.isClient()) return ActionResult.PASS;
        if (!(entity instanceof VillagerEntity villager)) return ActionResult.PASS;

        // Re-evaluate on interaction (covers renames / sanity checks)
        applyRule(villager);
        return ActionResult.PASS;
    }

    private void applyRule(VillagerEntity villager) {
        final String match = this.cachedMatch;

        boolean manage = shouldManage(villager, match);
        boolean currentlyManaged = managed.contains(villager);

        if (manage && !currentlyManaged) {
            managed.add(villager);
            KaNSMPApiMod.LOGGER.info("Managing villager '{}' ({})",
                    safeName(villager), villager.getUuidAsString());
        } else if (!manage && currentlyManaged) {
            unmanage(villager);
        }
    }

    private void unmanage(VillagerEntity villager) {
        managed.remove(villager);
        unfreeze(villager);
        try {
            ((MobEntity) villager).setAiDisabled(false);
        } catch (Throwable ignored) {}
        KaNSMPApiMod.LOGGER.info("Stopped managing villager ({})", villager.getUuidAsString());
    }

    private boolean shouldManage(VillagerEntity villager, String match) {
        Text custom = villager.getCustomName();
        return custom != null && custom.getString().contains(match);
    }

    private String safeName(VillagerEntity villager) {
        Text custom = villager.getCustomName();
        return custom == null ? "<unnamed>" : custom.getString();
    }

    private String normalizeMode(String raw) {
        if (raw == null) return "freeze";
        String m = raw.trim().toLowerCase(Locale.ROOT);
        return switch (m) {
            case "freeze", "statue", "disable" -> m;
            default -> "freeze";
        };
    }

    // -------------------------
    // Freeze mode (movement only)
    // -------------------------

    private void freezeTick(VillagerEntity villager) {
        // Stop pathfinding (prevents walking goals from constantly recalculating)
        try {
            ((MobEntity) villager).getNavigation().stop();
        } catch (Throwable ignored) {}

        // Kill horizontal movement so they don't drift
        var vel = villager.getVelocity();
        villager.setVelocity(0.0, vel.y, 0.0);

        // Heavy slowness helps keep them "stuck" without breaking trading UI
        villager.addStatusEffect(FREEZE_SLOWNESS);
    }

    private void unfreeze(VillagerEntity villager) {
        try {
            villager.removeStatusEffect(StatusEffects.SLOWNESS);
        } catch (Throwable ignored) {}
    }

    // -------------------------
    // Statue mode (freeze + infinite-ish trades)
    // -------------------------
    // We DO NOT disable AI here (so trading still works).
    // Instead we keep trades from "locking up" by resetting uses near the cap.
    // This keeps leveling intact because the offer still reaches near-max.
    private void applyStatueRules(VillagerEntity villager) {
        var offers = villager.getOffers();
        if (offers == null || offers.isEmpty()) return;

        for (TradeOffer offer : offers) {
            try {
                int uses = offer.getUses();
                int max = offer.getMaxUses();

                // Reset only when near max so villagers can still level naturally.
                int resetThreshold = Math.max(1, max - 2);

                if (uses >= resetThreshold) {
                    resetOfferUses(offer);
                }
            } catch (Throwable ignored) {
                // If mappings change, we fail gracefully rather than crashing the server.
            }
        }
    }

    // Try modern API first, then reflection fallback.
    private void resetOfferUses(TradeOffer offer) {
        // 1) Preferred: if TradeOffer has resetUses()
        try {
            Method m = offer.getClass().getMethod("resetUses");
            m.invoke(offer);
            return;
        } catch (Throwable ignored) {}

        // 2) Last resort: set private field "uses" to 0.
        try {
            Field f = offer.getClass().getDeclaredField("uses");
            f.setAccessible(true);
            f.setInt(offer, 0);
        } catch (Throwable ignored) {}
    }
}
