package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Finds world seeds that match a list of conditions around the world spawn: a structure, or a biome, within
 * some distance of where new players appear, or a biome right at spawn. Seeds are drawn at random and checked
 * one after another on a background thread, cheapest condition first, so a seed is dropped as soon as one
 * condition fails.
 */
public final class SeedFinder {
    private SeedFinder() {}

    public enum Kind { STRUCTURE, BIOME }

    /** Distances a condition can ask for, in blocks from spawn; 0 means "at spawn" and is offered for biomes only. */
    public static final int[] RADII = {0, 100, 250, 500, 1000, 2000};

    /**
     * A condition. For structures with kinds (see {@link #variantsOf}), {@code variant} narrows it to one kind,
     * such as {@code "plains"} or {@code "zombie"} for villages; {@code null} accepts any kind.
     */
    public record Condition(Kind kind, StructureType structure, String variant, BiomeLocator.BiomeEntry biome, int radius) {
        public static Condition structure(StructureType type, int radius) {
            return structure(type, null, radius);
        }

        public static Condition structure(StructureType type, String variant, int radius) {
            return new Condition(Kind.STRUCTURE, type, variant, null, Math.max(RADII[1], radius));
        }

        public static Condition biome(BiomeLocator.BiomeEntry biome, int radius) {
            return new Condition(Kind.BIOME, null, null, biome, Math.max(0, radius));
        }

        public String targetName() {
            if (kind == Kind.BIOME) return biome.displayName();
            if (variant != null) {
                for (Variant v : variantsOf(structure)) {
                    if (v.id().equals(variant)) return v.label();
                }
            }
            return structure.getDisplayName();
        }

        /** Whether a found structure is of the kind this condition asks for. */
        boolean accepts(StructureCalculator.StructureLocation loc) {
            if (variant == null || structure != StructureType.VILLAGE) return true;
            String name = loc.displayName();
            if ("zombie".equals(variant)) return VillageLocator.isZombieVillageName(name);
            for (String[] v : VillageLocator.variantNames()) {
                if (v[0].equals(variant)) return name != null && name.endsWith(v[1]);
            }
            return false;
        }

        public String describe() {
            String where = radius == 0 ? "at spawn" : "within " + radius + " blocks of spawn";
            return targetName() + " " + where;
        }

        /** Rough cost rank, so cheap checks run first and expensive ones only on seeds that got that far. */
        int cost() {
            if (kind == Kind.BIOME) return radius == 0 ? 0 : 1 + radius / 500;
            return 10 + radius / 250 + (SLOW_STRUCTURES.contains(structure) ? 20 : 0);
        }
    }

    /** One kind of a structure, offered in the finder's structure list. */
    public record Variant(String id, String label, net.minecraft.resources.Identifier icon) {}

    /**
     * The kinds a structure comes in that the locators tell apart: the village biome kinds and abandoned
     * (zombie) villages. Empty for structures without kinds.
     */
    public static List<Variant> variantsOf(StructureType type) {
        if (type != StructureType.VILLAGE) return List.of();
        List<Variant> out = new ArrayList<>();
        for (String[] v : VillageLocator.variantNames()) {
            out.add(new Variant(v[0], v[1], VillageLocator.variantIcon(v[0])));
        }
        out.add(new Variant("zombie", "Zombie Village", VillageLocator.ZOMBIE_ICON));
        return List.copyOf(out);
    }

    /** One satisfied condition of a found seed: what was found and how far from spawn. */
    public record Hit(String label, int distance) {}

    public record Result(long seed, BlockPos spawn, List<Hit> hits) {}

    /** Structures whose nearest search costs a second or more per seed; still offered, but checked last. */
    private static final Set<StructureType> SLOW_STRUCTURES = EnumSet.of(
            StructureType.VILLAGE, StructureType.CAMP, StructureType.RUINED_PORTAL, StructureType.SHIPWRECK,
            StructureType.OCEAN_RUIN, StructureType.MONUMENT, StructureType.FOSSIL, StructureType.DESERT_WELL);

