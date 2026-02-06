package me.apifiny.kansmpapi.config;

import java.util.LinkedHashMap;
import java.util.Map;

public class ApiConfig {

    // ------------------------------------------------------------
    // Addons
    // ------------------------------------------------------------
    // Controls which built-in addons are enabled.
    // Keys are addon IDs (lowercase), values are true/false.
    public Map<String, Boolean> addonsEnabled = new LinkedHashMap<>();

    // ------------------------------------------------------------
    // Villager performance modes (NoVillagerAIAddon)
    // ------------------------------------------------------------
    // Villagers are managed only if their custom name contains villagerNameMatch.
    // Default: "KaNSMP"
    public String villagerNameMatch = "KaNSMP";

    // Modes:
    // - "freeze": freezes movement/pathing BUT keeps trading + restocking working.
    // - "disable": disables AI entirely (best performance) BUT can break trading/restocking.
    // - "statue": freeze + “vendor” style behavior.
    public String villagerMode = "freeze";

    // ------------------------------------------------------------
    // Farming Simulator (FarmingSimulatorAddon)
    // ------------------------------------------------------------

    // How many crops a player must fully harvest to earn the special hoe
    public int farmingCropsRequired = 500;

    // XP dropped per harvested crop (can be fractional)
    public float farmingXpPerCrop = 0.1f;

    // Chance (0.0–1.0) to roll bonus loot when tilling farmland
    public float farmingTillingLootChance = 0.05f;

    // Loot table namespace/path for tilling bonus loot
    // Example: "minecraft:gameplay/suspicious_gravel"
    public String farmingTillingLootTable = "minecraft:gameplay/suspicious_gravel";

    // ------------------------------------------------------------
    // General
    // ------------------------------------------------------------
    public boolean debugLogging = false;

    public static ApiConfig defaults() {
        ApiConfig cfg = new ApiConfig();

        // Default addon states
        cfg.addonsEnabled.put("hello", true);
        cfg.addonsEnabled.put("speed_paths", true);
        cfg.addonsEnabled.put("no_villager_ai", true);
        cfg.addonsEnabled.put("disable_dolphins_grace", true);
        cfg.addonsEnabled.put("farming_simulator", false); // opt-in

        // Villager defaults
        cfg.villagerNameMatch = "KaNSMP";
        cfg.villagerMode = "freeze";

        // Farming defaults
        cfg.farmingCropsRequired = 500;
        cfg.farmingXpPerCrop = 0.1f;
        cfg.farmingTillingLootChance = 0.05f;
        cfg.farmingTillingLootTable = "minecraft:gameplay/suspicious_gravel";

        return cfg;
    }
}
