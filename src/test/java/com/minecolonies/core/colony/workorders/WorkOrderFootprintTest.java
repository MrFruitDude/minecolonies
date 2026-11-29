package com.minecolonies.core.colony.workorders;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WorkOrderFootprintTest
{
    @Test
    public void checksTheTrailingCornerAcrossBothChunkBorders()
    {
        final BlockPos first = new BlockPos(15, 64, -17);
        final BlockPos last = new BlockPos(17, 64, -15);
        final Set<ChunkPos> owned = Set.of(new ChunkPos(0, -2), new ChunkPos(1, -2), new ChunkPos(0, -1));
        assertFalse(WorkManager.allFootprintChunksOwned(first, last, owned::contains));
    }

    @Test
    public void singleChunkFootprintChecksOnlyItsOwnClaim()
    {
        final ChunkPos owned = new ChunkPos(-1, 0);
        assertTrue(WorkManager.allFootprintChunksOwned(new BlockPos(-16, 64, 0), new BlockPos(-1, 64, 15), owned::equals));
        final BlockPos anchor = new BlockPos(-1, 64, 15);
        assertFalse(WorkManager.allFootprintChunksOwned(anchor, anchor, chunk -> false));
        assertTrue(WorkManager.allFootprintChunksOwned(anchor, anchor, owned::equals));
    }

    @Test
    public void oneBlockWideFootprintStillChecksEveryCrossedChunk()
    {
        final BlockPos first = new BlockPos(8, 64, -1);
        final BlockPos last = new BlockPos(8, 64, 16);
        final Set<ChunkPos> owned = Set.of(new ChunkPos(0, -1), new ChunkPos(0, 0));
        assertFalse(WorkManager.allFootprintChunksOwned(first, last, owned::contains));
        assertTrue(WorkManager.allFootprintChunksOwned(first, last, chunk -> chunk.x() == 0));
    }
}
