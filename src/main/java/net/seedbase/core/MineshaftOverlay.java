package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-safe Step-3 Mineshaft piece placement simulator used to resolve exact
 * pre-dungeon {@code CAVE_AIR}, plank, fence, chain, cobweb, and rail overrides
 * when a Mineshaft piece intersects a {@link DungeonLocator} candidate bounding box.
 */
final class MineshaftOverlay {
    private static final int SEARCH_RADIUS_CHUNKS = 7;
    private static final BlockState CAVE_AIR = Blocks.CAVE_AIR.defaultBlockState();
    private static final BlockState COBWEB = Blocks.COBWEB.defaultBlockState();
    private static final BlockState SPAWNER = Blocks.SPAWNER.defaultBlockState();
    private static final BlockState RAIL = Blocks.RAIL.defaultBlockState();
    private static final BlockState WALL_TORCH = Blocks.WALL_TORCH.defaultBlockState();
    private static final BlockState CHAIN = Blocks.IRON_CHAIN.defaultBlockState();
    private static final StructurePieceSerializationContext EMPTY_SER_CTX =
            new StructurePieceSerializationContext(null, null, null);

    private MineshaftOverlay() {}

    private enum PieceKind {
        ROOM, CORRIDOR, CROSSING, STAIRS, OTHER
    }

    private record PieceData(
            PieceKind kind,
            BoundingBox box,
            Direction orientation,
            boolean isMesa,
            int numSections,
            boolean hasRails,
            boolean spiderCorridor,
            boolean isTwoFloored,
            List<BoundingBox> roomEntrances
    ) {}

    private record StartData(boolean isMesa, BoundingBox totalBox, List<PieceData> pieces) {}

    static final class TileStarts {
        private final List<StartData> starts;

        private TileStarts(List<StartData> starts) {
            this.starts = starts;
        }

        boolean isEmpty() {
            return starts.isEmpty();
        }

