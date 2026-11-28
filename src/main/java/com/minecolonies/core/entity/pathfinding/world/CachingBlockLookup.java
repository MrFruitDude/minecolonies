package com.minecolonies.core.entity.pathfinding.world;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FluidState;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * Small block lookup cache, to avoid repeated lookups
 */
public class CachingBlockLookup implements BlockGetter
{
    private final static int SIZE         = 5;
    private final static int AREA         = SIZE * SIZE;
    private final static int AXIS_MASK    = (1 << SIZE) - 1;
    private final static int MIDDLEOFFSET = SIZE / 2;

    /**
     * Center of the cache
     */
    private int centerX;
    private int centerY;
    private int centerZ;

    /**
     * Original world lookup
     */
    private final LevelReader world;

    /**
     * Temp world access
     */
    private final BlockPos.MutableBlockPos temp = new BlockPos.MutableBlockPos();

    /** Each axis wraps inside the cache so overlapping blocks keep their slots as the center moves. */
    private final BlockState[] states = new BlockState[AREA * SIZE];
    private int offsetX;
    private int offsetY;
    private int offsetZ;

    private ChunkAccess chunk = null;

    public CachingBlockLookup(final BlockPos center, final LevelReader world)
    {
        centerX = center.getX() + MIDDLEOFFSET;
        centerY = center.getY() + MIDDLEOFFSET;
        centerZ = center.getZ() + MIDDLEOFFSET;
        this.world = world;
    }

    @Nullable
    @Override
    public BlockEntity getBlockEntity(final BlockPos p_45570_)
    {
        return null;
    }

    /**
     * Get a blockstate
     *
     * @param pos
     * @return
     */
    public BlockState getBlockState(final BlockPos pos)
    {
        return getBlockState(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public FluidState getFluidState(final BlockPos pos)
    {
        return getBlockState(pos).getFluidState();
    }

    /**
     * Get a blockstate
     *
     * @param x
     * @param y
     * @param z
     * @return
     */
    public BlockState getBlockState(final int x, final int y, final int z)
    {
        final int xPos = centerX - x;
        final int yPos = centerY - y;
        final int zPos = centerZ - z;

        if (xPos < 0 || xPos >= SIZE || yPos < 0 || yPos >= SIZE || zPos < 0 || zPos >= SIZE)
        {
            return world.getBlockState(temp.set(x, y, z));
        }
        else
        {
            final int index = wrap(xPos + offsetX) + wrap(yPos + offsetY) * SIZE + wrap(zPos + offsetZ) * AREA;
            BlockState state = states[index];
            if (state == null)
            {
                if (chunk == null || chunk.getPos().x() != x >> 4 || chunk.getPos().z() != z >> 4)
                {
                    chunk = world.getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false);
                }

                if (chunk != null)
                {
                    state = chunk.getBlockState(temp.set(x, y, z));
                }
                else
                {
                    state = world.getBlockState(temp.set(x, y, z));
                }

                states[index] = state;
            }

            return state;
        }
    }

    /**
     * Resets the cache's position and data
     */
    public void resetToNextPos(final int x, final int y, final int z)
    {
        final int xDiff = (x + MIDDLEOFFSET) - centerX;
        final int yDiff = (y + MIDDLEOFFSET) - centerY;
        final int zDiff = (z + MIDDLEOFFSET) - centerZ;

        if ((xDiff | yDiff | zDiff) == 0)
        {
            return;
        }
        if (xDiff <= -SIZE || xDiff >= SIZE || yDiff <= -SIZE || yDiff >= SIZE || zDiff <= -SIZE || zDiff >= SIZE)
        {
            Arrays.fill(states, null);
            offsetX = 0;
            offsetY = 0;
            offsetZ = 0;
        }
        else
        {
            if (xDiff != 0 && (yDiff != 0 || zDiff != 0))
            {
                discardOverlappingSlices(xDiff, yDiff, zDiff);
            }
            else
            {
                discardSlices(offsetX, xDiff, 1);
                discardSlices(offsetY, yDiff, SIZE);
                discardSlices(offsetZ, zDiff, AREA);
            }
            offsetX = wrap(offsetX - xDiff);
            offsetY = wrap(offsetY - yDiff);
            offsetZ = wrap(offsetZ - zDiff);
        }

        centerX = x + MIDDLEOFFSET;
        centerY = y + MIDDLEOFFSET;
        centerZ = z + MIDDLEOFFSET;
    }

    private void discardSlices(final int offset, final int displacement, final int stride)
    {
        // Local coordinates count back from the center, so a positive move expires the high slices.
        final int first = displacement < 0 ? 0 : SIZE - displacement;
        final int end = displacement < 0 ? -displacement : SIZE;
        for (int slice = first; slice < end; slice++)
        {
            for (int index = wrap(offset + slice) * stride; index < states.length; index += SIZE * stride)
            {
                Arrays.fill(states, index, index + stride, null);
            }
        }
    }

    /** Clear planes, then rows, then columns so an expired slot is written at most once. */
    private void discardOverlappingSlices(final int xDiff, final int yDiff, final int zDiff)
    {
        discardSlices(offsetZ, zDiff, AREA);
        final int retainedY = retainedSlots(offsetY, yDiff);
        final int expiredX = AXIS_MASK ^ retainedSlots(offsetX, xDiff);
        for (int planes = retainedSlots(offsetZ, zDiff); planes != 0; planes &= planes - 1)
        {
            final int plane = Integer.numberOfTrailingZeros(planes) * AREA;
            for (int y = 0; y < SIZE; y++)
            {
                final int row = plane + y * SIZE;
                if ((retainedY & (1 << y)) == 0)
                {
                    Arrays.fill(states, row, row + SIZE, null);
                    continue;
                }
                for (int columns = expiredX; columns != 0; columns &= columns - 1)
                {
                    states[row + Integer.numberOfTrailingZeros(columns)] = null;
                }
            }
        }
    }

    private static int retainedSlots(final int offset, final int displacement)
    {
        final int first = wrap(offset + Math.max(0, -displacement));
        final int slots = ((1 << (SIZE - Math.abs(displacement))) - 1) << first;
        return (slots | (slots >>> SIZE)) & AXIS_MASK;
    }

    /** Offsets and overlapping displacements can differ by at most one wrap. */
    private static int wrap(final int coordinate)
    {
        if (coordinate < 0)
        {
            return coordinate + SIZE;
        }
        return coordinate >= SIZE ? coordinate - SIZE : coordinate;
    }

    @Override
    public int getHeight()
    {
        return world.getHeight();
    }

    @Override
    public int getMinY()
    {
        return world.getMinY();
    }
}
