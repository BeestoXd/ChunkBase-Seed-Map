package net.seedbase.core;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.RandomState;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * The biomes {@code /locate biome} can find, per dimension, and the exact search behind that command.
 *
 * <p>{@link #locate} calls vanilla 26.4 {@code BiomeSource#findClosestBiome3d(origin, 6400, 32, 64, ...)},
 * which is what {@code LocateCommand#locateBiome} runs: a square spiral of columns 32 blocks apart out to
 * 6,400 blocks, each column tried from the origin's Y outwards in 64-block steps, reading the noise
 * biome, first match wins. The result is therefore the same block the command prints, not the closest
 * block of the biome.
 *
 * <p>{@link #locateAll} gives one pin per patch of a biome on the map. It reads the same columns the
 * command reads (32 blocks apart, lined up on the origin, the same Ys in the same order) and groups the
 * matching columns into patches of touching columns. Each patch is pinned on the column the command's
 * spiral reaches first, at the Y the command would print there, so the pin nearest to the origin is
 * exactly what {@code /locate biome} prints, and every other pin is what it prints when run from that
 * pin's X and Z at the origin's Y.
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
        Sources sources = borrow(seed, biome.dimension());
        if (sources == null) {
            return Optional.empty();
        }
        ResourceKey<Biome> key = biome.key();
        Pair<BlockPos, Holder<Biome>> found = sources.source().findClosestBiome3d(
                origin, SEARCH_RADIUS, HORIZONTAL_STEP, VERTICAL_STEP,
                h -> h.is(key), sources.randomState(), levelBounds(biome.dimension())
        );
        return found == null ? Optional.empty() : Optional.of(found.getFirst().immutable());
    }

    /** A biome pin: the biome and the block {@code /locate biome} reports for its patch. */
    public record BiomePin(BiomeEntry biome, BlockPos pos) {}

    /** Columns per side of a cached tile of the sample lattice (512 blocks). */
    static final int TILE = 16;
    /** Blocks per side of a cached tile; callers that move their search box in these steps reuse whole tiles. */
    public static final int TILE_BLOCKS = TILE * HORIZONTAL_STEP;
    private record TileKey(long seed, StructureType.Dimension dimension, int offsetX, int offsetZ, int originY, int tileX, int tileZ) {}
    /** Biome index (into {@link #biomes}) of every sample of a tile, column by column, Ys in search order; -1 for none. */
    private static final Map<TileKey, byte[]> TILES = ExactStructureHelper.createLruMap(4096);

    private record Sources(BiomeSource source, RandomState randomState) {}

    private static Sources borrow(long seed, StructureType.Dimension dimension) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        synchronized (provider) {
            // Borrow the dimension's sources without leaving the provider switched away from what the map shows.
            StructureType.Dimension previous = provider.getActiveDimension();
            long previousSeed = provider.getActiveSeed();
            boolean ready = provider.ensureReady(seed, dimension);
            BiomeSource source = ready ? provider.getActiveBiomeSource() : null;
            RandomState rs = ready ? provider.getRandomState() : null;
            if (previous != null && previous != dimension && previousSeed == seed) {
                provider.ensureReady(seed, previous);
            }
            return source == null || rs == null ? null : new Sources(source, rs);
        }
    }

    /** The Ys {@code /locate biome} tries in every column, in the order it tries them. */
    static int[] sampleYs(StructureType.Dimension dimension, int originY) {
        LevelReader level = levelBounds(dimension);
        return Mth.outFromOrigin(originY, level.getMinY() + 1, level.getMaxY() + 1, VERTICAL_STEP).toArray();
    }

    /**
     * Position of a lattice column in {@code BlockPos.spiralAround(ZERO, r, EAST, SOUTH)}, the order
     * {@code /locate biome} visits columns in: ring by ring outwards, each ring starting one column south of
     * its north-east corner and going south, west, north, then east.
     */
    static long spiralOrder(int i, int j) {
        int k = Math.max(Math.abs(i), Math.abs(j));
        if (k == 0) return 0L;
        int index;
        if (i == k && j > -k) {
            index = j + k - 1;
        } else if (j == k) {
            index = 2 * k + (k - 1 - i);
        } else if (i == -k) {
            index = 4 * k + (k - 1 - j);
        } else {
            index = 6 * k + (i + k - 1);
        }
        return ((long) k << 32) | index;
    }

    /**
     * One pin per patch of each biome inside the block box {@code minX..maxX, minZ..maxZ}, searched from
     * {@code origin} the way {@code /locate biome} searches. All biomes must belong to one dimension.
     * Patches cut by the box edge are pinned on their part inside the box, so callers pass a box a bit
     * larger than what they show.
     */
    public static List<BiomePin> locateAll(long seed, List<BiomeEntry> wanted, BlockPos origin,
                                           int minX, int minZ, int maxX, int maxZ, BooleanSupplier cancelled) {
        if (wanted.isEmpty()) return List.of();
        StructureType.Dimension dimension = wanted.get(0).dimension();
        Sources sources = borrow(seed, dimension);
        if (sources == null) return List.of();
        List<BiomeEntry> all = biomes(dimension);
        int[] ys = sampleYs(dimension, origin.getY());
        int offsetX = Math.floorMod(origin.getX(), HORIZONTAL_STEP);
        int offsetZ = Math.floorMod(origin.getZ(), HORIZONTAL_STEP);
        // Lattice column a sits at block x = offsetX + 32 * a.
        int tileX0 = Math.floorDiv(Math.ceilDiv(minX - offsetX, HORIZONTAL_STEP), TILE);
        int tileX1 = Math.floorDiv(Math.floorDiv(maxX - offsetX, HORIZONTAL_STEP), TILE);
        int tileZ0 = Math.floorDiv(Math.ceilDiv(minZ - offsetZ, HORIZONTAL_STEP), TILE);
        int tileZ1 = Math.floorDiv(Math.floorDiv(maxZ - offsetZ, HORIZONTAL_STEP), TILE);
        int tilesW = tileX1 - tileX0 + 1, tilesH = tileZ1 - tileZ0 + 1;
        if (tilesW <= 0 || tilesH <= 0) return List.of();

        byte[][] tiles = new byte[tilesW * tilesH][];
        List<int[]> missing = new ArrayList<>();
        for (int tx = 0; tx < tilesW; tx++) {
            for (int tz = 0; tz < tilesH; tz++) {
                TileKey key = new TileKey(seed, dimension, offsetX, offsetZ, origin.getY(), tileX0 + tx, tileZ0 + tz);
                byte[] cached = TILES.get(key);
                if (cached != null) tiles[tx * tilesH + tz] = cached;
                else missing.add(new int[]{tx, tz});
            }
        }
        Map<ResourceKey<Biome>, Byte> indexOf = new HashMap<>();
        for (int b = 0; b < all.size(); b++) indexOf.put(all.get(b).key(), (byte) b);
        missing.parallelStream().forEach(t -> {
            if (cancelled.getAsBoolean()) return;
            // A caching resolver per task, like the command's own; the cache only memoises noise values.
            NoiseBiomeResolver resolver = sources.source().createCachingResolver(sources.randomState());
            int ax0 = (tileX0 + t[0]) * TILE, az0 = (tileZ0 + t[1]) * TILE;
            byte[] data = new byte[TILE * TILE * ys.length];
            int n = 0;
            for (int ca = 0; ca < TILE; ca++) {
                int qx = QuartPos.fromBlock(offsetX + (ax0 + ca) * HORIZONTAL_STEP);
                for (int cb = 0; cb < TILE; cb++) {
                    int qz = QuartPos.fromBlock(offsetZ + (az0 + cb) * HORIZONTAL_STEP);
                    for (int y : ys) {
                        Holder<Biome> h = resolver.getNoiseBiome(qx, QuartPos.fromBlock(y), qz);
                        data[n++] = h.unwrapKey().map(k -> indexOf.getOrDefault(k, (byte) -1)).orElse((byte) -1);
                    }
                }
            }
            tiles[t[0] * tilesH + t[1]] = data;
            TILES.put(new TileKey(seed, dimension, offsetX, offsetZ, origin.getY(), tileX0 + t[0], tileZ0 + t[1]), data);
        });
        if (cancelled.getAsBoolean()) return List.of();

        // Which biomes each column holds at any of its Ys, as a bit mask over the dimension's biome list.
        int w = tilesW * TILE, h = tilesH * TILE;
        long[] present = new long[w * h];
        for (int gx = 0; gx < w; gx++) {
            for (int gz = 0; gz < h; gz++) {
                byte[] data = tiles[(gx / TILE) * tilesH + gz / TILE];
                int base = ((gx % TILE) * TILE + gz % TILE) * ys.length;
                long mask = 0L;
                for (int k = 0; k < ys.length; k++) {
                    if (data[base + k] >= 0) mask |= 1L << data[base + k];
                }
                present[gx * h + gz] = mask;
            }
        }

        int originA = Math.floorDiv(origin.getX(), HORIZONTAL_STEP), originB = Math.floorDiv(origin.getZ(), HORIZONTAL_STEP);
        int ax0 = tileX0 * TILE, az0 = tileZ0 * TILE;
        List<BiomePin> pins = new ArrayList<>();
        int[] queue = new int[w * h];
        for (BiomeEntry biome : wanted) {
            int bi = all.indexOf(biome);
            if (bi < 0) continue;
            long bit = 1L << bi;
            BitSet seen = new BitSet(w * h);
            for (int start = 0; start < w * h; start++) {
                if ((present[start] & bit) == 0 || seen.get(start)) continue;
                if (cancelled.getAsBoolean()) return List.of();
                int head = 0, tail = 0;
                queue[tail++] = start;
                seen.set(start);
                int best = start;
                long bestOrder = Long.MAX_VALUE;
                while (head < tail) {
                    int cell = queue[head++];
                    int gx = cell / h, gz = cell % h;
                    long order = spiralOrder(ax0 + gx - originA, az0 + gz - originB);
                    if (order < bestOrder) {
                        bestOrder = order;
                        best = cell;
                    }
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            int nx = gx + dx, nz = gz + dz;
                            if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                            int next = nx * h + nz;
                            if ((present[next] & bit) != 0 && !seen.get(next)) {
                                seen.set(next);
                                queue[tail++] = next;
                            }
                        }
                    }
                }
                int gx = best / h, gz = best % h;
                byte[] data = tiles[(gx / TILE) * tilesH + gz / TILE];
                int base = ((gx % TILE) * TILE + gz % TILE) * ys.length;
                int y = ys[0];
                for (int k = 0; k < ys.length; k++) {
                    if (data[base + k] == bi) {
                        y = ys[k];
                        break;
                    }
                }
                pins.add(new BiomePin(biome, new BlockPos(
                        offsetX + (ax0 + gx) * HORIZONTAL_STEP, y, offsetZ + (az0 + gz) * HORIZONTAL_STEP)));
            }
        }
        return pins;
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