        boolean intersectsBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            for (StartData start : starts) {
                BoundingBox tb = start.totalBox;
                if (tb.maxX() >= minX && tb.minX() <= maxX
                        && tb.maxY() >= minY && tb.minY() <= maxY
                        && tb.maxZ() >= minZ && tb.minZ() <= maxZ) {
                    for (PieceData p : start.pieces) {
                        BoundingBox pb = p.box;
                        if (pb.maxX() >= minX && pb.minX() <= maxX
                                && pb.maxY() >= minY && pb.minY() <= maxY
                                && pb.maxZ() >= minZ && pb.minZ() <= maxZ) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }

    static TileStarts findIntersectingStarts(
            CarvedTerrainHelper.CarvedContext cctx,
            int tileMinCX,
            int tileMinCZ,
            int tileChunks
    ) {
        if (cctx.mineshaftSet == null
                || !(cctx.mineshaftSet.placement() instanceof RandomSpreadStructurePlacement rs)) {
            return new TileStarts(List.of());
        }
        int minStartCX = tileMinCX - SEARCH_RADIUS_CHUNKS;
        int maxStartCX = tileMinCX + tileChunks - 1 + SEARCH_RADIUS_CHUNKS;
        int minStartCZ = tileMinCZ - SEARCH_RADIUS_CHUNKS;
        int maxStartCZ = tileMinCZ + tileChunks - 1 + SEARCH_RADIUS_CHUNKS;

        int padMinX = (tileMinCX - 1) << 4;
        int padMinZ = (tileMinCZ - 1) << 4;
        int padMaxX = ((tileMinCX + tileChunks) << 4) + 15;
        int padMaxZ = ((tileMinCZ + tileChunks) << 4) + 15;

        Climate.Sampler climate = cctx.rs.createClimateSampler(
                net.minecraft.world.level.levelgen.densityfunction.SamplerContext.EMPTY_UNCACHED
        );
        List<StartData> starts = new ArrayList<>();

        for (int cx = minStartCX; cx <= maxStartCX; cx++) {
            for (int cz = minStartCZ; cz <= maxStartCZ; cz++) {
                if (!rs.applyAdditionalChunkRestrictions(cx, cz, cctx.seed)) {
                    continue;
                }
                MineshaftLocator.GeneratedMineshaft gen = MineshaftLocator.generatePieces(
                        cctx.seed, cctx.mineshaftSet, cctx.generator, cctx.rs, climate, cx, cz
                );
                if (gen == null || gen.pieces().isEmpty()) {
                    continue;
                }
                BoundingBox total = null;
                List<PieceData> pdList = new ArrayList<>();
                for (StructurePiece piece : gen.pieces()) {
                    BoundingBox bb = piece.getBoundingBox();
                    total = (total == null) ? bb : BoundingBox.encapsulating(total, bb);
                    if (bb.maxX() >= padMinX && bb.minX() <= padMaxX
                            && bb.maxZ() >= padMinZ && bb.minZ() <= padMaxZ) {
                        pdList.add(extractPieceData(piece, gen.isMesa()));
                    }
                }
                if (!pdList.isEmpty() && total != null) {
                    starts.add(new StartData(gen.isMesa(), total, List.copyOf(pdList)));
                }
            }
        }
        return new TileStarts(starts.isEmpty() ? List.of() : List.copyOf(starts));
    }

    /**
     * Generates chunk-level Step-3 Mineshaft block overrides covering {@code [chunkX, chunkZ]}.
     */
    static Map<Long, BlockState> buildChunkOverrides(
            TileStarts tileStarts,
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            int chunkX,
            int chunkZ
    ) {
        int cMinX = chunkX << 4;
        int cMinZ = chunkZ << 4;
        BoundingBox chunkBB = new BoundingBox(cMinX, -64, cMinZ, cMinX + 15, 319, cMinZ + 15);
        Map<Long, BlockState> overrides = new HashMap<>();

        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));
        long decSeed = rand.setDecorationSeed(cctx.seed, cMinX, cMinZ);
        int stepOrd = net.minecraft.world.level.levelgen.GenerationStep.Decoration.UNDERGROUND_STRUCTURES.ordinal();

        for (StartData start : tileStarts.starts) {
            BoundingBox tb = start.totalBox;
            if (tb.maxX() < cMinX || tb.minX() > cMinX + 15 || tb.maxZ() < cMinZ || tb.minZ() > cMinZ + 15) {
                continue;
            }
            rand.setFeatureSeed(decSeed, start.isMesa ? cctx.idxMineshaftMesaStep3 : cctx.idxMineshaftStep3, stepOrd);
            for (PieceData p : start.pieces) {
                if (p.box.intersects(chunkBB)) {
                    postProcessPiece(p, bctx, biomeMgr, baseBlocks, overrides, rand, chunkBB);
                }
            }
        }
        return overrides;
    }

    private static PieceData extractPieceData(StructurePiece piece, boolean isMesa) {
        CompoundTag tag = piece.createTag(EMPTY_SER_CTX);
        BoundingBox bb = piece.getBoundingBox();
        Direction dir = piece.getOrientation();
        if (piece instanceof MineshaftPieces.MineShaftCorridor) {
            return new PieceData(
                    PieceKind.CORRIDOR, bb, dir, isMesa,
                    tag.getIntOr("Num", 0),
                    tag.getBooleanOr("hr", false),
                    tag.getBooleanOr("sc", false),
                    false, List.of()
            );
        } else if (piece instanceof MineshaftPieces.MineShaftRoom) {
            List<BoundingBox> ent = tag.read("Entrances", BoundingBox.CODEC.listOf()).orElse(List.of());
            return new PieceData(PieceKind.ROOM, bb, dir, isMesa, 0, false, false, false, ent);
        } else if (piece instanceof MineshaftPieces.MineShaftCrossing) {
            return new PieceData(
                    PieceKind.CROSSING, bb, dir, isMesa, 0, false, false,
                    tag.getBooleanOr("tf", false), List.of()
            );
        } else if (piece instanceof MineshaftPieces.MineShaftStairs) {
            return new PieceData(PieceKind.STAIRS, bb, dir, isMesa, 0, false, false, false, List.of());
        }
        return new PieceData(PieceKind.OTHER, bb, dir, isMesa, 0, false, false, false, List.of());
    }

