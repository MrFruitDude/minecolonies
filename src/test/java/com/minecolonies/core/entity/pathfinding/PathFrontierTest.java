package com.minecolonies.core.entity.pathfinding;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

/** Differential check against the JDK heap used by path jobs. */
public final class PathFrontierTest
{
    @Test
    public void ignoresIndexesOwnedByAnotherFrontier()
    {
        final PathFrontier local = new PathFrontier(1);
        final PathFrontier other = new PathFrontier(2);
        final MNode resident = new MNode(null, 0, 0, 0, 0, 0);
        final MNode foreignRoot = new MNode(null, 0, 0, 0, 0, 0);
        final MNode foreignLeaf = new MNode(null, 1, 0, 0, 1, 0);
        local.offer(resident);
        other.offer(foreignRoot);
        other.offer(foreignLeaf);

        local.remove(foreignRoot);
        local.remove(foreignLeaf);

        assertEquals(1, local.size());
        assertSame(resident, local.poll());
        assertEquals(0, foreignRoot.frontierIndex);
        assertEquals(1, foreignLeaf.frontierIndex);
        assertSame(foreignRoot, other.poll());
        assertSame(foreignLeaf, other.poll());
    }

    @Test
    public void matchesPriorityQueueLayoutAcrossSearchOperations()
    {
        final Random random = new Random(789456);
        final PathFrontier actual = new PathFrontier(1);
        PriorityQueue<MNode> expected = new PriorityQueue<>();
        final MNode[] nodes = new MNode[512];
        for (int i = 0; i < nodes.length; i++)
        {
            nodes[i] = new MNode(null, i, 0, 0, 0, 0);
        }
        for (int step = 0; step < 100_000; step++)
        {
            final MNode node = nodes[random.nextInt(nodes.length)];
            if (step % 5 == 0)
            {
                if (actual.poll() != expected.poll())
                {
                    throw new AssertionError("poll at " + step);
                }
            }
            else
            {
                expected.remove(node);
                actual.remove(node);
                node.setCost(random.nextInt(4));
                node.setHeuristic(random.nextInt(4));
                expected.offer(node);
                actual.offer(node);
            }
            if (step % 197 == 0)
            {
                final var old = new ArrayList<>(expected);
                expected.clear();
                for (final MNode entry : old)
                {
                    entry.setHeuristic((entry.x + step) % 3);
                    expected.offer(entry);
                }
                final int phase = step;
                actual.retune(entry -> entry.setHeuristic((entry.x + phase) % 3));
            }
            if (step == 50_000)
            {
                final Comparator<MNode> order = Comparator.comparingDouble(MNode::getHeuristic);
                final var reordered = new PriorityQueue<MNode>(order);
                reordered.addAll(expected);
                expected = reordered;
                actual.orderBy(order);
            }
            if (expected.size() != actual.size())
            {
                throw new AssertionError("size at " + step);
            }
            int index = 0;
            for (final MNode entry : expected)
            {
                if (actual.at(index) != entry || entry.frontierIndex != index)
                {
                    throw new AssertionError("heap layout at " + step);
                }
                index++;
            }
        }
    }
}
