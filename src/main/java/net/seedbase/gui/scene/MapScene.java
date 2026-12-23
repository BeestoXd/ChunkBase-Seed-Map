package net.seedbase.gui.scene;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.seedbase.core.SeedWorldBuilder;
import net.seedbase.core.SeedWorldBuilder.Column;
import net.seedbase.core.StructureType;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The world map in 3D. Chunks the client has loaded show their real blocks; all others are rebuilt from the seed. They
 * are prepared on background threads, nearest first, and until a chunk is ready the flat map lies in its place.
 * Everything here runs on the render thread except {@link #buildChunk}.
 */
public final class MapScene {
    private static final Logger LOGGER = LoggerFactory.getLogger("seedbase");
    /** No blocks are cut off above this height. */
    public static final int NO_CUT_OFF = Integer.MAX_VALUE;

    private static final int MAX_VISIBLE_CHUNKS = 460;
    private static final int MAX_KEPT_CHUNKS = 560;
    private static final int MAX_SNAPSHOTS = 640;
    private static final int UPLOADS_PER_FRAME = 6;
    private static final int SNAPSHOTS_PER_FRAME = 24;
    private static final int CHUNK_RADIUS = 18;
    private static final int LOWEST_BLOCK = -64;
    /** Lines of sight through a cave run on past the edge of the chunks before they reach the bottom. */
    private static final int BOTTOM_MARGIN = 512;
    private static final long REAL_CHUNK_LIFETIME_MS = 15_000L;
    private static final long KEEP_AFTER_CLOSING_MS = 10_000L;
    private static final int FRAMES_BEFORE_FREEING = 4;
    private static final int WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 5);

    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("seedbase", "core/map_scene");
    private static final RenderPipeline SOLID = pipeline("map_solid", 0.35f, ColorTargetState.DEFAULT);
    private static final RenderPipeline TRANSLUCENT = pipeline("map_translucent", 0.02f, new ColorTargetState(BlendFunction.TRANSLUCENT));

    /** Last of the constants, because creating it uses them. */
    private static final MapScene INSTANCE = new MapScene();

    private static RenderPipeline pipeline(String name, float alphaCutOut, ColorTargetState color) {
        return RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("seedbase", "pipeline/" + name))
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withShaderDefine("ALPHA_CUTOUT", alphaCutOut)
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(color)
                // Depth runs from 1 at the eye to 0 far away.
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
                .withCull(true)
                .build();
    }

    /** @param coverCut whether solid blocks that only the cut-off lays open are drawn as plain rock */
    private record World(long seed, StructureType.Dimension dimension, int cutOffY, boolean coverCut, BlockStateModelSet models) {}

    /** @param mesh null when the chunk could not be built */
    private record Built(World world, long chunk, boolean real, SceneMesher.Mesh mesh, short[] surface) {
        void free() {
            if (mesh != null) mesh.close();
        }
    }

    private record Snapshot(Column column, long takenAt) {}

    private static final class ChunkMesh {
        GpuBuffer vertices;
        int solidIndices;
        int translucentIndices;
        short[] surface;
        boolean real;
        long builtAt;
    }

    private final ExecutorService workers = Executors.newFixedThreadPool(WORKERS, task -> {
        Thread thread = new Thread(task, "SeedBase-Map3D");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private final ConcurrentLinkedQueue<Built> finished = new ConcurrentLinkedQueue<>();
    private final Map<Long, ChunkMesh> meshes = new LinkedHashMap<>(256, 0.75f, true);
    private final Map<Long, Snapshot> snapshots = new LinkedHashMap<>(256, 0.75f, true);
    private final Set<Long> building = new HashSet<>();
    /** Chunks that could not be built; the flat map stays visible there. */
    private final Set<Long> failed = new HashSet<>();
    private final Deque<List<GpuBuffer>> retired = new ArrayDeque<>();
    private final Projection projection = new Projection();
    private ProjectionMatrixBuffer projectionBuffer;
    private TextureTarget target;
    private TextureResources plain;
    private volatile World world;
    private List<Long> visible = List.of();
    private int waiting;
    private long lastUsed;
    private boolean broken;

    private MapScene() {}

    /** Whether drawing failed before; the map stays flat then. */
    public boolean isBroken() {
        return broken;
    }

    public static MapScene getInstance() {
        return INSTANCE;
    }

    /** Chunks in view that are not drawn in 3D yet. */
    public int waiting() {
        return waiting;
    }

    /** Top of the highest block at this position, or null while its chunk is not ready. */
    public Integer surfaceY(int x, int z) {
        ChunkMesh mesh = meshes.get(ChunkPos.pack(x >> 4, z >> 4));
        return mesh == null || mesh.surface == null ? null : (int) mesh.surface[(z & 15) << 4 | x & 15];
    }

    /**
     * Draws the view and returns it as a texture the size of the window, or null when 3D does not work on this computer.
     *
     * @param level   the level the client is in when the map shows that dimension, otherwise null
     * @param cutOffY blocks above this height are left out
     * @param ground  the flat map, or null to leave the ground empty
     */
    public GpuTextureView render(
            MapCamera camera, long seed, StructureType.Dimension dimension, ClientLevel level, int cutOffY, GroundTiles.Source ground
    ) {
        if (broken) return null;
        try {
            return renderView(camera, seed, dimension, level, cutOffY, ground);
        } catch (RuntimeException failure) {
            broken = true;
            LOGGER.error("The 3D map does not work here and stays off until the game restarts", failure);
            release();
            return null;
        }
    }

    private GpuTextureView renderView(
            MapCamera camera, long seed, StructureType.Dimension dimension, ClientLevel level, int cutOffY, GroundTiles.Source ground
    ) {
        Minecraft client = Minecraft.getInstance();
        lastUsed = System.currentTimeMillis();
        BlockStateModelSet models = client.getModelManager().getBlockStateModelSet();
        // In someone else's world, cutting the ground open must not lay bare the ores in it.
        boolean coverCut = client.level != null && client.getSingleplayerServer() == null;
        World wanted = new World(seed, dimension, cutOffY, coverCut, models);
        if (!wanted.equals(world)) {
            boolean sameChunks = world != null && world.seed == seed && world.dimension == dimension;
            clearMeshes();
            if (!sameChunks) snapshots.clear();
            world = wanted;
        }
        takeFinished();
        chooseChunks(camera, level);
        evict();

        int width = Math.max(1, client.getWindow().getWidth());
        int height = Math.max(1, client.getWindow().getHeight());
        if (target == null) {
            target = new TextureTarget("seedbase_map_3d", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        } else if (target.width != width || target.height != height) {
            target.resize(width, height);
        }
        draw(camera, dimension, ground, width, height);
        return target.getColorTextureView();
    }

    /** Frees memory some time after the map was closed. Call once per client tick. */
    public void tick() {
        if (world == null) {
            freeFinished();
        } else if (System.currentTimeMillis() - lastUsed > KEEP_AFTER_CLOSING_MS) {
            release();
        }
    }

    /** Frees everything. */
    public void release() {
        if (!RenderSystem.isOnRenderThread()) {
            Minecraft.getInstance().execute(this::release);
            return;
        }
        world = null;
        clearMeshes();
        snapshots.clear();
        freeFinished();
        while (!retired.isEmpty()) retired.poll().forEach(GpuBuffer::close);
        if (target != null) {
            target.destroyBuffers();
            target = null;
        }
        SeedWorldBuilder.release();
    }

    /** Workers may still hand over chunks after everything was released. */
    private void freeFinished() {
        Built built;
        while ((built = finished.poll()) != null) built.free();
    }

    private void clearMeshes() {
        for (ChunkMesh mesh : meshes.values()) retire(mesh.vertices);
        meshes.clear();
        building.clear();
        failed.clear();
        visible = List.of();
    }

    /** The GPU may still be reading a buffer from the last frames. */
    private void retire(GpuBuffer buffer) {
        if (buffer == null) return;
        if (retired.isEmpty()) retired.add(new ArrayList<>());
        retired.getLast().add(buffer);
    }

    private void takeFinished() {
        retired.add(new ArrayList<>());
        while (retired.size() > FRAMES_BEFORE_FREEING) retired.poll().forEach(GpuBuffer::close);

        Built built;
        for (int uploads = 0; uploads < UPLOADS_PER_FRAME && (built = finished.poll()) != null; uploads++) {
            try (SceneMesher.Mesh mesh = built.mesh) {
                if (!built.world.equals(world)) continue;
                building.remove(built.chunk);
                if (mesh == null) {
                    failed.add(built.chunk);
                    continue;
                }
                ChunkMesh chunk = upload(mesh);
                chunk.surface = built.surface;
                chunk.real = built.real;
                chunk.builtAt = System.currentTimeMillis();
                ChunkMesh old = meshes.put(built.chunk, chunk);
                if (old != null) retire(old.vertices);
            }
        }
    }

    private static ChunkMesh upload(SceneMesher.Mesh mesh) {
        ChunkMesh chunk = new ChunkMesh();
        long solidBytes = mesh.solid() == null ? 0L : mesh.solid().vertexBuffer().remaining();
        long translucentBytes = mesh.translucent() == null ? 0L : mesh.translucent().vertexBuffer().remaining();
        if (solidBytes + translucentBytes == 0L) return chunk;
        chunk.vertices = RenderSystem.getDevice().createBuffer(
                () -> "SeedBase map chunk", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, solidBytes + translucentBytes
        );
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        if (solidBytes > 0L) {
            encoder.writeToBuffer(chunk.vertices.slice(0L, solidBytes), mesh.solid().vertexBuffer());
            chunk.solidIndices = mesh.solid().drawState().indexCount();
        }
        if (translucentBytes > 0L) {
            encoder.writeToBuffer(chunk.vertices.slice(solidBytes, translucentBytes), mesh.translucent().vertexBuffer());
            chunk.translucentIndices = mesh.translucent().drawState().indexCount();
        }
        return chunk;
    }

    private void chooseChunks(MapCamera camera, ClientLevel level) {
        double[] box = camera.groundBounds();
        int centerX = (int) Math.floor(camera.targetX()) >> 4;
        int centerZ = (int) Math.floor(camera.targetZ()) >> 4;
        int minX = Math.max(((int) Math.floor(box[0]) >> 4) - 2, centerX - CHUNK_RADIUS);
        int maxX = Math.min(((int) Math.floor(box[2]) >> 4) + 2, centerX + CHUNK_RADIUS);
        int minZ = Math.max(((int) Math.floor(box[1]) >> 4) - 2, centerZ - CHUNK_RADIUS);
        int maxZ = Math.min(((int) Math.floor(box[3]) >> 4) + 2, centerZ + CHUNK_RADIUS);

        List<Long> inView = new ArrayList<>();
        for (int cz = minZ; cz <= maxZ; cz++) {
            for (int cx = minX; cx <= maxX; cx++) {
                if (inView(camera, cx * 16 + 8, cz * 16 + 8)) inView.add(ChunkPos.pack(cx, cz));
            }
        }
        double tx = camera.targetX() / 16.0 - 0.5;
        double tz = camera.targetZ() / 16.0 - 0.5;
        inView.sort(Comparator.comparingDouble(key -> Math.hypot(ChunkPos.getX(key) - tx, ChunkPos.getZ(key) - tz)));
        if (inView.size() > MAX_VISIBLE_CHUNKS) inView = inView.subList(0, MAX_VISIBLE_CHUNKS);
        visible = inView;

        long now = System.currentTimeMillis();
        int snapshotBudget = SNAPSHOTS_PER_FRAME;
        waiting = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (long key : visible) {
                ChunkMesh mesh = meshes.get(key);
                if (mesh == null && failed.contains(key)) continue;
                if (pass == 0 && mesh == null) waiting++;
                if ((mesh == null) != (pass == 0) || building.contains(key)) continue;
                if (building.size() >= WORKERS * 2 || snapshotBudget <= 0) continue;
                boolean loaded = isLoaded(level, ChunkPos.getX(key), ChunkPos.getZ(key));
                if (world.seed == 0L && !loaded) continue;
                // Second pass: replace guesses by real blocks once loaded, and keep real blocks up to date.
                if (mesh != null && !(loaded && (!mesh.real || now - mesh.builtAt > REAL_CHUNK_LIFETIME_MS))) continue;
                snapshotBudget -= submit(level, key, loaded, mesh != null && mesh.real);
            }
        }
    }

    /** Checked near the ground and at the height looked at, since a chunk is far taller than it is wide. */
    private boolean inView(MapCamera camera, int x, int z) {
        Integer surface = surfaceY(x, z);
        return camera.sees(x, camera.groundY(), z, 24.0)
                || surface != null && camera.sees(x, surface, z, 24.0)
                || camera.sees(x, Math.min(camera.targetY(), camera.groundY() + 60.0), z, 24.0);
    }

    private static boolean isLoaded(ClientLevel level, int cx, int cz) {
        return level != null && level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false) != null;
    }

    /** Hands a chunk to the workers. Returns how many loaded chunks had to be copied for it. */
    private int submit(ClientLevel level, long key, boolean loaded, boolean refresh) {
        int cx = ChunkPos.getX(key);
        int cz = ChunkPos.getZ(key);
        Column[] around = new Column[9];
        int copies = 0;
        for (int i = 0; i < 9; i++) {
            int nx = cx + i % 3 - 1;
            int nz = cz + i / 3 - 1;
            long neighbour = ChunkPos.pack(nx, nz);
            Snapshot snapshot = snapshots.get(neighbour);
            if (snapshot == null || refresh && i == 4) {
                LevelChunk chunk = level == null ? null : level.getChunkSource().getChunk(nx, nz, ChunkStatus.FULL, false);
                if (chunk != null) {
                    snapshot = new Snapshot(copy(chunk), System.currentTimeMillis());
                    snapshots.put(neighbour, snapshot);
                    copies++;
                }
            }
            around[i] = snapshot == null ? null : snapshot.column;
        }
        building.add(key);
        World target = world;
        workers.execute(() -> buildChunk(target, key, loaded, around));
        return copies;
    }

    private static Column copy(LevelChunk chunk) {
        LevelChunkSection[] sections = chunk.getSections();
        LevelChunkSection[] copies = new LevelChunkSection[sections.length];
        for (int i = 0; i < sections.length; i++) copies[i] = sections[i].copy();
        return new Column(chunk.getPos().x(), chunk.getPos().z(), chunk.getMinY(), copies);
    }

    private void buildChunk(World target, long key, boolean real, Column[] around) {
        if (!target.equals(world)) return;
        try {
            int cx = ChunkPos.getX(key);
            int cz = ChunkPos.getZ(key);
            for (int i = 0; i < 9; i++) {
                if (around[i] == null) around[i] = fromSeed(target, cx + i % 3 - 1, cz + i / 3 - 1, around[4]);
            }
            if (!target.equals(world)) return;
            SceneBlocks blocks = new SceneBlocks(around, target.cutOffY, target.coverCut ? target.dimension : null);
            Minecraft client = Minecraft.getInstance();
            try (SceneMesher mesher = new SceneMesher(
                    blocks, target.models, client.getModelManager().getFluidStateModelSet(), client.getBlockColors()
            )) {
                SceneMesher.Mesh mesh = mesher.build(cx << 4, cz << 4);
                finished.add(new Built(target, key, real, mesh, blocks.surface()));
            }
        } catch (Throwable failure) {
            LOGGER.warn("Could not draw chunk {}, {} in 3D", ChunkPos.getX(key), ChunkPos.getZ(key), failure);
            finished.add(new Built(target, key, real, null, null));
        }
    }

    private static Column fromSeed(World target, int cx, int cz, Column center) {
        if (target.seed != 0L) return SeedWorldBuilder.of(target.seed, target.dimension).column(cx, cz);
        // Without a seed the world simply ends where the loaded chunks do.
        LevelChunkSection[] empty = new LevelChunkSection[center.sections().length];
        for (int i = 0; i < empty.length; i++) {
            LevelChunkSection section = center.sections()[i];
            empty[i] = new LevelChunkSection(section.getStates().recreate(), section.getBiomes());
        }
        return new Column(cx, cz, center.minY(), empty);
    }

    private void evict() {
        if (meshes.size() > MAX_KEPT_CHUNKS) {
            Set<Long> keep = new HashSet<>(visible);
            Iterator<Map.Entry<Long, ChunkMesh>> oldest = meshes.entrySet().iterator();
            while (meshes.size() > MAX_KEPT_CHUNKS && oldest.hasNext()) {
                Map.Entry<Long, ChunkMesh> entry = oldest.next();
                if (keep.contains(entry.getKey())) continue;
                retire(entry.getValue().vertices);
                oldest.remove();
            }
        }
        Iterator<Snapshot> oldest = snapshots.values().iterator();
        while (snapshots.size() > MAX_SNAPSHOTS && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    private static int skyColor(StructureType.Dimension dimension) {
        return switch (dimension) {
            case NETHER -> 0x2B0A0A;
            case END -> 0x0B0911;
            default -> 0xB9D2FF;
        };
    }

    private record GroundDraw(GpuTextureView texture, int firstQuad, int quads) {}

    private record ChunkDraw(ChunkMesh mesh, GpuBufferSlice transform) {}

    private void draw(MapCamera camera, StructureType.Dimension dimension, GroundTiles.Source ground, int width, int height) {
        int sky = skyColor(dimension);
        Vector4f skyVector = new Vector4f((sky >> 16 & 255) / 255.0f, (sky >> 8 & 255) / 255.0f, (sky & 255) / 255.0f, 1.0f);
        float hazeStart = (float) Math.max(420.0, camera.distance() * 2.2);
        float hazeEnd = (float) Math.max(1000.0, camera.distance() * 3.2);
        Matrix4f haze = new Matrix4f().m00(hazeStart).m11(hazeEnd);
        Matrix4f view = camera.viewRotation();

        float near = (float) Math.max(0.2, camera.distance() * 0.02);
        projection.setupPerspective(near, hazeEnd * 1.5f, MapCamera.FIELD_OF_VIEW, width, height);
        if (projectionBuffer == null) projectionBuffer = new ProjectionMatrixBuffer("seedbase map 3d");
        GpuBufferSlice projectionSlice = projectionBuffer.getBuffer(projection);

        // Everything is uploaded first: nothing may be written while a pass is open.
        List<GroundDraw> groundDraws = new ArrayList<>();
        GpuBuffer groundVertices = ground == null ? null : buildGround(camera, ground, groundDraws);
        GpuBufferSlice groundTransform = RenderSystem.getDynamicUniforms().writeTransform(new DynamicGpuData.Transform(
                view, skyVector, new Vector3f(
                        (float) ((int) Math.floor(camera.targetX()) - camera.eyeX()),
                        (float) (camera.groundY() - camera.eyeY()),
                        (float) ((int) Math.floor(camera.targetZ()) - camera.eyeZ())
                ), haze
        ));
        List<ChunkDraw> chunks = new ArrayList<>();
        int mostIndices = groundDraws.stream().mapToInt(d -> (d.firstQuad + d.quads) * 6).max().orElse(6);
        for (long key : visible) {
            ChunkMesh mesh = meshes.get(key);
            if (mesh == null || mesh.vertices == null) continue;
            Vector3f offset = new Vector3f(
                    (float) ((ChunkPos.getX(key) << 4) - camera.eyeX()),
                    (float) -camera.eyeY(),
                    (float) ((ChunkPos.getZ(key) << 4) - camera.eyeZ())
            );
            chunks.add(new ChunkDraw(mesh, RenderSystem.getDynamicUniforms().writeTransform(
                    new DynamicGpuData.Transform(view, skyVector, offset, haze)
            )));
            mostIndices = Math.max(mostIndices, mesh.solidIndices + mesh.translucentIndices);
        }
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer indices = quadIndices.getBuffer(mostIndices);
        var atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).getTexture();
        GpuSampler blockSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true);
        GpuSampler groundSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "SeedBase 3D map", RenderPassLayouts.COLOR_DEPTH,
                target.getColorTextureView(), Optional.of(skyVector), target.getDepthTextureView(), OptionalDouble.of(RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE)
        )) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(SOLID, pass.activeSubpass()));
            pass.setUniform("Projection", projectionSlice);
            pass.setIndexBuffer(indices, quadIndices.type());
            if (groundVertices != null) {
                pass.setUniform("DynamicTransforms", groundTransform);
                pass.setVertexBuffer(0, groundVertices.slice());
                for (GroundDraw draw : groundDraws) {
                    pass.setUniform("Sampler0", draw.texture, groundSampler);
                    pass.drawIndexed(draw.quads * 6, 1, draw.firstQuad * 6, 0, 0);
                }
            }
            pass.setUniform("Sampler0", atlas.textureView(), blockSampler);
            for (ChunkDraw chunk : chunks) {
                if (chunk.mesh.solidIndices == 0) continue;
                pass.setUniform("DynamicTransforms", chunk.transform);
                pass.setVertexBuffer(0, chunk.mesh.vertices.slice());
                pass.drawIndexed(chunk.mesh.solidIndices, 1, 0, 0, 0);
            }
            pass.setPipeline(RenderSystem.getCompiledPipeline(TRANSLUCENT, pass.activeSubpass()));
            pass.setUniform("Projection", projectionSlice);
            pass.setIndexBuffer(indices, quadIndices.type());
            pass.setUniform("Sampler0", atlas.textureView(), blockSampler);
            // Far chunks first, so water further away shows through water in front of it.
            for (int i = chunks.size() - 1; i >= 0; i--) {
                ChunkDraw chunk = chunks.get(i);
                if (chunk.mesh.translucentIndices == 0) continue;
                pass.setUniform("DynamicTransforms", chunk.transform);
                pass.setVertexBuffer(0, chunk.mesh.vertices.slice());
                pass.drawIndexed(chunk.mesh.translucentIndices, 1, chunk.mesh.solidIndices, 0, 0);
            }
        }
        retire(groundVertices);
    }

    /** Lays the flat map out on the ground, leaving out chunks that are drawn in 3D. */
    private GpuBuffer buildGround(MapCamera camera, GroundTiles.Source ground, List<GroundDraw> draws) {
        double[] box = camera.groundBounds();
        int originX = (int) Math.floor(camera.targetX());
        int originZ = (int) Math.floor(camera.targetZ());
        Set<Long> solid = new HashSet<>();
        int minCx = Integer.MAX_VALUE;
        int minCz = Integer.MAX_VALUE;
        int maxCx = Integer.MIN_VALUE;
        int maxCz = Integer.MIN_VALUE;
        for (long key : visible) {
            if (!meshes.containsKey(key)) continue;
            solid.add(key);
            minCx = Math.min(minCx, ChunkPos.getX(key));
            maxCx = Math.max(maxCx, ChunkPos.getX(key));
            minCz = Math.min(minCz, ChunkPos.getZ(key));
            maxCz = Math.max(maxCz, ChunkPos.getZ(key));
        }
        int areaMinX = minCx;
        int areaMinZ = minCz;
        int areaMaxX = maxCx;
        int areaMaxZ = maxCz;
        int[] quads = {0};
        try (ByteBufferBuilder memory = new ByteBufferBuilder(64 * 1024)) {
            BufferBuilder out = new BufferBuilder(memory, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            if (!solid.isEmpty() && world.dimension != StructureType.Dimension.END) {
                // Caves are only drawn as far as daylight reaches. Beyond that this keeps them dark.
                float bottom = (float) (LOWEST_BLOCK - 2 - camera.groundY());
                groundQuad(
                        out, bottom, (minCx << 4) - originX - BOTTOM_MARGIN, (minCz << 4) - originZ - BOTTOM_MARGIN,
                        (maxCx + 1 << 4) - originX + BOTTOM_MARGIN, (maxCz + 1 << 4) - originZ + BOTTOM_MARGIN,
                        0.0f, 0.0f, 1.0f, 1.0f, 0xFF000000
                );
                draws.add(new GroundDraw(plainTexture().textureView(), 0, 1));
                quads[0] = 1;
            }
            ground.collect(
                    (int) Math.floor(box[0]), (int) Math.floor(box[1]), (int) Math.ceil(box[2]), (int) Math.ceil(box[3]), camera.zoom(),
                    (texture, x0, z0, x1, z1, u0, v0, u1, v1) -> {
                        int first = quads[0];
                        boolean whole = solid.isEmpty() || x1 <= areaMinX << 4 || x0 > (areaMaxX << 4) + 15
                                || z1 <= areaMinZ << 4 || z0 > (areaMaxZ << 4) + 15;
                        int step = whole ? Math.max(x1 - x0, z1 - z0) : 16;
                        for (int z = z0; z < z1; z += step) {
                            for (int x = x0; x < x1; x += step) {
                                if (!whole && solid.contains(ChunkPos.pack(x >> 4, z >> 4))) continue;
                                int ex = Math.min(x + step, x1);
                                int ez = Math.min(z + step, z1);
                                float us = (u1 - u0) / (x1 - x0);
                                float vs = (v1 - v0) / (z1 - z0);
                                groundQuad(
                                        out, 0.0f, x - originX, z - originZ, ex - originX, ez - originZ,
                                        u0 + (x - x0) * us, v0 + (z - z0) * vs, u0 + (ex - x0) * us, v0 + (ez - z0) * vs, -1
                                );
                                quads[0]++;
                            }
                        }
                        if (quads[0] > first) draws.add(new GroundDraw(texture, first, quads[0] - first));
                    }
            );
            try (MeshData mesh = out.build()) {
                if (mesh == null) return null;
                return RenderSystem.getDevice().createBuffer(() -> "SeedBase map ground", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
            }
        }
    }

    private static void groundQuad(
            BufferBuilder out, float y, float x0, float z0, float x1, float z1, float u0, float v0, float u1, float v1, int color
    ) {
        out.addVertex(x0, y, z0).setUv(u0, v0).setColor(color);
        out.addVertex(x0, y, z1).setUv(u0, v1).setColor(color);
        out.addVertex(x1, y, z1).setUv(u1, v1).setColor(color);
        out.addVertex(x1, y, z0).setUv(u1, v0).setColor(color);
    }

    private TextureResources plainTexture() {
        if (plain == null) {
            try (NativeImage image = new NativeImage(1, 1, false)) {
                image.setPixel(0, 0, -1);
                plain = TextureResources.from2dImage(() -> "seedbase_plain", image);
            }
        }
        return plain;
    }
}