    private static void postProcessPiece(
            PieceData p,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            WorldgenRandom rand,
            BoundingBox chunkBB
    ) {
        if (isInInvalidLocation(p, biomeMgr, baseBlocks, overrides, chunkBB)) {
            return;
        }
        BlockState planks = (p.isMesa ? MineshaftStructure.Type.MESA : MineshaftStructure.Type.NORMAL).getPlanksState();
        BlockState wood = (p.isMesa ? MineshaftStructure.Type.MESA : MineshaftStructure.Type.NORMAL).getWoodState();
        BlockState fence = (p.isMesa ? MineshaftStructure.Type.MESA : MineshaftStructure.Type.NORMAL).getFenceState();

        switch (p.kind) {
            case ROOM -> {
                BoundingBox bb = p.box;
                generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX(), bb.minY() + 1, bb.minZ(),
                        bb.maxX(), Math.min(bb.minY() + 3, bb.maxY()), bb.maxZ(), CAVE_AIR);
                for (BoundingBox eb : p.roomEntrances) {
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, eb.minX(), eb.maxY() - 2, eb.minZ(),
                            eb.maxX(), eb.maxY(), eb.maxZ(), CAVE_AIR);
                }
                generateUpperHalfSphereAbs(p, baseBlocks, overrides, chunkBB, bb.minX(), bb.minY() + 4, bb.minZ(),
                        bb.maxX(), bb.maxY(), bb.maxZ(), CAVE_AIR);
            }
            case STAIRS -> {
                generateBoxLocal(p, baseBlocks, overrides, chunkBB, 0, 5, 0, 2, 7, 1, CAVE_AIR);
                generateBoxLocal(p, baseBlocks, overrides, chunkBB, 0, 0, 7, 2, 2, 8, CAVE_AIR);
                for (int i = 0; i < 5; i++) {
                    generateBoxLocal(p, baseBlocks, overrides, chunkBB,
                            0, 5 - i - (i < 4 ? 1 : 0), 2 + i, 2, 7 - i, 2 + i, CAVE_AIR);
                }
            }
            case CROSSING -> {
                BoundingBox bb = p.box;
                if (p.isTwoFloored) {
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX() + 1, bb.minY(), bb.minZ(),
                            bb.maxX() - 1, bb.minY() + 3 - 1, bb.maxZ(), CAVE_AIR);
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX(), bb.minY(), bb.minZ() + 1,
                            bb.maxX(), bb.minY() + 3 - 1, bb.maxZ() - 1, CAVE_AIR);
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX() + 1, bb.maxY() - 2, bb.minZ(),
                            bb.maxX() - 1, bb.maxY(), bb.maxZ(), CAVE_AIR);
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX(), bb.maxY() - 2, bb.minZ() + 1,
                            bb.maxX(), bb.maxY(), bb.maxZ() - 1, CAVE_AIR);
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX() + 1, bb.minY() + 3, bb.minZ() + 1,
                            bb.maxX() - 1, bb.minY() + 3, bb.maxZ() - 1, CAVE_AIR);
                } else {
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX() + 1, bb.minY(), bb.minZ(),
                            bb.maxX() - 1, bb.maxY(), bb.maxZ(), CAVE_AIR);
                    generateBoxAbs(p, baseBlocks, overrides, chunkBB, bb.minX(), bb.minY(), bb.minZ() + 1,
                            bb.maxX(), bb.maxY(), bb.maxZ() - 1, CAVE_AIR);
                }
                placeSupportPillar(p, baseBlocks, overrides, chunkBB, planks, bb.minX() + 1, bb.minY(), bb.minZ() + 1, bb.maxY());
                placeSupportPillar(p, baseBlocks, overrides, chunkBB, planks, bb.minX() + 1, bb.minY(), bb.maxZ() - 1, bb.maxY());
                placeSupportPillar(p, baseBlocks, overrides, chunkBB, planks, bb.maxX() - 1, bb.minY(), bb.minZ() + 1, bb.maxY());
                placeSupportPillar(p, baseBlocks, overrides, chunkBB, planks, bb.maxX() - 1, bb.minY(), bb.maxZ() - 1, bb.maxY());
                int py = bb.minY() - 1;
                for (int x = bb.minX(); x <= bb.maxX(); x++) {
                    for (int z = bb.minZ(); z <= bb.maxZ(); z++) {
                        setPlanksAbs(p, baseBlocks, overrides, chunkBB, planks, x, py, z);
                    }
                }
            }
            case CORRIDOR -> {
                int len = p.numSections * 5 - 1;
                generateBoxLocal(p, baseBlocks, overrides, chunkBB, 0, 0, 0, 2, 1, len, CAVE_AIR);
                generateMaybeBox(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.8f, 0, 2, 0, 2, 2, len, CAVE_AIR, false, false);
                if (p.spiderCorridor) {
                    generateMaybeBox(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.6f, 0, 0, 0, 2, 1, len, COBWEB, false, true);
                }

                boolean placedSpider = false;
                for (int i = 0; i < p.numSections; i++) {
                    int z = 2 + i * 5;
                    placeSupport(p, baseBlocks, overrides, chunkBB, rand, planks, fence, 0, 0, z, 2, 2);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.1f, 0, 2, z - 1);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.1f, 2, 2, z - 1);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.1f, 0, 2, z + 1);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.1f, 2, 2, z + 1);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.05f, 0, 2, z - 2);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.05f, 2, 2, z - 2);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.05f, 0, 2, z + 2);
                    maybePlaceCobWeb(p, bctx, baseBlocks, overrides, chunkBB, rand, 0.05f, 2, 2, z + 2);

                    if (rand.nextInt(100) == 0) {
                        simulateCreateChest(p, baseBlocks, overrides, chunkBB, rand, 2, 0, z - 1);
                    }
                    if (rand.nextInt(100) == 0) {
                        simulateCreateChest(p, baseBlocks, overrides, chunkBB, rand, 0, 0, z + 1);
                    }
                    if (p.spiderCorridor && !placedSpider) {
                        int sz = z - 1 + rand.nextInt(3);
                        int wx = worldX(p, 1, sz);
                        int wy = worldY(p, 0);
                        int wz = worldZ(p, 1, sz);
                        if (chunkBB.isInside(wx, wy, wz) && isInterior(p, bctx, 1, 0, sz, chunkBB)) {
                            placedSpider = true;
                            placeBlockAbs(p, baseBlocks, overrides, chunkBB, SPAWNER, wx, wy, wz);
                        }
                    }
                }

                for (int lx = 0; lx <= 2; lx++) {
                    for (int lz = 0; lz <= len; lz++) {
                        setPlanksLocal(p, baseBlocks, overrides, chunkBB, planks, lx, -1, lz);
                    }
                }
                placeDoubleLowerOrUpperSupport(p, baseBlocks, overrides, chunkBB, planks, wood, fence, 0, -1, 2);
                if (p.numSections > 1) {
                    placeDoubleLowerOrUpperSupport(p, baseBlocks, overrides, chunkBB, planks, wood, fence, 0, -1, len - 2);
                }
                if (p.hasRails) {
                    for (int lz = 0; lz <= len; lz++) {
                        BlockState below = getLocal(p, baseBlocks, overrides, chunkBB, 1, -1, lz);
                        if (!below.isAir() && below.isSolidRender()) {
                            float chance = isInterior(p, bctx, 1, 0, lz, chunkBB) ? 0.7f : 0.9f;
                            if (rand.nextFloat() < chance) {
                                placeBlockLocal(p, baseBlocks, overrides, chunkBB, RAIL, 1, 0, lz);
                            }
                        }
                    }
                }
            }
            case OTHER -> {}
        }
    }

    private static boolean isInInvalidLocation(
            PieceData p,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB
    ) {
        int minX = Math.max(p.box.minX() - 1, chunkBB.minX());
        int minY = Math.max(p.box.minY() - 1, chunkBB.minY());
        int minZ = Math.max(p.box.minZ() - 1, chunkBB.minZ());
        int maxX = Math.min(p.box.maxX() + 1, chunkBB.maxX());
        int maxY = Math.min(p.box.maxY() + 1, chunkBB.maxY());
        int maxZ = Math.min(p.box.maxZ() + 1, chunkBB.maxZ());

        int cx = (minX + maxX) / 2;
        int cy = (minY + maxY) / 2;
        int cz = (minZ + maxZ) / 2;
        String centerBiome = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(cx, cy, cz)));
        if ("deep_dark".equals(centerBiome)) {
            return true;
        }
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (getBlock(baseBlocks, overrides, x, minY, z).liquid()
                        || getBlock(baseBlocks, overrides, x, maxY, z).liquid()) {
                    return true;
                }
            }
        }
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                if (getBlock(baseBlocks, overrides, x, y, minZ).liquid()
                        || getBlock(baseBlocks, overrides, x, y, maxZ).liquid()) {
                    return true;
                }
            }
        }
        for (int z = minZ; z <= maxZ; z++) {
            for (int y = minY; y <= maxY; y++) {
                if (getBlock(baseBlocks, overrides, minX, y, z).liquid()
                        || getBlock(baseBlocks, overrides, maxX, y, z).liquid()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void placeSupport(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            WorldgenRandom rand,
            BlockState planks,
            BlockState fence,
            int x0, int y0, int z, int y1, int x1
    ) {
        for (int lx = x0; lx <= x1; lx++) {
            if (getLocal(p, baseBlocks, overrides, chunkBB, lx, y1 + 1, z).isAir()) {
                return;
            }
        }
        generateBoxLocal(p, baseBlocks, overrides, chunkBB, x0, y0, z, x0, y1 - 1, z, fence);
        generateBoxLocal(p, baseBlocks, overrides, chunkBB, x1, y0, z, x1, y1 - 1, z, fence);
        if (rand.nextInt(4) == 0) {
            generateBoxLocal(p, baseBlocks, overrides, chunkBB, x0, y1, z, x0, y1, z, planks);
            generateBoxLocal(p, baseBlocks, overrides, chunkBB, x1, y1, z, x1, y1, z, planks);
        } else {
            generateBoxLocal(p, baseBlocks, overrides, chunkBB, x0, y1, z, x1, y1, z, planks);
            if (rand.nextFloat() < 0.05f) {
                placeBlockLocal(p, baseBlocks, overrides, chunkBB, WALL_TORCH, x0 + 1, y1, z - 1);
            }
            if (rand.nextFloat() < 0.05f) {
                placeBlockLocal(p, baseBlocks, overrides, chunkBB, WALL_TORCH, x0 + 1, y1, z + 1);
            }
        }
    }

    private static void maybePlaceCobWeb(
            PieceData p,
            ExactStructureHelper.BiomeContext bctx,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            WorldgenRandom rand,
            float chance,
            int lx, int ly, int lz
    ) {
        if (!isInterior(p, bctx, lx, ly, lz, chunkBB)) return;
        if (rand.nextFloat() >= chance) return;
        int wx = worldX(p, lx, lz);
        int wy = worldY(p, ly);
        int wz = worldZ(p, lx, lz);
        int sturdy = 0;
        for (Direction d : Direction.values()) {
            int nx = wx + d.getStepX();
            int ny = wy + d.getStepY();
            int nz = wz + d.getStepZ();
            if (chunkBB.isInside(nx, ny, nz) && getBlock(baseBlocks, overrides, nx, ny, nz).isSolid()) {
                if (++sturdy >= 2) {
                    placeBlockAbs(p, baseBlocks, overrides, chunkBB, COBWEB, wx, wy, wz);
                    return;
                }
            }
        }
    }

    private static void simulateCreateChest(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            WorldgenRandom rand,
            int lx, int ly, int lz
    ) {
        int wx = worldX(p, lx, lz);
        int wy = worldY(p, ly);
        int wz = worldZ(p, lx, lz);
        if (chunkBB.isInside(wx, wy, wz)
                && getBlock(baseBlocks, overrides, wx, wy, wz).isAir()
                && !getBlock(baseBlocks, overrides, wx, wy - 1, wz).isAir()) {
            rand.nextBoolean();
            placeBlockAbs(p, baseBlocks, overrides, chunkBB, RAIL, wx, wy, wz);
            rand.nextLong();
        }
    }

    private static void placeSupportPillar(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState planks,
            int wx, int minY, int wz, int maxY
    ) {
        if (!getBlock(baseBlocks, overrides, wx, maxY + 1, wz).isAir()) {
            generateBoxAbs(p, baseBlocks, overrides, chunkBB, wx, minY, wz, wx, maxY, wz, planks);
        }
    }

    private static void placeDoubleLowerOrUpperSupport(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState planks,
            BlockState wood,
            BlockState fence,
            int lx, int ly, int lz
    ) {
        if (getLocal(p, baseBlocks, overrides, chunkBB, lx, ly, lz).getBlock() == planks.getBlock()) {
            fillPillarDownOrChainUp(p, baseBlocks, overrides, chunkBB, wood, fence, lx, ly, lz);
        }
        if (getLocal(p, baseBlocks, overrides, chunkBB, lx + 2, ly, lz).getBlock() == planks.getBlock()) {
            fillPillarDownOrChainUp(p, baseBlocks, overrides, chunkBB, wood, fence, lx + 2, ly, lz);
        }
    }

    private static void fillPillarDownOrChainUp(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState wood,
            BlockState fence,
            int lx, int ly, int lz
    ) {
        int wx = worldX(p, lx, lz);
        int wy = worldY(p, ly);
        int wz = worldZ(p, lx, lz);
        if (!chunkBB.isInside(wx, wy, wz)) return;

        int dist = 1;
        boolean downOk = true;
        boolean upOk = true;
        while (downOk || upOk) {
            if (downOk) {
                int y = wy - dist;
                BlockState st = getBlock(baseBlocks, overrides, wx, y, wz);
                boolean rep = isReplaceableByStructures(st) && !st.is(Blocks.LAVA);
                if (!rep && st.isSolid()) {
                    for (int fy = y + 1; fy < wy; fy++) {
                        overrides.put(packPos(wx, fy, wz), wood);
                    }
                    return;
                }
                downOk = dist <= 20 && rep && y > -63;
            }
            if (upOk) {
                int y = wy + dist;
                BlockState st = getBlock(baseBlocks, overrides, wx, y, wz);
                boolean rep = isReplaceableByStructures(st);
                if (!rep && st.isSolid()) {
                    overrides.put(packPos(wx, wy + 1, wz), fence);
                    for (int fy = wy + 2; fy < wy + dist; fy++) {
                        overrides.put(packPos(wx, fy, wz), CHAIN);
                    }
                    return;
                }
                upOk = dist <= 50 && rep && y < 319;
            }
            dist++;
        }
    }

    private static void generateMaybeBox(
            PieceData p,
            ExactStructureHelper.BiomeContext bctx,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            WorldgenRandom rand,
            float chance,
            int lx0, int ly0, int lz0,
            int lx1, int ly1, int lz1,
            BlockState state,
            boolean skipAir,
            boolean requiresInterior
    ) {
        for (int y = ly0; y <= ly1; y++) {
            for (int x = lx0; x <= lx1; x++) {
                for (int z = lz0; z <= lz1; z++) {
                    if (rand.nextFloat() > chance) continue;
                    if (skipAir && getLocal(p, baseBlocks, overrides, chunkBB, x, y, z).isAir()) continue;
                    if (requiresInterior && !isInterior(p, bctx, x, y, z, chunkBB)) continue;
                    placeBlockLocal(p, baseBlocks, overrides, chunkBB, state, x, y, z);
                }
            }
        }
    }

    private static void generateBoxLocal(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            int lx0, int ly0, int lz0,
            int lx1, int ly1, int lz1,
            BlockState state
    ) {
        for (int y = ly0; y <= ly1; y++) {
            for (int x = lx0; x <= lx1; x++) {
                for (int z = lz0; z <= lz1; z++) {
                    placeBlockLocal(p, baseBlocks, overrides, chunkBB, state, x, y, z);
                }
            }
        }
    }

    private static void generateBoxAbs(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            int x0, int y0, int z0,
            int x1, int y1, int z1,
            BlockState state
    ) {
        int minX = Math.max(x0, chunkBB.minX());
        int maxX = Math.min(x1, chunkBB.maxX());
        int minZ = Math.max(z0, chunkBB.minZ());
        int maxZ = Math.min(z1, chunkBB.maxZ());
        for (int y = y0; y <= y1; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    placeBlockAbs(p, baseBlocks, overrides, chunkBB, state, x, y, z);
                }
            }
        }
    }

    private static void generateUpperHalfSphereAbs(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            int x0, int y0, int z0,
            int x1, int y1, int z1,
            BlockState state
    ) {
        float rx = (x1 - x0 + 1) / 2.0f;
        float hy = y1 - y0 + 1;
        float rz = (z1 - z0 + 1) / 2.0f;
        float cx = x0 + rx;
        float cz = z0 + rz;
        for (int y = y0; y <= y1; y++) {
            float fy = (y - y0) / hy;
            for (int x = x0; x <= x1; x++) {
                float fx = (x - cx) / rx;
                for (int z = z0; z <= z1; z++) {
                    float fz = (z - cz) / rz;
                    if (fx * fx + fy * fy + fz * fz <= 1.0f) {
                        placeBlockAbs(p, baseBlocks, overrides, chunkBB, state, x, y, z);
                    }
                }
            }
        }
    }

    private static void setPlanksLocal(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState planks,
            int lx, int ly, int lz
    ) {
        if (!isInteriorLocalBoxOnly(p, lx, ly, lz, chunkBB)) return;
        setPlanksAbs(p, baseBlocks, overrides, chunkBB, planks, worldX(p, lx, lz), worldY(p, ly), worldZ(p, lx, lz));
    }

    private static void setPlanksAbs(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState planks,
            int wx, int wy, int wz
    ) {
        if (!chunkBB.isInside(wx, wy, wz)) return;
        BlockState existing = getBlock(baseBlocks, overrides, wx, wy, wz);
        if (!existing.isSolid()) {
            overrides.put(packPos(wx, wy, wz), planks);
        }
    }

    private static void placeBlockLocal(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState state,
            int lx, int ly, int lz
    ) {
        placeBlockAbs(p, baseBlocks, overrides, chunkBB, state,
                worldX(p, lx, lz), worldY(p, ly), worldZ(p, lx, lz));
    }

    private static void placeBlockAbs(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            BlockState state,
            int wx, int wy, int wz
    ) {
        if (!chunkBB.isInside(wx, wy, wz)) return;
        BlockState existing = getBlock(baseBlocks, overrides, wx, wy, wz);
        if (canBeReplaced(existing, p.isMesa)) {
            overrides.put(packPos(wx, wy, wz), state);
        }
    }

    private static BlockState getLocal(
            PieceData p,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            BoundingBox chunkBB,
            int lx, int ly, int lz
    ) {
        int wx = worldX(p, lx, lz);
        int wy = worldY(p, ly);
        int wz = worldZ(p, lx, lz);
        if (!chunkBB.isInside(wx, wy, wz)) {
            return Blocks.AIR.defaultBlockState();
        }
        return getBlock(baseBlocks, overrides, wx, wy, wz);
    }

    private static BlockState getBlock(
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            int wx, int wy, int wz
    ) {
        BlockState ov = overrides.get(packPos(wx, wy, wz));
        return ov != null ? ov : baseBlocks.getBlock(wx, wy, wz);
    }

    private static boolean canBeReplaced(BlockState st, boolean isMesa) {
        MineshaftStructure.Type t = isMesa ? MineshaftStructure.Type.MESA : MineshaftStructure.Type.NORMAL;
        return !st.is(t.getPlanksState().getBlock())
                && !st.is(t.getWoodState().getBlock())
                && !st.is(t.getFenceState().getBlock())
                && !st.is(Blocks.IRON_CHAIN);
    }

    private static boolean isReplaceableByStructures(BlockState st) {
        return st.isAir() || st.liquid();
    }

    private static boolean isInterior(
            PieceData p,
            ExactStructureHelper.BiomeContext bctx,
            int lx, int ly, int lz,
            BoundingBox chunkBB
    ) {
        int wx = worldX(p, lx, lz);
        int wy = worldY(p, ly + 1);
        int wz = worldZ(p, lx, lz);
        if (!chunkBB.isInside(wx, wy, wz)) return false;
        int oceanFreeY = ExactStructureHelper.getOceanFloorOccupiedY(bctx, wx, wz) + 1;
        return wy < oceanFreeY;
    }

    private static boolean isInteriorLocalBoxOnly(
            PieceData p, int lx, int ly, int lz, BoundingBox chunkBB
    ) {
        return chunkBB.isInside(worldX(p, lx, lz), worldY(p, ly + 1), worldZ(p, lx, lz));
    }

    private static int worldX(PieceData p, int lx, int lz) {
        return switch (p.orientation) {
            case NORTH, SOUTH -> p.box.minX() + lx;
            case WEST -> p.box.maxX() - lz;
            case EAST -> p.box.minX() + lz;
            case null, default -> lx;
        };
    }

    private static int worldY(PieceData p, int ly) {
        return p.orientation == null ? ly : p.box.minY() + ly;
    }

    private static int worldZ(PieceData p, int lx, int lz) {
        return switch (p.orientation) {
            case NORTH -> p.box.maxZ() - lz;
            case SOUTH -> p.box.minZ() + lz;
            case WEST, EAST -> p.box.minZ() + lx;
            case null, default -> lz;
        };
    }

    static long packPos(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }
}
