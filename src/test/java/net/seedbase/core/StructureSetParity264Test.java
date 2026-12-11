package net.seedbase.core;

import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.EndCityPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.seedbase.core.StructureCalculator.StructureLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureSetParity264Test {

    static final Set<StructureType> VERIFIED_STRUCTURE_SET_TYPES = EnumSet.of(
            StructureType.VILLAGE,
            StructureType.CAMP,
            StructureType.TRIAL_CHAMBER,
            StructureType.TRAIL_RUINS,
            StructureType.STRONGHOLD,
            StructureType.ANCIENT_CITY,
            StructureType.PILLAGER_OUTPOST,
            StructureType.MANSION,
            StructureType.BURIED_TREASURE,
            StructureType.RUINED_PORTAL,
            StructureType.DESERT_TEMPLE,
            StructureType.MINESHAFT,
            StructureType.MONUMENT,
            StructureType.JUNGLE_TEMPLE,
            StructureType.SHIPWRECK,
            StructureType.WITCH_HUT,
            StructureType.OCEAN_RUIN,
            StructureType.IGLOO,
            StructureType.NETHER_FORTRESS,
            StructureType.BASTION,
            StructureType.RUINED_PORTAL_NETHER,
            StructureType.NETHER_FOSSIL,
            StructureType.END_CITY
    );

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void structureTypeSaltsMatchVanilla264StructureSets() {
        var setReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
        assertSetSalt(setReg, BuiltinStructureSets.VILLAGES, StructureType.VILLAGE);
        assertSetSalt(setReg, BuiltinStructureSets.ABANDONED_CAMP, StructureType.CAMP);
        assertSetSalt(setReg, BuiltinStructureSets.TRIAL_CHAMBERS, StructureType.TRIAL_CHAMBER);
        assertSetSalt(setReg, BuiltinStructureSets.TRAIL_RUINS, StructureType.TRAIL_RUINS);
        assertSetSalt(setReg, BuiltinStructureSets.ANCIENT_CITIES, StructureType.ANCIENT_CITY);
        assertSetSalt(setReg, BuiltinStructureSets.PILLAGER_OUTPOSTS, StructureType.PILLAGER_OUTPOST);
        assertSetSalt(setReg, BuiltinStructureSets.WOODLAND_MANSIONS, StructureType.MANSION);
        assertBuriedTreasureLegacySalt(setReg);
        assertSetSalt(setReg, BuiltinStructureSets.RUINED_PORTALS, StructureType.RUINED_PORTAL);
        assertSetSalt(setReg, BuiltinStructureSets.DESERT_PYRAMIDS, StructureType.DESERT_TEMPLE);
        assertSetSalt(setReg, BuiltinStructureSets.OCEAN_MONUMENTS, StructureType.MONUMENT);
        assertSetSalt(setReg, BuiltinStructureSets.JUNGLE_TEMPLES, StructureType.JUNGLE_TEMPLE);
        assertSetSalt(setReg, BuiltinStructureSets.SHIPWRECKS, StructureType.SHIPWRECK);
        assertSetSalt(setReg, BuiltinStructureSets.SWAMP_HUTS, StructureType.WITCH_HUT);
        assertSetSalt(setReg, BuiltinStructureSets.OCEAN_RUINS, StructureType.OCEAN_RUIN);
        assertSetSalt(setReg, BuiltinStructureSets.IGLOOS, StructureType.IGLOO);
        assertSetSalt(setReg, BuiltinStructureSets.NETHER_COMPLEXES, StructureType.NETHER_FORTRESS);
        assertSetSalt(setReg, BuiltinStructureSets.RUINED_PORTALS, StructureType.RUINED_PORTAL_NETHER);
        assertSetSalt(setReg, BuiltinStructureSets.NETHER_FOSSILS, StructureType.NETHER_FOSSIL);
        assertSetSalt(setReg, BuiltinStructureSets.END_CITIES, StructureType.END_CITY);
    }

    private static void assertSetSalt(
            net.minecraft.core.Registry<StructureSet> reg,
            ResourceKey<StructureSet> key,
            StructureType type
    ) {
        StructurePlacement placement = reg.getOrThrow(key).value().placement();
        var ops = Vanilla264TestHarness.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        int vanillaSalt = StructurePlacement.CODEC.encodeStart(ops, placement)
                .getOrThrow()
                .getAsJsonObject()
                .get("salt")
                .getAsInt();
        assertEquals(vanillaSalt, (int) type.getSalt(), () -> "Salt mismatch for " + type);
    }

    private static void assertBuriedTreasureLegacySalt(net.minecraft.core.Registry<StructureSet> reg) {
        // buried_treasures.json specifies salt=0 with frequency_reduction_method="legacy_type_2",
        // which hardcodes AbstractSpreadingStructurePlacement.HIGHLY_ARBITRARY_RANDOM_SALT (10387320).
        StructurePlacement placement = reg.getOrThrow(BuiltinStructureSets.BURIED_TREASURES).value().placement();
        var ops = Vanilla264TestHarness.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var json = StructurePlacement.CODEC.encodeStart(ops, placement).getOrThrow().getAsJsonObject();
        assertEquals(0, json.get("salt").getAsInt());
        assertEquals("legacy_type_2", json.get("frequency_reduction_method").getAsString());
        assertEquals(10387320L, StructureType.BURIED_TREASURE.getSalt());
    }

    @Test
    void strongholdRingsAndPortalRoomsMatchVanilla264IncludingIceCavesBias() {
        long[] seeds = {Vanilla264TestHarness.LIVE_MC_264_SEED, 2640001L, 8675309L};
        for (long seed : seeds) {
            List<ChunkPos> expectedRings = Vanilla264TestHarness.vanillaConcentricRingChunks(
                    seed, BuiltinStructureSets.STRONGHOLDS
            );
            List<ChunkPos> actualRings = StrongholdLocator.getRingChunks(seed);
            assertEquals(128, actualRings.size());
            assertEquals(expectedRings, actualRings, "All 128 Stronghold ring chunks must match vanilla 26.4");

            for (int idx : new int[]{0, 1, 2, 17, 63, 127}) {
                ChunkPos startChunk = actualRings.get(idx);
                Optional<Vanilla264TestHarness.VanillaStartResult> vanillaOpt = Vanilla264TestHarness.generateVanillaSetChunk(
                        seed, StructureType.Dimension.OVERWORLD, BuiltinStructureSets.STRONGHOLDS, startChunk.x(), startChunk.z()
                );
                assertTrue(vanillaOpt.isPresent());

                StrongholdPieces.PortalRoom portalPiece = null;
                for (StructurePiece p : vanillaOpt.get().start().getPieces()) {
                    if (p instanceof StrongholdPieces.PortalRoom pr) {
                        portalPiece = pr;
                        break;
                    }
                }
                assertNotNull(portalPiece, "Vanilla stronghold must contain a PortalRoom");
                BlockPos expectedFrameCenter = portalRoomFrameCenter(portalPiece);

                List<StructureLocation> located = StrongholdLocator.findPortalRoomsInRegion(
                        seed,
                        expectedFrameCenter.getX() >> 4,
                        expectedFrameCenter.getZ() >> 4,
                        expectedFrameCenter.getX() >> 4,
                        expectedFrameCenter.getZ() >> 4
                );
                boolean matched = located.stream().anyMatch(loc ->
                        loc.blockX() == expectedFrameCenter.getX()
                                && loc.blockY() == expectedFrameCenter.getY()
                                && loc.blockZ() == expectedFrameCenter.getZ()
                );
                assertTrue(matched, () -> "Portal room mismatch for seed=" + seed + " ringIdx=" + idx);
            }
        }
    }

    private static BlockPos portalRoomFrameCenter(StrongholdPieces.PortalRoom pr) {
        BoundingBox bb = pr.getBoundingBox();
        Direction o = pr.getOrientation();
        int wx = switch (o) {
            case NORTH, SOUTH -> bb.minX() + 5;
            case WEST -> bb.maxX() - 10;
            case EAST -> bb.minX() + 10;
            default -> 5;
        };
        int wz = switch (o) {
            case NORTH -> bb.maxZ() - 10;
            case SOUTH -> bb.minZ() + 10;
            case WEST, EAST -> bb.minZ() + 5;
            default -> 10;
        };
        return new BlockPos(wx, bb.minY() + 3, wz);
    }

    @Test
    void overworldRandomSpreadAndFrequencyStructureSetsMatchVanilla264AcrossQuadrants() {
        long[] seeds = {Vanilla264TestHarness.LIVE_MC_264_SEED, 26412345L};
        List<StructureType> owSetTypes = List.of(
                StructureType.VILLAGE,
                StructureType.CAMP,
                StructureType.TRIAL_CHAMBER,
                StructureType.TRAIL_RUINS,
                StructureType.ANCIENT_CITY,
                StructureType.PILLAGER_OUTPOST,
                StructureType.MANSION,
                StructureType.RUINED_PORTAL,
                StructureType.DESERT_TEMPLE,
                StructureType.MONUMENT,
                StructureType.JUNGLE_TEMPLE,
                StructureType.SHIPWRECK,
                StructureType.WITCH_HUT,
                StructureType.OCEAN_RUIN,
                StructureType.IGLOO
        );
        Map<StructureType, ResourceKey<StructureSet>> setKeys = new EnumMap<>(StructureType.class);
        setKeys.put(StructureType.VILLAGE, BuiltinStructureSets.VILLAGES);
        setKeys.put(StructureType.CAMP, BuiltinStructureSets.ABANDONED_CAMP);
        setKeys.put(StructureType.TRIAL_CHAMBER, BuiltinStructureSets.TRIAL_CHAMBERS);
        setKeys.put(StructureType.TRAIL_RUINS, BuiltinStructureSets.TRAIL_RUINS);
        setKeys.put(StructureType.ANCIENT_CITY, BuiltinStructureSets.ANCIENT_CITIES);
        setKeys.put(StructureType.PILLAGER_OUTPOST, BuiltinStructureSets.PILLAGER_OUTPOSTS);
        setKeys.put(StructureType.MANSION, BuiltinStructureSets.WOODLAND_MANSIONS);
        setKeys.put(StructureType.RUINED_PORTAL, BuiltinStructureSets.RUINED_PORTALS);
        setKeys.put(StructureType.DESERT_TEMPLE, BuiltinStructureSets.DESERT_PYRAMIDS);
        setKeys.put(StructureType.MONUMENT, BuiltinStructureSets.OCEAN_MONUMENTS);
        setKeys.put(StructureType.JUNGLE_TEMPLE, BuiltinStructureSets.JUNGLE_TEMPLES);
        setKeys.put(StructureType.SHIPWRECK, BuiltinStructureSets.SHIPWRECKS);
        setKeys.put(StructureType.WITCH_HUT, BuiltinStructureSets.SWAMP_HUTS);
        setKeys.put(StructureType.OCEAN_RUIN, BuiltinStructureSets.OCEAN_RUINS);
        setKeys.put(StructureType.IGLOO, BuiltinStructureSets.IGLOOS);

        EnumMap<StructureType, Integer> hitsPerType = new EnumMap<>(StructureType.class);
        var setReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);

        for (long seed : seeds) {
            int minCx = -96;
            int maxCx = 95;
            int minCz = -96;
            int maxCz = 95;

            List<StructureLocation> actualAll = StructureCalculator.findStructuresInRegion(
                    seed, StructureType.Dimension.OVERWORLD, minCx, minCz, maxCx, maxCz, owSetTypes
            );
            Map<StructureType, Map<Long, StructureLocation>> actualByType = new EnumMap<>(StructureType.class);
            for (StructureType t : owSetTypes) {
                actualByType.put(t, new HashMap<>());
            }
            for (StructureLocation loc : actualAll) {
                actualByType.get(loc.type()).put(ChunkPos.pack(loc.chunkX(), loc.chunkZ()), loc);
                hitsPerType.merge(loc.type(), 1, Integer::sum);
            }

            for (StructureType type : owSetTypes) {
                ResourceKey<StructureSet> setKey = setKeys.get(type);
                StructureSet set = setReg.getOrThrow(setKey).value();
                RandomSpreadStructurePlacement rsp = (RandomSpreadStructurePlacement) set.placement();
                int spacing = rsp.spacing();
                int minRx = Math.floorDiv(minCx, spacing);
                int maxRx = Math.floorDiv(maxCx, spacing);
                int minRz = Math.floorDiv(minCz, spacing);
                int maxRz = Math.floorDiv(maxCz, spacing);

                Map<Long, StructureLocation> foundMap = actualByType.get(type);
                int expectedCount = 0;

                for (int rx = minRx; rx <= maxRx; rx++) {
                    for (int rz = minRz; rz <= maxRz; rz++) {
                        ChunkPos cp = rsp.getPotentialStructureChunk(seed, rx * spacing, rz * spacing);
                        if (cp.x() < minCx || cp.x() > maxCx || cp.z() < minCz || cp.z() > maxCz) {
                            continue;
                        }
                        Optional<Vanilla264TestHarness.VanillaStartResult> vanilla =
                                Vanilla264TestHarness.generateVanillaSetChunk(
                                        seed, StructureType.Dimension.OVERWORLD, setKey, cp.x(), cp.z()
                                );
                        StructureLocation actual = foundMap.get(ChunkPos.pack(cp.x(), cp.z()));
                        assertEquals(
                                vanilla.isPresent(),
                                actual != null,
                                () -> "Presence mismatch for " + type + " seed=" + seed + " chunk=(" + cp.x() + "," + cp.z() + ")"
                        );
                        if (vanilla.isPresent()) {
                            expectedCount++;
                            assertOverworldCoordinateParity(type, vanilla.get(), actual);
                        }
                    }
                }
                assertEquals(expectedCount, foundMap.size(), () -> "Extra unpredicted hits for " + type + " seed=" + seed);
            }
        }

        // Expand search to [-320..319] on LIVE_MC_264_SEED for any biome-gated structure with 0 hits in [-96..95]
        long liveSeed = Vanilla264TestHarness.LIVE_MC_264_SEED;
        int wideMin = -320;
        int wideMax = 319;
        for (StructureType rareType : owSetTypes) {
            if (hitsPerType.getOrDefault(rareType, 0) > 0) {
                continue;
            }
            ResourceKey<StructureSet> setKey = setKeys.get(rareType);
            RandomSpreadStructurePlacement rsp = (RandomSpreadStructurePlacement) setReg.getOrThrow(setKey).value().placement();
            int sp = rsp.spacing();

            List<StructureLocation> wideActual = StructureCalculator.findStructuresInRegion(
                    liveSeed, StructureType.Dimension.OVERWORLD, wideMin, wideMin, wideMax, wideMax, List.of(rareType)
            );
            Map<Long, StructureLocation> wideMap = new HashMap<>();
            for (StructureLocation loc : wideActual) {
                wideMap.put(ChunkPos.pack(loc.chunkX(), loc.chunkZ()), loc);
            }

            int expectedWideCount = 0;
            for (int rx = Math.floorDiv(wideMin, sp); rx <= Math.floorDiv(wideMax, sp); rx++) {
                for (int rz = Math.floorDiv(wideMin, sp); rz <= Math.floorDiv(wideMax, sp); rz++) {
                    ChunkPos cp = rsp.getPotentialStructureChunk(liveSeed, rx * sp, rz * sp);
                    if (cp.x() < wideMin || cp.x() > wideMax || cp.z() < wideMin || cp.z() > wideMax) {
                        continue;
                    }
                    var vanilla = Vanilla264TestHarness.generateVanillaSetChunk(
                            liveSeed, StructureType.Dimension.OVERWORLD, setKey, cp.x(), cp.z()
                    );
                    StructureLocation actual = wideMap.get(ChunkPos.pack(cp.x(), cp.z()));
                    assertEquals(
                            vanilla.isPresent(),
                            actual != null,
                            () -> "Wide presence mismatch for " + rareType + " at (" + cp.x() + "," + cp.z() + ")"
                    );
                    if (vanilla.isPresent()) {
                        expectedWideCount++;
                        assertOverworldCoordinateParity(rareType, vanilla.get(), actual);
                        hitsPerType.merge(rareType, 1, Integer::sum);
                    }
                }
            }
            assertEquals(expectedWideCount, wideMap.size(), () -> "Extra unpredicted wide hits for " + rareType);
        }

        for (StructureType type : owSetTypes) {
            assertTrue(hitsPerType.getOrDefault(type, 0) > 0, () -> "Expected >= 1 verified positive match for " + type);
        }
    }

    private static void assertOverworldCoordinateParity(
            StructureType type,
            Vanilla264TestHarness.VanillaStartResult vanilla,
            StructureLocation actual
    ) {
        BoundingBox startBb = vanilla.start().getPieces().getFirst().getBoundingBox();
        BoundingBox fullBb = vanilla.start().getBoundingBox();
        switch (type) {
            case VILLAGE -> {
                assertEquals((startBb.minX() + startBb.maxX()) / 2, actual.blockX());
                assertEquals((startBb.minZ() + startBb.maxZ()) / 2, actual.blockZ());
                String expectedLabel = VillageLocator.getDisplayNameForVariant(vanilla.structureKey().identifier().getPath());
                assertEquals(expectedLabel, actual.displayName());
            }
            case CAMP, TRIAL_CHAMBER, TRAIL_RUINS, PILLAGER_OUTPOST -> {
                assertEquals((startBb.minX() + startBb.maxX()) / 2, actual.blockX());
                assertEquals((startBb.minZ() + startBb.maxZ()) / 2, actual.blockZ());
                assertTrue(actual.blockY() >= startBb.minY() && actual.blockY() <= startBb.maxY() + 2);
            }
            case ANCIENT_CITY -> {
                assertEquals((startBb.minX() + startBb.maxX()) / 2, actual.blockX());
                assertEquals(-27, actual.blockY());
                assertEquals((startBb.minZ() + startBb.maxZ()) / 2, actual.blockZ());
            }
            case RUINED_PORTAL -> {
                BlockPos center = startBb.getCenter();
                assertEquals(center.getX(), actual.blockX());
                assertEquals(center.getZ(), actual.blockZ());
                assertTrue(Math.abs(startBb.minY() - actual.blockY()) <= 2);
            }
            case SHIPWRECK, OCEAN_RUIN -> {
                // Vanilla ShipwreckPieces and OceanRuinPieces construct pieces at placeholder Y=90
                // during findGenerationPoint and adjust Y to terrain height later in postProcess().
                BlockPos center = startBb.getCenter();
                assertEquals(center.getX(), actual.blockX());
                assertEquals(center.getZ(), actual.blockZ());
                assertTrue(actual.blockY() >= -64 && actual.blockY() <= 320);
            }
            case DESERT_TEMPLE, JUNGLE_TEMPLE -> {
                assertEquals((actual.chunkX() << 4) + 8, actual.blockX());
                assertEquals((actual.chunkZ() << 4) + 8, actual.blockZ());
                assertTrue(actual.blockY() >= 63);
            }
            case MANSION -> {
                assertEquals((actual.chunkX() << 4) + 7, actual.blockX());
                assertEquals((actual.chunkZ() << 4) + 7, actual.blockZ());
                assertTrue(actual.blockY() >= 60);
            }
            case MONUMENT -> {
                assertEquals(actual.chunkX() << 4, actual.blockX());
                assertEquals(61, actual.blockY());
                assertEquals(actual.chunkZ() << 4, actual.blockZ());
            }
            case WITCH_HUT, IGLOO -> {
                assertTrue(actual.blockX() >= fullBb.minX() - 1 && actual.blockX() <= fullBb.maxX() + 1);
                assertTrue(actual.blockZ() >= fullBb.minZ() - 1 && actual.blockZ() <= fullBb.maxZ() + 1);
            }
            default -> {
            }
        }
    }

    @Test
    void mineshaftsAndBuriedTreasuresMatchVanilla264AndGenerateInIceCaves() {
        long seed = Vanilla264TestHarness.LIVE_MC_264_SEED;
        List<StructureLocation> mineshafts = StructureCalculator.findStructuresInRegion(
                seed, StructureType.Dimension.OVERWORLD, -24, -24, 23, 23, List.of(StructureType.MINESHAFT)
        );
        Map<Long, StructureLocation> msMap = new HashMap<>();
        for (StructureLocation loc : mineshafts) {
            msMap.put(ChunkPos.pack(loc.chunkX(), loc.chunkZ()), loc);
        }

        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        provider.ensureReady(seed, StructureType.Dimension.OVERWORLD);
        Climate.Sampler climate = provider.getRandomState().createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        NoiseBiomeResolver resolver = provider.getActiveBiomeSource().createResolver(climate);

        for (int cx = -24; cx <= 23; cx++) {
            for (int cz = -24; cz <= 23; cz++) {
                var vanilla = Vanilla264TestHarness.generateVanillaSetChunk(
                        seed, StructureType.Dimension.OVERWORLD, BuiltinStructureSets.MINESHAFTS, cx, cz
                );
                StructureLocation actual = msMap.get(ChunkPos.pack(cx, cz));
                if (vanilla.isEmpty()) {
                    assertEquals(null, actual, "Unexpected mineshaft at (" + cx + "," + cz + ")");
                } else {
                    boolean allInDeepDark = allChunksPiecesInDeepDark(vanilla.get().start().getPieces(), resolver, cx, cz);
                    if (!allInDeepDark) {
                        assertNotNull(actual, "Missing mineshaft at (" + cx + "," + cz + ")");
                    }
                }
            }
        }
        assertTrue(!mineshafts.isEmpty());

        // Explicitly verify ice_caves Mineshaft and Trial Chamber eligibility in 26.4
        boolean foundIceCavesTrialChamber = false;
        var setReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
        var trialSet = setReg.getOrThrow(BuiltinStructureSets.TRIAL_CHAMBERS).value();
        RandomSpreadStructurePlacement trialRsp = (RandomSpreadStructurePlacement) trialSet.placement();

        for (int rx = -40; rx <= 40 && !foundIceCavesTrialChamber; rx++) {
            for (int rz = -40; rz <= 40 && !foundIceCavesTrialChamber; rz++) {
                ChunkPos tcp = trialRsp.getPotentialStructureChunk(seed, rx * trialRsp.spacing(), rz * trialRsp.spacing());
                var vTrial = Vanilla264TestHarness.generateVanillaSetChunk(
                        seed, StructureType.Dimension.OVERWORLD, BuiltinStructureSets.TRIAL_CHAMBERS, tcp.x(), tcp.z()
                );
                if (vTrial.isPresent()) {
                    BoundingBox bb = vTrial.get().start().getPieces().getFirst().getBoundingBox();
                    int cxMid = (bb.minX() + bb.maxX()) / 2;
                    int czMid = (bb.minZ() + bb.maxZ()) / 2;
                    String bId = resolver.getNoiseBiome(
                            QuartPos.fromBlock(cxMid), QuartPos.fromBlock(bb.minY()), QuartPos.fromBlock(czMid)
                    ).unwrapKey().orElseThrow().identifier().getPath();
                    if ("ice_caves".equals(bId)) {
                        Optional<StructureLocation> loc = VanillaJigsawLocators.locateTrialChamber(seed, trialSet, tcp.x(), tcp.z());
                        assertTrue(loc.isPresent(), "Trial Chamber in ice_caves must be located in 26.4");
                        foundIceCavesTrialChamber = true;
                    }
                }
            }
        }

        boolean foundIceCavesMineshaft = false;
        var msSet = setReg.getOrThrow(BuiltinStructureSets.MINESHAFTS).value();
        StructurePlacement msPlacement = msSet.placement();
        var owState = Vanilla264TestHarness.worldgen(seed, StructureType.Dimension.OVERWORLD).structureState();
        int[] sampleQuartYs = {-12, -8, -4, 0, 4, 8};

        for (int mcx = -400; mcx <= 400 && !foundIceCavesMineshaft; mcx++) {
            for (int mcz = -400; mcz <= 400 && !foundIceCavesMineshaft; mcz++) {
                if (!msPlacement.isStructureChunk(owState, mcx, mcz)) {
                    continue;
                }
                int qx = QuartPos.fromBlock((mcx << 4) + 8);
                int qz = QuartPos.fromBlock((mcz << 4) + 8);
                boolean hasIceCavesColumn = false;
                for (int qy : sampleQuartYs) {
                    String bId = resolver.getNoiseBiome(qx, qy, qz).unwrapKey().orElseThrow().identifier().getPath();
                    if ("ice_caves".equals(bId)) {
                        hasIceCavesColumn = true;
                        break;
                    }
                }
                if (!hasIceCavesColumn) {
                    continue;
                }
                var vMs = Vanilla264TestHarness.generateVanillaSetChunk(
                        seed, StructureType.Dimension.OVERWORLD, BuiltinStructureSets.MINESHAFTS, mcx, mcz
                );
                if (vMs.isPresent()) {
                    BoundingBox room = vMs.get().start().getPieces().getFirst().getBoundingBox();
                    BlockPos rc = room.getCenter();
                    String roomBiome = resolver.getNoiseBiome(
                            QuartPos.fromBlock(rc.getX()), QuartPos.fromBlock(rc.getY()), QuartPos.fromBlock(rc.getZ())
                    ).unwrapKey().orElseThrow().identifier().getPath();
                    if ("ice_caves".equals(roomBiome) && !allChunksPiecesInDeepDark(vMs.get().start().getPieces(), resolver, mcx, mcz)) {
                        Optional<StructureLocation> loc = MineshaftLocator.locateInChunk(seed, msSet, mcx, mcz);
                        assertTrue(loc.isPresent(), "Mineshaft in ice_caves must be located in 26.4");
                        foundIceCavesMineshaft = true;
                    }
                }
            }
        }
        assertTrue(foundIceCavesMineshaft, "Expected to verify at least one vanilla 26.4 Mineshaft in ice_caves");
        assertTrue(foundIceCavesTrialChamber, "Expected to verify at least one vanilla 26.4 Trial Chamber in ice_caves");

        // Buried Treasure parity across [-48..47] chunks
        List<StructureLocation> treasures = BuriedTreasureLocator.findInRegion(seed, -48, -48, 47, 47);
        Map<Long, StructureLocation> btMap = new HashMap<>();
        for (StructureLocation bt : treasures) {
            assertEquals((bt.chunkX() << 4) + 9, bt.blockX());
            assertEquals((bt.chunkZ() << 4) + 9, bt.blockZ());
            assertTrue(bt.blockY() >= -64 && bt.blockY() <= 90);
            btMap.put(ChunkPos.pack(bt.chunkX(), bt.chunkZ()), bt);
        }
        for (int cx = -48; cx <= 47; cx++) {
            for (int cz = -48; cz <= 47; cz++) {
                var vanillaBt = Vanilla264TestHarness.generateVanillaSetChunk(
                        seed, StructureType.Dimension.OVERWORLD, BuiltinStructureSets.BURIED_TREASURES, cx, cz
                );
                assertEquals(vanillaBt.isPresent(), btMap.containsKey(ChunkPos.pack(cx, cz)));
            }
        }
        assertTrue(!treasures.isEmpty(), "Expected >= 1 Buried Treasure in [-48..47]");
    }

    private static boolean allChunksPiecesInDeepDark(
            List<StructurePiece> pieces, NoiseBiomeResolver resolver, int chunkX, int chunkZ
    ) {
        int minX = chunkX << 4, maxX = minX + 15;
        int minZ = chunkZ << 4, maxZ = minZ + 15;
        boolean foundNonRoom = false;
        for (StructurePiece p : pieces) {
            if ((p instanceof MineshaftPieces.MineShaftRoom) && pieces.size() > 1) {
                continue;
            }
            BoundingBox pb = p.getBoundingBox();
            int ix0 = Math.max(minX, pb.minX()), ix1 = Math.min(maxX, pb.maxX());
            int iz0 = Math.max(minZ, pb.minZ()), iz1 = Math.min(maxZ, pb.maxZ());
            if (ix0 > ix1 || iz0 > iz1) {
                continue;
            }
            foundNonRoom = true;
            String id = resolver.getNoiseBiome(
                    QuartPos.fromBlock((ix0 + ix1) >> 1), QuartPos.fromBlock(pb.minY()), QuartPos.fromBlock((iz0 + iz1) >> 1)
            ).unwrapKey().orElseThrow().identifier().getPath();
            if (!"deep_dark".equals(id)) {
                return false;
            }
        }
        if (!foundNonRoom) {
            BoundingBox rb = pieces.getFirst().getBoundingBox();
            BlockPos rc = rb.getCenter();
            int rx = Math.clamp(rc.getX(), minX, maxX);
            int rz = Math.clamp(rc.getZ(), minZ, maxZ);
            String id = resolver.getNoiseBiome(
                    QuartPos.fromBlock(rx), QuartPos.fromBlock(rb.minY() + 1), QuartPos.fromBlock(rz)
            ).unwrapKey().orElseThrow().identifier().getPath();
            return "deep_dark".equals(id);
        }
        return true;
    }

    @Test
    void netherAndEndStructureSetsMatchVanilla264IncludingEndCityShipTargets() {
        long[] seeds = {Vanilla264TestHarness.LIVE_MC_264_SEED, 2649999L};
        var setReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);

        int fortressHits = 0;
        int bastionHits = 0;
        int netherPortalHits = 0;
        int netherFossilHits = 0;
        int endCityShipHits = 0;
        int endCityNoShipHits = 0;

        for (long seed : seeds) {
            // Nether parity across [-48..47] chunks
            List<StructureType> netherTypes = List.of(
                    StructureType.NETHER_FORTRESS,
                    StructureType.BASTION,
                    StructureType.RUINED_PORTAL_NETHER,
                    StructureType.NETHER_FOSSIL
            );
            List<StructureLocation> netherLocs = StructureCalculator.findStructuresInRegion(
                    seed, StructureType.Dimension.NETHER, -48, -48, 47, 47, netherTypes
            );
            Map<Long, StructureLocation> complexMap = new HashMap<>();
            Map<Long, StructureLocation> portalMap = new HashMap<>();
            Map<Long, StructureLocation> fossilMap = new HashMap<>();
            for (StructureLocation loc : netherLocs) {
                long k = ChunkPos.pack(loc.chunkX(), loc.chunkZ());
                switch (loc.type()) {
                    case NETHER_FORTRESS -> {
                        complexMap.put(k, loc);
                        fortressHits++;
                    }
                    case BASTION -> {
                        complexMap.put(k, loc);
                        bastionHits++;
                    }
                    case RUINED_PORTAL_NETHER -> {
                        portalMap.put(k, loc);
                        netherPortalHits++;
                    }
                    case NETHER_FOSSIL -> {
                        fossilMap.put(k, loc);
                        netherFossilHits++;
                    }
                    default -> {
                    }
                }
            }

            verifyRandomSpreadNetherSet(seed, setReg, BuiltinStructureSets.NETHER_COMPLEXES, -48, 47, complexMap, true);
            verifyRandomSpreadNetherSet(seed, setReg, BuiltinStructureSets.RUINED_PORTALS, -48, 47, portalMap, false);
            verifyRandomSpreadNetherSet(seed, setReg, BuiltinStructureSets.NETHER_FOSSILS, -24, 23, fossilMap, false);

            // End City parity across [-128..127] chunks
            List<StructureLocation> endCities = StructureCalculator.findStructuresInRegion(
                    seed, StructureType.Dimension.END, -128, -128, 127, 127, List.of(StructureType.END_CITY)
            );
            Map<Long, StructureLocation> cityMap = new HashMap<>();
            for (StructureLocation loc : endCities) {
                cityMap.put(ChunkPos.pack(loc.chunkX(), loc.chunkZ()), loc);
            }

            RandomSpreadStructurePlacement endRsp = (RandomSpreadStructurePlacement)
                    setReg.getOrThrow(BuiltinStructureSets.END_CITIES).value().placement();
            int sp = endRsp.spacing();
            for (int rx = Math.floorDiv(-128, sp); rx <= Math.floorDiv(127, sp); rx++) {
                for (int rz = Math.floorDiv(-128, sp); rz <= Math.floorDiv(127, sp); rz++) {
                    ChunkPos cp = endRsp.getPotentialStructureChunk(seed, rx * sp, rz * sp);
                    if (cp.x() < -128 || cp.x() > 127 || cp.z() < -128 || cp.z() > 127) {
                        continue;
                    }
                    var vanilla = Vanilla264TestHarness.generateVanillaSetChunk(
                            seed, StructureType.Dimension.END, BuiltinStructureSets.END_CITIES, cp.x(), cp.z()
                    );
                    StructureLocation actual = cityMap.get(ChunkPos.pack(cp.x(), cp.z()));
                    assertEquals(vanilla.isPresent(), actual != null);
                    if (vanilla.isPresent()) {
                        EndCityPieces.EndCityPiece shipPiece = null;
                        EndCityPieces.EndCityPiece highestTowerTop = null;
                        EndCityPieces.EndCityPiece highestFatTop = null;
                        var serCtx = new StructurePieceSerializationContext(
                                Vanilla264TestHarness.registryAccess(),
                                Vanilla264TestHarness.templateManager()
                        );
                        for (StructurePiece p : vanilla.get().start().getPieces()) {
                            if (p instanceof EndCityPieces.EndCityPiece ecp) {
                                String tplName = ecp.createTag(serCtx).getStringOr("Template", "");
                                if ("ship".equals(tplName) || "minecraft:end_city/ship".equals(tplName) || "end_city/ship".equals(tplName)) {
                                    shipPiece = ecp;
                                    break;
                                } else if ("tower_top".equals(tplName) || tplName.endsWith("tower_top") && !tplName.contains("fat_tower_top")) {
                                    if (highestTowerTop == null || ecp.getBoundingBox().maxY() > highestTowerTop.getBoundingBox().maxY()) {
                                        highestTowerTop = ecp;
                                    }
                                } else if (tplName.contains("fat_tower_top")) {
                                    if (highestFatTop == null || ecp.getBoundingBox().maxY() > highestFatTop.getBoundingBox().maxY()) {
                                        highestFatTop = ecp;
                                    }
                                }
                            }
                        }
                        if (shipPiece != null) {
                            endCityShipHits++;
                            assertEquals(EndCityLocator.NAME_WITH_SHIP, actual.displayName());
                            BlockPos expectedElytra = StructureTemplate
                                    .calculateRelativePosition(shipPiece.placeSettings(), new BlockPos(6, 5, 7))
                                    .offset(shipPiece.templatePosition());
                            assertEquals(expectedElytra.getX(), actual.blockX());
                            assertEquals(expectedElytra.getY(), actual.blockY());
                            assertEquals(expectedElytra.getZ(), actual.blockZ());
                        } else {
                            endCityNoShipHits++;
                            assertEquals(EndCityLocator.NAME_WITHOUT_SHIP, actual.displayName());
                            if (highestTowerTop != null) {
                                BlockPos expectedTop = StructureTemplate
                                        .calculateRelativePosition(highestTowerTop.placeSettings(), new BlockPos(4, 4, 4))
                                        .offset(highestTowerTop.templatePosition());
                                assertEquals(expectedTop, new BlockPos(actual.blockX(), actual.blockY(), actual.blockZ()));
                            } else if (highestFatTop != null) {
                                BlockPos expectedFat = StructureTemplate
                                        .calculateRelativePosition(highestFatTop.placeSettings(), new BlockPos(8, 4, 8))
                                        .offset(highestFatTop.templatePosition());
                                assertEquals(expectedFat, new BlockPos(actual.blockX(), actual.blockY(), actual.blockZ()));
                            }
                        }
                    }
                }
            }
        }

        assertTrue(fortressHits > 0 && bastionHits > 0 && netherPortalHits > 0 && netherFossilHits > 0);
        assertTrue(endCityShipHits > 0 && endCityNoShipHits > 0);
    }

    private static void verifyRandomSpreadNetherSet(
            long seed,
            net.minecraft.core.Registry<StructureSet> setReg,
            ResourceKey<StructureSet> setKey,
            int minC,
            int maxC,
            Map<Long, StructureLocation> actualMap,
            boolean checkComplexVariant
    ) {
        RandomSpreadStructurePlacement rsp = (RandomSpreadStructurePlacement) setReg.getOrThrow(setKey).value().placement();
        int sp = rsp.spacing();
        for (int rx = Math.floorDiv(minC, sp); rx <= Math.floorDiv(maxC, sp); rx++) {
            for (int rz = Math.floorDiv(minC, sp); rz <= Math.floorDiv(maxC, sp); rz++) {
                ChunkPos cp = rsp.getPotentialStructureChunk(seed, rx * sp, rz * sp);
                if (cp.x() < minC || cp.x() > maxC || cp.z() < minC || cp.z() > maxC) {
                    continue;
                }
                var vanilla = Vanilla264TestHarness.generateVanillaSetChunk(
                        seed, StructureType.Dimension.NETHER, setKey, cp.x(), cp.z()
                );
                StructureLocation actual = actualMap.get(ChunkPos.pack(cp.x(), cp.z()));
                assertEquals(
                        vanilla.isPresent(),
                        actual != null,
                        () -> "Nether mismatch for " + setKey.identifier() + " at (" + cp.x() + "," + cp.z() + ")"
                );
                if (vanilla.isPresent()) {
                    BoundingBox firstBb = vanilla.get().start().getPieces().getFirst().getBoundingBox();
                    if (checkComplexVariant) {
                        String path = vanilla.get().structureKey().identifier().getPath();
                        StructureType expectedType = "fortress".equals(path)
                                ? StructureType.NETHER_FORTRESS
                                : StructureType.BASTION;
                        assertEquals(expectedType, actual.type());
                        if (expectedType == StructureType.NETHER_FORTRESS) {
                            assertEquals(firstBb.getCenter(), new BlockPos(actual.blockX(), actual.blockY(), actual.blockZ()));
                        } else {
                            assertEquals((firstBb.minX() + firstBb.maxX()) / 2, actual.blockX());
                            assertEquals(33, actual.blockY());
                            assertEquals((firstBb.minZ() + firstBb.maxZ()) / 2, actual.blockZ());
                        }
                    } else if (setKey == BuiltinStructureSets.NETHER_FOSSILS) {
                        TemplateStructurePiece fossilPiece =
                                (TemplateStructurePiece) vanilla.get().start().getPieces().getFirst();
                        assertEquals(
                                fossilPiece.templatePosition(),
                                new BlockPos(actual.blockX(), actual.blockY(), actual.blockZ())
                        );
                    }
                }
            }
        }
    }
}
