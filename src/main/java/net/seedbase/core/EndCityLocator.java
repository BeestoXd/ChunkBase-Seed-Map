package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.3 End City predictor replicating {@code EndCityStructure} and {@code EndCityPieces}
 * to classify {@code End City (with ship)} and {@code End City (without ship)}.
 */
public final class EndCityLocator {
    public static final String NAME_WITH_SHIP = "End City (with ship)";
    public static final String NAME_WITHOUT_SHIP = "End City (without ship)";
    public static final Identifier ICON_WITH_SHIP =
            Identifier.fromNamespaceAndPath("seedbase", "textures/icons/end-city-icon-ship.png");
    public static final Identifier ICON_WITHOUT_SHIP =
            Identifier.fromNamespaceAndPath("seedbase", "textures/icons/end-city-icon.png");

    private static final int MAX_GEN_DEPTH = 8;
    private static final BlockPos SHIP_ELYTRA_MARKER = new BlockPos(6, 5, 7);
    private static final BlockPos TOWER_TOP_CENTER = new BlockPos(4, 4, 4);
    private static final BlockPos FAT_TOWER_TOP_CENTER = new BlockPos(8, 4, 8);
    private static final Set<String> END_CITY_BIOMES = Set.of("end_highlands", "end_midlands");
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(1024);

    record EndCityTarget(boolean hasShip, BlockPos targetPos) {}

    private record BridgeOffset(Rotation rot, BlockPos pos) {}

    private static final List<BridgeOffset> TOWER_BRIDGES = List.of(
            new BridgeOffset(Rotation.NONE, new BlockPos(1, -1, 0)),
            new BridgeOffset(Rotation.CLOCKWISE_90, new BlockPos(6, -1, 1)),
            new BridgeOffset(Rotation.COUNTERCLOCKWISE_90, new BlockPos(0, -1, 5)),
            new BridgeOffset(Rotation.CLOCKWISE_180, new BlockPos(5, -1, 6))
    );

    private static final List<BridgeOffset> FAT_TOWER_BRIDGES = List.of(
            new BridgeOffset(Rotation.NONE, new BlockPos(4, -1, 0)),
            new BridgeOffset(Rotation.CLOCKWISE_90, new BlockPos(12, -1, 4)),
            new BridgeOffset(Rotation.COUNTERCLOCKWISE_90, new BlockPos(0, -1, 8)),
            new BridgeOffset(Rotation.CLOCKWISE_180, new BlockPos(8, -1, 12))
    );

    private enum SectionKind {
        HOUSE_TOWER,
        TOWER,
        TOWER_BRIDGE,
        FAT_TOWER
    }

    private static final class SimContext {
        final HolderGetter<Block> blockLookup;
        boolean shipCreated;

        SimContext(HolderGetter<Block> blockLookup) {
            this.blockLookup = blockLookup;
        }
    }

    private static final class SimPiece {
        final String name;
        final StructureTemplate template;
        final StructurePlaceSettings placeSettings;
        final BoundingBox boundingBox;
        BlockPos templatePosition;
        int genDepth;

        SimPiece(HolderGetter<Block> blockLookup, String name, BlockPos pos, Rotation rot, boolean overwrite) {
            StructureTemplate tpl = JigsawStructureLocator.loadTemplate(
                    blockLookup, Identifier.withDefaultNamespace("end_city/" + name)
            );
            if (tpl == null) {
                tpl = new StructureTemplate();
            }
            BlockIgnoreProcessor proc = overwrite
                    ? BlockIgnoreProcessor.STRUCTURE_BLOCK
                    : BlockIgnoreProcessor.STRUCTURE_AND_AIR;
            this.name = name;
            this.template = tpl;
            this.placeSettings = new StructurePlaceSettings()
                    .setIgnoreEntities(true)
                    .addProcessor(proc)
                    .setRotation(rot);
            this.templatePosition = pos;
            this.boundingBox = tpl.getBoundingBox(this.placeSettings, pos);
        }

        void move(int dx, int dy, int dz) {
            this.boundingBox.move(dx, dy, dz);
            this.templatePosition = this.templatePosition.offset(dx, dy, dz);
        }

        Rotation rotation() {
            return this.placeSettings.getRotation();
        }
    }

    private EndCityLocator() {}

