package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.structures.EndCityPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.seedbase.core.StructureCalculator.StructureLocation;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Ground-truth comparison against region files written by a real Minecraft 26.4 dedicated server.
 * Runs only when SEEDBASE_LIVE_WORLD points at the world folder generated with the live seed.
 */
class LiveWorld264GroundTruthTest {
    static final long SEED = Vanilla264TestHarness.LIVE_MC_264_SEED;

    record Area(int minCx, int minCz, int maxCx, int maxCz) {
        boolean contains(int cx, int cz) {
            return cx >= minCx && cx <= maxCx && cz >= minCz && cz <= maxCz;
        }

        Area shrink(int n) {
            return new Area(minCx + n, minCz + n, maxCx - n, maxCz - n);
        }

        boolean containsBlock(int x, int z) {
            return contains(x >> 4, z >> 4);
        }
    }

    static final Area OW = new Area(-41, -41, 40, 40);
    static final Area NETHER = new Area(-25, -25, 24, 24);
    static final Area END = new Area(21, 51, 58, 88);

    static Path worldDir;
    static final List<String> report = new ArrayList<>();
    static final Map<String, int[]> summary = new LinkedHashMap<>(); // type -> {real, mod, matched, issues}

    @BeforeAll
    static void setUp() {
        String env = System.getenv("SEEDBASE_LIVE_WORLD");
        Assumptions.assumeTrue(env != null && Files.isDirectory(Path.of(env)), "SEEDBASE_LIVE_WORLD not set");
        worldDir = Path.of(env);
        Vanilla264TestHarness.ensureBootstrapped();
    }

    // ---------------------------------------------------------------- region IO

    static final class Section {
        String[] palette;
        long[] data;
        int bits;
        String[] biomePalette;
        long[] biomeData;
        int biomeBits;

        String block(int lx, int ly, int lz) {
            if (data == null || palette.length == 1) return palette[0];
            int idx = (ly << 8) | (lz << 4) | lx;
            int per = 64 / bits;
            long v = (data[idx / per] >>> ((idx % per) * bits)) & ((1L << bits) - 1);
            return palette[(int) v];
        }

        String biome(int lx, int ly, int lz) {
            if (biomeData == null || biomePalette.length == 1) return biomePalette[0];
            int idx = (ly << 8) | (lz << 4) | lx;
            int per = 64 / biomeBits;
            long v = (biomeData[idx / per] >>> ((idx % per) * biomeBits)) & ((1L << biomeBits) - 1);
            return biomePalette[(int) v];
        }
    }

    static final class Chunk {
        int cx, cz;
        String status;
        Map<Integer, Section> sections = new HashMap<>();
        ListTag blockEntities;
        CompoundTag starts;

        String block(int x, int y, int z) {
            Section s = sections.get(y >> 4);
            if (s == null) return "minecraft:air";
            return s.block(x & 15, y & 15, z & 15);
        }
    }

    static final class World {
        final Path regionDir;
        final Path entityDir;
        final Map<Long, Chunk> cache = new LinkedHashMap<>(4096, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Chunk> e) {
                return size() > 2500;
            }
        };

        World(Path dimDir) {
            this.regionDir = dimDir.resolve("region");
            this.entityDir = dimDir.resolve("entities");
        }

        Chunk chunk(int cx, int cz) {
            long k = (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
            Chunk c = cache.get(k);
            if (c == null && !cache.containsKey(k)) {
                CompoundTag tag = readRaw(regionDir, cx, cz);
                c = tag == null ? null : parse(tag);
                cache.put(k, c);
            }
            return c;
        }

        String block(int x, int y, int z) {
            Chunk c = chunk(x >> 4, z >> 4);
            return c == null ? null : c.block(x, y, z);
        }

        String biomeAt(int x, int y, int z) {
            Chunk c = chunk(x >> 4, z >> 4);
            if (c == null) return null;
            Section s = c.sections.get(y >> 4);
            if (s == null || s.biomePalette == null) return null;
            if (s.biomeData != null && s.biomeData.length < (4096 + (64 / s.biomeBits) - 1) / (64 / s.biomeBits)) {
                throw new IllegalStateException("unexpected biome container size " + s.biomeData.length);
            }
            return s.biome(x & 15, y & 15, z & 15);
        }
    }

    static CompoundTag readRaw(Path dir, int cx, int cz) {
        Path f = dir.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!Files.exists(f)) return null;
        try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r")) {
            int idx = (cx & 31) + (cz & 31) * 32;
            raf.seek(idx * 4L);
            int loc = raf.readInt();
            int off = loc >>> 8;
            if (off == 0) return null;
            raf.seek(off * 4096L);
            int len = raf.readInt();
            int comp = raf.readByte() & 0xFF;
            byte[] buf = new byte[len - 1];
            raf.readFully(buf);
            if ((comp & 128) != 0) {
                throw new IllegalStateException("external chunk not supported " + cx + "," + cz);
            }
            InputStream in = switch (comp) {
                case 1 -> new GZIPInputStream(new ByteArrayInputStream(buf));
                case 2 -> new InflaterInputStream(new ByteArrayInputStream(buf));
                case 3 -> new ByteArrayInputStream(buf);
                default -> throw new IllegalStateException("unsupported compression " + comp);
            };
            try (DataInputStream dis = new DataInputStream(in)) {
                return NbtIo.read(dis, NbtAccounter.unlimitedHeap());
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    static String stateString(Tag t) {
        String name;
        CompoundTag props = new CompoundTag();
        if (t instanceof CompoundTag st) {
            if (st.contains("id")) {
                name = st.getStringOr("id", "?");
                props = st.getCompoundOrEmpty("properties");
            } else if (st.contains("Name")) {
                name = st.getStringOr("Name", "?");
                props = st.getCompoundOrEmpty("Properties");
            } else {
                name = st.getStringOr("", "?");
            }
        } else {
            name = t.asString().orElse("?");
        }
        if (!name.contains(":")) name = "minecraft:" + name;
        if (name.equals("minecraft:lava") || name.equals("minecraft:water")) {
            return name + "[" + props.getStringOr("level", "0") + "]";
        }
        return name;
    }

    static Chunk parse(CompoundTag tag) {
        Chunk c = new Chunk();
        c.cx = tag.getIntOr("xPos", 0);
        c.cz = tag.getIntOr("zPos", 0);
        c.status = tag.getStringOr("status", tag.getStringOr("Status", "?"));
        ListTag secs = tag.getListOrEmpty("sections");
        for (int i = 0; i < secs.size(); i++) {
            CompoundTag s = secs.getCompoundOrEmpty(i);
            Section sec = new Section();
            CompoundTag bs = s.getCompoundOrEmpty("block_states");
            ListTag pal = bs.getListOrEmpty("palette");
            sec.palette = new String[Math.max(1, pal.size())];
            if (pal.size() == 0) sec.palette[0] = "minecraft:air";
            for (int p = 0; p < pal.size(); p++) sec.palette[p] = stateString(pal.get(p));
            sec.data = bs.getLongArray("data").orElse(null);
            sec.bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(Math.max(1, sec.palette.length - 1)));
            CompoundTag bio = s.getCompoundOrEmpty("biomes");
            ListTag bpal = bio.getListOrEmpty("palette");
            if (bpal.size() > 0) {
                sec.biomePalette = new String[bpal.size()];
                for (int p = 0; p < bpal.size(); p++) {
                    Tag bt = bpal.get(p);
                    sec.biomePalette[p] = bt instanceof CompoundTag bc ? bc.getStringOr("", "?") : bt.asString().orElse("?");
                }
                sec.biomeData = bio.getLongArray("data").orElse(null);
                sec.biomeBits = 32 - Integer.numberOfLeadingZeros(Math.max(1, bpal.size() - 1));
            }
            c.sections.put((int) s.getByte("Y").orElse((byte) 0), sec);
        }
        c.blockEntities = tag.getListOrEmpty("block_entities");
        c.starts = tag.getCompoundOrEmpty("structures").getCompoundOrEmpty("starts");
        return c;
    }

    // ---------------------------------------------------------------- reporting

    static void issue(String type, String msg) {
        report.add("[" + type + "] " + msg);
        summary.computeIfAbsent(type, k -> new int[4])[3]++;
    }

    static void counts(String type, int real, int mod, int matched) {
        int[] s = summary.computeIfAbsent(type, k -> new int[4]);
        s[0] += real;
        s[1] += mod;
        s[2] += matched;
    }

