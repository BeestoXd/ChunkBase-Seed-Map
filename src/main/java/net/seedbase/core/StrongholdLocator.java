package net.seedbase.core;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Exact vanilla 26.4 Stronghold Portal-Room locator.
 * Replicates ConcentricRingsStructurePlacement generation (including 112-block search in
 * #minecraft:stronghold_biased_to biomes), simulates StrongholdPieces layout, and targets
 * the exact center block of the 3x3 End Portal frame inside the Portal Room.
 */
public final class StrongholdLocator {
    private static final int DISTANCE = 32;
    private static final int INITIAL_SPREAD = 3;
    private static final int TOTAL_COUNT = 128;

    private static final int PORTAL_LOCAL_X = 5;
    private static final int PORTAL_LOCAL_Y = 3;
    private static final int PORTAL_LOCAL_Z = 10;
    private static final int MAX_PORTAL_CACHE = 1024;
    private static final int MAX_RING_CACHE = 4;

    // #minecraft:stronghold_biased_to from Minecraft 26.4
    private static final Set<String> STRONGHOLD_BIASED_TO = Set.of(
            "plains", "sunflower_plains", "snowy_plains", "ice_spikes", "desert",
            "forest", "flower_forest", "birch_forest", "dark_forest", "pale_garden",
            "old_growth_birch_forest", "old_growth_pine_taiga", "old_growth_spruce_taiga",
            "taiga", "snowy_taiga", "savanna", "savanna_plateau", "windswept_hills",
            "windswept_gravelly_hills", "windswept_forest", "windswept_savanna",
            "jungle", "sparse_jungle", "bamboo_jungle", "badlands", "eroded_badlands",
            "wooded_badlands", "meadow", "cherry_grove", "grove", "snowy_slopes",
            "frozen_peaks", "jagged_peaks", "stony_peaks", "mushroom_fields",
            "dripstone_caves", "lush_caves", "sulfur_caves", "ice_caves"
    );

    private static final Predicate<Holder<Biome>> BIASED_PREDICATE =
            holder -> holder.unwrapKey()
                    .map(k -> STRONGHOLD_BIASED_TO.contains(k.identifier().getPath()))
                    .orElse(false);

    // StrongholdPieces uses mutable static piece-weight lists during tree expansion.
    static final Object PIECE_GEN_LOCK = new Object();

    private record RingSeedTask(int idealChunkX, int idealChunkZ, RandomSource forkedRand) {}
    private record PortalKey(long seed, int chunkX, int chunkZ) {}

    private static final Map<Long, List<ChunkPos>> RING_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, List<ChunkPos>> eldest) {
                    return size() > MAX_RING_CACHE;
                }
            });

    private static final Map<PortalKey, StructureCalculator.StructureLocation> PORTAL_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<PortalKey, StructureCalculator.StructureLocation> eldest) {
                    return size() > MAX_PORTAL_CACHE;
                }
            });

    private StrongholdLocator() {}

    public static List<StructureCalculator.StructureLocation> findPortalRoomsInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        List<ChunkPos> ringChunks = getRingChunks(worldSeed);
        if (ringChunks.isEmpty()) {
            return Collections.emptyList();
        }

        List<StructureCalculator.StructureLocation> results = new ArrayList<>();
        for (ChunkPos startChunk : ringChunks) {
            if (startChunk.x() < minChunkX - 10 || startChunk.x() > maxChunkX + 10
                    || startChunk.z() < minChunkZ - 10 || startChunk.z() > maxChunkZ + 10) {
                continue;
            }
            StructureCalculator.StructureLocation portal = getOrComputePortalRoom(worldSeed, startChunk);
            if (portal != null
                    && portal.chunkX() >= minChunkX && portal.chunkX() <= maxChunkX
                    && portal.chunkZ() >= minChunkZ && portal.chunkZ() <= maxChunkZ) {
                results.add(portal);
            }
        }
        return results;
    }

    public static List<StructureCalculator.StructureLocation> findAllPortalRooms(long worldSeed, int maxCount) {
        List<ChunkPos> ringChunks = getRingChunks(worldSeed);
        if (ringChunks.isEmpty()) {
            return Collections.emptyList();
        }
        int limit = Math.min(maxCount, ringChunks.size());
        List<StructureCalculator.StructureLocation> all = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            StructureCalculator.StructureLocation loc = getOrComputePortalRoom(worldSeed, ringChunks.get(i));
            if (loc != null) {
                all.add(loc);
            }
        }
        return all;
    }

    public static StructureCalculator.StructureLocation findNearestPortalRoom(long worldSeed, int originX, int originZ) {
        List<ChunkPos> ringChunks = getRingChunks(worldSeed);
        if (ringChunks.isEmpty()) {
            return null;
        }

        List<ChunkPos> sorted = new ArrayList<>(ringChunks);
        sorted.sort((a, b) -> Double.compare(distSqToChunk(a, originX, originZ), distSqToChunk(b, originX, originZ)));

        StructureCalculator.StructureLocation best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ChunkPos startChunk : sorted) {
            double approxMinDist = Math.max(0.0, Math.sqrt(distSqToChunk(startChunk, originX, originZ)) - 160.0);
            if (best != null && approxMinDist * approxMinDist >= bestDistSq) {
                break;
            }
            StructureCalculator.StructureLocation loc = getOrComputePortalRoom(worldSeed, startChunk);
            if (loc == null) continue;
            double dx = loc.blockX() - originX;
            double dz = loc.blockZ() - originZ;
            double dSq = dx * dx + dz * dz;
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = loc;
            }
        }
        return best;
    }

    private static double distSqToChunk(ChunkPos chunk, int blockX, int blockZ) {
        double dx = ((chunk.x() << 4) + 8) - blockX;
        double dz = ((chunk.z() << 4) + 8) - blockZ;
        return dx * dx + dz * dz;
    }

    /**
     * Exact replication of ChunkGeneratorStructureState.generateRingPositions(STRONGHOLDS),
     * preserving exact RNG consumption order (nextDouble, fork(), nextRing) and parallel
     * 112-block horizontal biome searches.
     */
    static List<ChunkPos> getRingChunks(long worldSeed) {
        if (worldSeed == 0L) return Collections.emptyList();
        List<ChunkPos> cached = RING_CACHE.get(worldSeed);
        if (cached != null) {
            return cached;
        }

        synchronized (StrongholdLocator.class) {
            cached = RING_CACHE.get(worldSeed);
            if (cached != null) {
                return cached;
            }

            BiomeMapProvider provider = BiomeMapProvider.getInstance();
            if (!provider.ensureReady(worldSeed, StructureType.Dimension.OVERWORLD)) {
                return Collections.emptyList();
            }

            BiomeSource biomeSource = provider.getActiveBiomeSource();
            RandomState randomState = provider.getRandomState();
            if (biomeSource == null || randomState == null) {
                return Collections.emptyList();
            }

            RandomSource rand = RandomSource.create();
            rand.setSeed(worldSeed);
            double angle = rand.nextDouble() * Math.PI * 2.0;

            int inRing = 0;
            int ringIdx = 0;
            int spread = INITIAL_SPREAD;
            List<RingSeedTask> tasks = new ArrayList<>(TOTAL_COUNT);

            for (int i = 0; i < TOTAL_COUNT; i++) {
                double dist = 4.0 * DISTANCE + DISTANCE * ringIdx * 6.0 + (rand.nextDouble() - 0.5) * (DISTANCE * 2.5);
                int idealCx = (int) Math.round(Math.cos(angle) * dist);
                int idealCz = (int) Math.round(Math.sin(angle) * dist);
                RandomSource forked = rand.fork();
                tasks.add(new RingSeedTask(idealCx, idealCz, forked));

                angle += (Math.PI * 2.0) / spread;
                inRing++;
                if (inRing == spread) {
                    ringIdx++;
                    inRing = 0;
                    spread += 2 * spread / (ringIdx + 1);
                    spread = Math.min(spread, TOTAL_COUNT - i);
                    angle += rand.nextDouble() * Math.PI * 2.0;
                }
            }

            List<ChunkPos> resolved = tasks.parallelStream().map(task -> {
                Pair<BlockPos, Holder<Biome>> found = biomeSource.findBiomeHorizontal(
                        SectionPos.sectionToBlockCoord(task.idealChunkX(), 8),
                        0,
                        SectionPos.sectionToBlockCoord(task.idealChunkZ(), 8),
                        112,
                        BIASED_PREDICATE,
                        task.forkedRand(),
                        randomState
                );
                if (found != null) {
                    BlockPos pos = found.getFirst();
                    return new ChunkPos(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
                }
                return new ChunkPos(task.idealChunkX(), task.idealChunkZ());
            }).toList();

            List<ChunkPos> immutable = Collections.unmodifiableList(resolved);
            RING_CACHE.put(worldSeed, immutable);
            return immutable;
        }
    }

    private static StructureCalculator.StructureLocation getOrComputePortalRoom(long worldSeed, ChunkPos startChunk) {
        PortalKey key = new PortalKey(worldSeed, startChunk.x(), startChunk.z());
        StructureCalculator.StructureLocation cached = PORTAL_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        StructureCalculator.StructureLocation computed = computePortalRoom(worldSeed, startChunk);
        PORTAL_CACHE.put(key, computed);
        return computed;
    }

    private static StructureCalculator.StructureLocation computePortalRoom(long worldSeed, ChunkPos chunk) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        NoiseBasedChunkGenerator generator = provider.getActiveGenerator();
        int seaLevel = (generator != null) ? generator.getSeaLevel() : 63;
        int minY = (generator != null) ? generator.getMinY() : -64;

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        StructurePiecesBuilder builder = new StructurePiecesBuilder();
        StrongholdPieces.StartPiece startPiece;

        synchronized (PIECE_GEN_LOCK) {
            int attempt = 0;
            do {
                builder.clear();
                rand.setLargeFeatureSeed(worldSeed + (long) attempt++, chunk.x(), chunk.z());
                StrongholdPieces.resetPieces();
                startPiece = new StrongholdPieces.StartPiece(rand, chunk.getBlockX(2), chunk.getBlockZ(2));
                builder.addPiece(startPiece);
                startPiece.addChildren(startPiece, builder, rand);

                List<StructurePiece> pending = startPiece.pendingChildren;
                while (!pending.isEmpty()) {
                    int nextIdx = rand.nextInt(pending.size());
                    StructurePiece child = pending.remove(nextIdx);
                    child.addChildren(startPiece, builder, rand);
                }
                builder.moveBelowSeaLevel(seaLevel, minY, rand, 10);
            } while (builder.isEmpty() || startPiece.portalRoomPiece == null);
        }

        StrongholdPieces.PortalRoom portalRoom = startPiece.portalRoomPiece;
        BoundingBox bb = portalRoom.getBoundingBox();
        Direction orientation = portalRoom.getOrientation();

        int portalX = toWorldX(bb, orientation, PORTAL_LOCAL_X, PORTAL_LOCAL_Z);
        int portalY = bb.minY() + PORTAL_LOCAL_Y;
        int portalZ = toWorldZ(bb, orientation, PORTAL_LOCAL_X, PORTAL_LOCAL_Z);

        return new StructureCalculator.StructureLocation(
                StructureType.STRONGHOLD,
                portalX,
                portalY,
                portalZ,
                portalX >> 4,
                portalZ >> 4
        );
    }

    private static int toWorldX(BoundingBox bb, Direction orientation, int localX, int localZ) {
        if (orientation == null) return localX;
        return switch (orientation) {
            case NORTH, SOUTH -> bb.minX() + localX;
            case WEST -> bb.maxX() - localZ;
            case EAST -> bb.minX() + localZ;
            default -> localX;
        };
    }

    private static int toWorldZ(BoundingBox bb, Direction orientation, int localX, int localZ) {
        if (orientation == null) return localZ;
        return switch (orientation) {
            case NORTH -> bb.maxZ() - localZ;
            case SOUTH -> bb.minZ() + localZ;
            case WEST, EAST -> bb.minZ() + localX;
            default -> localZ;
        };
    }
}
