package net.seedbase.core;

import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.StructureSet;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Exact vanilla 26.3 Ancient City locator replicating JigsawStructure city_anchor alignment
 * at Y=-27, vertical bounds checks, and exact 3D deep_dark biome validation at the center stub.
 */
public final class AncientCityLocator {
    private static final Identifier CITY_ANCHOR = Identifier.withDefaultNamespace("city_anchor");
    private static final JigsawStructureLocator.JigsawRule ANCIENT_CITY_RULE =
            new JigsawStructureLocator.JigsawRule(
                    "ancient_city/city_center",
                    -27,
                    false,
                    CITY_ANCHOR,
                    "deep_dark"::equals
            );

    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Map<CityKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            ExactStructureHelper.createLruMap(MAX_CACHE_ENTRIES);

    private record CityKey(long seed, int chunkX, int chunkZ) {}

    private AncientCityLocator() {}

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            long worldSeed, StructureSet ancientCitySet, int chunkX, int chunkZ
    ) {
        CityKey key = new CityKey(worldSeed, chunkX, chunkZ);
        Optional<StructureCalculator.StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureCalculator.StructureLocation> computed = JigsawStructureLocator.locateStartPiece(
                worldSeed,
                ancientCitySet,
                chunkX,
                chunkZ,
                variant -> "ancient_city".equals(variant) ? ANCIENT_CITY_RULE : null
        ).map(match -> new StructureCalculator.StructureLocation(
                StructureType.ANCIENT_CITY,
                match.blockX(), match.blockY(), match.blockZ(),
                chunkX, chunkZ
        ));

        CACHE.put(key, computed);
        return computed;
    }
}
