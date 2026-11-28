package com.minecolonies.core.entity.pathfinding.world;

import com.minecolonies.api.util.WorldUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.List;

public class ChunkCache implements LevelReader
{
    /**
     * Dimensiontype.
     */
    private final DimensionType  dimType;
    protected     int            chunkX;
    protected     int            chunkZ;
    protected     LevelChunk[][] chunkArray;
    /**
     * set by !chunk.getAreLevelsEmpty
     */
    protected     boolean        empty;
    /**
     * Reference to the World object.
     */
    protected     Level          world;

    /**
     * Dimension limits
     */
    private final int minBuildHeight;
    private final int maxBuildHeight;

    public ChunkCache(Level worldIn, BlockPos posFromIn, BlockPos posToIn)
    {
        this.world = worldIn;
        this.chunkX = posFromIn.getX() >> 4;
        this.chunkZ = posFromIn.getZ() >> 4;
        final int width = (posToIn.getX() >> 4) - chunkX + 1;
        final int depth = (posToIn.getZ() >> 4) - chunkZ + 1;
        // Rows are allocated on first use, so validate their dimension up front.
        if (depth < 0)
        {
            throw new NegativeArraySizeException(Integer.toString(depth));
        }
        this.chunkArray = new LevelChunk[width][];
        this.empty = true;

        if (worldIn.getChunkSource() instanceof ServerChunkCache source)
        {
            // Capture on the caller thread. Path workers only read the captured chunk references.
            final var visible = source.chunkMap.visibleChunkMap;
            if (visible.size() < (long) width * depth)
            {
                for (final ChunkHolder holder : visible.values())
                {
                    final ChunkPos pos = holder.getPos();
                    final int x = pos.x() - chunkX;
                    final int z = pos.z() - chunkZ;
                    if (x >= 0 && x < width && z >= 0 && z < depth)
                    {
                        capture(holder, x, z, depth);
                    }
                }
            }
            else
            {
                for (int x = 0; x < width; ++x)
                {
                    for (int z = 0; z < depth; ++z)
                    {
                        final ChunkHolder holder = visible.get(ChunkPos.pack(chunkX + x, chunkZ + z));
                        if (holder != null)
                        {
                            capture(holder, x, z, depth);
                        }
                    }
                }
            }
        }
        this.dimType = worldIn.dimensionType();

        minBuildHeight = worldIn.getMinY();
        maxBuildHeight = worldIn.getMaxY();
    }

    private void capture(final ChunkHolder holder, final int x, final int z, final int depth)
    {
        if (WorldUtil.isEntityChunkLoaded(world, holder.getPos()))
        {
            final LevelChunk chunk = (LevelChunk) holder.getChunkIfPresent(ChunkStatus.FULL);
            if (chunk != null)
            {
                if (chunkArray[x] == null)
                {
                    chunkArray[x] = new LevelChunk[depth];
                }
                chunkArray[x][z] = chunk;
            }
        }
    }

    /**
     * set by !chunk.getAreLevelsEmpty
     *
     * @return if so.
     */
    public boolean isEmpty()
    {
        return this.empty;
    }

    @Nullable
    @Override
    public BlockEntity getBlockEntity(@NotNull BlockPos pos)
    {
        return this.getTileEntity(pos, LevelChunk.EntityCreationType.CHECK); // Forge: don't modify world from other threads
    }

    @Nullable
    public BlockEntity getTileEntity(BlockPos pos, LevelChunk.EntityCreationType createType)
    {
        int i = (pos.getX() >> 4) - this.chunkX;
        int j = (pos.getZ() >> 4) - this.chunkZ;
        final LevelChunk chunk = capturedChunk(i, j);
        return chunk == null ? null : chunk.getBlockEntity(pos, createType);
    }

    @Override
    public int getMinY()
    {
        return minBuildHeight;
    }

    @Override
    public int getMaxY()
    {
        return maxBuildHeight;
    }

