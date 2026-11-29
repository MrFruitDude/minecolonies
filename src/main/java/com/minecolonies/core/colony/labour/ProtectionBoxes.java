package com.minecolonies.core.colony.labour;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Spatial index over one labour protection snapshot. Each box occupies one leaf regardless of its extent. */
final class ProtectionBoxes
{
    private static final int LEAF_SIZE = 8;
    private static final Comparator<BoundingBox> BY_X = Comparator.comparingLong(box -> (long) box.minX() + box.maxX());
    private static final Comparator<BoundingBox> BY_Z = Comparator.comparingLong(box -> (long) box.minZ() + box.maxZ());
    static final ProtectionBoxes EMPTY = new ProtectionBoxes(List.of());

    private final BoundingBox[] boxes;
    private final Node root;

    ProtectionBoxes(final List<BoundingBox> snapshot)
    {
        boxes = snapshot.toArray(BoundingBox[]::new);
        root = boxes.length > LEAF_SIZE ? new Node(0, boxes.length) : null;
    }

    boolean contains(final BlockPos pos)
    {
        return root == null ? contains(0, boxes.length, pos) : root.contains(pos);
    }

    private boolean contains(final int from, final int to, final BlockPos pos)
    {
        for (int i = from; i < to; i++)
        {
            if (boxes[i].isInside(pos))
            {
                return true;
            }
        }
        return false;
    }

    boolean near(final int minX, final int minZ, final int maxX, final int maxZ, final int margin)
    {
        // Pruning needs monotone bounds. Keep the original int arithmetic for unusual inputs and wrapping margins.
        if (root == null || margin < 0 || minX > maxX || minZ > maxZ
              || (long) Math.min(root.minX, root.minZ) - margin < Integer.MIN_VALUE
              || (long) Math.max(root.maxX, root.maxZ) + margin > Integer.MAX_VALUE)
        {
            return near(0, boxes.length, minX, minZ, maxX, maxZ, margin);
        }
        return root.near(minX, minZ, maxX, maxZ, margin);
    }

    private boolean near(final int from, final int to, final int minX, final int minZ, final int maxX, final int maxZ, final int margin)
    {
        for (int i = from; i < to; i++)
        {
            final BoundingBox box = boxes[i];
            if (box.minX() - margin <= maxX && minX <= box.maxX() + margin && box.minZ() - margin <= maxZ && minZ <= box.maxZ() + margin)
            {
                return true;
            }
        }
        return false;
    }

    private final class Node
    {
        private final int from, to, minX, minZ, maxX, maxZ;
        private final Node left, right;

        Node(final int from, final int to)
        {
            this.from = from;
            this.to = to;
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (int i = from; i < to; i++)
            {
                final BoundingBox box = boxes[i];
                x0 = Math.min(x0, box.minX());
                z0 = Math.min(z0, box.minZ());
                x1 = Math.max(x1, box.maxX());
                z1 = Math.max(z1, box.maxZ());
            }
            minX = x0;
            minZ = z0;
            maxX = x1;
            maxZ = z1;
            if (to - from <= LEAF_SIZE)
            {
                left = right = null;
            }
            else
            {
                Arrays.sort(boxes, from, to, (long) maxX - minX >= (long) maxZ - minZ ? BY_X : BY_Z);
                final int mid = from + (to - from) / 2;
                left = new Node(from, mid);
                right = new Node(mid, to);
            }
        }

        boolean contains(final BlockPos pos)
        {
            if (pos.getX() < minX || pos.getX() > maxX || pos.getZ() < minZ || pos.getZ() > maxZ)
            {
                return false;
            }
            return left == null ? ProtectionBoxes.this.contains(from, to, pos) : left.contains(pos) || right.contains(pos);
        }

        boolean near(final int x0, final int z0, final int x1, final int z1, final int margin)
        {
            if (minX - margin > x1 || x0 > maxX + margin || minZ - margin > z1 || z0 > maxZ + margin)
            {
                return false;
            }
            return left == null ? ProtectionBoxes.this.near(from, to, x0, z0, x1, z1, margin)
              : left.near(x0, z0, x1, z1, margin) || right.near(x0, z0, x1, z1, margin);
        }
    }
}
