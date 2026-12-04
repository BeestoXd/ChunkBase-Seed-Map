package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.heightproviders.UniformHeight;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.3 locators for Nether Complexes (Fortress / Bastion shared StructureSet pool)
 * and Nether Fossils.
 */
final class NetherStructureLocator {
    private static final Set<String> NETHER_BIOMES = Set.of(
            "nether_wastes", "soul_sand_valley", "crimson_forest", "warped_forest", "basalt_deltas"
    );
    private static final Set<String> BASTION_BIOMES = Set.of(
            "nether_wastes", "crimson_forest", "soul_sand_valley", "warped_forest"
    );
    private static final JigsawStructureLocator.JigsawRule BASTION_RULE = new JigsawStructureLocator.JigsawRule(
            "bastion/starts", 33, false, null, BASTION_BIOMES::contains
    );
    private static final HeightProvider NETHER_FOSSIL_HEIGHT = UniformHeight.of(
            VerticalAnchor.absolute(32), VerticalAnchor.belowTop(2)
    );

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> COMPLEX_CACHE =
            ExactStructureHelper.createLruCache(512);
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> FOSSIL_CACHE =
            ExactStructureHelper.createLruCache(512);
    // NetherFortressPieces.StartPiece resets and mutates shared static PieceWeight.placeCount fields.
    private static final Object FORTRESS_GEN_LOCK = new Object();

    private NetherStructureLocator() {}

    /**
     * Resolves whether the given NETHER_COMPLEXES chunk produces a Fortress or a Bastion Remnant.
     * Both structures share one StructureSet pool; if Bastion is rolled in basalt_deltas, it fails
     * biome validation and falls back onto Fortress.
     */
    static Optional<StructureCalculator.StructureLocation> locateNetherComplex(
            long worldSeed, StructureSet complexSet, int chunkX, int chunkZ
    ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        var cached = COMPLEX_CACHE.get(key);
        if (cached != null) return cached;

        Optional<StructureCalculator.StructureLocation> computed = computeNetherComplex(worldSeed, complexSet, chunkX, chunkZ);
        COMPLEX_CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureCalculator.StructureLocation> computeNetherComplex(
            long worldSeed, StructureSet complexSet, int chunkX, int chunkZ
    ) {
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        var lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (ctx == null || lookup == null) return Optional.empty();

        HolderGetter<StructureTemplatePool> poolLookup;
        HolderGetter<Block> blockLookup;
        try {
            poolLookup = lookup.lookupOrThrow(Registries.TEMPLATE_POOL);
            blockLookup = lookup.lookupOrThrow(Registries.BLOCK);
        } catch (Exception e) {
            return Optional.empty();
        }

        List<StructureSet.StructureSelectionEntry> pool = new ArrayList<>(complexSet.structures());
        int totalWeight = 0;
        for (var e : pool) totalWeight += e.weight();
        if (totalWeight <= 0) return Optional.empty();

        WorldgenRandom pickRand = new WorldgenRandom(new LegacyRandomSource(0L));
        pickRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);

        while (!pool.isEmpty()) {
            int roll = pickRand.nextInt(totalWeight);
            int idx = 0;
            for (var e : pool) {
                roll -= e.weight();
                if (roll < 0) break;
                idx++;
            }
            var chosen = pool.remove(idx);
            totalWeight -= chosen.weight();

            String variant = chosen.structure().unwrapKey().map(k -> k.identifier().getPath()).orElse("");
            if ("fortress".equals(variant)) {
                int bx = chunkX << 4;
                int bz = chunkZ << 4;
                if (ExactStructureHelper.isValidBiomeAt(ctx, bx, 64, bz, NETHER_BIOMES::contains)) {
                    BlockPos center = computeFortressStartCenter(worldSeed, chunkX, chunkZ);
                    return Optional.of(new StructureCalculator.StructureLocation(
                            StructureType.NETHER_FORTRESS, center.getX(), center.getY(), center.getZ(), chunkX, chunkZ
                    ));
                }
            } else if ("bastion_remnant".equals(variant)) {
                Optional<JigsawStructureLocator.JigsawMatch> bastion = JigsawStructureLocator.evaluateVariant(
                        worldSeed, chunkX, chunkZ, variant, BASTION_RULE,
                        ctx.generator(), ctx.randomState(), ctx.heightAcc(), ctx.biomeResolver(),
                        poolLookup, blockLookup
                );
                if (bastion.isPresent()) {
                    var m = bastion.get();
                    return Optional.of(new StructureCalculator.StructureLocation(
                            StructureType.BASTION, m.blockX(), m.blockY(), m.blockZ(), chunkX, chunkZ
                    ));
                }
            }
        }
        return Optional.empty();
    }

    private static BlockPos computeFortressStartCenter(long worldSeed, int chunkX, int chunkZ) {
        synchronized (FORTRESS_GEN_LOCK) {
            WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
            rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
            NetherFortressPieces.StartPiece startPiece = new NetherFortressPieces.StartPiece(
                    rand, (chunkX << 4) + 2, (chunkZ << 4) + 2
            );
            StructurePiecesBuilder builder = new StructurePiecesBuilder();
            builder.addPiece(startPiece);
            startPiece.addChildren(startPiece, builder, rand);
            List<StructurePiece> pending = startPiece.pendingChildren;
            while (!pending.isEmpty()) {
                int idx = rand.nextInt(pending.size());
                StructurePiece piece = pending.remove(idx);
                piece.addChildren(startPiece, builder, rand);
            }
            builder.moveInsideHeights(rand, 48, 70);
            return startPiece.getBoundingBox().getCenter();
        }
    }

    static Optional<StructureCalculator.StructureLocation> locateNetherFossil(
            long worldSeed, int chunkX, int chunkZ
    ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        var cached = FOSSIL_CACHE.get(key);
        if (cached != null) return cached;

        Optional<StructureCalculator.StructureLocation> computed = computeNetherFossil(worldSeed, chunkX, chunkZ);
        FOSSIL_CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureCalculator.StructureLocation> computeNetherFossil(
            long worldSeed, int chunkX, int chunkZ
    ) {
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        if (ctx == null) return Optional.empty();

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);

        int x = (chunkX << 4) + rand.nextInt(16);
        int z = (chunkZ << 4) + rand.nextInt(16);
        int seaLevel = ctx.generator().getSeaLevel();
        int y = NETHER_FOSSIL_HEIGHT.sample(rand, new WorldGenerationContext(ctx.generator(), ctx.heightAcc()));

        NoiseColumn col = ctx.generator().getBaseColumn(x, z, ctx.heightAcc(), ctx.randomState());
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
        while (y > seaLevel) {
            BlockState at = col.getBlock(y);
            y--;
            BlockState below = col.getBlock(y);
            if (at.isAir() && (below.is(Blocks.SOUL_SAND) || below.isFaceSturdy(EmptyBlockGetter.INSTANCE, pos.setY(y), Direction.UP))) {
                break;
            }
        }

        if (y <= seaLevel) return Optional.empty();
        if (!ExactStructureHelper.isValidBiomeAt(ctx, x, y, z, "soul_sand_valley"::equals)) {
            return Optional.empty();
        }
        return Optional.of(new StructureCalculator.StructureLocation(
                StructureType.NETHER_FOSSIL, x, y, z, chunkX, chunkZ
        ));
    }
}
