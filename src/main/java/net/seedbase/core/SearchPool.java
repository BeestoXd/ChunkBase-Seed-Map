package net.seedbase.core;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * The threads that search for structures and biomes. There are few of them and they have a low priority, so a long
 * search takes longer instead of taking the CPU away from the game. A parallel stream started inside {@link #run}
 * stays on these threads.
 */
public final class SearchPool {
    static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 4);
    private static final long IDLE_MS = 90_000L;

    private static final AtomicInteger STARTED = new AtomicInteger();
    private static final ForkJoinPool POOL = new ForkJoinPool(THREADS, pool -> {
        ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
        thread.setName("SeedBase-Search-" + STARTED.getAndIncrement());
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    }, null, false);

    private static final AtomicInteger RUNNING = new AtomicInteger();
    private static volatile long lastUsed = System.currentTimeMillis();
    private static volatile boolean released = true;

    private SearchPool() {}

    /** Runs a search on the pool and waits for it. A search started by another search runs right away. */
    static <T> T run(Supplier<T> search) {
        if (Thread.currentThread() instanceof ForkJoinWorkerThread worker && worker.getPool() == POOL) {
            return search.get();
        }
        RUNNING.incrementAndGet();
        released = false;
        try {
            return POOL.submit(search::get).join();
        } finally {
            lastUsed = System.currentTimeMillis();
            RUNNING.decrementAndGet();
        }
    }

    /**
     * Frees the world generator copies that dungeon searches keep, once nothing has been searched for a while. They
     * hold about 100 MB and are rebuilt in a second or two. Call once per client tick.
     */
    public static void releaseWhenIdle() {
        if (released || RUNNING.get() > 0 || System.currentTimeMillis() - lastUsed < IDLE_MS) return;
        released = true;
        VanillaDecorationReplay.clearCache();
        UndergroundStructureOverlay.release();
    }
}
