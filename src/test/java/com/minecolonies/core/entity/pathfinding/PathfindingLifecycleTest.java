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
