package net.seedbase.core;

import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.StructureSet;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Exact vanilla 26.4 Village locator delegating Jigsaw town-center selection to
 * {@link JigsawStructureLocator}, assigning biome-specific names and Villager entity-head icons.
 */
public final class VillageLocator {
    private record VillageVariant(
            String structurePath,
            String displayName,
            String keyword,
            String poolPath,
            Identifier icon,
            String... allowedBiomes
    ) {
        boolean allowsBiome(String biome) {
            for (String allowed : allowedBiomes) {
                if (allowed.equals(biome)) return true;
            }
            return false;
        }
    }

    private static final VillageVariant PLAINS = new VillageVariant("village_plains", "Plains Village", "plains", "village/plains/town_centers", iconId("village-plains-icon.png"), "plains", "meadow");
    private static final VillageVariant DESERT = new VillageVariant("village_desert", "Desert Village", "desert", "village/desert/town_centers", iconId("village-desert-icon.png"), "desert");
    private static final VillageVariant SAVANNA = new VillageVariant("village_savanna", "Savanna Village", "savanna", "village/savanna/town_centers", iconId("village-savanna-icon.png"), "savanna");
    private static final VillageVariant SNOWY = new VillageVariant("village_snowy", "Snowy Village", "snowy", "village/snowy/town_centers", iconId("village-snowy-icon.png"), "snowy_plains");
    private static final VillageVariant TAIGA = new VillageVariant("village_taiga", "Taiga Village", "taiga", "village/taiga/town_centers", iconId("village-taiga-icon.png"), "taiga");
    private static final VillageVariant SWAMP = new VillageVariant("village_swamp", "Swamp Village", "swamp", "village/swamp/town_centers", iconId("village-swamp-icon.png"), "swamp", "mangrove_swamp");
    private static final VillageVariant JUNGLE = new VillageVariant("village_jungle", "Jungle Village", "jungle", "village/jungle/town_centers", iconId("village-jungle-icon.png"), "jungle", "sparse_jungle", "bamboo_jungle");

    // Snowy precedes Plains so "snowy_plains" resolves to Snowy Village instead of Plains Village.
    private static final List<VillageVariant> VARIANTS_MATCH_ORDER = List.of(
            DESERT, SAVANNA, SNOWY, TAIGA, SWAMP, JUNGLE, PLAINS
    );

    private static final Map<String, VillageVariant> VARIANTS_BY_KEY = Map.ofEntries(
            Map.entry(PLAINS.structurePath(), PLAINS),
            Map.entry(DESERT.structurePath(), DESERT),
            Map.entry(SAVANNA.structurePath(), SAVANNA),
            Map.entry(SNOWY.structurePath(), SNOWY),
            Map.entry(TAIGA.structurePath(), TAIGA),
            Map.entry(SWAMP.structurePath(), SWAMP),
            Map.entry(JUNGLE.structurePath(), JUNGLE)
    );

    private static Identifier iconId(String fileName) {
        return Identifier.fromNamespaceAndPath("seedbase", "textures/icons/" + fileName);
    }

    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Map<VillageKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            ExactStructureHelper.createLruMap(MAX_CACHE_ENTRIES);

    private record VillageKey(long seed, int chunkX, int chunkZ) {}

    private VillageLocator() {}

    /** Name prefix of abandoned (zombie) villages, as in "Zombie Plains Village". */
    public static final String ZOMBIE_PREFIX = "Zombie ";
    public static final Identifier ZOMBIE_ICON = iconId("village-zombie-icon.png");

    static boolean isZombieStart(String startTemplate) {
        return startTemplate != null && startTemplate.contains("/zombie/");
    }

    /** True for a village name the locator gave to an abandoned (zombie) village. */
    public static boolean isZombieVillageName(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).startsWith(ZOMBIE_PREFIX.toLowerCase(Locale.ROOT));
    }

    /** The biome kinds of village the locator tells apart, in display order: keyword and name. */
    public static List<String[]> variantNames() {
        List<String[]> out = new java.util.ArrayList<>();
        for (VillageVariant v : List.of(PLAINS, DESERT, SAVANNA, SNOWY, TAIGA, SWAMP, JUNGLE)) {
            out.add(new String[]{v.keyword(), v.displayName()});
        }
        return out;
    }

    /** Icon of a village kind by keyword ("plains", ... or "zombie"). */
    public static Identifier variantIcon(String keyword) {
        if ("zombie".equals(keyword)) return ZOMBIE_ICON;
        for (VillageVariant v : VARIANTS_MATCH_ORDER) {
            if (v.keyword().equals(keyword)) return v.icon();
        }
        return StructureType.VILLAGE.getIconTexture();
    }

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            long worldSeed, StructureSet villageSet, int chunkX, int chunkZ
    ) {
        VillageKey key = new VillageKey(worldSeed, chunkX, chunkZ);
        Optional<StructureCalculator.StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureCalculator.StructureLocation> computed = JigsawStructureLocator.locateStartPiece(
                worldSeed,
                villageSet,
                chunkX,
                chunkZ,
                variant -> {
                    VillageVariant info = VARIANTS_BY_KEY.get(variant);
                    if (info == null) return null;
                    return new JigsawStructureLocator.JigsawRule(info.poolPath(), 0, true, null, info::allowsBiome);
                }
        ).map(match -> {
            VillageVariant info = VARIANTS_BY_KEY.get(match.variantKey());
            // Abandoned villages start from a zombie town centre of the same pool, picked by the same weighted roll.
            boolean zombie = isZombieStart(match.startTemplate());
            return new StructureCalculator.StructureLocation(
                    StructureType.VILLAGE,
                    match.blockX(), match.blockY(), match.blockZ(),
                    chunkX, chunkZ,
                    zombie ? ZOMBIE_PREFIX + info.displayName() : info.displayName(),
                    zombie ? ZOMBIE_ICON : info.icon()
            );
        });

        CACHE.put(key, computed);
        return computed;
    }

    /**
     * Resolves the biome-specific Villager entity-head icon for a Village name or biome label.
     * Supports Plains, Desert, Savanna, Snowy, Taiga, Swamp, and Jungle variants.
     */
    public static Identifier getIconForVillageName(String name) {
        if (name == null || name.isBlank()) {
            return StructureType.VILLAGE.getIconTexture();
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (isZombieVillageName(name)) {
            return ZOMBIE_ICON;
        }
        for (VillageVariant variant : VARIANTS_MATCH_ORDER) {
            if (lower.contains(variant.keyword()) || variant.allowsBiome(lower)) {
                return variant.icon();
            }
        }
        return StructureType.VILLAGE.getIconTexture();
    }

    /**
     * Returns the user-facing biome Village name ("Plains Village", "Desert Village", etc.).
     */
    public static String getDisplayNameForVariant(String variantOrBiome) {
        if (variantOrBiome == null) return "Village";
        String key = variantOrBiome.toLowerCase(Locale.ROOT);
        VillageVariant direct = VARIANTS_BY_KEY.get(key);
        if (direct != null) return direct.displayName();
        for (VillageVariant v : VARIANTS_MATCH_ORDER) {
            if (v.allowsBiome(key)) return v.displayName();
        }
        return "Village";
    }
}