    public static Identifier getIconForEndCityName(String name) {
        if (name != null && name.toLowerCase(Locale.ROOT).contains("with ship")) {
            return ICON_WITH_SHIP;
        }
        return ICON_WITHOUT_SHIP;
    }

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            long worldSeed, int chunkX, int chunkZ
    ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        var cached = CACHE.get(key);
        if (cached != null) return cached;

        Optional<StructureCalculator.StructureLocation> computed = computeExactLocation(worldSeed, chunkX, chunkZ);
        CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureCalculator.StructureLocation> computeExactLocation(
            long worldSeed, int chunkX, int chunkZ
    ) {
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.getOrCreateEndContext(worldSeed);
        if (ctx == null) return Optional.empty();

        int x = (chunkX << 4) + 7;
        int z = (chunkZ << 4) + 7;
        if (!ExactStructureHelper.couldBiomeExistInColumn(ctx, x, z, END_CITY_BIOMES::contains)) {
            return Optional.empty();
        }

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        Rotation rot = Rotation.getRandom(rand);
        int dx = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.CLOCKWISE_180) ? -5 : 5;
        int dz = (rot == Rotation.CLOCKWISE_180 || rot == Rotation.COUNTERCLOCKWISE_90) ? -5 : 5;

        int lowestY = ExactStructureHelper.getLowestOccupiedY(ctx, x, z, dx, dz, Heightmap.Types.WORLD_SURFACE_WG);
        if (lowestY < 60) {
            return Optional.empty();
        }

        if (!ExactStructureHelper.isValidBiomeAt(ctx, x, lowestY, z, END_CITY_BIOMES::contains)) {
            return Optional.empty();
        }

