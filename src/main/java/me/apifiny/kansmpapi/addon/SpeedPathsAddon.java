package me.apifiny.kansmpapi.addon;

import me.apifiny.kansmpapi.KaNSMPApiMod;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.passive.AbstractHorseEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;

public final class SpeedPathsAddon implements KaNSMPAddon {

    // Reuse effect instances to avoid per-tick allocations.
    // Duration is short and constantly refreshed while on the path.
    private static final StatusEffectInstance SPEED_ON_PATH_PLAYER =
            new StatusEffectInstance(StatusEffects.SPEED, 25, 2, true, false, true);

    // Horse gets a slightly longer refresh window to reduce packet churn a bit
    private static final StatusEffectInstance SPEED_ON_PATH_HORSE =
            new StatusEffectInstance(StatusEffects.SPEED, 60, 2, true, false, true);

    @Override
    public String id() {
        return "speed_paths";
    }

    @Override
    public String name() {
        return "Speed Paths";
    }

    @Override
    public void onEnable() {
        KaNSMPApiMod.LOGGER.info("Speed Paths enabled.");
    }

    @Override
    public void onDisable() {
        KaNSMPApiMod.LOGGER.info("Speed Paths disabled.");
    }

    @Override
    public boolean shouldTick() {
        return true;
    }

    @Override
    public void onTick(MinecraftServer server) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (player.isSpectator()) continue;

            var world = player.getEntityWorld();

            // Use precise position to avoid rounding weirdness on non-full blocks like dirt_path
            BlockPos feet = BlockPos.ofFloored(player.getX(), player.getY() - 0.05, player.getZ());

            BlockState atFeet = world.getBlockState(feet);
            BlockState belowFeet = world.getBlockState(feet.down());

            boolean onPath =
                    atFeet.isOf(Blocks.DIRT_PATH) ||
                    belowFeet.isOf(Blocks.DIRT_PATH);

            if (!onPath) continue;

            // Apply/refresh constantly while on path
            player.addStatusEffect(SPEED_ON_PATH_PLAYER);

            // If riding a horse, also apply Speed III to the horse (no entity scanning)
            Entity vehicle = player.getVehicle();
            if (vehicle instanceof AbstractHorseEntity horse) {
                horse.addStatusEffect(SPEED_ON_PATH_HORSE);
            }
        }
    }
}
