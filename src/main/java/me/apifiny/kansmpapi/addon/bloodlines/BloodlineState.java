package me.apifiny.kansmpapi.addon.bloodlines;

import com.mojang.serialization.Codec;
import net.minecraft.datafixer.DataFixTypes;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.PersistentState;
import net.minecraft.world.PersistentStateManager;
import net.minecraft.world.PersistentStateType;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * World-persistent bloodline storage (survives restarts).
 * Stored in world/data via the overworld PersistentStateManager.
 */
public class BloodlineState extends PersistentState {

    private static final String SAVE_KEY = "kansmp_bloodlines";

    /**
     * PersistentState is codec-based in 1.21.11, not writeNbt overrides.
     */
    private static final Codec<BloodlineState> CODEC =
            NbtCompound.CODEC.xmap(BloodlineState::fromNbt, BloodlineState::toNbt);

    private static final PersistentStateType<BloodlineState> STATE_TYPE =
            new PersistentStateType<>(SAVE_KEY, BloodlineState::new, CODEC, DataFixTypes.LEVEL);

    private final Map<UUID, BloodlineType> bloodlines = new HashMap<>();

    public BloodlineType get(UUID uuid) {
        return bloodlines.get(uuid);
    }

    public void set(UUID uuid, BloodlineType type) {
        if (type == null) bloodlines.remove(uuid);
        else bloodlines.put(uuid, type);
        markDirty();
    }

    public void clear(UUID uuid) {
        if (bloodlines.remove(uuid) != null) markDirty();
    }

    private NbtCompound toNbt() {
        NbtCompound nbt = new NbtCompound();
        NbtList list = new NbtList();

        for (var entry : bloodlines.entrySet()) {
            NbtCompound e = new NbtCompound();
            e.putString("uuid", entry.getKey().toString());
            e.putString("type", entry.getValue().asString());
            list.add(e);
        }

        nbt.put("entries", list);
        return nbt;
    }

    private static BloodlineState fromNbt(NbtCompound nbt) {
        BloodlineState state = new BloodlineState();
        if (nbt == null) return state;

        NbtElement entriesEl = nbt.get("entries");
        if (!(entriesEl instanceof NbtList list)) return state;

        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof NbtCompound e)) continue;

            String uuidStr = getStringCompat(e, "uuid");
            String typeStr = getStringCompat(e, "type");

            if (uuidStr.isBlank() || typeStr.isBlank()) continue;

            try {
                UUID uuid = UUID.fromString(uuidStr);
                BloodlineType type = BloodlineType.fromString(typeStr);
                if (type != null) state.bloodlines.put(uuid, type);
            } catch (IllegalArgumentException ignored) {
                // skip malformed entries
            }
        }

        return state;
    }

    /**
     * 1.21.11 NbtCompound#getString returns Optional<String> in your mappings,
     * so we handle that. If you ever switch mappings where it returns String,
     * this still won’t be painful to adjust.
     */
    private static String getStringCompat(NbtCompound nbt, String key) {
        try {
            // Your compile errors indicate Optional<String>
            Optional<String> opt = nbt.getString(key);
            return opt.orElse("");
        } catch (Throwable ignored) {
            // Fallback if mappings differ: read raw element
            NbtElement el = nbt.get(key);
            if (el instanceof NbtString s) return s.asString().orElse("");
            return "";
        }
    }

    public static BloodlineState get(MinecraftServer server) {
        var overworld = server.getWorld(World.OVERWORLD);
        if (overworld == null) return new BloodlineState();

        PersistentStateManager manager = overworld.getPersistentStateManager();
        return manager.getOrCreate(STATE_TYPE);
    }
}