        BlockPos startPos = new BlockPos(x, lowestY, z);
        EndCityTarget target = new EndCityTarget(false, startPos);
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup != null) {
            try {
                HolderGetter<Block> blockLookup = lookup.lookupOrThrow(Registries.BLOCK);
                target = resolveEndCityTarget(blockLookup, startPos, rot, rand);
            } catch (Exception ignored) {}
        }

        BlockPos targetPos = target.targetPos();
        return Optional.of(new StructureCalculator.StructureLocation(
                StructureType.END_CITY,
                targetPos.getX(), targetPos.getY(), targetPos.getZ(),
                chunkX, chunkZ,
                target.hasShip() ? NAME_WITH_SHIP : NAME_WITHOUT_SHIP,
                target.hasShip() ? ICON_WITH_SHIP : ICON_WITHOUT_SHIP
        ));
    }

    static EndCityTarget resolveEndCityTarget(
            HolderGetter<Block> blockLookup,
            BlockPos startPos,
            Rotation rot,
            RandomSource rand
    ) {
        SimContext sc = new SimContext(blockLookup);
        List<SimPiece> pieces = new ArrayList<>(32);

        SimPiece cur = addHelper(pieces, new SimPiece(blockLookup, "base_floor", startPos, rot, true));
        cur = addHelper(pieces, addPiece(blockLookup, cur, new BlockPos(-1, 0, -1), "second_floor_1", rot, false));
        cur = addHelper(pieces, addPiece(blockLookup, cur, new BlockPos(-1, 4, -1), "third_floor_1", rot, false));
        cur = addHelper(pieces, addPiece(blockLookup, cur, new BlockPos(-1, 8, -1), "third_roof", rot, true));

        recursiveChildren(sc, SectionKind.TOWER, 1, cur, null, pieces, rand);

        SimPiece bestTowerTop = null;
        SimPiece bestFatTowerTop = null;

        for (int i = 0; i < pieces.size(); i++) {
            SimPiece p = pieces.get(i);
            if ("ship".equals(p.name)) {
                BlockPos elytraPos = StructureTemplate
                        .calculateRelativePosition(p.placeSettings, SHIP_ELYTRA_MARKER)
                        .offset(p.templatePosition);
                return new EndCityTarget(true, elytraPos);
            }
            if ("tower_top".equals(p.name)) {
                if (bestTowerTop == null || p.boundingBox.maxY() > bestTowerTop.boundingBox.maxY()) {
                    bestTowerTop = p;
                }
            } else if ("fat_tower_top".equals(p.name)) {
                if (bestFatTowerTop == null || p.boundingBox.maxY() > bestFatTowerTop.boundingBox.maxY()) {
                    bestFatTowerTop = p;
                }
            }
        }

        if (bestTowerTop != null) {
            BlockPos topPos = StructureTemplate
                    .calculateRelativePosition(bestTowerTop.placeSettings, TOWER_TOP_CENTER)
                    .offset(bestTowerTop.templatePosition);
            return new EndCityTarget(false, topPos);
        }
        if (bestFatTowerTop != null) {
            BlockPos fatTopPos = StructureTemplate
                    .calculateRelativePosition(bestFatTowerTop.placeSettings, FAT_TOWER_TOP_CENTER)
                    .offset(bestFatTowerTop.templatePosition);
            return new EndCityTarget(false, fatTopPos);
        }
        return new EndCityTarget(false, startPos);
    }

    private static SimPiece addPiece(
            HolderGetter<Block> blockLookup,
            SimPiece parent,
            BlockPos offset,
            String name,
            Rotation rot,
            boolean overwrite
    ) {
        SimPiece child = new SimPiece(blockLookup, name, parent.templatePosition, rot, overwrite);
        BlockPos delta = parent.template.calculateConnectedPosition(
                parent.placeSettings, offset, child.placeSettings, BlockPos.ZERO
        );
        child.move(delta.getX(), delta.getY(), delta.getZ());
        return child;
    }

    private static SimPiece addHelper(List<SimPiece> list, SimPiece piece) {
        list.add(piece);
        return piece;
    }

    private static SimPiece findCollisionPiece(List<SimPiece> pieces, BoundingBox box) {
        for (int i = 0; i < pieces.size(); i++) {
            SimPiece p = pieces.get(i);
            if (p.boundingBox.intersects(box)) {
                return p;
            }
        }
        return null;
    }

    private static boolean recursiveChildren(
            SimContext sc,
            SectionKind kind,
            int depth,
            SimPiece parent,
            BlockPos offset,
            List<SimPiece> pieces,
            RandomSource rand
    ) {
        if (depth > MAX_GEN_DEPTH) {
            return false;
        }
        List<SimPiece> local = new ArrayList<>();
        if (generateSection(sc, kind, depth, parent, offset, local, rand)) {
            boolean collided = false;
            int childGenDepth = rand.nextInt();
            for (int i = 0; i < local.size(); i++) {
                SimPiece p = local.get(i);
                p.genDepth = childGenDepth;
                SimPiece hit = findCollisionPiece(pieces, p.boundingBox);
                if (hit != null && hit.genDepth != parent.genDepth) {
                    collided = true;
                    break;
                }
            }
            if (!collided) {
                pieces.addAll(local);
                return true;
            }
        }
        return false;
    }

    private static boolean generateSection(
            SimContext sc,
            SectionKind kind,
            int depth,
            SimPiece parent,
            BlockPos offset,
            List<SimPiece> out,
            RandomSource rand
    ) {
        return switch (kind) {
            case HOUSE_TOWER -> generateHouseTower(sc, depth, parent, offset, out, rand);
            case TOWER -> generateTower(sc, depth, parent, out, rand);
            case TOWER_BRIDGE -> generateTowerBridge(sc, depth, parent, out, rand);
            case FAT_TOWER -> generateFatTower(sc, depth, parent, out, rand);
        };
    }

    private static boolean generateHouseTower(
            SimContext sc,
            int depth,
            SimPiece parent,
            BlockPos offset,
            List<SimPiece> out,
            RandomSource rand
    ) {
        if (depth > MAX_GEN_DEPTH) {
            return false;
        }
        Rotation rot = parent.rotation();
        SimPiece cur = addHelper(out, addPiece(sc.blockLookup, parent, offset, "base_floor", rot, true));
        int roll = rand.nextInt(3);
        if (roll == 0) {
            addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 4, -1), "base_roof", rot, true));
        } else if (roll == 1) {
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 0, -1), "second_floor_2", rot, false));
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 8, -1), "second_roof", rot, false));
            recursiveChildren(sc, SectionKind.TOWER, depth + 1, cur, null, out, rand);
        } else if (roll == 2) {
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 0, -1), "second_floor_2", rot, false));
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 4, -1), "third_floor_2", rot, false));
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 8, -1), "third_roof", rot, true));
            recursiveChildren(sc, SectionKind.TOWER, depth + 1, cur, null, out, rand);
        }
        return true;
    }

    private static boolean generateTower(
            SimContext sc,
            int depth,
            SimPiece parent,
            List<SimPiece> out,
            RandomSource rand
    ) {
        Rotation rot = parent.rotation();
        SimPiece cur = addHelper(out, addPiece(
                sc.blockLookup, parent,
                new BlockPos(3 + rand.nextInt(2), -3, 3 + rand.nextInt(2)),
                "tower_base", rot, true
        ));
        cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, 7, 0), "tower_piece", rot, true));
        SimPiece bridgePiece = (rand.nextInt(3) == 0) ? cur : null;
        int floorCount = 1 + rand.nextInt(3);
        for (int i = 0; i < floorCount; i++) {
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, 4, 0), "tower_piece", rot, true));
            if (i < floorCount - 1 && rand.nextBoolean()) {
                bridgePiece = cur;
            }
        }
        if (bridgePiece != null) {
            for (int i = 0; i < TOWER_BRIDGES.size(); i++) {
                BridgeOffset b = TOWER_BRIDGES.get(i);
                if (rand.nextBoolean()) {
                    SimPiece end = addHelper(out, addPiece(
                            sc.blockLookup, bridgePiece, b.pos(), "bridge_end", rot.getRotated(b.rot()), true
                    ));
                    recursiveChildren(sc, SectionKind.TOWER_BRIDGE, depth + 1, end, null, out, rand);
                }
            }
            addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 4, -1), "tower_top", rot, true));
        } else {
            if (depth != 7) {
                return recursiveChildren(sc, SectionKind.FAT_TOWER, depth + 1, cur, null, out, rand);
            }
            addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-1, 4, -1), "tower_top", rot, true));
        }
        return true;
    }

    private static boolean generateTowerBridge(
            SimContext sc,
            int depth,
            SimPiece parent,
            List<SimPiece> out,
            RandomSource rand
    ) {
        Rotation rot = parent.rotation();
        int spanCount = rand.nextInt(4) + 1;
        SimPiece cur = addHelper(out, addPiece(sc.blockLookup, parent, new BlockPos(0, 0, -4), "bridge_piece", rot, true));
        // Negative depth ensures nested house towers collide against the starting bridge span.
        cur.genDepth = -1;
        int yOff = 0;
        for (int i = 0; i < spanCount; i++) {
            if (rand.nextBoolean()) {
                cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, yOff, -4), "bridge_piece", rot, true));
                yOff = 0;
            } else {
                if (rand.nextBoolean()) {
                    cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, yOff, -4), "bridge_steep_stairs", rot, true));
                } else {
                    cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, yOff, -8), "bridge_gentle_stairs", rot, true));
                }
                yOff = 4;
            }
        }
        if (!sc.shipCreated && rand.nextInt(10 - depth) == 0) {
            addHelper(out, addPiece(
                    sc.blockLookup, cur,
                    new BlockPos(-8 + rand.nextInt(8), yOff, -70 + rand.nextInt(10)),
                    "ship", rot, true
            ));
            sc.shipCreated = true;
        } else if (!recursiveChildren(sc, SectionKind.HOUSE_TOWER, depth + 1, cur, new BlockPos(-3, yOff + 1, -11), out, rand)) {
            return false;
        }
        cur = addHelper(out, addPiece(
                sc.blockLookup, cur, new BlockPos(4, yOff, 0), "bridge_end", rot.getRotated(Rotation.CLOCKWISE_180), true
        ));
        cur.genDepth = -1;
        return true;
    }

    private static boolean generateFatTower(
            SimContext sc,
            int depth,
            SimPiece parent,
            List<SimPiece> out,
            RandomSource rand
    ) {
        Rotation rot = parent.rotation();
        SimPiece cur = addHelper(out, addPiece(sc.blockLookup, parent, new BlockPos(-3, 4, -3), "fat_tower_base", rot, true));
        cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, 4, 0), "fat_tower_middle", rot, true));
        for (int j = 0; j < 2; j++) {
            if (rand.nextInt(3) == 0) {
                break;
            }
            cur = addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(0, 8, 0), "fat_tower_middle", rot, true));
            for (int i = 0; i < FAT_TOWER_BRIDGES.size(); i++) {
                BridgeOffset b = FAT_TOWER_BRIDGES.get(i);
                if (rand.nextBoolean()) {
                    SimPiece end = addHelper(out, addPiece(
                            sc.blockLookup, cur, b.pos(), "bridge_end", rot.getRotated(b.rot()), true
                    ));
                    recursiveChildren(sc, SectionKind.TOWER_BRIDGE, depth + 1, end, null, out, rand);
                }
            }
        }
        addHelper(out, addPiece(sc.blockLookup, cur, new BlockPos(-2, 8, -2), "fat_tower_top", rot, true));
        return true;
    }
}
