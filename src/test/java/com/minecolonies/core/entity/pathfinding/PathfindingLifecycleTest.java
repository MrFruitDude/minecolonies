package com.minecolonies.core.entity.pathfinding;

import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

public class PathfindingLifecycleTest
{
    @Test
    public void expiredLookupReadsConcurrentRefresh() throws Exception
    {
        final var time = new AtomicLong();
        final var readExpired = new CountDownLatch(1);
        final var updated = new CountDownLatch(1);
        final var firstRead = new AtomicBoolean(true);
        final var cache = new RecentTargetCache(() -> {
            if (Thread.currentThread().getName().equals("target-expiry-test") && firstRead.getAndSet(false))
            {
                readExpired.countDown();
                try
                {
                    assertTrue(updated.await(5, TimeUnit.SECONDS));
                }
                catch (final InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
            return time.get();
        });
        final BlockPos position = new BlockPos(12, 70, -18);
        cache.add(position, 3);
        time.addAndGet(TimeUnit.SECONDS.toNanos(200));
        final var lookup = new FutureTask<>(() -> cache.getExtraCost(position));
        Thread.ofPlatform().name("target-expiry-test").start(lookup);
        try
        {
            assertTrue(readExpired.await(5, TimeUnit.SECONDS));
            cache.add(position, 7);
        }
        finally
        {
            updated.countDown();
        }
        assertEquals(7.0, lookup.get(5, TimeUnit.SECONDS), 0.0);
    }

    @Test
    public void pathTargetExpiresOnItsOwnLevelsFourThousandthSimulationTick()
    {
        final var worlds = new RecentTargetCache.Worlds<String>();
        worlds.load("overworld");
        worlds.load("nether");
        final var cache = worlds.get("overworld");
        final var other = worlds.get("nether");
        cache.add(BlockPos.ZERO, 50);
        other.add(BlockPos.ZERO, 7);

        for (int tick = 0; tick < 3999; tick++)
        {
            worlds.tick("overworld", true);
        }
        for (int tick = 0; tick < 4000; tick++)
        {
            worlds.tick("overworld", false);
        }
        cache.discardExpired();
        assertEquals(50.0, cache.getExtraCost(BlockPos.ZERO), 0.0);
        worlds.tick("overworld", true);
        assertEquals(0.0, cache.getExtraCost(BlockPos.ZERO), 0.0);
        assertEquals(7.0, other.getExtraCost(BlockPos.ZERO), 0.0);
    }

    @Test
    public void oldWorkersCannotWriteIntoTheReloadedLevel() throws Exception
    {
        final var worlds = new RecentTargetCache.Worlds<String>();
        worlds.load("overworld");
        final var old = worlds.get("overworld");
        final var release = new CountDownLatch(1);
        final var lateWrite = new FutureTask<>(() -> {
            assertTrue(release.await(5, TimeUnit.SECONDS));
            old.add(BlockPos.ZERO, 50);
            return old.getExtraCost(BlockPos.ZERO);
        });
        Thread.ofPlatform().start(lateWrite);
        try
        {
            worlds.unload("overworld");
            final var detached = worlds.get("overworld");
            detached.add(BlockPos.ZERO, 7);
            worlds.load("overworld");
            final var fresh = worlds.get("overworld");
            assertNotSame(old, fresh);
            assertNotSame(detached, fresh);
            release.countDown();
            assertEquals(50.0, lateWrite.get(5, TimeUnit.SECONDS), 0.0);
            assertEquals(0.0, fresh.getExtraCost(BlockPos.ZERO), 0.0);

            fresh.add(BlockPos.ZERO, 3);
            worlds.clear();
            worlds.load("overworld");
            assertEquals(0.0, worlds.get("overworld").getExtraCost(BlockPos.ZERO), 0.0);
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void worldStopInterruptsActiveJobsAndCancelsQueuedJobs() throws Exception
    {
        final var oldPool = Pathfinding.getExecutor();
        final int workerCount = oldPool.getCorePoolSize();
        final var ready = new CountDownLatch(workerCount);
        final var block = new CountDownLatch(1);
        final var interrupted = new AtomicInteger();
        try
        {
            for (int worker = 0; worker < workerCount; worker++)
            {
                oldPool.submit(() -> {
                    ready.countDown();
                    try
                    {
                        block.await();
                    }
                    catch (final InterruptedException e)
                    {
                        interrupted.incrementAndGet();
                    }
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            final var queued = oldPool.submit(() -> 1);
            assertFalse(queued.isDone());
            Pathfinding.shutdown();
            assertTrue(queued.isCancelled());
            assertTrue(oldPool.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(workerCount, interrupted.get());

            final var freshPool = Pathfinding.getExecutor();
            assertNotSame(oldPool, freshPool);
            assertEquals(42, freshPool.submit(() -> 42).get(5, TimeUnit.SECONDS).intValue());
        }
        finally
        {
            block.countDown();
            Pathfinding.shutdown();
        }
    }
}
