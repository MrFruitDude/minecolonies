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
    private static final Map<Level, RecentTargetCache> LEVELS = new WeakHashMap<>();

    private record TargetInfo(long expiresAt, double extraCost)
    {
    }

    private final Map<BlockPos, TargetInfo> targets = new ConcurrentHashMap<>();
    private final LongSupplier clock;
    private final AtomicLong nextCleanup;

    RecentTargetCache(final LongSupplier clock)
    {
        this.clock = clock;
        this.nextCleanup = new AtomicLong(clock.getAsLong() + CLEANUP_NANOS);
    }

    /** Look up the cache once per search. Its values do not retain the level. */
    public static synchronized RecentTargetCache forLevel(final Level level)
    {
        return LEVELS.computeIfAbsent(level, ignored -> new RecentTargetCache(System::nanoTime));
    }

    static synchronized void clear()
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
