package me.apifiny.kansmpapi.mixin;

import me.apifiny.kansmpapi.addon.bloodlines.BloodlineState;
import me.apifiny.kansmpapi.addon.bloodlines.BloodlineType;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.AnvilScreenHandler;
import net.minecraft.screen.ScreenHandlerContext;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

@Mixin(AnvilScreenHandler.class)
public abstract class AnvilHumanMaxEnchantMixin {

    // Captured safely from constructor args (no @Shadow)
    @Unique private PlayerEntity kansmp$player;

    // Reflection caches (fast after first resolve)
    @Unique private static boolean kansmp$enchResolved = false;
    @Unique private static Method kansmp$getEnchants = null;
    @Unique private static Method kansmp$setEnchants = null;

    @Inject(
            method = "<init>(ILnet/minecraft/entity/player/PlayerInventory;Lnet/minecraft/screen/ScreenHandlerContext;)V",
            at = @At("TAIL")
    )
    private void kansmp$capturePlayer(int syncId, PlayerInventory inv, ScreenHandlerContext ctx, CallbackInfo ci) {
        if (inv != null) {
            this.kansmp$player = inv.player;
        }
    }

    @Inject(method = "updateResult", at = @At("TAIL"))
    private void kansmp$humanMaxEnchantPlusOne(CallbackInfo ci) {
        // Must be server player
        if (!(this.kansmp$player instanceof ServerPlayerEntity sp)) return;

        // Must be HUMAN
        ServerWorld sw = (ServerWorld) sp.getEntityWorld();
        MinecraftServer server = sw.getServer();
        BloodlineType type = BloodlineState.get(server).get(sp.getUuid());
        if (type != BloodlineType.HUMAN) return;

        // Output slot in anvil is index 2
        Slot out = ((AnvilScreenHandler)(Object)this).getSlot(2);
        if (out == null) return;

        ItemStack result = out.getStack();
        if (result == null || result.isEmpty()) return;

        // Read enchantments
        Map<?, ?> ench = kansmp$getEnchantments(result);
        if (ench == null || ench.isEmpty()) return;

        // Adjust: level==max -> max+1, cap at max+1
        boolean changed = false;
        Map<Object, Object> updated = new HashMap<>();

        for (Map.Entry<?, ?> e : ench.entrySet()) {
            Object key = e.getKey();
            Object val = e.getValue();

            int lvl = (val instanceof Integer i) ? i : -1;
            if (lvl < 0) {
                updated.put(key, val);
                continue;
            }

            Enchantment enchant = kansmp$extractEnchantment(key);
            if (enchant == null) {
                // Unknown key type; keep as-is
                updated.put(key, val);
                continue;
            }

            int max = enchant.getMaxLevel();
            int cap = max + 1;

            int newLvl = lvl;

            if (lvl == max) newLvl = cap;
            if (newLvl > cap) newLvl = cap;

            if (newLvl != lvl) {
                changed = true;
                updated.put(key, newLvl);
            } else {
                updated.put(key, lvl);
            }
        }

        if (!changed) return;

        // Write back
        kansmp$setEnchantments(result, updated);

        // Ensure slot sees the modified stack (safe)
        out.setStack(result);
    }

    // ----------------------------
    // Enchantment access (reflection)
    // ----------------------------

    @Unique
    @SuppressWarnings("unchecked")
    private static Map<?, ?> kansmp$getEnchantments(ItemStack stack) {
        try {
            kansmp$resolveEnchantMethods();
            if (kansmp$getEnchants == null) return null;
            Object out = kansmp$getEnchants.invoke(null, stack);
            if (out instanceof Map<?, ?> m) return m;
        } catch (Throwable ignored) {}
        return null;
    }

    @Unique
    @SuppressWarnings("unchecked")
    private static void kansmp$setEnchantments(ItemStack stack, Map<Object, Object> map) {
        try {
            kansmp$resolveEnchantMethods();
            if (kansmp$setEnchants == null) return;

            Class<?>[] p = kansmp$setEnchants.getParameterTypes();
            if (p.length == 2) {
                // Either (ItemStack, Map) or (Map, ItemStack)
                if (ItemStack.class.isAssignableFrom(p[0])) {
                    kansmp$setEnchants.invoke(null, stack, map);
                } else {
                    kansmp$setEnchants.invoke(null, map, stack);
                }
            }
        } catch (Throwable ignored) {}
    }

    @Unique
    private static void kansmp$resolveEnchantMethods() {
        if (kansmp$enchResolved) return;
        kansmp$enchResolved = true;

        try {
            // Find getEnchantments(ItemStack) -> Map
            for (Method m : EnchantmentHelper.class.getMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                if (m.getParameterCount() != 1) continue;
                if (m.getParameterTypes()[0] != ItemStack.class) continue;
                if (!Map.class.isAssignableFrom(m.getReturnType())) continue;

                // Prefer obvious name if present
                if (m.getName().toLowerCase().contains("getenchant")) {
                    kansmp$getEnchants = m;
                    break;
                }
                if (kansmp$getEnchants == null) kansmp$getEnchants = m;
            }

            // Find setEnchantments(?, ?) void
            for (Method m : EnchantmentHelper.class.getMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                if (m.getReturnType() != void.class) continue;
                if (m.getParameterCount() != 2) continue;

                Class<?> a = m.getParameterTypes()[0];
                Class<?> b = m.getParameterTypes()[1];

                boolean ok =
                        (a == ItemStack.class && Map.class.isAssignableFrom(b)) ||
                        (b == ItemStack.class && Map.class.isAssignableFrom(a));

                if (!ok) continue;

                if (m.getName().toLowerCase().contains("setenchant")) {
                    kansmp$setEnchants = m;
                    break;
                }
                if (kansmp$setEnchants == null) kansmp$setEnchants = m;
            }
        } catch (Throwable ignored) {}
    }

    // Extract Enchantment from map key which might be:
    // - Enchantment
    // - RegistryEntry<Enchantment> (has value())
    @Unique
    private static Enchantment kansmp$extractEnchantment(Object key) {
        if (key instanceof Enchantment e) return e;

        try {
            // Try RegistryEntry.value()
            Method value = key.getClass().getMethod("value");
            Object out = value.invoke(key);
            if (out instanceof Enchantment e2) return e2;
        } catch (Throwable ignored) {}

        return null;
    }
}
