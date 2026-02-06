package me.apifiny.kansmpapi.addon;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import me.apifiny.kansmpapi.KaNSMPApiMod;
import me.apifiny.kansmpapi.config.ConfigManager;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.CropBlock;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.item.BlockItem;
import net.minecraft.item.HoeItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class FarmingSimulatorAddon implements KaNSMPAddon {

    private boolean enabled = false;

    // Fabric event hooks are global; we must register them only once per JVM
    private static boolean HOOKS_REGISTERED = false;

    private final Map<UUID, Integer> plantedCounts = new HashMap<>();
    private final Set<UUID> rewarded = new HashSet<>();
    private final ArrayDeque<PendingPlacement> pending = new ArrayDeque<>();

    // Pending confirmation for farmland tilling (hoe use -> farmland)
    private final ArrayDeque<PendingTill> pendingTills = new ArrayDeque<>();

    // Fractional XP accumulator per player (e.g. 0.1 per crop)
    private final Map<UUID, Float> xpRemainder = new HashMap<>();

    // Simple anti-spam guard: last tick a player successfully rolled till-loot
    private final Map<UUID, Integer> lastTillLootTick = new HashMap<>();

    private int cropsRequired = 500;
    private float xpPerCrop = 0.1f;

    private float tillLootChance = 0.05f;

    // Raw config string (may contain pipes)
    // Default: suspicious gravel + archaeology suspicious sand table that includes sniffer eggs
    private String tillLootTable = "minecraft:gameplay/suspicious_gravel|minecraft:archaeology/ocean_ruin_warm";

    // Parsed options from tillLootTable
    private String[] tillLootTableOptions = new String[] {
            "minecraft:gameplay/suspicious_gravel",
            "minecraft:archaeology/ocean_ruin_warm"
    };

    private int tickCounter = 0;

    // ---- persistence (one-time hoe reward) ----
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type STRING_LIST_TYPE = new TypeToken<List<String>>() {}.getType();
    private static final Path REWARDED_FILE = FabricLoader.getInstance()
            .getConfigDir()
            .resolve("kansmp-api")
            .resolve("farming_simulator_rewarded.json");

    // ---- XP method cache (mapping-proof + performance) ----
    private Method cachedAddXpMethod = null;
    private boolean xpMethodResolved = false;

    @Override
    public String id() {
        return "farming_simulator";
    }

    @Override
    public String name() {
        return "Farming Simulator";
    }

    @Override
    public void onEnable() {
        if (enabled) return;
        enabled = true;

        refreshConfigCache();
        loadRewardedFromDisk();

        // reset XP method cache (safe for reloads / dev)
        cachedAddXpMethod = null;
        xpMethodResolved = false;

        // Register hooks only once; behavior is gated by `enabled`
        if (!HOOKS_REGISTERED) {
            HOOKS_REGISTERED = true;

            UseBlockCallback.EVENT.register(this::onUseBlock);

            // Prevent breaking immature crops while holding the hoe
            PlayerBlockBreakEvents.BEFORE.register(this::onBeforeBlockBreak);

            // Replant after breaking mature crops
            PlayerBlockBreakEvents.AFTER.register(this::onAfterBlockBreak);
        }

        KaNSMPApiMod.LOGGER.info("Farming Simulator enabled.");
    }

    @Override
    public void onDisable() {
        if (!enabled) return;
        enabled = false;

        plantedCounts.clear();
        rewarded.clear();
        pending.clear();
        pendingTills.clear();
        xpRemainder.clear();
        lastTillLootTick.clear();
        tickCounter = 0;

        // XP cache reset
        cachedAddXpMethod = null;
        xpMethodResolved = false;

        KaNSMPApiMod.LOGGER.info("Farming Simulator disabled.");
    }

    @Override
    public void onReload() {
        if (!enabled) return;
        refreshConfigCache();
        KaNSMPApiMod.LOGGER.info("Farming Simulator reloaded.");
    }

    @Override
    public boolean shouldTick() {
        return enabled;
    }

    @Override
    public void onTick(MinecraftServer server) {
        if (!enabled) return;

        tickCounter++;

        // ---- process crop placement confirmations ----
        if (!pending.isEmpty()) {
            int toProcess = Math.min(pending.size(), 200);
            while (toProcess-- > 0) {
                PendingPlacement pp = pending.pollFirst();
                if (pp == null) break;
                if (pp.expireAtTick < tickCounter) continue;

                ServerWorld world = server.getWorld(pp.worldKey);
                if (world == null) continue;

                Block current = world.getBlockState(pp.placePos).getBlock();
                if (current == pp.expectedBlock) {
                    ServerPlayerEntity player = server.getPlayerManager().getPlayer(pp.playerId);
                    if (player != null) {
                        onConfirmedPlant(player);
                    }
                }
            }
        }

        // ---- process till confirmations ----
        if (!pendingTills.isEmpty()) {
            int toProcess = Math.min(pendingTills.size(), 200);
            while (toProcess-- > 0) {
                PendingTill pt = pendingTills.pollFirst();
                if (pt == null) break;
                if (pt.expireAtTick < tickCounter) continue;

                ServerWorld world = server.getWorld(pt.worldKey);
                if (world == null) continue;

                Block current = world.getBlockState(pt.pos).getBlock();
                if (current != pt.expectedBlock) continue;

                ServerPlayerEntity player = server.getPlayerManager().getPlayer(pt.playerId);
                if (player == null) continue;

                onConfirmedTill(server, player, world, pt.pos);
            }
        }
    }

    private ActionResult onUseBlock(net.minecraft.entity.player.PlayerEntity player, World world, Hand hand, BlockHitResult hit) {
        if (!enabled) return ActionResult.PASS;
        if (world.isClient()) return ActionResult.PASS;
        if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;

        ItemStack stack = sp.getStackInHand(hand);

        // --- Crop placement tracking (seed/plant items) ---
        if (stack.getItem() instanceof BlockItem blockItem) {
            Block placedBlock = blockItem.getBlock();
            if (placedBlock instanceof CropBlock) {
                BlockPos placePos = hit.getBlockPos().offset(hit.getSide());

                pending.addLast(new PendingPlacement(
                        sp.getUuid(),
                        world.getRegistryKey(),
                        placePos.toImmutable(),
                        placedBlock,
                        tickCounter + 5
                ));

                return ActionResult.PASS;
            }
        }

        // --- Hoe tilling loot tracking ---
        if (stack.getItem() instanceof HoeItem) {
            BlockPos targetPos = hit.getBlockPos().toImmutable();
            pendingTills.addLast(new PendingTill(
                    sp.getUuid(),
                    world.getRegistryKey(),
                    targetPos,
                    Blocks.FARMLAND,
                    tickCounter + 5
            ));
        }

        return ActionResult.PASS;
    }

    private void onConfirmedTill(MinecraftServer server, ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
        if (tillLootChance <= 0.0f) return;
        if (tillLootTableOptions == null || tillLootTableOptions.length == 0) return;

        UUID id = player.getUuid();

        // Guard: don’t let one player spam-roll multiple times in the same tick
        int last = lastTillLootTick.getOrDefault(id, -999999);
        if (last == tickCounter) return;

        if (world.getRandom().nextFloat() > tillLootChance) return;

        lastTillLootTick.put(id, tickCounter);

        String chosenTable = tillLootTableOptions[0];
        if (tillLootTableOptions.length > 1) {
            int idx = world.getRandom().nextInt(tillLootTableOptions.length);
            chosenTable = tillLootTableOptions[idx];
        }

        String playerName = player.getName().getString();
        String cmd = "loot give " + playerName + " loot " + chosenTable;

        if (!tryExecuteCommand(server, cmd)) {
            if (ConfigManager.get().debugLogging) {
                KaNSMPApiMod.LOGGER.warn("Failed to execute till-loot command: {}", cmd);
            }
        }
    }

    // --- COMMAND EXECUTION (current working path) ---

    private boolean tryExecuteCommand(MinecraftServer server, String command) {
        try {
            var source = server.getCommandSource().withSilent();
            var parse = server.getCommandManager().getDispatcher().parse(command, source);
            server.getCommandManager().execute(parse, command);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // --- CROP / HOE LOGIC ---

    private boolean onBeforeBlockBreak(World world, net.minecraft.entity.player.PlayerEntity player, BlockPos pos, BlockState state, net.minecraft.block.entity.BlockEntity blockEntity) {
        if (!enabled) return true;
        if (!(world instanceof ServerWorld)) return true;
        if (!(player instanceof ServerPlayerEntity sp)) return true;

        if (sp.isCreative()) return true;
        if (!isHoldingFarmingHoe(sp)) return true;

        Block block = state.getBlock();
        if (!(block instanceof CropBlock crop)) return true;

        try {
            int age = crop.getAge(state);
            int max = crop.getMaxAge();
            if (age < max) return false;
        } catch (Throwable ignored) {
            return true;
        }

        return true;
    }

    private void onAfterBlockBreak(World world, net.minecraft.entity.player.PlayerEntity player, BlockPos pos, BlockState state, net.minecraft.block.entity.BlockEntity blockEntity) {
        if (!enabled) return;
        if (!(world instanceof ServerWorld serverWorld)) return;
        if (!(player instanceof ServerPlayerEntity sp)) return;

        if (!isHoldingFarmingHoe(sp)) return;

        Block block = state.getBlock();
        if (!(block instanceof CropBlock crop)) return;

        try {
            int age = crop.getAge(state);
            int max = crop.getMaxAge();
            if (age < max) return;
        } catch (Throwable ignored) {
            return;
        }

        try {
            BlockState now = serverWorld.getBlockState(pos);
            if (!now.isAir()) return;
            serverWorld.setBlockState(pos, crop.getDefaultState(), Block.NOTIFY_LISTENERS);
        } catch (Throwable ignored) {}
    }

    private boolean isHoldingFarmingHoe(ServerPlayerEntity player) {
        ItemStack main = player.getMainHandStack();
        if (isFarmingHoe(main)) return true;

        ItemStack off = player.getOffHandStack();
        return isFarmingHoe(off);
    }

    private boolean isFarmingHoe(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.getItem() != Items.DIAMOND_HOE) return false;

        try {
            Object comp = stack.get(DataComponentTypes.CUSTOM_DATA);
            if (!(comp instanceof NbtComponent nbtComp)) return false;

            NbtCompound tag = tryGetNbtFromComponent(nbtComp);
            if (tag == null) return false;

            return getBooleanCompat(tag, "KaNSMP_FARMING_HOE");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private NbtCompound tryGetNbtFromComponent(NbtComponent comp) {
        try {
            Method m = comp.getClass().getMethod("copyNbt");
            Object out = m.invoke(comp);
            if (out instanceof NbtCompound n) return n;
        } catch (Throwable ignored) {}

        try {
            Method m = comp.getClass().getMethod("getNbt");
            Object out = m.invoke(comp);
            if (out instanceof NbtCompound n) return n;
        } catch (Throwable ignored) {}

        return null;
    }

    private boolean getBooleanCompat(NbtCompound tag, String key) {
        try {
            Method m = tag.getClass().getMethod("getBoolean", String.class);
            Object out = m.invoke(tag, key);

            if (out instanceof Boolean b) return b;

            if (out instanceof Optional<?> opt) {
                Object v = opt.orElse(null);
                return v instanceof Boolean b2 && b2;
            }
        } catch (Throwable ignored) {}

        return false;
    }

    private void onConfirmedPlant(ServerPlayerEntity player) {
        UUID id = player.getUuid();
        int next = plantedCounts.getOrDefault(id, 0) + 1;
        plantedCounts.put(id, next);

        awardXpForCrop(player);

        if (!rewarded.contains(id) && next >= cropsRequired) {
            rewarded.add(id);
            saveRewardedToDisk(); // save immediately so restarts/crashes won't duplicate
            giveRewardHoe(player);
            player.sendMessage(Text.literal("§dYou have mastered the land.").formatted(Formatting.LIGHT_PURPLE), false);
            KaNSMPApiMod.LOGGER.info("Gave Farmer's Hoe to {} after {} plantings.", player.getName().getString(), next);
        }
    }

    private void awardXpForCrop(ServerPlayerEntity player) {
        if (xpPerCrop <= 0.0f) return;

        UUID id = player.getUuid();
        float carry = xpRemainder.getOrDefault(id, 0.0f);
        float total = carry + xpPerCrop;

        int whole = (int) total;
        float rem = total - whole;

        if (whole <= 0) {
            xpRemainder.put(id, rem);
            return;
        }

        xpRemainder.put(id, rem);

        tryAddXpPointsReflectCached(player, whole);
    }

    private boolean tryAddXpPointsReflectCached(ServerPlayerEntity player, int points) {
        try {
            if (!xpMethodResolved) {
                xpMethodResolved = true;
                cachedAddXpMethod = resolveAddXpMethod(player.getClass());
                if (ConfigManager.get().debugLogging) {
                    if (cachedAddXpMethod != null) {
                        KaNSMPApiMod.LOGGER.info("Resolved XP method for farming: {}.{}(int)",
                                cachedAddXpMethod.getDeclaringClass().getSimpleName(),
                                cachedAddXpMethod.getName());
                    } else {
                        KaNSMPApiMod.LOGGER.warn("Could not resolve any XP-award method on ServerPlayerEntity; farming XP will be skipped.");
                    }
                }
            }

            if (cachedAddXpMethod == null) return false;
            cachedAddXpMethod.invoke(player, points);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Method resolveAddXpMethod(Class<?> cls) {
        try {
            Method[] methods = cls.getMethods();

            // 1) Prefer known names (stable across a lot of mappings)
            List<String> preferred = List.of("addExperience", "addExperiencePoints", "addExperiencePointsToPlayer");
            for (String name : preferred) {
                for (Method m : methods) {
                    if (!m.getName().equals(name)) continue;
                    if (m.getParameterCount() != 1) continue;
                    Class<?> p0 = m.getParameterTypes()[0];
                    if (p0 != int.class && p0 != Integer.class) continue;
                    if (m.getReturnType() != void.class) continue;
                    return m;
                }
            }

            // 2) Fallback: any "Experience" method that takes one int and returns void
            for (Method m : methods) {
                if (m.getParameterCount() != 1) continue;
                Class<?> p0 = m.getParameterTypes()[0];
                if (p0 != int.class && p0 != Integer.class) continue;
                if (m.getReturnType() != void.class) continue;

                String n = m.getName();
                if (!n.contains("Experience")) continue;

                return m;
            }
        } catch (Throwable ignored) {}

        return null;
    }

    private void giveRewardHoe(ServerPlayerEntity player) {
        ItemStack hoe = new ItemStack(Items.DIAMOND_HOE);

        hoe.set(
                DataComponentTypes.CUSTOM_NAME,
                Text.literal("✦ KaNSMP Farmer’s Hoe ✦")
                        .formatted(Formatting.LIGHT_PURPLE, Formatting.BOLD)
        );

        hoe.set(
                DataComponentTypes.LORE,
                new LoreComponent(List.of(
                        Text.literal("A tool forged through patience and soil.").formatted(Formatting.GRAY),
                        Text.literal("Rewards those who cultivate the land.").formatted(Formatting.DARK_PURPLE),
                        Text.literal(" "),
                        Text.literal("It hungers for harvests.").formatted(Formatting.DARK_GRAY)
                ))
        );

        trySetUnbreakable(hoe);

        NbtCompound tag = new NbtCompound();
        tryPutBooleanCompat(tag, "KaNSMP_FARMING_HOE", true);
        hoe.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(tag));

        boolean inserted = player.getInventory().insertStack(hoe);
        if (!inserted) player.dropItem(hoe, false);
    }

    private void trySetUnbreakable(ItemStack stack) {
        try {
            Field f = DataComponentTypes.class.getField("UNBREAKABLE");
            Object unbreakableType = f.get(null);
            if (unbreakableType == null) return;

            Object unbreakableComponent = null;

            try {
                Class<?> cls = Class.forName("net.minecraft.component.type.UnbreakableComponent");
                for (Constructor<?> c : cls.getConstructors()) {
                    Class<?>[] p = c.getParameterTypes();
                    if (p.length == 1 && p[0] == boolean.class) {
                        unbreakableComponent = c.newInstance(false);
                        break;
                    }
                    if (p.length == 2 && p[0] == boolean.class && p[1] == boolean.class) {
                        unbreakableComponent = c.newInstance(true, false);
                        break;
                    }
                }
            } catch (Throwable ignored) {}

            if (unbreakableComponent == null) return;

            for (Method m : stack.getClass().getMethods()) {
                if (!m.getName().equals("set")) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2) continue;
                if (p[0].isInstance(unbreakableType)) {
                    m.invoke(stack, unbreakableType, unbreakableComponent);
                    return;
                }
            }
        } catch (Throwable ignored) {}
    }

    private void tryPutBooleanCompat(NbtCompound tag, String key, boolean value) {
        try {
            Method m = tag.getClass().getMethod("putBoolean", String.class, boolean.class);
            m.invoke(tag, key, value);
        } catch (Throwable ignored) {}
    }

    private void refreshConfigCache() {
        this.cropsRequired = Math.max(1, ConfigManager.get().farmingCropsRequired);
        this.xpPerCrop = Math.max(0.0f, ConfigManager.get().farmingXpPerCrop);

        this.tillLootChance = Math.max(0.0f, Math.min(1.0f, ConfigManager.get().farmingTillingLootChance));
        this.tillLootTable = ConfigManager.get().farmingTillingLootTable;
        if (this.tillLootTable != null) this.tillLootTable = this.tillLootTable.trim();

        // If config is empty/unset, use our safer default combo
        if (this.tillLootTable == null || this.tillLootTable.isBlank()) {
            this.tillLootTable = "minecraft:gameplay/suspicious_gravel|minecraft:archaeology/ocean_ruin_warm";
        }

        this.tillLootTableOptions = parseLootTableOptions(this.tillLootTable);
    }

    private String[] parseLootTableOptions(String raw) {
        if (raw == null) return new String[0];
        String s = raw.trim();
        if (s.isEmpty()) return new String[0];
        if (!s.contains("|")) return new String[] { s };

        String[] parts = s.split("\\|");
        ArrayList<String> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            if (p == null) continue;
            String t = p.trim();
            if (t.isEmpty()) continue;
            out.add(t);
        }
        return out.toArray(new String[0]);
    }

    // ---- persistence helpers ----

    private void loadRewardedFromDisk() {
        try {
            Files.createDirectories(REWARDED_FILE.getParent());

            if (!Files.exists(REWARDED_FILE)) {
                // No file yet; fine.
                return;
            }

            try (Reader r = Files.newBufferedReader(REWARDED_FILE, StandardCharsets.UTF_8)) {
                List<String> list = GSON.fromJson(r, STRING_LIST_TYPE);
                if (list == null) return;

                rewarded.clear();
                for (String s : list) {
                    if (s == null) continue;
                    String t = s.trim();
                    if (t.isEmpty()) continue;

                    try {
                        rewarded.add(UUID.fromString(t));
                    } catch (Throwable ignored) {}
                }
            }

            if (ConfigManager.get().debugLogging) {
                KaNSMPApiMod.LOGGER.info("Loaded {} rewarded UUID(s) from {}", rewarded.size(), REWARDED_FILE.getFileName().toString());
            }

        } catch (Throwable t) {
            KaNSMPApiMod.LOGGER.warn("Failed to load farming rewarded list (continuing): {}", REWARDED_FILE.toString());
        }
    }

    private void saveRewardedToDisk() {
        try {
            Files.createDirectories(REWARDED_FILE.getParent());

            ArrayList<String> out = new ArrayList<>(rewarded.size());
            for (UUID id : rewarded) {
                if (id != null) out.add(id.toString());
            }
            out.sort(String::compareTo);

            try (Writer w = Files.newBufferedWriter(REWARDED_FILE, StandardCharsets.UTF_8)) {
                GSON.toJson(out, w);
            }

        } catch (Throwable t) {
            KaNSMPApiMod.LOGGER.warn("Failed to save farming rewarded list (continuing): {}", REWARDED_FILE.toString());
        }
    }

    private record PendingPlacement(
            UUID playerId,
            RegistryKey<World> worldKey,
            BlockPos placePos,
            Block expectedBlock,
            int expireAtTick
    ) {}

    private record PendingTill(
            UUID playerId,
            RegistryKey<World> worldKey,
            BlockPos pos,
            Block expectedBlock,
            int expireAtTick
    ) {}
}
