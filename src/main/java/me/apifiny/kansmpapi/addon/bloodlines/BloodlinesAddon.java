package me.apifiny.kansmpapi.addon.bloodlines;

import me.apifiny.kansmpapi.KaNSMPApiMod;
import me.apifiny.kansmpapi.addon.KaNSMPAddon;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.block.Block;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.*;

public class BloodlinesAddon implements KaNSMPAddon {

    private static final String ID = "bloodlines";
    private static final String NAME = "Bloodlines";

    private static boolean ACTIVE = false;
    private static boolean EVENTS_REGISTERED = false;

    // We store the server reference so events never need player.getServer()
    private static MinecraftServer SERVER = null;

    // Werewolf radar: only after being hit
    private static final Map<UUID, Integer> WEREWOLF_RADAR_TICKS = new HashMap<>();
    private static final int WEREWOLF_RADAR_TOTAL_TICKS = 20 * 20;   // 20 seconds after being hit
    private static final int WEREWOLF_RADAR_PULSE_EVERY = 40;        // every 2s
    private static final int WEREWOLF_RADAR_PULSE_DURATION = 25;     // 1.25s glowing
    private static final double WEREWOLF_RADAR_RADIUS = 75.0;

    // Lifesteal tuning
    private static final float VAMPIRE_LIFESTEAL_RATIO = 0.20f; // 20% of damage dealt (melee only)

    // Human damage tuning vs mobs
    private static final float HUMAN_DEAL_MULT = 0.75f;
    private static final float HUMAN_TAKE_MULT = 1.50f;

    // Guard to prevent infinite recursion when we cancel + reapply damage
    private static final ThreadLocal<Boolean> DAMAGE_REENTRANT = ThreadLocal.withInitial(() -> false);

    // Message cooldown to avoid spam
    private static final Map<UUID, Integer> MSG_COOLDOWN = new HashMap<>();
    private static final int MSG_COOLDOWN_TICKS = 40; // 2s

    // Advanced “components” (Humans only)
    private static final Set<Item> HUMAN_ONLY_ITEMS = Set.of(
            Items.OBSERVER,
            Items.COMPARATOR,
            Items.HOPPER,
            Items.DISPENSER,
            Items.SCULK_SENSOR,
            Items.CALIBRATED_SCULK_SENSOR,
            Items.SLIME_BLOCK,
            Items.HONEY_BLOCK
    );

    // Wooden tools list (Vampires cannot use)
    private static final Set<Item> WOODEN_TOOLS = Set.of(
            Items.WOODEN_SWORD,
            Items.WOODEN_PICKAXE,
            Items.WOODEN_AXE,
            Items.WOODEN_SHOVEL,
            Items.WOODEN_HOE
    );

    // Gold gear/tools (Werewolves cannot hold/use)
    private static final Set<Item> GOLD_GEAR = Set.of(
            Items.GOLDEN_SWORD,
            Items.GOLDEN_PICKAXE,
            Items.GOLDEN_AXE,
            Items.GOLDEN_SHOVEL,
            Items.GOLDEN_HOE,
            Items.GOLDEN_HELMET,
            Items.GOLDEN_CHESTPLATE,
            Items.GOLDEN_LEGGINGS,
            Items.GOLDEN_BOOTS
    );

    // Golden foods (Werewolves cannot hold/use/eat)
    private static final Set<Item> GOLD_FOODS = Set.of(
            Items.GOLDEN_APPLE,
            Items.ENCHANTED_GOLDEN_APPLE,
            Items.GOLDEN_CARROT,
            Items.GLISTERING_MELON_SLICE
    );

    @Override
    public String id() { return ID; }

    @Override
    public String name() { return NAME; }

    @Override
    public void onEnable() {
        ACTIVE = true;
        registerEventsOnce();
        KaNSMPApiMod.LOGGER.info("[Bloodlines] Enabled.");
    }

    @Override
    public void onDisable() {
        ACTIVE = false;
        WEREWOLF_RADAR_TICKS.clear();
        MSG_COOLDOWN.clear();
        KaNSMPApiMod.LOGGER.info("[Bloodlines] Disabled.");
    }

    @Override
    public void onServerStart(MinecraftServer server) {
        SERVER = server;
        BloodlineState.get(server); // force-load persistent state
        KaNSMPApiMod.LOGGER.info("[Bloodlines] State loaded.");
    }

    @Override
    public void onServerStop(MinecraftServer server) {
        if (SERVER == server) SERVER = null;
    }

    @Override
    public boolean shouldTick() {
        return true;
    }

    @Override
    public void onTick(MinecraftServer server) {
        if (!ACTIVE) return;

        // Cooldowns
        if (!MSG_COOLDOWN.isEmpty()) {
            Iterator<Map.Entry<UUID, Integer>> it = MSG_COOLDOWN.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                int next = e.getValue() - 1;
                if (next <= 0) it.remove();
                else e.setValue(next);
            }
        }