    /**
     * Overworld structures the finder can look for. Features that need a full decoration replay per chunk
     * (dungeons, golden apples, ore veins, caves, ravines, lava pools, geodes) take seconds to a minute per
     * seed and are left out.
     */
    public static List<StructureType> searchableStructures() {
        Set<StructureType> excluded = EnumSet.of(StructureType.BIOME, StructureType.GOLDEN_APPLE, StructureType.DUNGEON,
                StructureType.IRON_VEIN, StructureType.COPPER_VEIN, StructureType.CAVE, StructureType.RAVINE,
                StructureType.LAVA_POOL, StructureType.AMETHYST_GEODE);
        List<StructureType> out = new ArrayList<>();
        for (StructureType type : StructureType.values()) {
            if (type.getDimension() == StructureType.Dimension.OVERWORLD && !excluded.contains(type)) {
                out.add(type);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Where a new world's spawn will be, to within the spawn chunk: the chunk vanilla starts its spawn search
     * from ({@code ChunkGenerator#getOrigin}), at its centre and its generated surface. The server then takes
     * the first valid block in that chunk or one of its neighbours, so the real spawn is almost always inside
     * this chunk.
     */
    public static BlockPos approximateSpawn(long seed) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        NoiseBasedChunkGenerator generator;
        RandomState randomState;
        synchronized (provider) {
            if (!provider.ensureReady(seed, StructureType.Dimension.OVERWORLD)) {
                return new BlockPos(0, 64, 0);
            }
            generator = provider.getActiveGenerator();
            randomState = provider.getRandomState();
        }
        ChunkPos chunk = generator.getOrigin(randomState);
        int x = chunk.x() * 16 + 8;
        int z = chunk.z() * 16 + 8;
        int y = 64;
        try {
            y = generator.getFirstFreeHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG,
                    LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth()), randomState);
        } catch (Throwable ignored) {
        }
        return new BlockPos(x, y, z);
    }

    /** Checks one seed; {@code null} when a condition fails or the check was cancelled. */
    public static Result check(long seed, List<Condition> conditions, BooleanSupplier cancelled) {
        if (seed == 0L) return null;
        List<Condition> ordered = new ArrayList<>(conditions);
        ordered.sort(Comparator.comparingInt(Condition::cost));
        StructureDiskCache.beginTransient(seed);
        try {
            BlockPos spawn = approximateSpawn(seed);
            List<Hit> hits = new ArrayList<>(ordered.size());
            for (Condition c : ordered) {
                if (cancelled.getAsBoolean()) return null;
                int distance;
                if (c.kind() == Kind.BIOME) {
                    distance = BiomeLocator.nearestWithin(seed, c.biome(), spawn, c.radius(), cancelled);
                } else if (c.variant() != null) {
                    distance = nearestOfKind(seed, c, spawn);
                } else {
                    StructureCalculator.StructureLocation loc =
                            StructureCalculator.findNearest(seed, c.structure(), spawn.getX(), spawn.getZ(), c.radius());
                    distance = loc == null ? -1 : (int) loc.horizontalDistanceTo(spawn.getX(), spawn.getZ());
                    if (distance > c.radius()) distance = -1;
                }
                if (distance < 0) return null;
                hits.add(new Hit(c.targetName(), distance));
            }
            return new Result(seed, spawn, List.copyOf(hits));
        } finally {
            StructureDiskCache.endTransient(seed);
        }
    }

    /**
     * Distance to the nearest structure of the condition's kind within its radius, or -1. The nearest
     * structure of the type may be another kind while one of the right kind sits further out, so every
     * structure in the radius is looked at.
     */
    private static int nearestOfKind(long seed, Condition c, BlockPos spawn) {
        int r = (c.radius() >> 4) + 1;
        int cx = spawn.getX() >> 4, cz = spawn.getZ() >> 4;
        List<StructureCalculator.StructureLocation> found = StructureCalculator.findStructuresInRegion(
                seed, c.structure().getDimension(), cx - r, cz - r, cx + r, cz + r, List.of(c.structure()));
        long best = Long.MAX_VALUE;
        for (StructureCalculator.StructureLocation loc : found) {
            if (loc.type() != c.structure() || !c.accepts(loc)) continue;
            long d = loc.horizontalDistanceTo(spawn.getX(), spawn.getZ());
            if (d <= c.radius() && d < best) best = d;
        }
        return best == Long.MAX_VALUE ? -1 : (int) best;
    }

    /** A running or finished search. Only one runs at a time; starting a new one stops the previous. */
    public static final class Search {
        private final List<Condition> conditions;
        private final int maxResults;
        private final AtomicLong checked = new AtomicLong();
        private final List<Result> results = Collections.synchronizedList(new ArrayList<>());
        private final long startNanos = System.nanoTime();
        private volatile long endNanos = 0L;
        private volatile boolean stopRequested = false;
        private volatile String error = null;
        private final Thread thread;
        private final Thread previous;

        private Search(List<Condition> conditions, int maxResults, Thread previous) {
            this.conditions = List.copyOf(conditions);
            this.maxResults = maxResults;
            this.previous = previous;
            this.thread = new Thread(this::run, "SeedBase-SeedFinder");
            this.thread.setDaemon(true);
            this.thread.setPriority(Thread.MIN_PRIORITY);
        }

        private void run() {
            SecureRandom random = new SecureRandom();
            try {
                // Searches share the biome provider's seed state, so never overlap with the one before.
                if (previous != null) previous.join();
                while (!stopRequested && results.size() < maxResults) {
                    long seed = random.nextLong();
                    Result r = check(seed, conditions, () -> stopRequested);
                    if (stopRequested) break;
                    checked.incrementAndGet();
                    if (r != null) results.add(r);
                }
            } catch (Throwable t) {
                error = t.toString();
            } finally {
                endNanos = System.nanoTime();
            }
        }

        public void stop() {
            stopRequested = true;
        }

        public boolean isRunning() {
            return thread.isAlive();
        }

        public long checked() {
            return checked.get();
        }

        public double seedsPerSecond() {
            long end = endNanos != 0L ? endNanos : System.nanoTime();
            double seconds = (end - startNanos) / 1e9;
            return seconds <= 0 ? 0 : checked.get() / seconds;
        }

        public List<Result> results() {
            synchronized (results) {
                return List.copyOf(results);
            }
        }

        public List<Condition> conditions() {
            return conditions;
        }

        public String error() {
            return error;
        }
    }

    private static volatile Search current;

    /** Starts a search; a previous one is asked to stop and the new one waits for it to end first. */
    public static synchronized Search start(List<Condition> conditions, int maxResults) {
        Search before = current;
        if (before != null) before.stop();
        Search search = new Search(conditions, maxResults, before != null ? before.thread : null);
        current = search;
        search.thread.start();
        return search;
    }

    /** Asks the running search to stop after the seed it is on; returns at once. */
    public static void stop() {
        Search s = current;
        if (s != null) s.stop();
    }

    /** True when no search thread is running, so the map may use the biome provider again. */
    public static boolean isIdle() {
        Search s = current;
        return s == null || !s.isRunning();
    }

    public static Search current() {
        return current;
    }
}