    static void out(String line) {
        System.out.println(line);
        report.add(line);
    }

    // ---------------------------------------------------------------- main test

    @Test
    void compareAllLocatorsAgainstRealServerWorld() throws IOException {
        Path dims = worldDir.resolve("dimensions/minecraft");
        World ow = new World(dims.resolve("overworld"));
        World nether = new World(dims.resolve("the_nether"));
        World end = new World(dims.resolve("the_end"));

        boolean iceOnly = System.getenv("SEEDBASE_LIVE_ICE_ONLY") != null;
        if (!iceOnly) {
        verifyStatus(ow, OW, "overworld");
        verifyStatus(nether, NETHER, "the_nether");
        verifyStatus(end, END, "the_end");

        compareStructures(ow, OW, StructureType.Dimension.OVERWORLD);
        compareStructures(nether, NETHER, StructureType.Dimension.NETHER);
        compareStructures(end, END, StructureType.Dimension.END);

        compareBiomes(ow, OW, StructureType.Dimension.OVERWORLD, 64);
        compareBiomes(nether, NETHER, StructureType.Dimension.NETHER, 16);
        compareBiomes(end, END, StructureType.Dimension.END, 16);

        compareOverworldFeatures(ow, OW, "main");
        compareEndGateways(end, END);

        String extra = System.getenv("SEEDBASE_LIVE_EXTRA");
        if (extra != null && !extra.isBlank()) {
            for (String spec : extra.split(";")) {
                String[] f = spec.trim().split(",");
                String dimName = f[0];
                Area gen = new Area(Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]), Integer.parseInt(f[4]));
                Area eval = gen.shrink(1);
                String tag = dimName + "_" + gen.minCx + "_" + gen.minCz;
                out("\n===== EXTRA AREA " + tag + " eval " + eval + " =====");
                switch (dimName) {
                    case "overworld" -> {
                        verifyStatus(ow, eval, tag);
                        compareStructures(ow, eval, StructureType.Dimension.OVERWORLD);
                        compareOverworldFeatures(ow, eval, tag);
                    }
                    case "the_nether" -> {
                        verifyStatus(nether, eval, tag);
                        compareStructures(nether, eval, StructureType.Dimension.NETHER);
                    }
                    default -> {
                        verifyStatus(end, eval, tag);
                        compareStructures(end, eval, StructureType.Dimension.END);
                        compareEndGateways(end, eval);
                    }
                }
            }
        }

        }

        String ice = System.getenv("SEEDBASE_LIVE_ICE");
        if (ice != null && !ice.isBlank()) {
            for (String spec : ice.split(";")) {
                String[] f = spec.trim().split(",");
                Area gen = new Area(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]));
                out("\n===== ICE AREA " + gen + " =====");
                compareIceCaves(ow, gen);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("\n===== SUMMARY (type: real / mod / matched / issues) =====\n");
        for (var e : summary.entrySet()) {
            int[] s = e.getValue();
            sb.append(String.format("%-22s real=%-6d mod=%-6d matched=%-6d issues=%d%n", e.getKey(), s[0], s[1], s[2], s[3]));
        }
        out(sb.toString());
        Path outFile = Path.of(System.getenv().getOrDefault("SEEDBASE_LIVE_REPORT", "build/live-world-report.txt"));
        Files.createDirectories(outFile.toAbsolutePath().getParent());
        Files.writeString(outFile, String.join("\n", report), StandardCharsets.UTF_8);
        System.out.println("Report written to " + outFile.toAbsolutePath());
    }

    static void verifyStatus(World w, Area a, String name) {
        int total = 0, full = 0, missing = 0;
        Map<String, Integer> other = new TreeMap<>();
        for (int cx = a.minCx; cx <= a.maxCx; cx++) {
            for (int cz = a.minCz; cz <= a.maxCz; cz++) {
                total++;
                Chunk c = w.chunk(cx, cz);
                if (c == null) {
                    missing++;
                } else if (c.status.equals("minecraft:full")) {
                    full++;
                } else {
                    other.merge(c.status, 1, Integer::sum);
                }
            }
        }
        out(String.format("[status] %s area %s: %d chunks, full=%d missing=%d other=%s", name, a, total, full, missing, other));
        if (full != total) {
            issue("STATUS", name + " has non-full chunks in evaluated area");
        }
    }

    // ---------------------------------------------------------------- structures

    static StructureType typeOf(String id, StructureType.Dimension dim) {
        String p = id.startsWith("minecraft:") ? id.substring(10) : id;
        if (p.startsWith("village_")) return StructureType.VILLAGE;
        if (p.startsWith("abandoned_camp")) return StructureType.CAMP;
        if (p.startsWith("ocean_ruin")) return StructureType.OCEAN_RUIN;
        if (p.startsWith("shipwreck")) return StructureType.SHIPWRECK;
        if (p.startsWith("mineshaft")) return StructureType.MINESHAFT;
        if (p.equals("ruined_portal_nether")) return StructureType.RUINED_PORTAL_NETHER;
        if (p.startsWith("ruined_portal")) return dim == StructureType.Dimension.NETHER
                ? StructureType.RUINED_PORTAL_NETHER : StructureType.RUINED_PORTAL;
        return switch (p) {
            case "trial_chambers" -> StructureType.TRIAL_CHAMBER;
            case "trail_ruins" -> StructureType.TRAIL_RUINS;
            case "stronghold" -> StructureType.STRONGHOLD;
            case "ancient_city" -> StructureType.ANCIENT_CITY;
            case "pillager_outpost" -> StructureType.PILLAGER_OUTPOST;
            case "mansion" -> StructureType.MANSION;
            case "buried_treasure" -> StructureType.BURIED_TREASURE;
            case "desert_pyramid" -> StructureType.DESERT_TEMPLE;
            case "monument" -> StructureType.MONUMENT;
            case "jungle_pyramid" -> StructureType.JUNGLE_TEMPLE;
            case "swamp_hut" -> StructureType.WITCH_HUT;
            case "igloo" -> StructureType.IGLOO;
            case "fortress" -> StructureType.NETHER_FORTRESS;
            case "bastion_remnant" -> StructureType.BASTION;
            case "nether_fossil" -> StructureType.NETHER_FOSSIL;
            case "end_city" -> StructureType.END_CITY;
            default -> null;
        };
    }

    static List<StructureType> structureTypes(StructureType.Dimension dim) {
        List<StructureType> list = new ArrayList<>();
        for (StructureType t : StructureType.values()) {
            if (t.getDimension() != dim) continue;
            switch (t) {
                case BIOME, SLIME_CHUNK, IRON_VEIN, COPPER_VEIN, DUNGEON, GOLDEN_APPLE, RAVINE, CAVE,
                     AMETHYST_GEODE, FOSSIL, DESERT_WELL, LAVA_POOL, END_GATEWAY, ICE_CAVES, ICE_CREVASSE -> {
                }
                default -> list.add(t);
            }
        }
        return list;
    }

    static final List<BoundingBox> realStructureBoxes = new ArrayList<>();

    static boolean insideStructure(Cluster c) {
        for (BoundingBox bb : realStructureBoxes) {
            for (P p : c.pts) {
                if (bb.inflatedBy(2).isInside(p.x, p.y, p.z)) return true;
            }
        }
        return false;
    }

    record RealStart(String id, StructureType type, int cx, int cz, StructureStart start) {}

    static void compareStructures(World w, Area a, StructureType.Dimension dim) {
        var structReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        var ctx = new StructurePieceSerializationContext(
                Vanilla264TestHarness.registryAccess(), Vanilla264TestHarness.templateManager());
        Map<String, RealStart> real = new HashMap<>();
        for (int cx = a.minCx; cx <= a.maxCx; cx++) {
            for (int cz = a.minCz; cz <= a.maxCz; cz++) {
                Chunk c = w.chunk(cx, cz);
                if (c == null) continue;
                for (String key : c.starts.keySet()) {
                    CompoundTag st = c.starts.getCompoundOrEmpty(key);
                    if ("INVALID".equals(st.getStringOr("id", ""))) continue;
                    StructureType t = typeOf(key, dim);
                    if (t == null) {
                        issue("UNMAPPED", "Unknown structure id " + key);
                        continue;
                    }
                    Structure s = structReg.getOrThrow(net.minecraft.resources.ResourceKey.create(
                            Registries.STRUCTURE, Identifier.parse(key))).value();
                    StructureStart start = StructureStart.load(ctx, st, SEED, s);
                    real.put(t + "@" + cx + "," + cz, new RealStart(key, t, cx, cz, start));
                    // Only structures that place lava (ruined portals) or bone blocks (trial chambers) are excluded,
                    // and only by their individual piece boxes.
                    if (dim == StructureType.Dimension.OVERWORLD && (key.contains("ruined_portal") || key.contains("trial_chambers") || key.contains("stronghold"))) {
                        for (StructurePiece piece : start.getPieces()) realStructureBoxes.add(piece.getBoundingBox());
                    }
                }
            }
        }

        List<StructureType> types = structureTypes(dim);
        List<StructureLocation> mod = StructureCalculator.computeUncachedRange(
                SEED, dim, a.minCx, a.minCz, a.maxCx, a.maxCz, types);
        Map<String, StructureLocation> modMap = new HashMap<>();
        for (StructureLocation l : mod) {
            modMap.put(l.type() + "@" + l.chunkX() + "," + l.chunkZ(), l);
        }

        // Strongholds are reported at the portal room, whose chunk differs from the start chunk.
        for (var e : real.entrySet()) {
            if (e.getValue().type != StructureType.STRONGHOLD) continue;
            BoundingBox bb = e.getValue().start.getBoundingBox();
            String found = null;
            for (var m : modMap.entrySet()) {
                StructureLocation l = m.getValue();
                if (l.type() == StructureType.STRONGHOLD && bb.isInside(l.blockX(), l.blockY(), l.blockZ())) found = m.getKey();
            }
            if (found != null && !found.equals(e.getKey())) modMap.put(e.getKey(), modMap.remove(found));
        }

        EnumMap<StructureType, int[]> per = new EnumMap<>(StructureType.class);
        for (StructureType t : types) per.put(t, new int[3]);
        for (RealStart r : real.values()) per.get(r.type)[0]++;
        for (StructureLocation l : mod) per.get(l.type())[1]++;

        for (var e : real.entrySet()) {
            RealStart r = e.getValue();
            StructureLocation l = modMap.get(e.getKey());
            if (l == null) {
                issue(r.type.name(), "MISSING in mod: " + r.id + " start chunk (" + r.cx + "," + r.cz + ") bb=" + r.start.getBoundingBox());
                continue;
            }
            per.get(r.type)[2]++;
            String err = coordinateCheck(w, r, l);
            if (err != null) {
                issue(r.type.name(), "COORD " + r.id + " chunk (" + r.cx + "," + r.cz + "): " + err);
            }
        }
        for (var e : modMap.entrySet()) {
            if (!real.containsKey(e.getKey())) {
                StructureLocation l = e.getValue();
                issue(l.type().name(), "EXTRA in mod (not in world): " + l.displayName() + " at (" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ") chunk (" + l.chunkX() + "," + l.chunkZ() + ")");
            }
        }
        for (var e : per.entrySet()) {
            counts(e.getKey().name(), e.getValue()[0], e.getValue()[1], e.getValue()[2]);
            out(String.format("[%s] %-20s real=%d mod=%d matched=%d", dim, e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2]));
        }
    }

    static String coordinateCheck(World w, RealStart r, StructureLocation l) {
        StructureStart start = r.start;
        List<StructurePiece> pieces = start.getPieces();
        BoundingBox first = pieces.getFirst().getBoundingBox();
        BoundingBox full = start.getBoundingBox();
        String got = "(" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ")";
        switch (r.type) {
            case VILLAGE -> {
                String expLabel = VillageLocator.getDisplayNameForVariant(r.id.substring(10));
                int ex = (first.minX() + first.maxX()) / 2, ez = (first.minZ() + first.maxZ()) / 2;
                if (ex != l.blockX() || ez != l.blockZ() || !expLabel.equals(l.displayName())) {
                    return "expected xz (" + ex + "," + ez + ") " + expLabel + " got " + got + " " + l.displayName();
                }
            }
            case CAMP, TRIAL_CHAMBER, TRAIL_RUINS, PILLAGER_OUTPOST -> {
                int ex = (first.minX() + first.maxX()) / 2, ez = (first.minZ() + first.maxZ()) / 2;
                if (ex != l.blockX() || ez != l.blockZ() || l.blockY() < first.minY() || l.blockY() > first.maxY() + 2) {
                    return "expected (" + ex + ", y in [" + first.minY() + ".." + (first.maxY() + 2) + "], " + ez + ") got " + got;
                }
            }
            case ANCIENT_CITY -> {
                int ex = (first.minX() + first.maxX()) / 2, ez = (first.minZ() + first.maxZ()) / 2;
                if (ex != l.blockX() || ez != l.blockZ() || l.blockY() != -27) {
                    return "expected (" + ex + ",-27," + ez + ") got " + got;
                }
            }
            case RUINED_PORTAL, RUINED_PORTAL_NETHER -> {
                BlockPos c = first.getCenter();
                if (c.getX() != l.blockX() || c.getZ() != l.blockZ() || Math.abs(first.minY() - l.blockY()) > 2) {
                    return "expected (" + c.getX() + ", ~" + first.minY() + ", " + c.getZ() + ") got " + got;
                }
            }
            case SHIPWRECK, OCEAN_RUIN -> {
                BlockPos c = first.getCenter();
                if (c.getX() != l.blockX() || c.getZ() != l.blockZ()) {
                    return "expected xz (" + c.getX() + "," + c.getZ() + ") got " + got;
                }
            }
            case DESERT_TEMPLE, JUNGLE_TEMPLE -> {
                if (l.blockX() != (l.chunkX() << 4) + 8 || l.blockZ() != (l.chunkZ() << 4) + 8) {
                    return "expected chunk center got " + got;
                }
            }
            case MANSION -> {
                if (l.blockX() != (l.chunkX() << 4) + 7 || l.blockZ() != (l.chunkZ() << 4) + 7) {
                    return "expected chunk+7 got " + got;
                }
            }
            case MONUMENT -> {
                if (l.blockX() != l.chunkX() << 4 || l.blockZ() != l.chunkZ() << 4 || l.blockY() != 61) {
                    return "expected chunk origin y61 got " + got;
                }
            }
            case WITCH_HUT, IGLOO -> {
                if (l.blockX() < full.minX() - 1 || l.blockX() > full.maxX() + 1 || l.blockZ() < full.minZ() - 1 || l.blockZ() > full.maxZ() + 1) {
                    return "outside bb " + full + " got " + got;
                }
            }
            case BURIED_TREASURE -> {
                BlockPos chest = findChest(w, r.cx, r.cz, "minecraft:chests/buried_treasure");
                if (chest == null) return "no buried treasure chest block entity in start chunk";
                if (chest.getX() != l.blockX() || chest.getY() != l.blockY() || chest.getZ() != l.blockZ()) {
                    return "real chest at (" + chest.getX() + "," + chest.getY() + "," + chest.getZ() + ") got " + got;
                }
            }
            case NETHER_FORTRESS -> {
                BlockPos c = first.getCenter();
                if (!c.equals(new BlockPos(l.blockX(), l.blockY(), l.blockZ()))) {
                    return "expected " + c + " got " + got;
                }
            }
            case BASTION -> {
                int ex = (first.minX() + first.maxX()) / 2, ez = (first.minZ() + first.maxZ()) / 2;
                if (ex != l.blockX() || ez != l.blockZ() || l.blockY() != 33) {
                    return "expected (" + ex + ",33," + ez + ") got " + got;
                }
            }
            case NETHER_FOSSIL -> {
                BlockPos tp = ((TemplateStructurePiece) pieces.getFirst()).templatePosition();
                if (!tp.equals(new BlockPos(l.blockX(), l.blockY(), l.blockZ()))) {
                    return "expected template pos " + tp + " got " + got;
                }
            }
            case STRONGHOLD -> {
                for (StructurePiece p : pieces) {
                    if (p instanceof StrongholdPieces.PortalRoom pr) {
                        BlockPos exp = portalFrameCenter(pr);
                        if (!exp.equals(new BlockPos(l.blockX(), l.blockY(), l.blockZ()))) {
                            return "expected portal frame center " + exp + " got " + got;
                        }
                        return null;
                    }
                }
                return "no portal room in real start";
            }
            case END_CITY -> {
                return endCityCheck(r, l);
            }
            case MINESHAFT -> {
                BlockPos c = first.getCenter();
                if (!first.isInside(new BlockPos(l.blockX(), l.blockY(), l.blockZ()))
                        && !full.isInside(new BlockPos(l.blockX(), l.blockY(), l.blockZ()))) {
                    return "outside mineshaft bb " + full + " (room center " + c + ") got " + got;
                }
            }
            default -> {
            }
        }
        return null;
    }

    static BlockPos portalFrameCenter(StrongholdPieces.PortalRoom pr) {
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

    static String endCityCheck(RealStart r, StructureLocation l) {
        var serCtx = new StructurePieceSerializationContext(
                Vanilla264TestHarness.registryAccess(), Vanilla264TestHarness.templateManager());
        EndCityPieces.EndCityPiece ship = null, top = null, fat = null;
        for (StructurePiece p : r.start.getPieces()) {
            if (p instanceof EndCityPieces.EndCityPiece ecp) {
                String tpl = ecp.createTag(serCtx).getStringOr("Template", "");
                if (tpl.endsWith("ship")) {
                    ship = ecp;
                } else if (tpl.endsWith("tower_top") && !tpl.contains("fat")) {
                    if (top == null || ecp.getBoundingBox().maxY() > top.getBoundingBox().maxY()) top = ecp;
                } else if (tpl.contains("fat_tower_top")) {
                    if (fat == null || ecp.getBoundingBox().maxY() > fat.getBoundingBox().maxY()) fat = ecp;
                }
            }
        }
        BlockPos got = new BlockPos(l.blockX(), l.blockY(), l.blockZ());
        if (ship != null) {
            if (!EndCityLocator.NAME_WITH_SHIP.equals(l.displayName())) return "real city has ship but label=" + l.displayName();
            BlockPos exp = StructureTemplate.calculateRelativePosition(ship.placeSettings(), new BlockPos(6, 5, 7)).offset(ship.templatePosition());
            if (!exp.equals(got)) return "elytra frame expected " + exp + " got " + got;
            shipTargets.add(exp);
        } else {
            if (!EndCityLocator.NAME_WITHOUT_SHIP.equals(l.displayName())) return "real city has no ship but label=" + l.displayName();
            BlockPos exp = top != null
                    ? StructureTemplate.calculateRelativePosition(top.placeSettings(), new BlockPos(4, 4, 4)).offset(top.templatePosition())
                    : fat != null
                    ? StructureTemplate.calculateRelativePosition(fat.placeSettings(), new BlockPos(8, 4, 8)).offset(fat.templatePosition())
                    : null;
            if (exp != null && !exp.equals(got)) return "tower top expected " + exp + " got " + got;
        }
        return null;
    }

    static final List<BlockPos> shipTargets = new ArrayList<>();

    static BlockPos findChest(World w, int cx, int cz, String lootTable) {
        Chunk c = w.chunk(cx, cz);
        if (c == null) return null;
        for (int i = 0; i < c.blockEntities.size(); i++) {
            CompoundTag be = c.blockEntities.getCompoundOrEmpty(i);
            if (lootTable.equals(be.getStringOr("LootTable", ""))) {
                return new BlockPos(be.getIntOr("x", 0), be.getIntOr("y", 0), be.getIntOr("z", 0));
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- biomes

    static void compareBiomes(World w, Area a, StructureType.Dimension dim, int quartY) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        provider.ensureReady(SEED, dim);
        var wg = Vanilla264TestHarness.worldgen(SEED, dim);
        var sampler = wg.randomState().createClimateSampler(net.minecraft.world.level.levelgen.densityfunction.SamplerContext.EMPTY_UNCACHED);
        var vanResolver = wg.generator().getBiomeSource().createResolver(sampler);
        var zoom = new net.minecraft.world.level.biome.BiomeManager(vanResolver::getNoiseBiome,
                net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(SEED));
        int y = quartY << 2;
        int total = 0, modVsRealQuart = 0, noiseVsRealQuart = 0, modVsNoise = 0;
        int perBlock = 0, perBlockNoise = 0, perBlockZoom = 0, perBlockMod = 0, perBlockTile = 0, perBlockTileFar = 0;
        // What the map tiles render: close zoom (grid of quarts) and far zoom (direct lookups).
        int tileY = WorldTerrainProvider.tileBiomeY(dim);
        var tileNear = WorldTerrainProvider.createTileBiomeManager(provider.getActiveResolver(), SEED, dim,
                a.minCx * 16, a.minCz * 16, (a.maxCx - a.minCx + 1) * 16, 1, () -> false);
        var tileFar = WorldTerrainProvider.createTileBiomeManager(provider.getActiveResolver(), SEED, dim,
                a.minCx * 16, a.minCz * 16, (a.maxCx - a.minCx + 1) * 2, 8, () -> false);
        Map<String, Integer> diffs = new TreeMap<>();
        for (int qx = a.minCx * 4; qx <= a.maxCx * 4 + 3; qx++) {
            for (int qz = a.minCz * 4; qz <= a.maxCz * 4 + 3; qz++) {
                int bx = qx << 2, bz = qz << 2;
                String realB = w.biomeAt(bx, y, bz);
                if (realB == null) continue;
                String modB = "minecraft:" + provider.getBiomeIdentifier(bx, bz);
                String noiseB = vanResolver.getNoiseBiome(qx, quartY, qz).unwrapKey().orElseThrow().identifier().toString();
                total++;
                if (noiseB.equals(realB)) noiseVsRealQuart++;
                if (noiseB.equals(modB)) modVsNoise++;
                // Quart-resolution lookup kept for locator internals; reported for reference only.
                if (modB.equals(realB)) {
                    modVsRealQuart++;
                }
                // every block of the 4x4 column footprint
                for (int ox = 0; ox < 4; ox++) {
                    for (int oz = 0; oz < 4; oz++) {
                        String r = w.biomeAt(bx + ox, y, bz + oz);
                        perBlock++;
                        if (r.equals(noiseB)) perBlockNoise++;
                        if (r.equals(modB)) perBlockMod++;
                        if (r.equals(zoom.getBiome(new BlockPos(bx + ox, y, bz + oz)).unwrapKey().orElseThrow().identifier().toString())) perBlockZoom++;
                        String tileB = tileNear.getBiome(bx + ox, tileY, bz + oz).unwrapKey().orElseThrow().identifier().toString();
                        String tileF = tileFar.getBiome(bx + ox, tileY, bz + oz).unwrapKey().orElseThrow().identifier().toString();
                        String realT = w.biomeAt(bx + ox, tileY, bz + oz);
                        if (tileB.equals(realT)) perBlockTile++;
                        else if (diffs.merge("tile " + realT + " vs " + tileB, 1, Integer::sum) <= 2)
                            issue("BIOME_" + dim, "map tile block (" + (bx + ox) + "," + tileY + "," + (bz + oz) + ") real=" + realT + " tile=" + tileB);
                        if (tileF.equals(realT)) perBlockTileFar++;
                    }
                }
            }
        }
        // What the map shows: every block of the area, close and far zoom.
        counts("BIOME_" + dim, perBlock, perBlock, Math.min(perBlockTile, perBlockTileFar));
        out(String.format("[biome %s] y=%d quart columns=%d: mod==real %d, vanillaNoise==real %d, mod==vanillaNoise %d; "
                        + "per-block (%d): real==mod %d, real==vanillaNoise(quart) %d, real==BiomeManager.getBiome %d, real==tile(near) %d, real==tile(far) %d; diffs=%s",
                dim, y, total, modVsRealQuart, noiseVsRealQuart, modVsNoise, perBlock, perBlockMod, perBlockNoise, perBlockZoom, perBlockTile, perBlockTileFar, diffs));
    }


    // ---------------------------------------------------------------- ice caves and crevasses

    static void compareIceCaves(World w, Area gen) {
        Area eval = gen.shrink(2);
        verifyStatus(w, eval, "ice");

        // Ice Caves: one pin per 4x4-chunk cell; every pin must stand in a block whose stored biome is
        // ice_caves, and every cell whose real chunks hold ice_caves between Y -60 and 255 needs a pin.
        int c = IceCaveLocator.CELL_CHUNKS;
        int cellMinX = Math.floorDiv(eval.minCx + c - 1, c), cellMaxX = Math.floorDiv(eval.maxCx + 1, c) - 1;
        int cellMinZ = Math.floorDiv(eval.minCz + c - 1, c), cellMaxZ = Math.floorDiv(eval.maxCz + 1, c) - 1;
        List<StructureLocation> cavePins = IceCaveLocator.findIceCavesInRegion(
                SEED, cellMinX * c, cellMinZ * c, cellMaxX * c + c - 1, cellMaxZ * c + c - 1, () -> false);
        Map<Long, StructureLocation> pinByCell = new HashMap<>();
        int pinsInIce = 0;
        for (StructureLocation l : cavePins) {
            pinByCell.put((((long) Math.floorDiv(l.chunkX(), c)) << 32) ^ (Math.floorDiv(l.chunkZ(), c) & 0xFFFFFFFFL), l);
            String b = w.biomeAt(l.blockX(), l.blockY(), l.blockZ());
            if ("minecraft:ice_caves".equals(b)) {
                pinsInIce++;
            } else {
                issue("ICE_CAVES", "pin " + l.blockX() + "," + l.blockY() + "," + l.blockZ() + " stands in " + b);
            }
        }
        int realCells = 0, matchedCells = 0;
        for (int gx = cellMinX; gx <= cellMaxX; gx++) {
            for (int gz = cellMinZ; gz <= cellMaxZ; gz++) {
                boolean real = false;
                for (int cx = gx * c; cx < gx * c + c && !real; cx++) {
                    for (int cz = gz * c; cz < gz * c + c && !real; cz++) {
                        Chunk ch = w.chunk(cx, cz);
                        if (ch == null) continue;
                        for (var e : ch.sections.entrySet()) {
                            if (e.getKey() < -4 || e.getKey() > 15 || e.getValue().biomePalette == null) continue;
                            if (Arrays.asList(e.getValue().biomePalette).contains("minecraft:ice_caves")) {
                                real = true;
                                break;
                            }
                        }
                    }
                }
                boolean mod = pinByCell.containsKey((((long) gx) << 32) ^ (gz & 0xFFFFFFFFL));
                if (real) realCells++;
                if (real && mod) matchedCells++;
                if (real != mod) {
                    issue("ICE_CAVES", "cell " + gx + "," + gz + " real=" + real + " mod=" + mod);
                }
            }
        }
        counts("ICE_CAVES", realCells, pinByCell.size(), Math.min(matchedCells, pinsInIce));
        out(String.format("[ice_caves] cells real=%d mod=%d matched=%d pinsInIceCavesBiome=%d/%d",
                realCells, pinByCell.size(), matchedCells, pinsInIce, cavePins.size()));

        // Ice Crevasse: real brittle ice clusters vs mod origins (each origin column is capped with brittle ice).
        Set<P> brittle = new HashSet<>();
        for (int cx = eval.minCx; cx <= eval.maxCx; cx++) {
            for (int cz = eval.minCz; cz <= eval.maxCz; cz++) {
                Chunk ch = w.chunk(cx, cz);
                if (ch == null) continue;
                for (var e : ch.sections.entrySet()) {
                    Section sec = e.getValue();
                    if (!Arrays.asList(sec.palette).contains("minecraft:brittle_ice")) continue;
                    for (int ly = 0; ly < 16; ly++)
                        for (int lz = 0; lz < 16; lz++)
                            for (int lx = 0; lx < 16; lx++)
                                if (sec.block(lx, ly, lz).equals("minecraft:brittle_ice"))
                                    brittle.add(new P(cx * 16 + lx, e.getKey() * 16 + ly, cz * 16 + lz));
                }
            }
        }
        long t0 = System.nanoTime();
        List<StructureLocation> crev = IceCaveLocator.findCrevassesInRegion(SEED, eval.minCx, eval.minCz, eval.maxCx, eval.maxCz, () -> false);
        double ms = (System.nanoTime() - t0) / 1e6;
        List<Cluster> clusters = cluster(brittle, 1);
        Area inner = eval.shrink(1);
        int real = 0, matchedReal = 0;
        for (Cluster cl : clusters) {
            P ce = cl.center();
            if (!inner.containsBlock(ce.x(), ce.z())) continue;
            real++;
            boolean hit = false;
            for (StructureLocation l : crev) {
                if (l.blockX() >= cl.minX() - 1 && l.blockX() <= cl.maxX() + 1 && l.blockZ() >= cl.minZ() - 1 && l.blockZ() <= cl.maxZ() + 1
                        && l.blockY() >= cl.minY() - 2 && l.blockY() <= cl.maxY() + 2) {
                    hit = true;
                    break;
                }
            }
            if (hit) matchedReal++;
            else issue("ICE_CREVASSE", "missing real crevasse " + cl.pts().size() + " brittle ice around " + ce + " box "
                    + cl.minX() + "," + cl.minY() + "," + cl.minZ() + ".." + cl.maxX() + "," + cl.maxY() + "," + cl.maxZ());
        }
        int modInner = 0, exact = 0;
        for (StructureLocation l : crev) {
            if (!inner.containsBlock(l.blockX(), l.blockZ())) continue;
            modInner++;
            if (brittle.contains(new P(l.blockX(), l.blockY(), l.blockZ()))) {
                exact++;
                report.add("[ice_crevasse exact] " + l.blockX() + "," + l.blockY() + "," + l.blockZ());
            } else {
                issue("ICE_CREVASSE", "mod crevasse " + l.blockX() + "," + l.blockY() + "," + l.blockZ() + " has "
                        + w.block(l.blockX(), l.blockY(), l.blockZ()) + " (nearest brittle ice " + nearest(new P(l.blockX(), l.blockY(), l.blockZ()), brittle) + ")");
            }
        }
        counts("ICE_CREVASSE", real, modInner, Math.min(matchedReal, exact));
        out(String.format("[ice_crevasse] real clusters=%d matched=%d; mod pins=%d on real brittle ice=%d; brittle blocks=%d; %.0f ms for %d chunks",
                real, matchedReal, modInner, exact, brittle.size(), ms,
                (eval.maxCx - eval.minCx + 1) * (eval.maxCz - eval.minCz + 1)));
    }

    // ---------------------------------------------------------------- overworld features

    record P(int x, int y, int z) {
        double dist(int ox, int oy, int oz) {
            double dx = x - ox, dy = y - oy, dz = z - oz;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    record Cluster(List<P> pts, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        P center() {
            return new P((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2);
        }
    }

    static List<Cluster> cluster(Set<P> pts, int link) {
        List<Cluster> res = new ArrayList<>();
        Set<P> seen = new HashSet<>();
        for (P p : pts) {
            if (!seen.add(p)) continue;
            List<P> comp = new ArrayList<>();
            ArrayDeque<P> q = new ArrayDeque<>();
            q.add(p);
            while (!q.isEmpty()) {
                P c = q.poll();
                comp.add(c);
                for (int dx = -link; dx <= link; dx++)
                    for (int dy = -link; dy <= link; dy++)
                        for (int dz = -link; dz <= link; dz++) {
                            P n = new P(c.x + dx, c.y + dy, c.z + dz);
                            if (pts.contains(n) && seen.add(n)) q.add(n);
                        }
            }
            int a = Integer.MAX_VALUE, b = Integer.MAX_VALUE, cc = Integer.MAX_VALUE, d = Integer.MIN_VALUE, e = Integer.MIN_VALUE, f = Integer.MIN_VALUE;
            for (P c : comp) {
                a = Math.min(a, c.x); b = Math.min(b, c.y); cc = Math.min(cc, c.z);
                d = Math.max(d, c.x); e = Math.max(e, c.y); f = Math.max(f, c.z);
            }
            res.add(new Cluster(comp, a, b, cc, d, e, f));
        }
        return res;
    }

    static boolean nonSolid(String b) {
        return b == null || b.equals("minecraft:air") || b.equals("minecraft:cave_air") || b.startsWith("minecraft:water")
                || b.startsWith("minecraft:lava") || b.equals("minecraft:void_air");
    }

    static boolean naturalRock(String b) {
        if (b == null) return false;
        String n = b.startsWith("minecraft:") ? b.substring(10) : b;
        return n.equals("stone") || n.equals("deepslate") || n.equals("granite") || n.equals("diorite") || n.equals("andesite")
                || n.equals("tuff") || n.equals("dirt") || n.equals("gravel") || n.equals("clay") || n.equals("sand")
                || n.equals("sandstone") || n.equals("red_sand") || n.endsWith("terracotta") || n.endsWith("_ore")
                || n.equals("sulfur") || n.equals("cinnabar") || n.equals("bedrock");
    }

    static void compareOverworldFeatures(World w, Area a, String tag) throws IOException {
        Area inner = a.shrink(2);
        List<StructureType> featTypes = List.of(
                StructureType.DUNGEON, StructureType.GOLDEN_APPLE, StructureType.RAVINE, StructureType.CAVE,
                StructureType.AMETHYST_GEODE, StructureType.FOSSIL, StructureType.DESERT_WELL, StructureType.LAVA_POOL,
                StructureType.IRON_VEIN, StructureType.COPPER_VEIN);
        List<StructureLocation> mod = StructureCalculator.computeUncachedRange(
                SEED, StructureType.Dimension.OVERWORLD, a.minCx, a.minCz, a.maxCx, a.maxCz, featTypes);
        Map<StructureType, List<StructureLocation>> modBy = new EnumMap<>(StructureType.class);
        for (StructureType t : featTypes) modBy.put(t, new ArrayList<>());
        for (StructureLocation l : mod) modBy.get(l.type()).add(l);

        // Scan real blocks
        List<CompoundTag> spawners = new ArrayList<>();
        List<CompoundTag> chests = new ArrayList<>();
        Set<P> amethyst = new HashSet<>(), bone = new HashSet<>(), lava = new HashSet<>();
        Set<P> rawIron = new HashSet<>(), rawCopper = new HashSet<>();
        List<P> wellCandidates = new ArrayList<>();
        for (int cx = a.minCx; cx <= a.maxCx; cx++) {
            for (int cz = a.minCz; cz <= a.maxCz; cz++) {
                Chunk c = w.chunk(cx, cz);
                for (int i = 0; i < c.blockEntities.size(); i++) {
                    CompoundTag be = c.blockEntities.getCompoundOrEmpty(i);
                    String id = be.getStringOr("id", "");
                    if (id.equals("minecraft:mob_spawner")) spawners.add(be);
                    if (id.equals("minecraft:chest") && be.getString("LootTable").isPresent()) chests.add(be);
                }
                for (var se : c.sections.entrySet()) {
                    Section s = se.getValue();
                    boolean interesting = false;
                    for (String n : s.palette) {
                        if (n.equals("minecraft:amethyst_block") || n.equals("minecraft:budding_amethyst") || n.equals("minecraft:bone_block")
                                || n.equals("minecraft:lava[0]") || n.equals("minecraft:raw_iron_block") || n.equals("minecraft:raw_copper_block")
                                || n.equals("minecraft:water[0]")) {
                            interesting = true;
                            break;
                        }
                    }
                    if (!interesting) continue;
                    int baseY = se.getKey() << 4;
                    for (int ly = 0; ly < 16; ly++)
                        for (int lz = 0; lz < 16; lz++)
                            for (int lx = 0; lx < 16; lx++) {
                                String n = s.block(lx, ly, lz);
                                int x = (cx << 4) + lx, y = baseY + ly, z = (cz << 4) + lz;
                                switch (n) {
                                    case "minecraft:amethyst_block", "minecraft:budding_amethyst" -> amethyst.add(new P(x, y, z));
                                    case "minecraft:bone_block" -> bone.add(new P(x, y, z));
                                    case "minecraft:lava[0]" -> {
                                        if (y >= -45) lava.add(new P(x, y, z));
                                    }
                                    case "minecraft:raw_iron_block" -> rawIron.add(new P(x, y, z));
                                    case "minecraft:raw_copper_block" -> rawCopper.add(new P(x, y, z));
                                    case "minecraft:water[0]" -> {
                                        if (y > 40) wellCandidates.add(new P(x, y, z));
                                    }
                                    default -> {
                                    }
                                }
                            }
                }
            }
        }

        // ---- Dungeons: exact spawner position and mob
        Map<P, String> realDungeons = new HashMap<>();
        for (CompoundTag be : spawners) {
            String ent = be.getCompoundOrEmpty("SpawnData").getCompoundOrEmpty("entity").getStringOr("id", "");
            if (ent.equals("minecraft:zombie") || ent.equals("minecraft:skeleton") || ent.equals("minecraft:spider")) {
                realDungeons.put(new P(be.getIntOr("x", 0), be.getIntOr("y", 0), be.getIntOr("z", 0)), ent);
            }
        }
        {
            int matched = 0;
            Map<P, StructureLocation> modD = new HashMap<>();
            for (StructureLocation l : modBy.get(StructureType.DUNGEON)) modD.put(new P(l.blockX(), l.blockY(), l.blockZ()), l);
            for (var e : realDungeons.entrySet()) {
                StructureLocation l = modD.get(e.getKey());
                if (l == null) {
                    issue("DUNGEON", "MISSING real spawner " + e.getValue() + " at " + e.getKey() + nearest(e.getKey(), modD.keySet()));
                    continue;
                }
                String mob = e.getValue().substring(10);
                if (!l.displayName().toLowerCase().contains(mob)) {
                    issue("DUNGEON", "MOB mismatch at " + e.getKey() + " real=" + mob + " mod=" + l.displayName());
                } else {
                    matched++;
                    report.add("[dungeon exact] " + e.getKey().x() + "," + e.getKey().y() + "," + e.getKey().z() + " " + mob);
                }
            }
            for (var e : modD.entrySet()) {
                if (!realDungeons.containsKey(e.getKey())) {
                    issue("DUNGEON", "EXTRA mod dungeon " + e.getValue().displayName() + " at " + e.getKey() + nearest(e.getKey(), realDungeons.keySet()));
                }
            }
            counts("DUNGEON", realDungeons.size(), modD.size(), matched);
        }

        // ---- Dungeon chests: position and loot seed (the seed fixes the loot, golden apples included).
        // Chests a player or an earlier check already opened carry no LootTable and are skipped.
        {
            Map<P, Long> realSeeds = new HashMap<>();
            for (CompoundTag be : chests) {
                if (be.getStringOr("LootTable", "").endsWith("simple_dungeon")) {
                    realSeeds.put(new P(be.getIntOr("x", 0), be.getIntOr("y", 0), be.getIntOr("z", 0)), be.getLongOr("LootTableSeed", 0L));
                }
            }
            if (!realSeeds.isEmpty()) {
                Map<P, Long> modSeeds = new HashMap<>();
                for (DungeonLocator.DungeonChest c : DungeonLocator.findDungeonChestsInRegion(SEED, a.minCx, a.minCz, a.maxCx, a.maxCz)) {
                    if (inner.containsBlock(c.blockX(), c.blockZ())) modSeeds.put(new P(c.blockX(), c.blockY(), c.blockZ()), c.lootSeed());
                }
                int real = 0, exact = 0;
                for (var e : realSeeds.entrySet()) {
                    if (!inner.containsBlock(e.getKey().x(), e.getKey().z())) continue;
                    real++;
                    Long m = modSeeds.get(e.getKey());
                    if (m != null && m.longValue() == e.getValue()) exact++;
                    else issue("DUNGEON_CHEST", "real chest " + e.getKey() + " seed " + e.getValue() + " mod " + m);
                }
                for (var e : modSeeds.entrySet()) {
                    if (!realSeeds.containsKey(e.getKey())) issue("DUNGEON_CHEST", "EXTRA mod chest " + e.getKey());
                }
                counts("DUNGEON_CHEST", real, modSeeds.size(), exact);
            }
        }

        // ---- Golden apple chest dump (verified against real loot via RCON afterwards)
        StringBuilder chestDump = new StringBuilder();
        for (CompoundTag be : chests) {
            String lt = be.getStringOr("LootTable", "");
            if (lt.endsWith("simple_dungeon") || lt.endsWith("desert_pyramid")) {
                chestDump.append(be.getIntOr("x", 0)).append(' ').append(be.getIntOr("y", 0)).append(' ')
                        .append(be.getIntOr("z", 0)).append(' ').append(lt).append(' ')
                        .append(be.getLongOr("LootTableSeed", 0L)).append('\n');
            }
        }
        StringBuilder appleDump = new StringBuilder();
        for (StructureLocation l : modBy.get(StructureType.GOLDEN_APPLE)) {
            appleDump.append(l.blockX()).append(' ').append(l.blockY()).append(' ').append(l.blockZ()).append(' ')
                    .append(l.displayName().replace(' ', '_')).append('\n');
        }
        Path dumpDir = Path.of(System.getenv().getOrDefault("SEEDBASE_LIVE_DUMP", "build/live-world"));
        Files.createDirectories(dumpDir);
        Files.writeString(dumpDir.resolve("real_chests_" + tag + ".txt"), chestDump.toString());
        Files.writeString(dumpDir.resolve("mod_golden_apples_" + tag + ".txt"), appleDump.toString());
        out("[GOLDEN_APPLE] dumped " + chestDump.toString().lines().count() + " real loot chests and "
                + modBy.get(StructureType.GOLDEN_APPLE).size() + " mod golden apples to " + dumpDir.toAbsolutePath());

        // ---- Geodes
        compareGeodes(amethyst, modBy.get(StructureType.AMETHYST_GEODE), inner);
        // ---- Fossils
        matchClusters(w, "FOSSIL", cluster(bone, 2).stream().filter(c -> !insideStructure(c)).toList(),
                modBy.get(StructureType.FOSSIL), inner, 6, 8);
        // ---- Lava pools: real lava-source clusters vs mod lake boxes
        compareLava(cluster(lava, 1).stream().filter(c -> !insideStructure(c)).toList(), modBy.get(StructureType.LAVA_POOL), inner);
        // ---- Desert wells
        compareWells(w, wellCandidates, modBy.get(StructureType.DESERT_WELL), inner);
        // ---- Caves / ravines: mod pin must be carved (non-solid) in real world
        for (StructureType t : List.of(StructureType.CAVE, StructureType.RAVINE)) {
            int ok = 0, n = 0;
            for (StructureLocation l : modBy.get(t)) {
                if (!inner.contains(l.chunkX(), l.chunkZ())) continue;
                n++;
                String b = w.block(l.blockX(), l.blockY(), l.blockZ());
                // Carved voxels may later hold water plants, lush vegetation, or blocks of a geode/structure placed afterwards.
                if (!naturalRock(b)) ok++;
                else issue(t.name(), "pin (" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ") is natural rock in real world: " + b);
            }
            counts(t.name(), n, n, ok);
            out(String.format("[%s] %d pins checked, %d carved in real world", t, n, ok));
        }
        // ---- Ore veins
        compareVeins(w, rawIron, rawCopper, modBy, inner);
    }

    static String nearest(P p, Set<P> set) {
        P best = null;
        double bd = Double.MAX_VALUE;
        for (P q : set) {
            double d = q.dist(p.x, p.y, p.z);
            if (d < bd) {
                bd = d;
                best = q;
            }
        }
        return best == null ? "" : String.format(" (nearest other: %s d=%.1f)", best, bd);
    }

    /**
     * Geodes can touch, and then their amethyst shells form one connected cluster whose centre sits between
     * them (issue #15). Score each predicted geode by the amethyst blocks closest to it instead: every
     * amethyst block goes to the nearest pin within GEODE_REACH, a pin backed by at least GEODE_MIN_BLOCKS
     * of them is a real geode, and amethyst left over forms the real geodes no pin explains.
     */
    static final double GEODE_REACH = 10.0;
    static final int GEODE_MIN_BLOCKS = 40;

    static void compareGeodes(Set<P> amethyst, List<StructureLocation> mod, Area inner) {
        Map<StructureLocation, Integer> backing = new HashMap<>();
        Set<P> unexplained = new HashSet<>();
        for (P p : amethyst) {
            StructureLocation best = null;
            double bd = GEODE_REACH;
            for (StructureLocation l : mod) {
                double d = p.dist(l.blockX(), l.blockY(), l.blockZ());
                if (d <= bd) {
                    bd = d;
                    best = l;
                }
            }
            if (best == null) unexplained.add(p);
            else backing.merge(best, 1, Integer::sum);
        }
        int modIn = 0, matched = 0;
        for (StructureLocation l : mod) {
            if (!inner.contains(l.chunkX(), l.chunkZ())) continue;
            modIn++;
            int n = backing.getOrDefault(l, 0);
            if (n >= GEODE_MIN_BLOCKS) {
                matched++;
            } else {
                issue("AMETHYST_GEODE", String.format("EXTRA mod geode at (%d,%d,%d) with %d amethyst blocks nearby",
                        l.blockX(), l.blockY(), l.blockZ(), n));
            }
        }
        int missing = 0;
        for (Cluster c : cluster(unexplained, 2)) {
            P ctr = c.center();
            if (c.pts().size() < GEODE_MIN_BLOCKS || !inner.containsBlock(ctr.x(), ctr.z())) continue;
            missing++;
            issue("AMETHYST_GEODE", "MISSING real geode around " + ctr + " size=" + c.pts().size());
        }
        counts("AMETHYST_GEODE", matched + missing, modIn, matched);
        out(String.format("[AMETHYST_GEODE] pins(inner)=%d backed by real amethyst=%d; real geodes with no pin=%d",
                modIn, matched, missing));
    }

    static void matchClusters(World w, String type, List<Cluster> clusters, List<StructureLocation> mod, Area inner, int minSize, double tol) {
        List<Cluster> real = clusters.stream().filter(c -> c.pts.size() >= minSize).toList();
        int matched = 0, realIn = 0, modIn = 0;
        Set<StructureLocation> used = new HashSet<>();
        for (Cluster c : real) {
            P ctr = c.center();
            if (!inner.containsBlock(ctr.x, ctr.z)) continue;
            realIn++;
            StructureLocation best = null;
            double bd = Double.MAX_VALUE;
            for (StructureLocation l : mod) {
                double d = ctr.dist(l.blockX(), l.blockY(), l.blockZ());
                if (d < bd) {
                    bd = d;
                    best = l;
                }
            }
            if (best != null && bd <= tol) {
                matched++;
                used.add(best);
            } else {
                issue(type, String.format("MISSING real cluster center %s size=%d bb=[%d,%d,%d..%d,%d,%d] nearest mod d=%.1f %s",
                        ctr, c.pts.size(), c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ, bd,
                        best == null ? "" : "(" + best.blockX() + "," + best.blockY() + "," + best.blockZ() + ")"));
            }
        }
        for (StructureLocation l : mod) {
            if (!inner.contains(l.chunkX(), l.chunkZ())) continue;
            modIn++;
            if (used.contains(l)) continue;
            double bd = Double.MAX_VALUE;
            Cluster bc = null;
            for (Cluster c : clusters) {
                double d = c.center().dist(l.blockX(), l.blockY(), l.blockZ());
                if (d < bd) {
                    bd = d;
                    bc = c;
                }
            }
            if (bd > tol) {
                issue(type, String.format("EXTRA mod at (%d,%d,%d) chunk (%d,%d); nearest real cluster d=%.1f %s",
                        l.blockX(), l.blockY(), l.blockZ(), l.chunkX(), l.chunkZ(), bd, bc == null ? "" : bc.center() + " size=" + bc.pts.size()));
            }
        }
        counts(type, realIn, modIn, matched);
        out(String.format("[%s] real clusters(inner)=%d mod(inner)=%d matched=%d", type, realIn, modIn, matched));
    }

    static void compareLava(List<Cluster> clusters, List<StructureLocation> mod, Area inner) {
        int realIn = 0, matched = 0, modIn = 0, modOk = 0;
        for (Cluster c : clusters) {
            if (c.pts.size() < 3 || c.maxY < -11) continue;
            P ctr = c.center();
            if (!inner.containsBlock(ctr.x, ctr.z)) continue;
            realIn++;
            boolean hit = false;
            for (StructureLocation l : mod) {
                if (boxOverlap(c, l)) {
                    hit = true;
                    break;
                }
            }
            if (hit) matched++;
            else issue("LAVA_POOL", String.format("MISSING real lava cluster center %s size=%d bb=[%d,%d,%d..%d,%d,%d]",
                    ctr, c.pts.size(), c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ));
        }
        for (StructureLocation l : mod) {
            if (!inner.contains(l.chunkX(), l.chunkZ())) continue;
            modIn++;
            boolean hit = false;
            for (Cluster c : clusters) {
                if (boxOverlap(c, l)) {
                    hit = true;
                    break;
                }
            }
            if (hit) modOk++;
            else issue("LAVA_POOL", "EXTRA mod lava pool at (" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ") has no lava source in its lake box");
        }
        counts("LAVA_POOL", realIn, modIn, matched);
        out(String.format("[LAVA_POOL] real lava clusters(>=3, inner)=%d matched=%d; mod pools(inner)=%d with real lava=%d", realIn, matched, modIn, modOk));
    }

    static boolean boxOverlap(Cluster c, StructureLocation l) {
        int x0 = l.blockX() - 8, x1 = l.blockX() + 7, y0 = l.blockY() - 4, y1 = l.blockY() + 3, z0 = l.blockZ() - 8, z1 = l.blockZ() + 7;
        for (P p : c.pts) {
            if (p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1 && p.z >= z0 && p.z <= z1) return true;
        }
        return false;
    }

    static void compareWells(World w, List<P> water, List<StructureLocation> mod, Area inner) {
        // Desert well: plus-shaped water at the same Y with sandstone at the 4 diagonals.
        Set<P> centers = new HashSet<>();
        for (P p : water) {
            boolean plus = true;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                String b = w.block(p.x + d[0], p.y, p.z + d[1]);
                if (b == null || !b.startsWith("minecraft:water")) plus = false;
            }
            if (!plus) continue;
            boolean diag = true;
            for (int[] d : new int[][]{{1, 1}, {-1, 1}, {1, -1}, {-1, -1}}) {
                String b = w.block(p.x + d[0], p.y, p.z + d[1]);
                if (!"minecraft:sandstone".equals(b)) diag = false;
            }
            int slabs = 0;
            for (int dx = -2; dx <= 2; dx++)
                for (int dz = -2; dz <= 2; dz++)
                    if ("minecraft:sandstone_slab".equals(w.block(p.x + dx, p.y + 1, p.z + dz))) slabs++;
            if (diag && slabs >= 4) centers.add(p);
        }
        int realIn = 0, matched = 0, modIn = 0;
        for (P c : centers) {
            if (!inner.containsBlock(c.x, c.z)) continue;
            realIn++;
            boolean hit = false;
            for (StructureLocation l : mod) {
                if (Math.abs(l.blockX() - c.x) <= 2 && Math.abs(l.blockZ() - c.z) <= 2 && Math.abs(l.blockY() - c.y) <= 3) {
                    hit = true;
                    if (l.blockX() != c.x || l.blockZ() != c.z) {
                        issue("DESERT_WELL", "xz offset real water center " + c + " mod (" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ")");
                    }
                }
            }
            if (hit) matched++;
            else issue("DESERT_WELL", "MISSING real well water center " + c);
        }
        for (StructureLocation l : mod) {
            if (!inner.contains(l.chunkX(), l.chunkZ())) continue;
            modIn++;
            boolean hit = centers.stream().anyMatch(c -> Math.abs(l.blockX() - c.x) <= 2 && Math.abs(l.blockZ() - c.z) <= 2);
            if (!hit) issue("DESERT_WELL", "EXTRA mod well at (" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ")");
        }
        counts("DESERT_WELL", realIn, modIn, matched);
        out(String.format("[DESERT_WELL] real wells(inner)=%d mod(inner)=%d matched=%d", realIn, modIn, matched));
    }

    static void compareVeins(World w, Set<P> rawIron, Set<P> rawCopper, Map<StructureType, List<StructureLocation>> modBy, Area inner) {
        for (StructureType t : List.of(StructureType.IRON_VEIN, StructureType.COPPER_VEIN)) {
            boolean iron = t == StructureType.IRON_VEIN;
            int n = 0, ok = 0;
            for (StructureLocation l : modBy.get(t)) {
                if (!inner.contains(l.chunkX(), l.chunkZ())) continue;
                n++;
                String b = w.block(l.blockX(), l.blockY(), l.blockZ());
                boolean isOre = iron
                        ? (b.equals("minecraft:iron_ore") || b.equals("minecraft:deepslate_iron_ore") || b.equals("minecraft:raw_iron_block"))
                        : (b.equals("minecraft:copper_ore") || b.equals("minecraft:deepslate_copper_ore") || b.equals("minecraft:raw_copper_block"));
                if (isOre) ok++;
                else issue(t.name(), "pin (" + l.blockX() + "," + l.blockY() + "," + l.blockZ() + ") is " + b + " in real world");
            }
            // Every raw ore block in the real world must be predicted as vein ore by the mod's predicate
            Set<P> raws = iron ? rawIron : rawCopper;
            int rawIn = 0, rawOk = 0;
            for (P p : raws) {
                if (!inner.containsBlock(p.x, p.z)) continue;
                rawIn++;
                if (OreVeinLocator.isExactSolidOre(SEED, p.x, p.y, p.z, iron)) rawOk++;
                else if (rawIn - rawOk <= 10) issue(t.name(), "real raw block at " + p + " not predicted by isExactSolidOre");
            }
            counts(t.name(), n, n, ok);
            counts(t.name() + "_RAW_BLOCKS", rawIn, rawIn, rawOk);
            out(String.format("[%s] pins=%d ore-at-pin=%d; real raw blocks=%d predicted=%d", t, n, ok, rawIn, rawOk));
        }
    }

    // ---------------------------------------------------------------- end gateways

    static void compareEndGateways(World w, Area a) {
        Area inner = a.shrink(2);
        Set<P> real = new HashSet<>();
        for (int cx = a.minCx; cx <= a.maxCx; cx++) {
            for (int cz = a.minCz; cz <= a.maxCz; cz++) {
                Chunk c = w.chunk(cx, cz);
                for (int i = 0; i < c.blockEntities.size(); i++) {
                    CompoundTag be = c.blockEntities.getCompoundOrEmpty(i);
                    if ("minecraft:end_gateway".equals(be.getStringOr("id", ""))) {
                        real.add(new P(be.getIntOr("x", 0), be.getIntOr("y", 0), be.getIntOr("z", 0)));
                    }
                }
            }
        }
        List<StructureLocation> mod = EndGatewayLocator.findInRegion(SEED, a.minCx, a.minCz, a.maxCx, a.maxCz, () -> false);
        Set<P> modSet = new HashSet<>();
        for (StructureLocation l : mod) modSet.add(new P(l.blockX(), l.blockY(), l.blockZ()));
        int realIn = 0, matched = 0, modIn = 0;
        for (P p : real) {
            if (!inner.containsBlock(p.x, p.z)) continue;
            realIn++;
            if (modSet.contains(p)) matched++;
            else issue("END_GATEWAY", "MISSING real gateway at " + p + nearest(p, modSet));
        }
        for (P p : modSet) {
            if (!inner.containsBlock(p.x, p.z)) continue;
            modIn++;
            if (!real.contains(p)) issue("END_GATEWAY", "EXTRA mod gateway at " + p + nearest(p, real));
        }
        counts("END_GATEWAY", realIn, modIn, matched);
        out(String.format("[END_GATEWAY] real(inner)=%d mod(inner)=%d matched=%d", realIn, modIn, matched));

        // Elytra item frames for End City ships
        List<BlockPos> targets = new ArrayList<>(shipTargets);
        shipTargets.clear();
        for (BlockPos target : targets) {
            CompoundTag ent = readRaw(w.entityDir, target.getX() >> 4, target.getZ() >> 4);
            boolean found = false;
            List<String> frames = new ArrayList<>();
            if (ent != null) {
                ListTag list = ent.getListOrEmpty("Entities");
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag e = list.getCompoundOrEmpty(i);
                    if (!e.getStringOr("id", "").endsWith("item_frame")) continue;
                    String item = e.getCompoundOrEmpty("Item").getStringOr("id", "");
                    int[] bp = e.getIntArray("block_pos").orElse(null);
                    BlockPos pos = bp != null ? new BlockPos(bp[0], bp[1], bp[2])
                            : new BlockPos(e.getIntOr("TileX", 0), e.getIntOr("TileY", 0), e.getIntOr("TileZ", 0));
                    frames.add(item + "@" + pos);
                    if (item.equals("minecraft:elytra") && pos.equals(target)) found = true;
                }
            }
            counts("END_CITY_ELYTRA", 1, 1, found ? 1 : 0);
            if (!found) issue("END_CITY_ELYTRA", "no elytra item frame at " + target + " frames in chunk: " + frames);
            else out("[END_CITY_ELYTRA] elytra item frame found exactly at " + target);
        }
    }

    @SuppressWarnings("unused")
    private static Tag unused() {
        return null;
    }
}