    @NotNull
    @Override
    public BlockState getBlockState(BlockPos pos)
    {
        if (pos.getY() >= getMinY() && pos.getY() < getMaxY())
        {
            int i = (pos.getX() >> 4) - this.chunkX;
            int j = (pos.getZ() >> 4) - this.chunkZ;

            final LevelChunk chunk = capturedChunk(i, j);
            if (chunk != null)
            {
                return chunk.getBlockState(pos);
            }
        }

        // TODO: Raiders can path through air with leaves, potential issue
        return Blocks.AIR.defaultBlockState();
    }

    @Override
    public FluidState getFluidState(final BlockPos pos)
    {
        if (pos.getY() >= getMinY() && pos.getY() < getMaxY())
        {
            int i = (pos.getX() >> 4) - this.chunkX;
            int j = (pos.getZ() >> 4) - this.chunkZ;

            final LevelChunk chunk = capturedChunk(i, j);
            if (chunk != null)
            {
                return chunk.getFluidState(pos);
            }
        }

        return Fluids.EMPTY.defaultFluidState();
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(final int x, final int y, final int z)
    {
        return null;
    }

    /**
     * Checks to see if an air block exists at the provided location. Note that this only checks to see if the blocks material is set to air, meaning it is possible for non-vanilla
     * blocks to still pass this check.
     */
    @Override
    public boolean isEmptyBlock(BlockPos pos)
    {
        BlockState state = this.getBlockState(pos);
        return state.isAir();
    }

    @Nullable
    @Override
    public ChunkAccess getChunk(final int x, final int z, final ChunkStatus requiredStatus, final boolean nonnull)
    {
        int i = x - this.chunkX;
        int j = z - this.chunkZ;

        return capturedChunk(i, j);
    }

    @Override
    public boolean hasChunk(final int chunkX, final int chunkZ)
    {
        return false;
    }

    @Override
    public BlockPos getHeightmapPos(final Heightmap.Types heightmapType, final BlockPos pos)
    {
        return null;
    }

    @Override
    public int getHeight(final Heightmap.Types heightmapType, final int x, final int z)
    {
        return 0;
    }

    @Override
    public int getSkyDarken()
    {
        return 0;
    }

    @Override
    public BiomeManager getBiomeManager()
    {
        return null;
    }

    @Override
    public WorldBorder getWorldBorder()
    {
        return null;
    }

    @Override
    public boolean isUnobstructed(@Nullable final Entity entityIn, final VoxelShape shape)
    {
        return false;
    }

    @Override
    public List<VoxelShape> getEntityCollisions(@org.jetbrains.annotations.Nullable final Entity p_186427_, final AABB p_186428_)
    {
        return null;
    }

    @Override
    public int getDirectSignal(BlockPos pos, Direction direction)
    {
        return this.getBlockState(pos).getDirectSignal(this, pos, direction);
    }

    @Override
    public RegistryAccess registryAccess()
    {
        return RegistryAccess.EMPTY;
    }

    @Override
    public FeatureFlagSet enabledFeatures()
    {
        return FeatureFlagSet.of();
    }

    @Override
    public EnvironmentAttributeReader environmentAttributes()
    {
        return EnvironmentAttributeReader.EMPTY;
    }

    @Override
    public boolean isClientSide()
    {
        return false;
    }

    @Override
    public int getSeaLevel()
    {
        return 0;
    }

    @Override
    public @NotNull DimensionType dimensionType()
    {
        return dimType;
    }

    @Nullable
    private LevelChunk capturedChunk(final int x, final int z)
    {
        if (x < 0 || x >= chunkArray.length)
        {
            return null;
        }
        final LevelChunk[] row = chunkArray[x];
        return row != null && z >= 0 && z < row.length ? row[z] : null;
    }


    @Override
    public LevelLightEngine getLightEngine()
    {
        return null;
    }
}
