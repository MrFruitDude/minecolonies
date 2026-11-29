package com.minecolonies.core.entity.pathfinding;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Small target cache class, which tracks used target positions for some time to have citizens spread out more naturally when a target was recently used.
 */
public final class RecentTargetCache
{
    private static final long EXPIRE_NANOS = TimeUnit.SECONDS.toNanos(200);
    private static final long CLEANUP_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long NORMAL_TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final Worlds<Level> LEVELS = new Worlds<>();

    /** Only a loaded server level can publish a simulation clock. Workers hold a cache, never its level. */
    static final class Worlds<L>
    {
        private final Map<L, RecentTargetCache> loaded = new WeakHashMap<>();
        private final Map<L, RecentTargetCache> fallback = new WeakHashMap<>();

        synchronized void load(final L level)
        {
            if (!loaded.containsKey(level))
            {
                loaded.put(level, null); // Allocate a cache only when this level first needs a path.
                fallback.remove(level);
            }
        }

        synchronized RecentTargetCache get(final L level)
        {
            if (loaded.containsKey(level))
            {
                return loaded.computeIfAbsent(level, ignored -> new RecentTargetCache());
            }
            // Unregistered levels retain the old real-time expiry. Late workers cannot reopen a simulation clock.
            return fallback.computeIfAbsent(level, ignored -> new RecentTargetCache(System::nanoTime));
        }

        synchronized void tick(final L level, final boolean runsNormally)
        {
            final RecentTargetCache cache = loaded.get(level);
            if (cache != null && runsNormally)
            {
                cache.simulationNanos += NORMAL_TICK_NANOS;
            }
        }

        synchronized void unload(final L level)
        {
            loaded.remove(level);
            fallback.remove(level);
        }

        synchronized void clear()
        {
            loaded.clear();
            fallback.clear();
        }
    }

    private record TargetInfo(long expiresAt, double extraCost)
    {
    }

    private final Map<BlockPos, TargetInfo> targets = new ConcurrentHashMap<>();
    // Single server-thread writer. Pathfinding workers read through clock without touching Level.
    private volatile long simulationNanos;
    private final LongSupplier clock;
    private final AtomicLong nextCleanup;

    private RecentTargetCache()
    {
        clock = () -> simulationNanos;
        nextCleanup = new AtomicLong(CLEANUP_NANOS);
    }

    RecentTargetCache(final LongSupplier clock)
    {
        this.clock = clock;
        this.nextCleanup = new AtomicLong(clock.getAsLong() + CLEANUP_NANOS);
    }

    /** Look up the cache once per search. Its values do not retain the level. */
    public static RecentTargetCache forLevel(final Level level)
    {
        return LEVELS.get(level);
    }

    public static void onLevelLoad(final Level level)
    {
        LEVELS.load(level);
    }

    public static void onLevelTick(final Level level)
    {
        LEVELS.tick(level, level.tickRateManager().runsNormally());
    }

    public static void onLevelUnload(final Level level)
    {
        LEVELS.unload(level);
    }

    static void clear()
    {
        LEVELS.clear();
    }

    /**
     * Adds a position that got used as path target
     *
     * @param pos
     * @param extraCost extra cost assigned to further paths resulting in this pos
     */
    public void add(final BlockPos pos, final double extraCost)
    {
        targets.compute(pos.immutable(), (key, previous) -> new TargetInfo(clock.getAsLong() + EXPIRE_NANOS, extraCost));
    }

    /**
     * Get the extra cost associated with ending a path at this blockpos
     *
     * @param pos
     * @return
     */
    public double getExtraCost(final BlockPos pos)
    {
        while (true)
        {
            final TargetInfo target = targets.get(pos);
            if (target == null)
            {
                return 0.0;
            }
            if (clock.getAsLong() - target.expiresAt() < 0)
            {
                return target.extraCost();
            }
            if (targets.remove(pos, target))
            {
                return 0.0;
            }
        }
    }

    /**
     * Once per interval, a search sweeps expired targets its own nodes may never visit.
     */
    public void discardExpired()
    {
        final long now = clock.getAsLong();
        final long due = nextCleanup.get();
        if (now - due >= 0 && nextCleanup.compareAndSet(due, now + CLEANUP_NANOS))
        {
            targets.entrySet().removeIf(entry -> now - entry.getValue().expiresAt() >= 0);
        }
    }
}