        // Tick down werewolf radar timers
        if (!WEREWOLF_RADAR_TICKS.isEmpty()) {
            Iterator<Map.Entry<UUID, Integer>> it = WEREWOLF_RADAR_TICKS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                int next = e.getValue() - 1;
                if (next <= 0) it.remove();
                else e.setValue(next);
            }
        }

        var state = BloodlineState.get(server);

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            BloodlineType type = state.get(player.getUuid());
            if (type == null) continue;

            World w = player.getEntityWorld();
            boolean isNight = isNight(w);
            boolean isDay = !isNight;

            // Inventory enforcement that needs to be “always true”
            if (type != BloodlineType.HUMAN) {
                enforceNoNetheriteTemplate(player);
                enforceNoHumanOnlyItems(player); // NOW inventory-wide, template-style
            }

            if (type == BloodlineType.WEREWOLF) {
                enforceWerewolfGoldHandsOnly(player);
            }

            applyBloodlineEffects(player, type, isDay, isNight);

            // Werewolf radar pulse
            if (type == BloodlineType.WEREWOLF && isNight) {
                Integer ticksLeft = WEREWOLF_RADAR_TICKS.get(player.getUuid());
                if (ticksLeft != null && ticksLeft > 0) {
                    if ((ticksLeft % WEREWOLF_RADAR_PULSE_EVERY) == 0) {
                        pulseWerewolfRadar(player);
                    }
                }
            }
        }
    }

    // ----------------------------
    // Time helpers
    // ----------------------------

    private static boolean isNight(World world) {
        // timeOfDay cycles 0..23999; night is roughly 13000..23000
        long t = world.getTimeOfDay() % 24000L;
        return t >= 13000L && t <= 23000L;
    }

    // ----------------------------
    // Effects
    // ----------------------------

    private static void applyBloodlineEffects(ServerPlayerEntity player, BloodlineType type, boolean isDay, boolean isNight) {
        final int dur = 220;

        switch (type) {
            case VAMPIRE -> {
                if (isNight) {
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.SPEED, dur, 0, true, false, true));
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.STRENGTH, dur, 0, true, false, true));
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.NIGHT_VISION, dur, 0, true, false, true));
                }
                if (isDay) {
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.WEAKNESS, dur, 0, true, false, true));
                }
                int hungerAmp = isDay ? 1 : 0;
                player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.HUNGER, dur, hungerAmp, true, false, true));
            }
            case WEREWOLF -> {
                if (isNight) {
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.RESISTANCE, dur, 0, true, false, true));
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.STRENGTH, dur, 0, true, false, true));
                }
                if (isDay) {
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.SLOWNESS, dur, 0, true, false, true));
                }
                int hungerAmp = isDay ? 1 : 0;
                player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.HUNGER, dur, hungerAmp, true, false, true));
            }
            case HUMAN -> {
                if (isNight) {
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.WEAKNESS, dur, 0, true, false, true));
                    player.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.SLOWNESS, dur, 0, true, false, true));
                }
            }
        }
    }

    private static void pulseWerewolfRadar(ServerPlayerEntity werewolf) {
        World w = werewolf.getEntityWorld();
        if (!(w instanceof ServerWorld world)) return;

        Vec3d p = new Vec3d(werewolf.getX(), werewolf.getY(), werewolf.getZ());

        Box box = new Box(
                p.x - WEREWOLF_RADAR_RADIUS, p.y - WEREWOLF_RADAR_RADIUS, p.z - WEREWOLF_RADAR_RADIUS,
                p.x + WEREWOLF_RADAR_RADIUS, p.y + WEREWOLF_RADAR_RADIUS, p.z + WEREWOLF_RADAR_RADIUS
        );

        List<LivingEntity> nearby = world.getEntitiesByClass(LivingEntity.class, box, e -> e.isAlive() && e != werewolf);

        for (LivingEntity e : nearby) {
            e.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(
                    net.minecraft.entity.effect.StatusEffects.GLOWING,
                    WEREWOLF_RADAR_PULSE_DURATION,
                    0,
                    true,
                    false,
                    true
            ));
        }
    }

    // ----------------------------
    // Restrictions (tick-enforced)
    // ----------------------------

    private static void enforceNoNetheriteTemplate(ServerPlayerEntity player) {
        Item template = Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE;

        PlayerInventory inv = player.getInventory();
        boolean removedAny = false;

        for (int i = 0; i < inv.size(); i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            if (stack.getItem() != template) continue;

            int count = stack.getCount();
            inv.setStack(i, ItemStack.EMPTY);
            removedAny = true;

            dropWithPickupDelay(player, new ItemStack(template, count), 40);
        }

        if (removedAny) {
            msg(player, "You cannot pick up the Netherite Upgrade Template.");
        }
    }

    /**
     * Template-style: non-humans cannot possess these at all.
     * Removes from inventory + drops with pickup delay, message cooldown to prevent spam.
     */
    private static void enforceNoHumanOnlyItems(ServerPlayerEntity player) {
        PlayerInventory inv = player.getInventory();
        boolean removedAny = false;

        for (int i = 0; i < inv.size(); i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            if (!HUMAN_ONLY_ITEMS.contains(stack.getItem())) continue;

            inv.setStack(i, ItemStack.EMPTY);
            dropWithPickupDelay(player, stack, 40);
            removedAny = true;
        }

        if (removedAny) {
            msg(player, "Only Humans can use that component.");
        }
    }

    private static void enforceWerewolfGoldHandsOnly(ServerPlayerEntity player) {
        ItemStack main = player.getMainHandStack();
        if (!main.isEmpty() && isWerewolfBannedGold(main.getItem())) {
            stripFromHand(player, Hand.MAIN_HAND, "Werewolves cannot hold gold items.");
        }

        ItemStack off = player.getOffHandStack();
        if (!off.isEmpty() && isWerewolfBannedGold(off.getItem())) {
            stripFromHand(player, Hand.OFF_HAND, "Werewolves cannot hold gold items.");
        }
    }

    private static boolean isWerewolfBannedGold(Item item) {
        return GOLD_GEAR.contains(item) || GOLD_FOODS.contains(item);
    }

    private static void stripFromHand(ServerPlayerEntity player, Hand hand, String message) {
        ItemStack stack = (hand == Hand.MAIN_HAND) ? player.getMainHandStack() : player.getOffHandStack();
        if (stack.isEmpty()) return;

        ItemStack toMove = stack.copy();
        player.setStackInHand(hand, ItemStack.EMPTY);

        if (!player.getInventory().insertStack(toMove)) {
            dropWithPickupDelay(player, toMove, 20);
        }

        msg(player, message);
    }

    private static void dropWithPickupDelay(ServerPlayerEntity player, ItemStack stack, int pickupDelayTicks) {
        if (stack == null || stack.isEmpty()) return;

        World w = player.getEntityWorld();
        if (!(w instanceof ServerWorld world)) return;

        ItemEntity ent = new ItemEntity(world, player.getX(), player.getY(), player.getZ(), stack);
        ent.setPickupDelay(pickupDelayTicks);
        world.spawnEntity(ent);
    }

    private static void msg(ServerPlayerEntity player, String message) {
        UUID id = player.getUuid();
        if (MSG_COOLDOWN.containsKey(id)) return;
        MSG_COOLDOWN.put(id, MSG_COOLDOWN_TICKS);
        player.sendMessage(Text.literal(message), true);
    }

    // ----------------------------
    // Events
    // ----------------------------

    private static void registerEventsOnce() {
        if (EVENTS_REGISTERED) return;
        EVENTS_REGISTERED = true;

        // Vampires: cannot *use* wooden tools
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!ACTIVE) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            if (SERVER == null) return ActionResult.PASS;

            BloodlineType type = BloodlineState.get(SERVER).get(sp.getUuid());
            if (type != BloodlineType.VAMPIRE) return ActionResult.PASS;

            ItemStack held = sp.getStackInHand(hand);
            if (!held.isEmpty() && WOODEN_TOOLS.contains(held.getItem())) {
                msg(sp, "Vampires cannot use wooden tools.");
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });

        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!ACTIVE) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            if (SERVER == null) return ActionResult.PASS;

            BloodlineType type = BloodlineState.get(SERVER).get(sp.getUuid());
            if (type != BloodlineType.VAMPIRE) return ActionResult.PASS;

            ItemStack held = sp.getStackInHand(hand);
            if (!held.isEmpty() && WOODEN_TOOLS.contains(held.getItem())) {
                msg(sp, "Vampires cannot use wooden tools.");
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });

        // Vampires: cannot break logs
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!ACTIVE) return true;
            if (!(player instanceof ServerPlayerEntity sp)) return true;
            if (SERVER == null) return true;

            BloodlineType type = BloodlineState.get(SERVER).get(sp.getUuid());
            if (type != BloodlineType.VAMPIRE) return true;

            if (state.isIn(BlockTags.LOGS)) {
                msg(sp, "Vampires cannot mine logs.");
                return false;
            }
            return true;
        });

        // Human-only components: prevent use/placement attempts (still useful even with inv-strip)
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!ACTIVE) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            if (SERVER == null) return ActionResult.PASS;

            BloodlineType type = BloodlineState.get(SERVER).get(sp.getUuid());
            if (type == null || type == BloodlineType.HUMAN) return ActionResult.PASS;

            ItemStack held = sp.getStackInHand(hand);
            if (!held.isEmpty() && HUMAN_ONLY_ITEMS.contains(held.getItem())) {
                msg(sp, "Only Humans can use that component.");
                return ActionResult.FAIL;
            }

            return ActionResult.PASS;
        });

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!ACTIVE) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            if (SERVER == null) return ActionResult.PASS;

            BloodlineType type = BloodlineState.get(SERVER).get(sp.getUuid());
            if (type == null || type == BloodlineType.HUMAN) return ActionResult.PASS;

            Block block = world.getBlockState(hitResult.getBlockPos()).getBlock();
            Item asItem = block.asItem();
            if (asItem != Items.AIR && HUMAN_ONLY_ITEMS.contains(asItem)) {
                msg(sp, "Only Humans can use that component.");
                return ActionResult.FAIL;
            }

            return ActionResult.PASS;
        });

        // Human mob damage scaling + Vampire lifesteal + Werewolf knockback
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!ACTIVE) return true;
            if (Boolean.TRUE.equals(DAMAGE_REENTRANT.get())) return true;
            if (SERVER == null) return true;

            World w = entity.getEntityWorld();
            if (!(w instanceof ServerWorld sw)) return true;

            // Human takes more from mobs
            if (entity instanceof ServerPlayerEntity victimPlayer) {
                BloodlineType t = BloodlineState.get(SERVER).get(victimPlayer.getUuid());
                if (t == BloodlineType.HUMAN) {
                    if (source.getAttacker() instanceof LivingEntity attacker && !(attacker instanceof ServerPlayerEntity)) {
                        float scaled = amount * HUMAN_TAKE_MULT;
                        DAMAGE_REENTRANT.set(true);
                        try {
                            entity.damage(sw, source, scaled);
                        } finally {
                            DAMAGE_REENTRANT.set(false);
                        }
                        return false;
                    }
                }
            }

            // Human deals less to mobs
            if (source.getAttacker() instanceof ServerPlayerEntity attackerPlayer) {
                BloodlineType t = BloodlineState.get(SERVER).get(attackerPlayer.getUuid());
                if (t == BloodlineType.HUMAN) {
                    if (!(entity instanceof ServerPlayerEntity)) {
                        float scaled = amount * HUMAN_DEAL_MULT;
                        DAMAGE_REENTRANT.set(true);
                        try {
                            entity.damage(sw, source, scaled);
                        } finally {
                            DAMAGE_REENTRANT.set(false);
                        }
                        return false;
                    }
                }
            }

            return true;
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) -> {
            if (!ACTIVE) return;
            if (SERVER == null) return;
            if (damageTaken <= 0.0f || blocked) return;

            // Werewolf radar activation after being hit
            if (entity instanceof ServerPlayerEntity sp) {
                BloodlineType t = BloodlineState.get(SERVER).get(sp.getUuid());
                if (t == BloodlineType.WEREWOLF) {
                    WEREWOLF_RADAR_TICKS.put(sp.getUuid(), WEREWOLF_RADAR_TOTAL_TICKS);
                }
            }

            // Vampire lifesteal (melee only)
            if (source.getAttacker() instanceof ServerPlayerEntity attacker) {
                BloodlineType t = BloodlineState.get(SERVER).get(attacker.getUuid());
                if (t == BloodlineType.VAMPIRE) {
                    if (source.isOf(DamageTypes.PLAYER_ATTACK)) {
                        float missing = attacker.getMaxHealth() - attacker.getHealth();
                        if (missing > 0.001f) {
                            float heal = damageTaken * VAMPIRE_LIFESTEAL_RATIO;
                            if (heal > 0.0f) attacker.heal(Math.min(heal, missing));
                        }
                    }
                }
            }

            // Werewolf extra knockback (melee only) — correct direction pushes away
            if (source.getAttacker() instanceof ServerPlayerEntity attacker) {
                BloodlineType t = BloodlineState.get(SERVER).get(attacker.getUuid());
                if (t == BloodlineType.WEREWOLF && entity instanceof LivingEntity victim && victim.isAlive()) {
                    if (source.isOf(DamageTypes.PLAYER_ATTACK)) {
                        double dx = attacker.getX() - victim.getX();
                        double dz = attacker.getZ() - victim.getZ();
                        double len = Math.sqrt(dx * dx + dz * dz);
                        if (len > 0.0001) {
                            dx /= len;
                            dz /= len;
                            victim.takeKnockback(0.6, dx, dz);
                        }
                    }
                }
            }
        });

        KaNSMPApiMod.LOGGER.info("[Bloodlines] Events registered.");
    }
}
