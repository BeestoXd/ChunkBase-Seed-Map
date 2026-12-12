package net.seedbase.core;

import net.minecraft.core.BlockPos;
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
import java.util.List;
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

    @Test
    void pinsLandOnTheBlockLocateBiomePrints() throws IOException {
        List<String> mismatches = new ArrayList<>();
        int checked = 0;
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
                Optional<BlockPos> found = BiomeLocator.locate(SEED, biome, origin);
                String expected = f[5].equals("NONE") ? "NONE" : f[5] + " " + f[6] + " " + f[7];
                String actual = found.map(p -> p.getX() + " " + p.getY() + " " + p.getZ()).orElse("NONE");
                if (!expected.equals(actual)) {
                    mismatches.add(line + " -> mod " + actual);
                }
                checked++;
            }
        }
        assertEquals(305, checked);
        assertTrue(mismatches.isEmpty(), mismatches.size() + " of " + checked + " differ from /locate biome:\n" + String.join("\n", mismatches));
    }
}
