package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Shared exact vanilla 26.4 Jigsaw structure start-piece evaluator.
 * Replicates weighted entry selection, template rotation, optional start_jigsaw_name anchor
 * alignment, bounding-box center calculation, dimension-padding and corner-constraint checks,
 * and 3D biome validation.
 */
final class JigsawStructureLocator {
    private static final ConcurrentHashMap<Identifier, StructureTemplate> TEMPLATES = new ConcurrentHashMap<>();
    private static final Comparator<StructureTemplate.JigsawBlockInfo> HIGHEST_SELECTION_PRIORITY_FIRST =
            Comparator.comparingInt(StructureTemplate.JigsawBlockInfo::selectionPriority).reversed();

    private JigsawStructureLocator() {}

    record JigsawRule(
            String poolPath,
            int startYMin,
            int startYMax,
            int dimensionPadding,
            boolean projectToSurface,
            Identifier startJigsawName,
            Predicate<String> validBiome
    ) {
        JigsawRule(String poolPath, int startYMin, int startYMax, boolean projectToSurface, Identifier startJigsawName, Predicate<String> validBiome) {
            this(poolPath, startYMin, startYMax, 0, projectToSurface, startJigsawName, validBiome);
        }

        JigsawRule(String poolPath, int startY, boolean projectToSurface, Identifier startJigsawName, Predicate<String> validBiome) {
            this(poolPath, startY, startY, 0, projectToSurface, startJigsawName, validBiome);
        }
    }

    record JigsawMatch(
            String variantKey,
            int blockX,
            int blockY,
            int blockZ,
            String biomeId,
            /** Path of the start piece's template, e.g. {@code village/plains/zombie/town_centers/plains_fountain_01}. */
            String startTemplate
    ) {}

    static Optional<JigsawMatch> locateStartPiece(
            long worldSeed,
            StructureSet structureSet,
            int chunkX,
            int chunkZ,
            Function<String, JigsawRule> ruleResolver
    ) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        NoiseBasedChunkGenerator generator = provider.getActiveGenerator();
        RandomState randomState = provider.getRandomState();
        var lookup = provider.getRegistryLookup();
        if (generator == null || randomState == null || lookup == null) {
            return Optional.empty();
        }

        HolderGetter<StructureTemplatePool> poolLookup;
        HolderGetter<Block> blockLookup;
        try {
            poolLookup = lookup.lookupOrThrow(Registries.TEMPLATE_POOL);
            blockLookup = lookup.lookupOrThrow(Registries.BLOCK);
        } catch (Exception e) {
            return Optional.empty();
        }

        List<StructureSet.StructureSelectionEntry> pool = new ArrayList<>(structureSet.structures());
        int totalWeight = 0;
        for (var entry : pool) {
            totalWeight += entry.weight();
        }
        if (totalWeight <= 0) return Optional.empty();

