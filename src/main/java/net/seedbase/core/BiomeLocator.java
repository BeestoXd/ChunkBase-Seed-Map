package net.seedbase.core;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.RandomState;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The biomes {@code /locate biome} can find, per dimension, and the exact search behind that command.
 *
 * <p>{@link #locate} calls vanilla 26.4 {@code BiomeSource#findClosestBiome3d(origin, 6400, 32, 64, ...)},
 * which is what {@code LocateCommand#locateBiome} runs: a square spiral of columns 32 blocks apart out to
 * 6,400 blocks, each column tried from the origin's Y outwards in 64-block steps, reading the noise
 * biome, first match wins. The result is therefore the same block the command prints, not the closest
 * block of the biome.
 */
public final class BiomeLocator {
    /** Radius and sampling steps {@code LocateCommand#locateBiome} passes to the biome source. */
    static final int SEARCH_RADIUS = 6400;
    static final int HORIZONTAL_STEP = 32;
    static final int VERTICAL_STEP = 64;

    public record BiomeEntry(String id, StructureType.Dimension dimension, String displayName, Identifier icon) {
        public ResourceKey<Biome> key() {
            return ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(id));
        }
    }

    /** Overworld, Nether and End biomes in the order {@code minecraft:worldgen/biome} registers them. */
    private static final String[] OVERWORLD = {
            "plains", "sunflower_plains", "snowy_plains", "ice_spikes", "desert", "swamp", "mangrove_swamp",
            "forest", "flower_forest", "birch_forest", "dappled_forest", "dark_forest", "pale_garden",
            "old_growth_birch_forest", "old_growth_pine_taiga", "old_growth_spruce_taiga", "taiga", "snowy_taiga",
            "savanna", "savanna_plateau", "windswept_hills", "windswept_gravelly_hills", "windswept_forest",
            "windswept_savanna", "jungle", "sparse_jungle", "bamboo_jungle", "badlands", "eroded_badlands",
            "wooded_badlands", "meadow", "cherry_grove", "grove", "snowy_slopes", "frozen_peaks", "jagged_peaks",
            "stony_peaks", "river", "frozen_river", "beach", "snowy_beach", "stony_shore", "warm_ocean",
            "lukewarm_ocean", "deep_lukewarm_ocean", "ocean", "deep_ocean", "cold_ocean", "deep_cold_ocean",
            "frozen_ocean", "deep_frozen_ocean", "mushroom_fields", "dripstone_caves", "lush_caves", "deep_dark",
            "sulfur_caves", "ice_caves"
    };
    private static final String[] NETHER = {
            "nether_wastes", "warped_forest", "crimson_forest", "soul_sand_valley", "basalt_deltas"
    };
    private static final String[] END = {
            "the_end", "end_highlands", "end_midlands", "small_end_islands", "end_barrens"
    };

    private static final Map<StructureType.Dimension, List<BiomeEntry>> ENTRIES = buildEntries();

    private BiomeLocator() {}

    private static Map<StructureType.Dimension, List<BiomeEntry>> buildEntries() {
        Map<StructureType.Dimension, List<BiomeEntry>> map = new LinkedHashMap<>();
        map.put(StructureType.Dimension.OVERWORLD, entries(OVERWORLD, StructureType.Dimension.OVERWORLD));
        map.put(StructureType.Dimension.NETHER, entries(NETHER, StructureType.Dimension.NETHER));
        map.put(StructureType.Dimension.END, entries(END, StructureType.Dimension.END));
        return Collections.unmodifiableMap(map);
    }

    private static List<BiomeEntry> entries(String[] ids, StructureType.Dimension dim) {
        List<BiomeEntry> out = new ArrayList<>(ids.length);
        for (String id : ids) {
            out.add(new BiomeEntry(id, dim, displayName(id),
                    Identifier.fromNamespaceAndPath("seedbase", "textures/icons/biome-" + id.replace('_', '-') + "-icon.png")));
        }
        return Collections.unmodifiableList(out);
    }

    static String displayName(String id) {
        StringBuilder sb = new StringBuilder();
        for (String word : id.split("_")) {
            if (word.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
    }

    public static List<BiomeEntry> biomes(StructureType.Dimension dimension) {
        return ENTRIES.getOrDefault(dimension, List.of());
    }

    public static List<BiomeEntry> allBiomes() {
        List<BiomeEntry> all = new ArrayList<>();
        ENTRIES.values().forEach(all::addAll);
        return all;
    }

    /** Looks a biome up by id, with or without the {@code minecraft:} prefix. */
    public static Optional<BiomeEntry> byId(String id) {
        if (id == null) return Optional.empty();
        String clean = id.toLowerCase(Locale.ROOT);
        if (clean.startsWith("minecraft:")) clean = clean.substring(10);
        for (BiomeEntry e : allBiomes()) {
            if (e.id().equals(clean)) return Optional.of(e);
        }
        return Optional.empty();
    }

    /** The biome a pin or waypoint name such as "Cherry Grove" refers to. */
    public static Optional<BiomeEntry> byDisplayName(String name) {
        if (name == null) return Optional.empty();
        for (BiomeEntry e : allBiomes()) {
            if (e.displayName().equalsIgnoreCase(name)) return Optional.of(e);
        }
        return Optional.empty();
    }

    /** Lowest block Y and world height of each dimension, as {@code /locate} sees the level. */
    static int minY(StructureType.Dimension dimension) {
        return dimension == StructureType.Dimension.OVERWORLD ? -64 : 0;
    }

    static int height(StructureType.Dimension dimension) {
        return dimension == StructureType.Dimension.OVERWORLD ? 384 : 256;
    }

    /**
     * What {@code /locate biome <id>} prints when run at {@code origin} in a world with this seed, or empty
     * when it reports that the biome could not be found within 6,400 blocks.
     */
    public static Optional<BlockPos> locate(long seed, BiomeEntry biome, BlockPos origin) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        BiomeSource source;
        RandomState rs;
        synchronized (provider) {
            // Borrow the dimension's sources without leaving the provider switched away from what the map shows.
            StructureType.Dimension previous = provider.getActiveDimension();
            long previousSeed = provider.getActiveSeed();
            boolean ready = provider.ensureReady(seed, biome.dimension());
            source = ready ? provider.getActiveBiomeSource() : null;
            rs = ready ? provider.getRandomState() : null;
            if (previous != null && previous != biome.dimension() && previousSeed == seed) {
                provider.ensureReady(seed, previous);
            }
        }
        if (source == null || rs == null) {
            return Optional.empty();
        }
        ResourceKey<Biome> key = biome.key();
        Pair<BlockPos, Holder<Biome>> found = source.findClosestBiome3d(
                origin, SEARCH_RADIUS, HORIZONTAL_STEP, VERTICAL_STEP,
                h -> h.is(key), rs, levelBounds(biome.dimension())
        );
        return found == null ? Optional.empty() : Optional.of(found.getFirst().immutable());
    }

    /** The search only asks the level for its Y range; everything else comes from the biome source. */
    private static LevelReader levelBounds(StructureType.Dimension dimension) {
        int minY = minY(dimension);
        int height = height(dimension);
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getMinY" -> minY;
            case "getHeight" -> height;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "SeedBaseLevelBounds[" + dimension + "]";
            default -> {
                if (method.isDefault()) {
                    yield InvocationHandler.invokeDefault(proxy, method, args);
                }
                throw new UnsupportedOperationException(method.getName());
            }
        };
        return (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(), new Class<?>[]{LevelReader.class}, handler);
    }
}
