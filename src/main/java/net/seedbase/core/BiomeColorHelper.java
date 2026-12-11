package net.seedbase.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Color palette and water-tint lookup covering all 68 Minecraft 26.4 biomes
 * across Overworld, Nether, and The End.
 */
public final class BiomeColorHelper {
    private static final Map<String, Integer> BIOME_COLORS = new HashMap<>();
    private static final Map<String, Integer> WATER_COLORS = new HashMap<>();

    static {
        // --- Plains, Savanna & Badlands ---
        BIOME_COLORS.put("plains", 0xFF8DB360);
        BIOME_COLORS.put("sunflower_plains", 0xFFB5DB68);
        BIOME_COLORS.put("meadow", 0xFF80C173);
        BIOME_COLORS.put("savanna", 0xFFBDB25F);
        BIOME_COLORS.put("savanna_plateau", 0xFFA79D64);
        BIOME_COLORS.put("windswept_savanna", 0xFFB4A456);
        BIOME_COLORS.put("desert", 0xFFFA9418);
        BIOME_COLORS.put("badlands", 0xFFD94515);
        BIOME_COLORS.put("wooded_badlands", 0xFFB06D32);
        BIOME_COLORS.put("eroded_badlands", 0xFFFF6D3D);
        BIOME_COLORS.put("mushroom_fields", 0xFFFF00FF);

        // --- Forests & Swamps ---
        BIOME_COLORS.put("forest", 0xFF056621);
        BIOME_COLORS.put("flower_forest", 0xFF2D8E49);
        BIOME_COLORS.put("birch_forest", 0xFF307444);
        BIOME_COLORS.put("old_growth_birch_forest", 0xFF589C6C);
        BIOME_COLORS.put("dark_forest", 0xFF29461A);
        BIOME_COLORS.put("dappled_forest", 0xFFD4762C);
        BIOME_COLORS.put("pale_garden", 0xFF7B8477);
        BIOME_COLORS.put("cherry_grove", 0xFFF7B9DC);
        BIOME_COLORS.put("taiga", 0xFF0B6659);
        BIOME_COLORS.put("old_growth_pine_taiga", 0xFF596651);
        BIOME_COLORS.put("old_growth_spruce_taiga", 0xFF6B775A);
        BIOME_COLORS.put("snowy_taiga", 0xFF31554A);
        BIOME_COLORS.put("jungle", 0xFF537B09);
        BIOME_COLORS.put("sparse_jungle", 0xFF628B17);
        BIOME_COLORS.put("bamboo_jungle", 0xFF76A614);
        BIOME_COLORS.put("swamp", 0xFF4C6843);
        BIOME_COLORS.put("mangrove_swamp", 0xFF2D6E4E);

        // --- Mountains, Hills & Peaks ---
        BIOME_COLORS.put("windswept_hills", 0xFF607B60);
        BIOME_COLORS.put("windswept_forest", 0xFF4C6D50);
        BIOME_COLORS.put("windswept_gravelly_hills", 0xFF7A837C);
        BIOME_COLORS.put("grove", 0xFF7DA39E);
        BIOME_COLORS.put("snowy_slopes", 0xFFDADADA);
        BIOME_COLORS.put("jagged_peaks", 0xFFE3E8EC);
        BIOME_COLORS.put("frozen_peaks", 0xFFB8D4EB);
        BIOME_COLORS.put("stony_peaks", 0xFF8C8C8C);

        // --- Snowy & Beaches ---
        BIOME_COLORS.put("snowy_plains", 0xFFF5F8FA);
        BIOME_COLORS.put("ice_spikes", 0xFFB4DCDC);
        BIOME_COLORS.put("beach", 0xFFFADE55);
        BIOME_COLORS.put("snowy_beach", 0xFFEAE5B8);
        BIOME_COLORS.put("stony_shore", 0xFF989A96);

        // --- Oceans & Rivers ---
        BIOME_COLORS.put("river", 0xFF2162DE);
        BIOME_COLORS.put("frozen_river", 0xFF88B2F0);
        BIOME_COLORS.put("ocean", 0xFF1745B8);
        BIOME_COLORS.put("deep_ocean", 0xFF0E2B85);
        BIOME_COLORS.put("cold_ocean", 0xFF223CB0);
        BIOME_COLORS.put("deep_cold_ocean", 0xFF15257D);
        BIOME_COLORS.put("frozen_ocean", 0xFF6182CF);
        BIOME_COLORS.put("deep_frozen_ocean", 0xFF455FAD);
        BIOME_COLORS.put("lukewarm_ocean", 0xFF0C96DF);
        BIOME_COLORS.put("deep_lukewarm_ocean", 0xFF086CB3);
        BIOME_COLORS.put("warm_ocean", 0xFF2CC8EA);

        // --- Underground & Caves ---
        BIOME_COLORS.put("dripstone_caves", 0xFF8C674B);
        BIOME_COLORS.put("lush_caves", 0xFF749A42);
        BIOME_COLORS.put("deep_dark", 0xFF111B24);
        BIOME_COLORS.put("sulfur_caves", 0xFFABA64F);
        BIOME_COLORS.put("ice_caves", 0xFF7FA8D6);

        // --- Nether ---
        BIOME_COLORS.put("nether_wastes", 0xFFBF3B3B);
        BIOME_COLORS.put("soul_sand_valley", 0xFF5C473C);
        BIOME_COLORS.put("crimson_forest", 0xFFDD0808);
        BIOME_COLORS.put("warped_forest", 0xFF1E9084);
        BIOME_COLORS.put("basalt_deltas", 0xFF55505C);

        // --- End & Void ---
        BIOME_COLORS.put("the_end", 0xFF9A9A68);
        BIOME_COLORS.put("end_highlands", 0xFFD9DF9E);
        BIOME_COLORS.put("end_midlands", 0xFFBEC384);
        BIOME_COLORS.put("small_end_islands", 0xFF8A8E5F);
        BIOME_COLORS.put("end_barrens", 0xFF737650);
        BIOME_COLORS.put("the_void", 0xFF101016);

        // --- Vanilla MC 26.4 biome water tints ---
        WATER_COLORS.put("warm_ocean", 0xFF28C6E8);
        WATER_COLORS.put("lukewarm_ocean", 0xFF1B86E5);
        WATER_COLORS.put("deep_lukewarm_ocean", 0xFF1566C4);
        WATER_COLORS.put("cold_ocean", 0xFF2342BC);
        WATER_COLORS.put("deep_cold_ocean", 0xFF172D94);
        WATER_COLORS.put("frozen_ocean", 0xFF426CC8);
        WATER_COLORS.put("deep_frozen_ocean", 0xFF3354AC);
        WATER_COLORS.put("frozen_river", 0xFF5C8CE0);
        WATER_COLORS.put("swamp", 0xFF4B6652);
        WATER_COLORS.put("mangrove_swamp", 0xFF2E6A5C);
        WATER_COLORS.put("dappled_forest", 0xFF375154);
        WATER_COLORS.put("pale_garden", 0xFF5D6F85);
        WATER_COLORS.put("cherry_grove", 0xFF3E9BE3);
        WATER_COLORS.put("meadow", 0xFF154EC8);
        WATER_COLORS.put("snowy_beach", 0xFF2749BC);
        WATER_COLORS.put("snowy_taiga", 0xFF2649BD);
        WATER_COLORS.put("sulfur_caves", 0xFF34BF89);
        WATER_COLORS.put("ice_caves", 0xFF14559B);
    }

