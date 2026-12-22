package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** The {@link WorldGenLevel} that vanilla features and structure pieces see when chunks are rebuilt without a server. */
final class WorldgenLevelView {
    private WorldgenLevelView() {}

    /** Chunks being decorated, and the world they belong to. */
    interface Backend {
        ProtoChunk chunk(int chunkX, int chunkZ);

        /** Whether the chunk being decorated may change blocks at this position. */
        boolean writable(int x, int z);

        void setBlock(BlockPos pos, BlockState state);

        int minY();

        int height();

        int seaLevel();

        long seed();

        BiomeManager biomeManager();

        NoiseBiomeResolver biomes();

        RegistryAccess registries();

        default BlockState read(int x, int y, int z) {
            if (y < minY() || y >= minY() + height()) {
                return Blocks.VOID_AIR.defaultBlockState();
            }
            return chunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)).getBlockState(new BlockPos(x, y, z));
        }

        default BlockEntity blockEntity(BlockPos pos) {
            return chunk(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ())).getBlockEntity(pos);
        }
    }

    static WorldGenLevel create(Backend backend) {
        RandomSource levelRandom = RandomSource.create(0L);
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                switch (method.getName()) {
                    case "getBlockState": {
                        BlockPos p = (BlockPos) args[0];
                        return backend.read(p.getX(), p.getY(), p.getZ());
                    }
                    case "getFluidState": {
                        BlockPos p = (BlockPos) args[0];
                        return backend.read(p.getX(), p.getY(), p.getZ()).getFluidState();
                    }
                    case "isStateAtPosition": {
                        BlockPos p = (BlockPos) args[0];
                        @SuppressWarnings("unchecked") Predicate<BlockState> pred = (Predicate<BlockState>) args[1];
                        return pred.test(backend.read(p.getX(), p.getY(), p.getZ()));
                    }
                    case "isFluidAtPosition": {
                        BlockPos p = (BlockPos) args[0];
                        @SuppressWarnings("unchecked") Predicate<FluidState> pred = (Predicate<FluidState>) args[1];
                        return pred.test(backend.read(p.getX(), p.getY(), p.getZ()).getFluidState());
                    }
                    case "setBlock": {
                        BlockPos p = (BlockPos) args[0];
                        if (!backend.writable(p.getX(), p.getZ()) || outsideHeight(p.getY())) return false;
                        backend.setBlock(p, (BlockState) args[1]);
                        return true;
                    }
                    case "removeBlock":
                    case "destroyBlock": {
                        BlockPos p = (BlockPos) args[0];
                        if (!backend.writable(p.getX(), p.getZ())) return false;
                        backend.setBlock(p, backend.read(p.getX(), p.getY(), p.getZ()).getFluidState().createLegacyBlock());
                        return true;
                    }
                    case "ensureCanWrite": {
                        BlockPos p = (BlockPos) args[0];
                        return backend.writable(p.getX(), p.getZ());
                    }
                    case "getChunk": {
                        if (args[0] instanceof BlockPos p) {
                            return backend.chunk(SectionPos.blockToSectionCoord(p.getX()), SectionPos.blockToSectionCoord(p.getZ()));
                        }
                        return backend.chunk((int) args[0], (int) args[1]);
                    }
                    case "getBlockEntity": {
                        BlockPos p = (BlockPos) args[0];
                        return backend.blockEntity(p);
                    }
                    case "hasChunk":
                    case "hasChunkAt":
                    case "hasChunksAt":
                        return true;
                    case "scheduleTick":
                        // Ticks only run after generation; they never change blocks during decoration.
                        return null;
                    case "getHeight": {
                        if (args == null || args.length == 0) return backend.height();
                        Heightmap.Types type = (Heightmap.Types) args[0];
                        int x = (int) args[1];
                        int z = (int) args[2];
                        return backend.chunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z))
                                .getHeight(type, x & 15, z & 15) + 1;
                    }
                    case "getMinY":
                        return backend.minY();
                    case "getSeaLevel":
                        return backend.seaLevel();
                    case "getSeed":
                        return backend.seed();
                    case "getRandom":
                        return levelRandom;
                    case "getBiomeManager":
                        return backend.biomeManager();
                    case "getUncachedBiome": {
                        return backend.biomeManager().getBiome(new BlockPos((int) args[0], (int) args[1], (int) args[2]));
                    }
                    case "getUncachedNoiseBiome":
                    case "getNoiseBiome":
                        return backend.biomes().getNoiseBiome((int) args[0], (int) args[1], (int) args[2]);
                    case "registryAccess":
                        return backend.registries();
                    case "enabledFeatures":
                        return FeatureFlags.VANILLA_SET;
                    case "isClientSide":
                        return false;
                    case "lookup": {
                        @SuppressWarnings({"rawtypes", "unchecked"}) ResourceKey key = (ResourceKey) args[0];
                        return lookup(backend.registries(), key);
                    }
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return proxy == args[0];
                    case "toString":
                        return "SeedBaseWorldgenLevel";
                    default:
                        if (method.isDefault()) {
                            return InvocationHandler.invokeDefault(proxy, method, args);
                        }
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) return false;
                        if (rt == int.class) return 0;
                        if (rt == long.class) return 0L;
                        if (rt == float.class) return 0f;
                        if (rt == double.class) return 0d;
                        if (rt == Optional.class) return Optional.empty();
                        if (rt == List.class) return List.of();
                        return null;
                }
            }

            private boolean outsideHeight(int y) {
                return y < backend.minY() || y >= backend.minY() + backend.height();
            }
        };
        return (WorldGenLevel) Proxy.newProxyInstance(
                WorldGenLevel.class.getClassLoader(), new Class<?>[]{WorldGenLevel.class}, handler
        );
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object lookup(RegistryAccess registries, ResourceKey key) {
        return registries.lookup(key);
    }
}
