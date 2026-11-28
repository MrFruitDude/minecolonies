package com.minecolonies.core.entity.pathfinding;

import java.util.Arrays;
import java.util.Comparator;
import java.util.function.Consumer;

/** Job-local heap of canonical nodes. Heap-array order is observable by the heuristic sampler. */
public final class PathFrontier
{
    private MNode[] heap;
    private int size;
    private Comparator<MNode> order = Comparator.naturalOrder();

    public PathFrontier(final int capacity)
    {
        if (capacity < 1)
        {
            throw new IllegalArgumentException("capacity");
        }
        heap = new MNode[capacity];
    }

    public int size()
    {
        return size;
    }

    public boolean isEmpty()
    {
        return size == 0;
    }

    public MNode at(final int index)
    {
        return heap[index];
    }

    public void offer(final MNode node)
    {
        if (size == heap.length)
        {
            final int growth = size < 64 ? size + 2 : size / 2;
            heap = Arrays.copyOf(heap, Math.addExact(size, growth));
        }
        siftUp(size++, node);
    }

    public MNode poll()
    {
        if (size == 0)
        {
            return null;
        }
        final MNode first = heap[0];
        remove(first);
        return first;
    }

    public void remove(final MNode node)
    {
        final int index = node.frontierIndex;
        if (index < 0 || index >= size || heap[index] != node)
        {
            return;
        }
        node.frontierIndex = -1;
        final MNode last = heap[--size];
        heap[size] = null;
        if (index == size)
        {
            return;
        }

        int slot = index;
        while (slot < size / 2)
        {
            int child = 2 * slot + 1;
            if (child + 1 < size && order.compare(heap[child], heap[child + 1]) > 0)
            {
                child++;
            }
            if (order.compare(last, heap[child]) <= 0)
            {
                break;
            }
            place(slot, heap[child]);
            slot = child;
        }
        if (slot == index)
        {
            siftUp(slot, last);
        }
        else
        {
            place(slot, last);
        }
    }

    private void siftUp(int slot, final MNode node)
    {
        while (slot > 0)
        {
            final int parent = (slot - 1) >>> 1;
            if (order.compare(node, heap[parent]) >= 0)
            {
                break;
            }
            place(slot, heap[parent]);
            slot = parent;
        }
        place(slot, node);
    }

    private void place(final int slot, final MNode node)
    {
        heap[slot] = node;
        node.frontierIndex = slot;
    }

    public void orderBy(final Comparator<MNode> comparator)
    {
        order = comparator;
        retune(null);
    }

    /** Reinsert in old array order. Sifting only touches the prefix already read. */
    public void retune(final Consumer<MNode> update)
    {
        for (int slot = 0; slot < size; slot++)
        {
            final MNode node = heap[slot];
            if (update != null)
            {
                update.accept(node);
            }
            siftUp(slot, node);
        }
    }
}