        WorldgenRandom pickRand = new WorldgenRandom(new LegacyRandomSource(0L));
        pickRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);

        LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
        Climate.Sampler climate = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        NoiseBiomeResolver biomeResolver = generator.getBiomeSource().createResolver(climate);

        while (!pool.isEmpty()) {
            int roll = pickRand.nextInt(totalWeight);
            int chosenIdx = 0;
            for (var entry : pool) {
                roll -= entry.weight();
                if (roll < 0) break;
                chosenIdx++;
            }
            var chosen = pool.remove(chosenIdx);
            totalWeight -= chosen.weight();

            String variant = chosen.structure().unwrapKey().map(k -> k.identifier().getPath()).orElse("");
            JigsawRule rule = ruleResolver.apply(variant);
            if (rule == null || rule.poolPath() == null) continue;

            Optional<JigsawMatch> match = evaluateVariant(
                    worldSeed, chunkX, chunkZ, variant, rule,
                    generator, randomState, heightAcc, biomeResolver, poolLookup, blockLookup
            );
            if (match.isPresent()) {
                return match;
            }
        }

        return Optional.empty();
    }

    static Optional<JigsawMatch> evaluateVariant(
            long worldSeed,
            int chunkX,
            int chunkZ,
            String variant,
            JigsawRule rule,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            LevelHeightAccessor heightAcc,
            NoiseBiomeResolver biomeResolver,
            HolderGetter<StructureTemplatePool> poolLookup,
            HolderGetter<Block> blockLookup
    ) {
        Optional<Holder.Reference<StructureTemplatePool>> poolHolder = poolLookup.get(
                ResourceKey.create(Registries.TEMPLATE_POOL, Identifier.withDefaultNamespace(rule.poolPath()))
        );
        if (poolHolder.isEmpty()) return Optional.empty();

        WorldgenRandom genRand = new WorldgenRandom(new LegacyRandomSource(0L));
        genRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        int sampledY = (rule.startYMax() > rule.startYMin())
                ? Mth.randomBetweenInclusive(genRand, rule.startYMin(), rule.startYMax())
                : rule.startYMin();
        Rotation rotation = Rotation.getRandom(genRand);
        StructurePoolElement element = poolHolder.get().value().getRandomTemplate(genRand);
        if (!(element instanceof SinglePoolElement single)) {
            return Optional.empty();
        }

        StructureTemplate template = loadTemplate(blockLookup, single.getTemplateLocation());
        if (template == null) return Optional.empty();

        BlockPos startPos = new BlockPos(chunkX << 4, sampledY, chunkZ << 4);
        Vec3i anchorRelOffset = Vec3i.ZERO;
        BlockPos pieceOrigin = startPos;

        if (rule.startJigsawName() != null) {
            List<StructureTemplate.JigsawBlockInfo> jigsaws = new ArrayList<>(template.getJigsaws(startPos, rotation));
            Util.shuffle(jigsaws, genRand);
            jigsaws.sort(HIGHEST_SELECTION_PRIORITY_FIRST);

            BlockPos anchorWorldPos = null;
            for (StructureTemplate.JigsawBlockInfo info : jigsaws) {
                if (rule.startJigsawName().equals(info.name())) {
                    anchorWorldPos = info.pos();
                    break;
                }
            }
            if (anchorWorldPos == null) {
                return Optional.empty();
            }
            anchorRelOffset = anchorWorldPos.subtract(startPos);
            pieceOrigin = startPos.subtract(anchorRelOffset);
        }

        BoundingBox bb = template.getBoundingBox(new StructurePlaceSettings().setRotation(rotation), pieceOrigin);
        int centerX = (bb.maxX() + bb.minX()) / 2;
        int centerZ = (bb.maxZ() + bb.minZ()) / 2;

        int targetY = rule.projectToSurface()
                ? startPos.getY() + generator.getFirstFreeHeight(centerX, centerZ, Heightmap.Types.WORLD_SURFACE_WG, heightAcc, randomState)
                : pieceOrigin.getY();

        int dy = targetY - (bb.minY() + single.getGroundLevelDelta());
        BoundingBox movedBb = bb.moved(0, dy, 0);
        if (rule.dimensionPadding() > 0) {
            int minBound = heightAcc.getMinY() + rule.dimensionPadding();
            int maxBound = heightAcc.getMaxY() - rule.dimensionPadding();
            if (movedBb.minY() < minBound || movedBb.maxY() > maxBound) {
                return Optional.empty();
            }
        }
        if (single.getCornerConstraint().isPresent() && !single.getCornerConstraint().get().test(movedBb, randomState)) {
            return Optional.empty();
        }

        int checkY = targetY + anchorRelOffset.getY();
        String biomeId = biomeResolver.getNoiseBiome(
                QuartPos.fromBlock(centerX), QuartPos.fromBlock(checkY), QuartPos.fromBlock(centerZ)
        ).unwrapKey().map(k -> k.identifier().getPath()).orElse("");

        if (rule.validBiome().test(biomeId)) {
            return Optional.of(new JigsawMatch(variant, centerX, checkY, centerZ, biomeId, single.getTemplateLocation().getPath()));
        }
        return Optional.empty();
    }

    static StructureTemplate loadTemplate(HolderGetter<Block> blockLookup, Identifier id) {
        return TEMPLATES.computeIfAbsent(id, key -> {
            String path = "data/" + key.getNamespace() + "/structure/" + key.getPath() + ".nbt";
            try (InputStream is = JigsawStructureLocator.class.getClassLoader().getResourceAsStream(path)) {
                if (is == null) return null;
                CompoundTag tag = NbtIo.readCompressed(is, NbtAccounter.unlimitedHeap());
                return StructureTemplate.load(blockLookup, tag);
            } catch (Exception e) {
                return null;
            }
        });
    }
}
