package net.seedbase.core;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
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
 * <p>{@link #locateAll} gives one pin per patch of a biome on the map. It reads columns on a fixed 32-block
 * grid where the map tiles read them, groups touching columns into patches, and pins each patch on its
 * deepest column, so the pin sits inside the area the map colours, on a block whose biome (after the
 * game's fuzzy zoom, as F3 shows it) is that biome. Unlike {@link #locate} it does not depend on where the
 * player stands, so pins stay put while the player moves; the nearest pin is therefore not necessarily the
 * block {@code /locate biome} prints, which is usually on the near rim of a patch.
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

    /**
     * Horizontal distance from {@code origin} to the nearest place of {@code biome} within {@code radius}
     * blocks, read the way the map is coloured (the map's Y, or the cave Ys for cave biomes), or -1 if there
     * is none. A radius of 0 asks for the biome at {@code origin} itself, per block as F3 shows it. Used by
     * the seed finder, so it searches nearest first and stops at the first ring past the closest match.
     */
    public static int nearestWithin(long seed, BiomeEntry biome, BlockPos origin, int radius, BooleanSupplier cancelled) {
        Sources sources = borrow(seed, biome.dimension());
        if (sources == null) return -1;
        NoiseBiomeResolver resolver = sources.source().createCachingResolver(sources.randomState());
        ResourceKey<Biome> key = biome.key();
        int[] ys = isCaveBiome(biome) ? CAVE_YS : new int[]{WorldTerrainProvider.tileBiomeY(biome.dimension())};
        if (radius <= 0) {
            BiomeManager fuzzy = new BiomeManager(resolver::getNoiseBiome, BiomeManager.obfuscateSeed(seed));
            for (int y : ys) {
                if (fuzzy.getBiome(new BlockPos(origin.getX(), y, origin.getZ())).is(key)) return 0;
            }
            return -1;
        }
        int step = radius <= 256 ? 8 : (radius <= 1024 ? 16 : HORIZONTAL_STEP);
        int rings = radius / step;
        long radiusSq = (long) radius * radius;
        long best = Long.MAX_VALUE;
        for (int r = 0; r <= rings; r++) {
            long ringMin = (long) r * step;
            if (best != Long.MAX_VALUE && ringMin * ringMin > best) break;
            if (cancelled.getAsBoolean()) return -1;
            for (int i = -r; i <= r; i++) {
                for (int j = -r; j <= r; j++) {
                    if (Math.max(Math.abs(i), Math.abs(j)) != r) continue;
                    long dx = (long) i * step, dz = (long) j * step;
                    long d2 = dx * dx + dz * dz;
                    if (d2 > radiusSq || d2 >= best) continue;
                    int qx = QuartPos.fromBlock(origin.getX() + (int) dx), qz = QuartPos.fromBlock(origin.getZ() + (int) dz);
                    for (int y : ys) {
                        if (resolver.getNoiseBiome(qx, QuartPos.fromBlock(y), qz).is(key)) {
                            best = d2;
                            break;
                        }
                    }
                }
            }
        }
        return best == Long.MAX_VALUE ? -1 : (int) Math.round(Math.sqrt(best));
    }

    /**
     * Whether {@code origin} is on an island, read like the map: a land biome there, and an ocean biome reached
     * within {@code radius} blocks along each of 16 directions (rivers do not count as sea). Returns the furthest
     * of those 16 distances to the sea, or -1 when it is not an island (#68).
     */
    public static int islandRadius(long seed, BlockPos origin, int radius, BooleanSupplier cancelled) {
        Sources sources = borrow(seed, StructureType.Dimension.OVERWORLD);
        if (sources == null) return -1;
        NoiseBiomeResolver resolver = sources.source().createCachingResolver(sources.randomState());
        BiomeManager fuzzy = new BiomeManager(resolver::getNoiseBiome, BiomeManager.obfuscateSeed(seed));
        int y = WorldTerrainProvider.tileBiomeY(StructureType.Dimension.OVERWORLD);
        if (isSea(fuzzy.getBiome(new BlockPos(origin.getX(), y, origin.getZ())))) return -1;
        int furthest = 0;
        for (int dir = 0; dir < 16; dir++) {
            if (cancelled.getAsBoolean()) return -1;
            double angle = dir * Math.PI / 8;
            int reached = -1;
            for (int d = 8; d <= radius; d += 8) {
                int x = origin.getX() + (int) Math.round(Math.cos(angle) * d);
                int z = origin.getZ() + (int) Math.round(Math.sin(angle) * d);
                if (isSea(fuzzy.getBiome(new BlockPos(x, y, z)))) {
                    reached = d;
                    break;
                }
            }
            if (reached < 0) return -1;
            furthest = Math.max(furthest, reached);
        }
        return furthest;
    }

    private static boolean isSea(Holder<Biome> biome) {
        return biome.unwrapKey().map(k -> k.identifier().getPath().contains("ocean")).orElse(false);
    }

    /** A biome pin: the biome and the block {@code /locate biome} reports for its patch. */
    public record BiomePin(BiomeEntry biome, BlockPos pos) {}

    /** Columns per side of a cached tile of the sample lattice (512 blocks). */
    static final int TILE = 16;
    /** Blocks per side of a cached tile; callers that move their search box in these steps reuse whole tiles. */
    public static final int TILE_BLOCKS = TILE * HORIZONTAL_STEP;
    /** Lattice tiles scanned around the search box so patches and their depth are judged past its edge. */
    private static final int MARGIN_TILES = 1;
    /** Ys where the Overworld cave biomes are looked for; every other biome is read where the map reads it. */
    private static final int[] CAVE_YS = {-56, -24, 8, 40};
    private static final java.util.Set<String> CAVE_BIOMES = java.util.Set.of(
            "dripstone_caves", "lush_caves", "deep_dark", "sulfur_caves", "ice_caves");
    private record TileKey(long seed, StructureType.Dimension dimension, int tileX, int tileZ) {}
    /** Biome index (into {@link #biomes}) of every sample of a tile, column by column, Ys as {@link #sampleYs}; -1 for none. */
    private static final Map<TileKey, byte[]> TILES = ExactStructureHelper.createLruMap(4096);

    private record Sources(BiomeSource source, RandomState randomState, net.minecraft.world.level.chunk.ChunkGenerator generator) {}

    private static Sources borrow(long seed, StructureType.Dimension dimension) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        synchronized (provider) {
            // Borrow the dimension's sources without leaving the provider switched away from what the map shows.
            StructureType.Dimension previous = provider.getActiveDimension();
            long previousSeed = provider.getActiveSeed();
            boolean ready = provider.ensureReady(seed, dimension);
            BiomeSource source = ready ? provider.getActiveBiomeSource() : null;
            RandomState rs = ready ? provider.getRandomState() : null;
            net.minecraft.world.level.chunk.ChunkGenerator generator = ready ? provider.getActiveGenerator() : null;
            if (previous != null && previous != dimension && previousSeed == seed) {
                provider.ensureReady(seed, previous);
            }
            return source == null || rs == null ? null : new Sources(source, rs, generator);
        }
    }

    /**
     * The Ys every lattice column is sampled at: first the Y the map tiles show
     * ({@link WorldTerrainProvider#tileBiomeY}), then, in the Overworld, the cave Ys.
     */
    static int[] sampleYs(StructureType.Dimension dimension) {
        int mapY = WorldTerrainProvider.tileBiomeY(dimension);
        if (dimension != StructureType.Dimension.OVERWORLD) {
            return new int[]{mapY};
        }
        int[] ys = new int[1 + CAVE_YS.length];
        ys[0] = mapY;
        System.arraycopy(CAVE_YS, 0, ys, 1, CAVE_YS.length);
        return ys;
    }

    public static boolean isCaveBiome(BiomeEntry biome) {
        return CAVE_BIOMES.contains(biome.id());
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
     * One pin per patch of each biome inside the block box {@code minX..maxX, minZ..maxZ}. All biomes must
     * belong to one dimension.
     *
     * <p>Columns 32 blocks apart on a fixed world grid are read the way the map is coloured: the noise biome at
     * the map's Y (cave biomes at the cave Ys instead). Touching columns of a biome form a patch, and the patch
     * is pinned on its deepest column, the one furthest from any other biome, so the pin sits inside the area
     * the map shows rather than on its rim. The chosen block must show that biome after the game's per-block
     * fuzzy zoom too, which is what the map tiles and F3 display. Pins depend only on the seed and the box,
     * not on where the player stands; {@code origin} only gives the Y of Nether pins.
     *
     * <p>Overworld and End pins sit on the generated surface, cave pins at the cave Y they were found at. A land
     * biome's pin goes on the deepest column that is dry ground; only a patch that is under water throughout
     * is pinned on the water. Oceans and rivers are pinned on the water surface.
     */
    public static List<BiomePin> locateAll(long seed, List<BiomeEntry> wanted, BlockPos origin,
                                           int minX, int minZ, int maxX, int maxZ, BooleanSupplier cancelled) {
        return SearchPool.run(() -> searchBox(seed, wanted, origin, minX, minZ, maxX, maxZ, cancelled));
    }

    private static List<BiomePin> searchBox(long seed, List<BiomeEntry> wanted, BlockPos origin,
                                            int minX, int minZ, int maxX, int maxZ, BooleanSupplier cancelled) {
        if (wanted.isEmpty()) return List.of();
        StructureType.Dimension dimension = wanted.get(0).dimension();
        Sources sources = borrow(seed, dimension);
        if (sources == null) return List.of();
        List<BiomeEntry> all = biomes(dimension);
        int[] ys = sampleYs(dimension);
        // Lattice column a sits at block x = 32 * a; the box's columns plus a margin of whole tiles.
        int boxA0 = Math.ceilDiv(minX, HORIZONTAL_STEP), boxA1 = Math.floorDiv(maxX, HORIZONTAL_STEP);
        int boxB0 = Math.ceilDiv(minZ, HORIZONTAL_STEP), boxB1 = Math.floorDiv(maxZ, HORIZONTAL_STEP);
        if (boxA1 < boxA0 || boxB1 < boxB0) return List.of();
        int tileX0 = Math.floorDiv(boxA0, TILE) - MARGIN_TILES, tileX1 = Math.floorDiv(boxA1, TILE) + MARGIN_TILES;
        int tileZ0 = Math.floorDiv(boxB0, TILE) - MARGIN_TILES, tileZ1 = Math.floorDiv(boxB1, TILE) + MARGIN_TILES;
        int tilesW = tileX1 - tileX0 + 1, tilesH = tileZ1 - tileZ0 + 1;

        byte[][] tiles = new byte[tilesW * tilesH][];
        List<int[]> missing = new ArrayList<>();
        for (int tx = 0; tx < tilesW; tx++) {
            for (int tz = 0; tz < tilesH; tz++) {
                byte[] cached = TILES.get(new TileKey(seed, dimension, tileX0 + tx, tileZ0 + tz));
                if (cached != null) tiles[tx * tilesH + tz] = cached;
                else missing.add(new int[]{tx, tz});
            }
        }
        Map<ResourceKey<Biome>, Byte> indexOf = new HashMap<>();
        for (int b = 0; b < all.size(); b++) indexOf.put(all.get(b).key(), (byte) b);
        missing.parallelStream().forEach(t -> {
            if (cancelled.getAsBoolean()) return;
            // A caching resolver per task; the cache only memoises noise values.
            NoiseBiomeResolver resolver = sources.source().createCachingResolver(sources.randomState());
            int ax0 = (tileX0 + t[0]) * TILE, az0 = (tileZ0 + t[1]) * TILE;
            byte[] data = new byte[TILE * TILE * ys.length];
            int n = 0;
            for (int ca = 0; ca < TILE; ca++) {
                int qx = QuartPos.fromBlock((ax0 + ca) * HORIZONTAL_STEP);
                for (int cb = 0; cb < TILE; cb++) {
                    int qz = QuartPos.fromBlock((az0 + cb) * HORIZONTAL_STEP);
                    for (int y : ys) {
                        Holder<Biome> h = resolver.getNoiseBiome(qx, QuartPos.fromBlock(y), qz);
                        data[n++] = h.unwrapKey().map(k -> indexOf.getOrDefault(k, (byte) -1)).orElse((byte) -1);
                    }
                }
            }
            tiles[t[0] * tilesH + t[1]] = data;
            TILES.put(new TileKey(seed, dimension, tileX0 + t[0], tileZ0 + t[1]), data);
        });
        if (cancelled.getAsBoolean()) return List.of();

        int w = tilesW * TILE, h = tilesH * TILE;
        int ax0 = tileX0 * TILE, az0 = tileZ0 * TILE;
        // Which biomes each column holds, as a bit mask: the map's Y for surface biomes, the cave Ys for cave ones.
        long caveMask = 0L;
        for (int b = 0; b < all.size(); b++) {
            if (isCaveBiome(all.get(b))) caveMask |= 1L << b;
        }
        long[] present = new long[w * h];
        for (int gx = 0; gx < w; gx++) {
            for (int gz = 0; gz < h; gz++) {
                byte[] data = tiles[(gx / TILE) * tilesH + gz / TILE];
                int base = ((gx % TILE) * TILE + gz % TILE) * ys.length;
                long mask = 0L;
                if (data[base] >= 0) mask |= (1L << data[base]) & ~caveMask;
                for (int k = 1; k < ys.length; k++) {
                    if (data[base + k] >= 0) mask |= (1L << data[base + k]) & caveMask;
                }
                present[gx * h + gz] = mask;
            }
        }

        BiomeManager fuzzy = new BiomeManager(sources.source().createCachingResolver(sources.randomState())::getNoiseBiome,
                BiomeManager.obfuscateSeed(seed));
        net.minecraft.world.level.LevelHeightAccessor bounds =
                net.minecraft.world.level.LevelHeightAccessor.create(minY(dimension), height(dimension));
        List<BiomePin> pins = new ArrayList<>();
        int[] queue = new int[w * h];
        int[] depth = new int[w * h];
        for (BiomeEntry biome : wanted) {
            int bi = all.indexOf(biome);
            if (bi < 0) continue;
            long bit = 1L << bi;
            boolean cave = isCaveBiome(biome);
            fillDepth(present, bit, w, h, depth, queue);
            BitSet seen = new BitSet(w * h);
            List<Integer> patch = new ArrayList<>();
            for (int start = 0; start < w * h; start++) {
                if ((present[start] & bit) == 0 || seen.get(start) || !inBox(start, h, ax0, az0, boxA0, boxA1, boxB0, boxB1)) continue;
                if (cancelled.getAsBoolean()) return List.of();
                // The patch is every touching column of the biome, margin included; it is pinned once, from the
                // first of its columns inside the box.
                patch.clear();
                int head = 0, tail = 0;
                queue[tail++] = start;
                seen.set(start);
                while (head < tail) {
                    int cell = queue[head++];
                    patch.add(cell);
                    int gx = cell / h, gz = cell % h;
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
                BlockPos pos = pinPatch(patch, depth, h, ax0, az0, boxA0, boxA1, boxB0, boxB1,
                        biome, bi, cave, tiles, tilesH, ys, fuzzy, sources, bounds, dimension, origin);
                if (pos != null) {
                    pins.add(new BiomePin(biome, pos));
                }
            }
        }
        return pins;
    }

    private static boolean inBox(int cell, int h, int ax0, int az0, int boxA0, int boxA1, int boxB0, int boxB1) {
        int a = ax0 + cell / h, b = az0 + cell % h;
        return a >= boxA0 && a <= boxA1 && b >= boxB0 && b <= boxB1;
    }

    /**
     * Chessboard distance, in columns, from every column of the biome to the nearest column that is not the
     * biome or lies outside the scanned area; 0 for columns of other biomes.
     */
    private static void fillDepth(long[] present, long bit, int w, int h, int[] depth, int[] queue) {
        int head = 0, tail = 0;
        for (int gx = 0; gx < w; gx++) {
            for (int gz = 0; gz < h; gz++) {
                int cell = gx * h + gz;
                boolean edge = gx == 0 || gz == 0 || gx == w - 1 || gz == h - 1;
                if ((present[cell] & bit) == 0) {
                    depth[cell] = 0;
                } else if (edge) {
                    depth[cell] = 1;
                    queue[tail++] = cell;
                } else {
                    depth[cell] = Integer.MAX_VALUE;
                }
            }
        }
        for (int cell = 0; cell < w * h; cell++) {
            if (depth[cell] != Integer.MAX_VALUE) continue;
            int gx = cell / h, gz = cell % h;
            outer:
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (depth[(gx + dx) * h + gz + dz] == 0) {
                        depth[cell] = 1;
                        queue[tail++] = cell;
                        break outer;
                    }
                }
            }
        }
        while (head < tail) {
            int cell = queue[head++];
            int gx = cell / h, gz = cell % h;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int nx = gx + dx, nz = gz + dz;
                    if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                    int next = nx * h + nz;
                    if (depth[next] == Integer.MAX_VALUE) {
                        depth[next] = depth[cell] + 1;
                        queue[tail++] = next;
                    }
                }
            }
        }
    }

    /**
     * The block a patch is pinned on: among its columns inside the box, the deepest one whose block shows the
     * biome after the fuzzy zoom, ties going to the column nearest the middle of the deepest columns and then
     * to the north-west one. {@code null} if no column inside the box shows the biome.
     */
    private static BlockPos pinPatch(List<Integer> patch, int[] depth, int h, int ax0, int az0,
                                     int boxA0, int boxA1, int boxB0, int boxB1,
                                     BiomeEntry biome, int bi, boolean cave, byte[][] tiles, int tilesH, int[] ys,
                                     BiomeManager fuzzy, Sources sources, net.minecraft.world.level.LevelHeightAccessor bounds,
                                     StructureType.Dimension dimension, BlockPos origin) {
        List<Integer> candidates = new ArrayList<>();
        for (int cell : patch) {
            if (inBox(cell, h, ax0, az0, boxA0, boxA1, boxB0, boxB1)) candidates.add(cell);
        }
        // Middle of the patch's deepest columns, so a wide flat core is pinned near its centre.
        int maxDepth = 0;
        for (int cell : candidates) maxDepth = Math.max(maxDepth, depth[cell]);
        double sumA = 0, sumB = 0;
        int count = 0;
        for (int cell : candidates) {
            if (depth[cell] == maxDepth) {
                sumA += cell / h;
                sumB += cell % h;
                count++;
            }
        }
        double midA = count == 0 ? 0 : sumA / count, midB = count == 0 ? 0 : sumB / count;
        candidates.sort((c1, c2) -> {
            if (depth[c1] != depth[c2]) return Integer.compare(depth[c2], depth[c1]);
            double d1 = Math.pow(c1 / h - midA, 2) + Math.pow(c1 % h - midB, 2);
            double d2 = Math.pow(c2 / h - midA, 2) + Math.pow(c2 % h - midB, 2);
            if (d1 != d2) return Double.compare(d1, d2);
            return Integer.compare(c1, c2);
        });
        ResourceKey<Biome> key = biome.key();
        // A land biome is pinned on dry ground when the patch has any (#58): its deepest column can be a lake.
        boolean wantDry = !cave && !isWaterBiome(biome) && dimension == StructureType.Dimension.OVERWORLD && sources.generator() != null;
        BlockPos wet = null;
        int dryChecks = 0;
        for (int cell : candidates) {
            int gx = cell / h, gz = cell % h;
            int x = (ax0 + gx) * HORIZONTAL_STEP, z = (az0 + gz) * HORIZONTAL_STEP;
            int sampleY = ys[0];
            if (cave) {
                byte[] data = tiles[(gx / TILE) * tilesH + gz / TILE];
                int base = ((gx % TILE) * TILE + gz % TILE) * ys.length;
                for (int k = 1; k < ys.length; k++) {
                    if (data[base + k] == bi) {
                        sampleY = ys[k];
                        break;
                    }
                }
            }
            // The fuzzy zoom shifts biome edges by a few blocks, so a column right at an edge may still show a
            // neighbour; take the nearest block around it that shows the biome.
            for (int[] off : NUDGES) {
                int bx = x + off[0], bz = z + off[1];
                if (!fuzzy.getBiome(new BlockPos(bx, sampleY, bz)).is(key)) continue;
                int y = pinY(cave, sampleY, bx, bz, sources, bounds, dimension, origin);
                if (!wantDry || isDry(bx, y, bz, sources, bounds)) {
                    return new BlockPos(bx, y, bz);
                }
                if (wet == null) wet = new BlockPos(bx, y, bz);
                break;
            }
            if (wet != null && ++dryChecks >= MAX_DRY_CHECKS) {
                break;
            }
        }
        return wet;
    }

    /** Columns tried per patch before a land biome settles for its deepest column under water. */
    private static final int MAX_DRY_CHECKS = 48;

    public static boolean isWaterBiome(BiomeEntry biome) {
        return biome.id().contains("ocean") || biome.id().contains("river");
    }

    /** True when no water or lava lies on the generated ground under {@code surfaceY}, the column's first free Y. */
    private static boolean isDry(int x, int surfaceY, int z, Sources sources, net.minecraft.world.level.LevelHeightAccessor bounds) {
        try {
            int floor = sources.generator().getFirstFreeHeight(x, z,
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, bounds, sources.randomState());
            return floor >= surfaceY;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Block offsets tried around a column, nearest first. */
    private static final int[][] NUDGES = buildNudges();

    private static int[][] buildNudges() {
        List<int[]> offs = new ArrayList<>();
        for (int dx = -8; dx <= 8; dx += 4) {
            for (int dz = -8; dz <= 8; dz += 4) offs.add(new int[]{dx, dz});
        }
        offs.sort((o1, o2) -> o1[0] * o1[0] + o1[1] * o1[1] != o2[0] * o2[0] + o2[1] * o2[1]
                ? Integer.compare(o1[0] * o1[0] + o1[1] * o1[1], o2[0] * o2[0] + o2[1] * o2[1])
                : o1[0] != o2[0] ? Integer.compare(o1[0], o2[0]) : Integer.compare(o1[1], o2[1]));
        return offs.toArray(new int[0][]);
    }

    private static int pinY(boolean cave, int sampleY, int x, int z, Sources sources,
                            net.minecraft.world.level.LevelHeightAccessor bounds, StructureType.Dimension dimension, BlockPos origin) {
        if (cave) return sampleY;
        if (dimension == StructureType.Dimension.NETHER || sources.generator() == null) {
            return Math.clamp(origin.getY(), bounds.getMinY() + 1, bounds.getMaxY());
        }
        try {
            int surface = sources.generator().getFirstFreeHeight(x, z,
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, bounds, sources.randomState());
            if (surface > bounds.getMinY() + 1) return surface;
        } catch (Throwable ignored) {
        }
        return Math.clamp(origin.getY(), bounds.getMinY() + 1, bounds.getMaxY());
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
