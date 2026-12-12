package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BiomeLocator#locate} against {@code /locate biome} on a vanilla 26.4 dedicated server (issue #33), and
 * the map's biome pins against what the map shows (issue #56). The expected results in
 * {@code locate-biome-vanilla-264.txt} were taken over RCON with
 * {@code execute in <dimension> positioned <origin> run locate biome minecraft:<biome>}.
 */
class BiomeLocate264Test {
    private static final long SEED = Vanilla264TestHarness.LIVE_MC_264_SEED;

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void biomeListsMatchWhatEachDimensionCanGenerate() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        for (StructureType.Dimension dim : StructureType.Dimension.values()) {
            assertTrue(provider.ensureReady(SEED, dim));
            Set<String> generated = new HashSet<>();
            for (Holder<Biome> h : provider.getActiveBiomeSource().possibleBiomes()) {
                generated.add(h.unwrapKey().orElseThrow().identifier().getPath());
            }
            Set<String> listed = new HashSet<>();
            for (BiomeLocator.BiomeEntry e : BiomeLocator.biomes(dim)) {
                listed.add(e.id());
                assertNotNull(BiomeLocate264Test.class.getResource("/assets/seedbase/textures/icons/biome-" + e.id().replace('_', '-') + "-icon.png"),
                        "missing icon for " + e.id());
            }
            assertEquals(generated, listed, "biome list for " + dim);
        }
        assertEquals(57 + 5 + 5, BiomeLocator.allBiomes().size());
        assertEquals("Old Growth Pine Taiga", BiomeLocator.displayName("old_growth_pine_taiga"));
        assertTrue(BiomeLocator.byId("minecraft:ice_caves").isPresent());
        assertTrue(BiomeLocator.byId("the_void").isEmpty());
    }

    /** One line of locate-biome-vanilla-264.txt; {@code result} is null when vanilla found nothing. */
    private record VanillaCase(String line, BlockPos origin, BiomeLocator.BiomeEntry biome, BlockPos result) {}

    private static List<VanillaCase> vanillaCases() throws IOException {
        List<VanillaCase> cases = new ArrayList<>();
        try (InputStream in = BiomeLocate264Test.class.getResourceAsStream("/locate-biome-vanilla-264.txt")) {
            assertNotNull(in);
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.trim().split(" ");
                StructureType.Dimension dim = switch (f[0]) {
                    case "the_nether" -> StructureType.Dimension.NETHER;
                    case "the_end" -> StructureType.Dimension.END;
                    default -> StructureType.Dimension.OVERWORLD;
                };
                BlockPos origin = new BlockPos(Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]));
                BiomeLocator.BiomeEntry biome = BiomeLocator.byId(f[4]).orElseThrow();
                assertEquals(dim, biome.dimension(), f[4]);
                BlockPos result = f[5].equals("NONE") ? null
                        : new BlockPos(Integer.parseInt(f[5]), Integer.parseInt(f[6]), Integer.parseInt(f[7]));
                cases.add(new VanillaCase(line, origin, biome, result));
            }
        }
        return cases;
    }

    @Test
    void locateMatchesLocateBiome() throws IOException {
        List<String> mismatches = new ArrayList<>();
        List<VanillaCase> cases = vanillaCases();
        for (VanillaCase c : cases) {
            Optional<BlockPos> found = BiomeLocator.locate(SEED, c.biome(), c.origin());
            if (!Objects.equals(c.result(), found.orElse(null))) {
                mismatches.add(c.line() + " -> mod " + found.map(BlockPos::toShortString).orElse("NONE"));
            }
        }
        assertEquals(305, cases.size());
        assertTrue(mismatches.isEmpty(), mismatches.size() + " of " + cases.size() + " differ from /locate biome:\n" + String.join("\n", mismatches));
    }

    @Test
    void spiralOrderFollowsTheLocateSpiral() {
        long previous = -1;
        for (BlockPos p : BlockPos.spiralAround(BlockPos.ZERO, 24, Direction.EAST, Direction.SOUTH)) {
            if (Math.max(Math.abs(p.getX()), Math.abs(p.getZ())) > 24) break;
            long order = BiomeLocator.spiralOrder(p.getX(), p.getZ());
            assertTrue(order > previous, "spiral order goes back at " + p.toShortString());
            previous = order;
        }
    }

    private static final BlockPos PIN_ORIGIN = new BlockPos(-2354, 70, 1921);
    private static final int PIN_BOX = 3000;

    private static List<BiomeLocator.BiomePin> overworldPins(BlockPos origin) {
        return BiomeLocator.locateAll(SEED, BiomeLocator.biomes(StructureType.Dimension.OVERWORLD), origin,
                PIN_ORIGIN.getX() - PIN_BOX, PIN_ORIGIN.getZ() - PIN_BOX, PIN_ORIGIN.getX() + PIN_BOX, PIN_ORIGIN.getZ() + PIN_BOX, () -> false);
    }

    /** Every pin stands on a block of its own biome as the map and F3 show it, not on a river or shore next to it. */
    @Test
    void everyPinShowsItsBiomeOnTheMap() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        assertTrue(provider.ensureReady(SEED, StructureType.Dimension.OVERWORLD));
        var resolver = provider.getActiveBiomeSource().createCachingResolver(provider.getRandomState());
        BiomeManager fuzzy = new BiomeManager(resolver::getNoiseBiome, BiomeManager.obfuscateSeed(SEED));
        List<BiomeLocator.BiomePin> pins = overworldPins(PIN_ORIGIN);
        Map<BiomeLocator.BiomeEntry, Integer> perBiome = new LinkedHashMap<>();
        List<String> wrong = new ArrayList<>();
        for (BiomeLocator.BiomePin pin : pins) {
            BlockPos p = pin.pos();
            int y = BiomeLocator.isCaveBiome(pin.biome()) ? p.getY() : WorldTerrainProvider.tileBiomeY(StructureType.Dimension.OVERWORLD);
            Holder<Biome> shown = fuzzy.getBiome(new BlockPos(p.getX(), y, p.getZ()));
            if (!shown.is(pin.biome().key())) {
                wrong.add(pin.biome().id() + " pin " + p.toShortString() + " shows " + shown.unwrapKey().orElseThrow().identifier());
            }
            perBiome.merge(pin.biome(), 1, Integer::sum);
        }
        assertTrue(wrong.isEmpty(), wrong.size() + " of " + pins.size() + " pins stand on another biome:\n" + String.join("\n", wrong));
        assertTrue(perBiome.getOrDefault(BiomeLocator.byId("plains").orElseThrow(), 0) > 1, "plains: " + perBiome);
        assertTrue(perBiome.keySet().stream().anyMatch(BiomeLocator::isCaveBiome), "cave biomes are pinned too: " + perBiome);
    }

    /** Pins depend on the seed and the searched area only, so walking around does not move them. */
    @Test
    void pinsDoNotMoveWithThePlayer() {
        List<BiomeLocator.BiomePin> here = overworldPins(PIN_ORIGIN).stream()
                .filter(p -> !BiomeLocator.isCaveBiome(p.biome())).toList();
        List<BiomeLocator.BiomePin> walked = overworldPins(PIN_ORIGIN.offset(7, 45, -13)).stream()
                .filter(p -> !BiomeLocator.isCaveBiome(p.biome())).toList();
        assertEquals(here, walked);
    }

    /**
     * Each pin is on the deepest column of its patch: no column of the same patch, among the columns the map
     * reads 32 blocks apart, is further from every other biome. Only patches well inside the box are checked.
     */
    @Test
    void pinsSitOnTheDeepestColumnOfTheirPatch() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        assertTrue(provider.ensureReady(SEED, StructureType.Dimension.OVERWORLD));
        var resolver = provider.getActiveBiomeSource().createCachingResolver(provider.getRandomState());
        int mapQY = net.minecraft.core.QuartPos.fromBlock(WorldTerrainProvider.tileBiomeY(StructureType.Dimension.OVERWORLD));
        int a0 = Math.floorDiv(PIN_ORIGIN.getX() - PIN_BOX, 32) - 16, b0 = Math.floorDiv(PIN_ORIGIN.getZ() - PIN_BOX, 32) - 16;
        int n = (2 * PIN_BOX) / 32 + 33;
        String[][] grid = new String[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                grid[i][j] = resolver.getNoiseBiome((a0 + i) * 8, mapQY, (b0 + j) * 8).unwrapKey().orElseThrow().identifier().getPath();
            }
        }
        int checked = 0;
        List<String> shallow = new ArrayList<>();
        for (BiomeLocator.BiomePin pin : overworldPins(PIN_ORIGIN)) {
            if (BiomeLocator.isCaveBiome(pin.biome())) continue;
            String id = pin.biome().id();
            int pi = Math.round((pin.pos().getX() - a0 * 32) / 32f), pj = Math.round((pin.pos().getZ() - b0 * 32) / 32f);
            if (!id.equals(grid[pi][pj])) continue; // nudged off a rim column by the fuzzy zoom
            // Flood the patch; skip it if it reaches the edge of the sampled grid.
            boolean[][] in = new boolean[n][n];
            java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>();
            queue.add(new int[]{pi, pj});
            in[pi][pj] = true;
            boolean touchesEdge = false;
            List<int[]> cells = new ArrayList<>();
            while (!queue.isEmpty()) {
                int[] c = queue.poll();
                cells.add(c);
                if (c[0] == 0 || c[1] == 0 || c[0] == n - 1 || c[1] == n - 1) touchesEdge = true;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int x = c[0] + dx, z = c[1] + dz;
                        if (x < 0 || z < 0 || x >= n || z >= n || in[x][z] || !id.equals(grid[x][z])) continue;
                        in[x][z] = true;
                        queue.add(new int[]{x, z});
                    }
                }
            }
            if (touchesEdge) continue;
            int boxA0 = Math.ceilDiv(PIN_ORIGIN.getX() - PIN_BOX, 32) - a0, boxA1 = Math.floorDiv(PIN_ORIGIN.getX() + PIN_BOX, 32) - a0;
            int boxB0 = Math.ceilDiv(PIN_ORIGIN.getZ() - PIN_BOX, 32) - b0, boxB1 = Math.floorDiv(PIN_ORIGIN.getZ() + PIN_BOX, 32) - b0;
            int best = 0;
            for (int[] c : cells) {
                if (c[0] >= boxA0 && c[0] <= boxA1 && c[1] >= boxB0 && c[1] <= boxB1) best = Math.max(best, depthOf(grid, in, c[0], c[1]));
            }
            int pinDepth = depthOf(grid, in, pi, pj);
            if (pinDepth < best) {
                // A land biome may give up depth for dry ground (#58): then the pin is dry and every deeper column is wet.
                boolean allowed = !BiomeLocator.isWaterBiome(pin.biome()) && dry(provider, pin.pos().getX(), pin.pos().getZ());
                for (int[] c : cells) {
                    if (!allowed) break;
                    if (c[0] < boxA0 || c[0] > boxA1 || c[1] < boxB0 || c[1] > boxB1 || depthOf(grid, in, c[0], c[1]) <= pinDepth) continue;
                    if (dry(provider, (a0 + c[0]) * 32, (b0 + c[1]) * 32)) allowed = false;
                }
                if (!allowed) shallow.add(id + " pin " + pin.pos().toShortString() + " depth " + pinDepth + " < " + best);
            }
            checked++;
        }
        assertTrue(checked >= 20, "only " + checked + " patches checked");
        assertTrue(shallow.isEmpty(), shallow.size() + " of " + checked + " pins are not on the deepest column:\n" + String.join("\n", shallow));
    }

    private static boolean dry(BiomeMapProvider provider, int x, int z) {
        var acc = net.minecraft.world.level.LevelHeightAccessor.create(-64, 384);
        int surface = provider.getActiveGenerator().getFirstFreeHeight(x, z,
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, acc, provider.getRandomState());
        int floor = provider.getActiveGenerator().getFirstFreeHeight(x, z,
                net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, acc, provider.getRandomState());
        return floor >= surface;
    }

    /**
     * Land biome pins stand on dry ground wherever their patch has some. The Plains patch at 384, -800 on the
     * tracked-pin seed is the case from #58: its deepest column is a lake 14 blocks deep.
     */
    @Test
    void landPinsStandOnDryGround() {
        long lakeSeed = -5932460175600377930L;
        BiomeLocator.BiomeEntry plains = BiomeLocator.byId("plains").orElseThrow();
        BlockPos o = new BlockPos(400, 120, -600);
        List<BiomeLocator.BiomePin> pins = BiomeLocator.locateAll(lakeSeed, List.of(plains), o,
                o.getX() - 1536, o.getZ() - 1536, o.getX() + 1536, o.getZ() + 1536, () -> false);
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        assertTrue(provider.ensureReady(lakeSeed, StructureType.Dimension.OVERWORLD));
        assertTrue(pins.stream().noneMatch(p -> p.pos().getX() == 384 && p.pos().getZ() == -800), "pin still in the lake");
        List<String> wet = new ArrayList<>();
        for (BiomeLocator.BiomePin pin : pins) {
            if (!dry(provider, pin.pos().getX(), pin.pos().getZ())) wet.add(pin.pos().toShortString());
        }
        assertTrue(wet.isEmpty(), wet.size() + " of " + pins.size() + " plains pins are in water: " + wet);
    }

    /** Chessboard distance in columns from (i, j) to the nearest column outside its patch. */
    private static int depthOf(String[][] grid, boolean[][] in, int i, int j) {
        for (int r = 1; ; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = i + dx, z = j + dz;
                    if (x < 0 || z < 0 || x >= grid.length || z >= grid.length || !in[x][z]) return r;
                }
            }
        }
    }
}
