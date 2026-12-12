package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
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
 * Biome pins against {@code /locate biome} on a vanilla 26.4 dedicated server (issue #33). The expected
 * results in {@code locate-biome-vanilla-264.txt} were taken over RCON with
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

    /**
     * The map pins every patch of a biome. Around each vanilla origin, the pin the /locate spiral reaches
     * first must be the exact block the vanilla server printed.
     */
    @Test
    void nearestPinIsWhatLocateBiomePrints() throws IOException {
        int box = 2560;
        Map<String, List<VanillaCase>> byOrigin = new LinkedHashMap<>();
        for (VanillaCase c : vanillaCases()) {
            byOrigin.computeIfAbsent(c.biome().dimension() + " " + c.origin().toShortString(), k -> new ArrayList<>()).add(c);
        }
        List<String> mismatches = new ArrayList<>();
        int checked = 0;
        for (List<VanillaCase> group : byOrigin.values()) {
            BlockPos o = group.get(0).origin();
            List<BiomeLocator.BiomeEntry> biomes = group.stream().map(VanillaCase::biome).toList();
            List<BiomeLocator.BiomePin> pins = BiomeLocator.locateAll(SEED, biomes, o,
                    o.getX() - box, o.getZ() - box, o.getX() + box, o.getZ() + box, () -> false);
            for (VanillaCase c : group) {
                // Results further out than the box can be pinned on a patch whose nearer column lies outside it.
                if (c.result() == null || Math.max(Math.abs(c.result().getX() - o.getX()), Math.abs(c.result().getZ() - o.getZ())) > box - 512) {
                    continue;
                }
                BlockPos nearest = null;
                long best = Long.MAX_VALUE;
                for (BiomeLocator.BiomePin pin : pins) {
                    if (!pin.biome().equals(c.biome())) continue;
                    long order = BiomeLocator.spiralOrder((pin.pos().getX() - o.getX()) / 32, (pin.pos().getZ() - o.getZ()) / 32);
                    if (order < best) {
                        best = order;
                        nearest = pin.pos();
                    }
                }
                if (!c.result().equals(nearest)) {
                    mismatches.add(c.line() + " -> nearest pin " + (nearest == null ? "NONE" : nearest.toShortString()));
                }
                checked++;
            }
        }
        assertTrue(checked >= 150, "only " + checked + " cases fell inside the box");
        assertTrue(mismatches.isEmpty(), mismatches.size() + " of " + checked + " differ:\n" + String.join("\n", mismatches));
    }

    /** Standing on any pin's X and Z at the origin's Y, /locate biome prints that pin, 0 blocks away. */
    @Test
    void everyPinIsALocateBiomeResult() {
        BlockPos origin = new BlockPos(-2354, 70, 1921);
        List<BiomeLocator.BiomeEntry> biomes = BiomeLocator.biomes(StructureType.Dimension.OVERWORLD);
        List<BiomeLocator.BiomePin> pins = BiomeLocator.locateAll(SEED, biomes, origin,
                origin.getX() - 3000, origin.getZ() - 3000, origin.getX() + 3000, origin.getZ() + 3000, () -> false);
        Map<BiomeLocator.BiomeEntry, Integer> perBiome = new LinkedHashMap<>();
        for (BiomeLocator.BiomePin pin : pins) {
            BlockPos p = pin.pos();
            assertEquals(0, Math.floorMod(p.getX() - origin.getX(), 32), "pin off the /locate column grid: " + p.toShortString());
            assertEquals(0, Math.floorMod(p.getZ() - origin.getZ(), 32), "pin off the /locate column grid: " + p.toShortString());
            BlockPos standing = new BlockPos(p.getX(), origin.getY(), p.getZ());
            assertEquals(Optional.of(p), BiomeLocator.locate(SEED, pin.biome(), standing),
                    pin.biome().id() + " pin " + p.toShortString());
            perBiome.merge(pin.biome(), 1, Integer::sum);
        }
        assertTrue(perBiome.values().stream().anyMatch(n -> n > 1), "some biome should have more than one patch here");
        assertTrue(perBiome.getOrDefault(BiomeLocator.byId("plains").orElseThrow(), 0) > 1, "plains: " + perBiome);
    }
}