    private BiomeColorHelper() {}

    public static int getColorForBiome(String biomeIdentifier) {
        if (biomeIdentifier == null) return 0xFF555555;
        String cleanId = stripNamespace(biomeIdentifier);
        return BIOME_COLORS.getOrDefault(cleanId, 0xFF586470);
    }

    public static int getWaterColorForBiome(String biomeIdentifier) {
        if (biomeIdentifier == null) return 0xFF1E5CD6;
        String cleanId = stripNamespace(biomeIdentifier);
        Integer custom = WATER_COLORS.get(cleanId);
        if (custom != null) return custom;
        if (cleanId.contains("deep_") && cleanId.contains("ocean")) return 0xFF0E2B85;
        if (cleanId.contains("ocean")) return 0xFF1745B8;
        return 0xFF2162DE;
    }

    public static boolean isWaterBiome(String cleanId) {
        return cleanId != null && (cleanId.contains("ocean") || cleanId.contains("river"));
    }

    public static boolean hasExplicitColor(String biomeIdentifier) {
        return biomeIdentifier != null && BIOME_COLORS.containsKey(stripNamespace(biomeIdentifier));
    }

    public static Set<String> getDefinedBiomeIds() {
        return Collections.unmodifiableSet(BIOME_COLORS.keySet());
    }

    private static String stripNamespace(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }
}
