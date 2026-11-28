package com.minecolonies.core.colony.managers;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.MinecoloniesAPIProxy;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.ICitizenDataManager;
import com.minecolonies.api.colony.ICivilianData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.HiringMode;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.jobs.IJobWithColonyFlag;
import com.minecolonies.api.colony.managers.interfaces.ICitizenManager;
import com.minecolonies.api.entity.ModEntities;
import com.minecolonies.api.entity.citizen.AbstractCivilianEntity;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.entity.citizen.happiness.IHappinessModifier;
import com.minecolonies.api.eventbus.events.colony.citizens.CitizenAddedModEvent;
import com.minecolonies.api.util.*;
import com.minecolonies.api.util.constant.CitizenConstants;
import com.minecolonies.core.MineColonies;
import com.minecolonies.core.colony.CitizenData;
import com.minecolonies.core.colony.Colony;
import com.minecolonies.core.colony.buildings.modules.AbstractAssignedCitizenModule;
import com.minecolonies.core.colony.buildings.modules.BuildingModules;
import com.minecolonies.core.colony.buildings.modules.LivingBuildingModule;
import com.minecolonies.core.colony.buildings.modules.WorkAtHomeBuildingModule;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.minecolonies.core.colony.eventhooks.citizenEvents.CitizenSpawnedEvent;
import com.minecolonies.core.colony.jobs.AbstractJobGuard;
import com.minecolonies.core.colony.jobs.JobUndertaker;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.network.messages.client.colony.ColonyViewCitizenViewMessage;
import com.minecolonies.core.network.messages.client.colony.ColonyViewRemoveCitizenMessage;
import com.minecolonies.core.quests.QuestInstance;
import com.minecolonies.core.quests.triggers.CitizenTriggerReturnData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.minecolonies.api.research.util.ResearchConstants.CITIZEN_CAP;
import static com.minecolonies.api.util.constant.Constants.*;
import static com.minecolonies.api.util.constant.NbtTagConstants.TAG_CITIZENS;
import static com.minecolonies.api.util.constant.NbtTagConstants.TAG_ID;
import static com.minecolonies.api.util.constant.TranslationConstants.*;

public class CitizenManager implements ICitizenManager
{
    /**
     * Map of citizens with ID,CitizenData
     */
    @NotNull
    private final Map<Integer, ICitizenData> citizens = new HashMap<>();
    private volatile List<ICitizenData> citizenSnapshot = List.of();

    /**
     * Variables to determine if citizens have to be updated on the client side.
     */
    private boolean isCitizensDirty = false;

    /**
     * CA-3: the full view payload of each citizen that close subscribers hold, so a change goes out as a patch.
     */
    private final Map<Integer, byte[]> viewBaselines = new HashMap<>();

    /**
     * The highest citizen id.
     */
    private int topCitizenId = 0;

    /**
     * Max citizens without housing.
     */
    private int maxCitizens = 0;

    /**
     * Max citizens considering the spot in the empty guard tower.
     */
    private int potentialMaxCitizens;

    /**
     * The colony of the manager.
     */
    private final Colony colony;

    /**
     * The initial citizen spawn interval
     */
    private int respawnInterval = 30 * TICKS_SECOND;

    /**
     * Whether the colony has had its starting citizens (server config initialcitizenamount). Until then free citizens spawn up to the starting count, afterwards
     * only up to the free floor (respawncitizenamount).
     */
    private boolean startingCitizensDone = false;

    /**
     * Save tag of {@link #startingCitizensDone}.
     */
    private static final String TAG_STARTING_CITIZENS_DONE = "startingCitizensDone";

    /**
     * The citizen spawn interval
     */
    private int citizenRespawnTimer = 5 * 60 * TICKS_SECOND;

    /**
     * Random obj.
     */
    private Random random = new Random();

    /**
     * Whether all citizens excluding guards are sleeping
     */
    private boolean areCitizensSleeping;

    /**
     * Creates the Citizenmanager for a colony.
     *
     * @param colony the colony.
     */
    public CitizenManager(final Colony colony)
    {
        this.colony = colony;
    }

    @Override
    public void registerCivilian(final AbstractCivilianEntity entity)
    {
        if (entity.getCivilianID() == 0 || citizens.get(entity.getCivilianID()) == null)
        {
            if (!entity.isAddedToLevel())
            {
                Log.getLogger().warn("Discarding entity not added to world, should be only called after:", new Exception());
            }
            entity.remove(Entity.RemovalReason.DISCARDED);
            return;
        }

        final ICitizenData data = citizens.get(entity.getCivilianID());

        if (data == null || !entity.getUUID().equals(data.getUUID()))
        {
            if (!entity.isAddedToLevel())
            {
                Log.getLogger().warn("Discarding entity not added to world, should be only called after:", new Exception());
            }
            entity.remove(Entity.RemovalReason.DISCARDED);
            return;
        }

        final Optional<AbstractEntityCitizen> existingCitizen = data.getEntity();

        if (existingCitizen.isEmpty())
        {
            data.setEntity(entity);
            return;
        }

        if (!entity.isAddedToLevel())
        {
            Log.getLogger().warn("Discarding entity not added to world, should be only called after:", new Exception());
        }
        entity.remove(Entity.RemovalReason.DISCARDED);
    }

    @Override
    public void unregisterCivilian(final AbstractCivilianEntity entity)
    {
        final ICitizenData data = citizens.get(entity.getCivilianID());
        if (data != null && data.getEntity().isPresent() && data.getEntity().get() == entity)
        {
            citizens.get(entity.getCivilianID()).setEntity(null);
        }
    }

    @Override
    public void read(@NotNull final HolderLookup.Provider provider, @NotNull final CompoundTag compound)
    {
        citizens.forEach((id, citizen) -> citizen.getEntity().ifPresent(e -> e.remove(Entity.RemovalReason.DISCARDED)));
        citizens.clear();
        citizenSnapshot = List.of();
        //  Citizens before Buildings, because Buildings track the Citizens
        citizens.putAll(NBTUtils.streamCompound(compound.getListOrEmpty(TAG_CITIZENS))
                          .map(s -> deserializeCitizen(provider, s))
                          .collect(Collectors.toMap(ICitizenData::getId, Function.identity())));
        citizenSnapshot = List.copyOf(citizens.values());
        startingCitizensDone = startingDoneOnLoad(compound.contains(TAG_STARTING_CITIZENS_DONE), compound.getBooleanOr(TAG_STARTING_CITIZENS_DONE, false));

        // Update child state after loading citizen data
        colony.updateHasChilds();
    }

    /**
     * Creates a citizen data from NBT
     *
     * @param compound NBT
     * @return citizen data
     */
    private ICitizenData deserializeCitizen(@NotNull final HolderLookup.Provider provider, @NotNull final CompoundTag compound)
    {
        final ICitizenData data = ICitizenDataManager.getInstance().createFromNBT(provider, compound, colony);
        topCitizenId = Math.max(topCitizenId, data.getId());
        return data;
    }

    @Override
    public void write(@NotNull final HolderLookup.Provider provider, @NotNull final CompoundTag compoundNBT)
    {
        @NotNull final ListTag citizenTagList = citizens.values().stream().map(citizen -> citizen.serializeNBT(provider)).collect(NBTUtils.toListNBT());
        compoundNBT.put(TAG_CITIZENS, citizenTagList);
        compoundNBT.putBoolean(TAG_STARTING_CITIZENS_DONE, startingCitizensDone);
    }

    /**
     * @param hasTag whether the save has the flag.
     * @param saved  the saved flag.
     * @return whether a loaded colony has had its starting citizens: a save from before the flag existed is an existing colony, so it has.
     */
    public static boolean startingDoneOnLoad(final boolean hasTag, final boolean saved)
    {
        return !hasTag || saved;
    }

    /**
     * How many citizens the colony gets for free (spawned at the town hall without a bed): the starting count until it has had them, then the free floor.
     *
     * @param startingDone whether the colony has had its starting citizens.
     * @param starting     the starting count (server config initialcitizenamount).
     * @param floor        the free floor (server config respawncitizenamount).
     * @return the free citizen target.
     */
    public static int freeCitizenTarget(final boolean startingDone, final int starting, final int floor)
    {
        return startingDone ? freeFloor(starting, floor) : starting;
    }

    /**
     * The free floor never lies above the starting count (a respawncitizenamount set higher than initialcitizenamount is read as the starting count).
     *
     * @param starting the starting count (server config initialcitizenamount).
     * @param floor    the configured free floor (server config respawncitizenamount).
     * @return the free floor in force.
     */
    public static int freeFloor(final int starting, final int floor)
    {
        return Math.min(floor, starting);
    }

    /**
     * @return the free floor in force from the server config (see {@link #freeFloor(int, int)}): also the disease and reproduction threshold.
     */
    public static int configuredFreeFloor()
    {
        final var server = com.minecolonies.api.MinecoloniesAPIProxy.getInstance().getConfig().getServer();
        return freeFloor(server.initialCitizenAmount.get(), server.respawnCitizenAmount.get());
    }

    /**
     * @return this colony's free citizen target now (see {@link #freeCitizenTarget(boolean, int, int)}).
     */
    public int getFreeCitizenTarget()
    {
        return freeCitizenTarget(startingCitizensDone, MineColonies.getConfig().getServer().initialCitizenAmount.get(),
          MineColonies.getConfig().getServer().respawnCitizenAmount.get());
    }

    /**
     * @param colony a colony.
     * @return its free citizen target; the starting count for a manager that is not this class.
     */
    public static int freeCitizenTarget(final IColony colony)
    {
        return colony.getCitizenManager() instanceof CitizenManager manager ? manager.getFreeCitizenTarget()
                 : MineColonies.getConfig().getServer().initialCitizenAmount.get();
    }

    @Override
    public void sendPackets(
      @NotNull final Set<ServerPlayer> closeSubscribers,
      @NotNull final Set<ServerPlayer> newSubscribers)
    {
        if (isCitizensDirty || !newSubscribers.isEmpty())
        {
            // CA-3: close subscribers get a patch against the view they hold, new subscribers the full view.
            final Set<ServerPlayer> closes = new HashSet<>(closeSubscribers);
            closes.removeAll(newSubscribers);
            for (@NotNull final ICitizenData citizen : citizens.values())
            {
                if (citizen.isDirty() || !newSubscribers.isEmpty())
                {
                    final byte[] now = ColonyViewCitizenViewMessage.viewPayload(colony, citizen);
                    final byte[] base = viewBaselines.get(citizen.getId());
                    if (!closes.isEmpty() && (base == null || !Arrays.equals(base, now)))
                    {
                        ColonyPackageManager.sendView(ColonyViewCitizenViewMessage.forSubscribers(colony, citizen.getId(), base, now), closes);
                    }
                    if (!newSubscribers.isEmpty())
                    {
                        ColonyPackageManager.sendView(ColonyViewCitizenViewMessage.forSubscribers(colony, citizen.getId(), null, now), newSubscribers);
                    }
                    viewBaselines.put(citizen.getId(), now);
                }
            }
        }
    }

    /**
     * CA-3: re-sends the full view close subscribers hold for a citizen to one player whose copy did not match a patch.
     */
    public void sendCitizenResync(@NotNull final ServerPlayer player, final int citizenId)
    {
        final byte[] base = viewBaselines.get(citizenId);
        final ICitizenData citizen = citizens.get(citizenId);
        if (citizen == null)
        {
            return;
        }
        final byte[] full = base != null ? base : ColonyViewCitizenViewMessage.viewPayload(colony, citizen);
        ColonyPackageManager.sendView(ColonyViewCitizenViewMessage.forSubscribers(colony, citizenId, null, full), List.of(player));
    }

    @Override
    public <T extends ICivilianData> T spawnOrCreateCivilian(final T data, final Level world, List<BlockPos> spawnPositions, final boolean force)
    {
        if (!colony.getSettings().getSetting(BuildingTownHall.MOVE_IN).getValue() && !force)
        {
            return data;
        }

        if (colony.getServerBuildingManager().hasTownHall() && spawnPositions.isEmpty())
        {
            spawnPositions = new ArrayList<>();
            spawnPositions.add(colony.getServerBuildingManager().getTownHall().getPosition());
        }

        for (final BlockPos spawnLocation : spawnPositions)
        {
            if (spawnLocation == null || spawnLocation.equals(BlockPos.ZERO))
            {
                continue;
            }

            if (WorldUtil.isEntityBlockLoaded(world, spawnLocation))
            {
                BlockPos calculatedSpawn = EntityUtils.getSpawnPoint(world, spawnLocation);
                if (calculatedSpawn != null)
                {
                    return (T) spawnCitizenOnPosition((ICitizenData) data, world, force, calculatedSpawn);
                }
                else if (colony.getServerBuildingManager().hasTownHall() && spawnLocation.equals(colony.getServerBuildingManager().getTownHall().getPosition()))
                {
                    final BlockPos townhallPos = colony.getServerBuildingManager().getTownHall().getPosition();
                    MessageUtils.format(WARNING_COLONY_NO_ARRIVAL_SPACE, townhallPos.getX(), townhallPos.getY(), townhallPos.getZ()).sendTo(colony).forAllPlayers();
                }
            }
        }

        return data;
    }

    @NotNull
    private ICitizenData spawnCitizenOnPosition(
      @Nullable final ICitizenData data,
      @NotNull final Level world,
      final boolean force,
      final BlockPos spawnPoint)
    {
        ICitizenData citizenData = data;
        if (citizenData == null)
        {
            citizenData = createAndRegisterCivilianData();

            if (getMaxCitizens() >= getCurrentCitizenCount() && !force)
            {
                if (maxCitizensFromResearch() <= getCurrentCitizenCount())
                {
                    MessageUtils.format(WARNING_MAX_CITIZENS_RESEARCH, colony.getName()).sendTo(colony).forAllPlayers();
                }
                else
                {
                    MessageUtils.format(WARNING_MAX_CITIZENS_CONFIG, colony.getName()).sendTo(colony).forAllPlayers();
                }
            }

            colony.getEventDescriptionManager().addEventDescription(new CitizenSpawnedEvent(spawnPoint, citizenData.getName()));
        }

        if (world instanceof ServerLevel serverLevel)
        {
            Entity existing = serverLevel.getEntity(citizenData.getUUID());
            if (existing != null)
            {
                existing.discard();
                existing = serverLevel.getEntity(citizenData.getUUID());
                if (existing != null)
                {
                    serverLevel.entityManager.stopTracking(existing);
                }
            }
        }

        final EntityCitizen entity = (EntityCitizen) ModEntities.CITIZEN.create(world, EntitySpawnReason.EVENT);

        entity.setUUID(citizenData.getUUID());
        entity.setPos(spawnPoint.getX() + HALF_BLOCK, spawnPoint.getY() + SLIGHTLY_UP, spawnPoint.getZ() + HALF_BLOCK);

        entity.setCitizenId(citizenData.getId());
        entity.getCitizenColonyHandler().setColonyId(colony.getID());
        world.addFreshEntity(entity);
        if (entity.isAddedToLevel())
        {
            entity.getCitizenColonyHandler().registerWithColony(citizenData.getColony().getID(), citizenData.getId());
        }

        markDirty();
        return citizenData;
    }

    @Override
    public ICitizenData createAndRegisterCivilianData()
    {
        //This ensures that citizen IDs are getting reused.
        //That's needed to prevent bugs when calling IDs that are not used.
        for (int i = 1; i <= this.getCurrentCitizenCount() + 1; i++)
        {
            if (this.getCivilian(i) == null)
            {
                topCitizenId = i;
                break;
            }
        }

        final CitizenData citizenData = new CitizenData(topCitizenId, colony);
        citizenData.initForNewCivilian();
        citizens.put(citizenData.getId(), citizenData);
        citizenSnapshot = List.copyOf(citizens.values());

        return citizenData;
    }

    @Override
    public ICitizenData resurrectCivilianData(@NotNull final CompoundTag compoundNBT, final boolean resetId, @NotNull final Level world, final BlockPos spawnPos)
    {
        //This ensures that citizen IDs are getting reused.
        //That's needed to prevent bugs when calling IDs that are not used.
        for (int i = 1; i <= this.getCurrentCitizenCount() + 1; i++)
        {
            if (this.getCivilian(i) == null)
            {
                topCitizenId = i;
                break;
            }
        }

        if(resetId)
        {
            compoundNBT.putInt(TAG_ID, topCitizenId);
        }

        final ICitizenData citizenData = deserializeCitizen(world.registryAccess(), compoundNBT);
        citizenData.onResurrect();
        citizens.put(citizenData.getId(), citizenData);
        citizenSnapshot = List.copyOf(citizens.values());
        spawnOrCreateCitizen(citizenData, world, spawnPos);

        IMinecoloniesAPI.getInstance().getEventBus().post(new CitizenAddedModEvent(citizenData, CitizenAddedModEvent.CitizenAddedSource.RESURRECTED));
        return citizenData;
    }

    @Override
    public void removeCivilian(@NotNull final ICivilianData citizen)
    {
        if (!(citizen instanceof ICitizenData))
        {
            return;
        }

        // The work manager has to look at the citizen while he still has his job and work building.
        colony.getWorkManager().clearWorkForCitizen((ICitizenData) citizen);

        //Remove the Citizen
        citizens.remove(citizen.getId());
        citizenSnapshot = List.copyOf(citizens.values());

        for (@NotNull final IBuilding building : colony.getServerBuildingManager().getBuildings().values())
        {
            for (final AbstractAssignedCitizenModule assignedCitizenModule : building.getModulesByType(AbstractAssignedCitizenModule.class))
            {
                assignedCitizenModule.removeCitizen((ICitizenData) citizen);
            }
        }

        //  Inform Subscribers of removed citizen
        viewBaselines.remove(citizen.getId());
        new ColonyViewRemoveCitizenMessage(colony, citizen.getId()).sendToPlayer(colony.getPackageManager().getCloseSubscribers());

        calculateMaxCitizens();
        markDirty();
        colony.markDirty();
    }

    @Override
    public ICitizenData getJoblessCitizen()
    {
        for (@NotNull final ICitizenData citizen : citizens.values())
        {
            if (citizen.getWorkBuilding() == null && !citizen.isChild())
            {
                return citizen;
            }
        }

        return null;
    }

    @Override
    public void calculateMaxCitizens()
    {
        int newMaxCitizens = 0;
        int potentialMax = 0;

        for (final IBuilding b : colony.getServerBuildingManager().getBuildings().values())
        {
            if (b.getBuildingLevel() > 0)
            {
                if (b.hasModule(BuildingModules.BED) && b.hasModule(WorkAtHomeBuildingModule.class))
                {
                    final WorkAtHomeBuildingModule module = b.getFirstModuleOccurance(WorkAtHomeBuildingModule.class);
                    newMaxCitizens += b.getAllAssignedCitizen().size();
                    potentialMax += module.getModuleMax() - b.getAllAssignedCitizen().size();
                }
                else if (b.hasModule(LivingBuildingModule.class))
                {
                    final LivingBuildingModule module = b.getFirstModuleOccurance(LivingBuildingModule.class);
                    if (HiringMode.LOCKED.equals(module.getHiringMode()))
                    {
                        newMaxCitizens += module.getAssignedCitizen().size();
                    }
                    else
                    {
                        newMaxCitizens += module.getModuleMax();
                    }
                }
            }
        }
        if (getMaxCitizens() != newMaxCitizens || getPotentialMaxCitizens() != potentialMax + newMaxCitizens)
        {
            setMaxCitizens(newMaxCitizens);
            setPotentialMaxCitizens(potentialMax + newMaxCitizens);
            colony.markDirty();
        }
    }

    /**
     * Spawn a brand new Citizen.
     */
    public void spawnOrCreateCitizen()
    {
        spawnOrCreateCitizen(null, colony.getWorld(), null);
    }

    @NotNull
    @Override
    public Map<Integer, ICivilianData> getCivilianDataMap()
    {
        return Collections.unmodifiableMap(citizens);
    }

    @Override
    public void markDirty()
    {
        // CA-2: a dirty citizen re-sends its own citizen view (sendPackets). It no longer re-sends the whole colony view
        // every second: the colony is still flagged for saving, and the colony view fields derived from citizens are
        // refreshed on the package manager's slower cadence. Colony-level changes call colony.markDirty() themselves.
        isCitizensDirty = true;
        colony.setDirty(true);
        colony.getPackageManager().markCitizenDerivedDirty();
    }

    @Override
    public ICitizenData getCivilian(final int citizenId)
    {
        return citizens.get(citizenId);
    }

    @Override
    public void clearDirty()
    {
        isCitizensDirty = false;
        citizens.values().forEach(ICitizenData::clearDirty);
    }

    @Override
    public List<ICitizenData> getCitizenSnapshot()
    {
        // A subclass may supply its own roster through getCitizens().
        return getClass() == CitizenManager.class ? citizenSnapshot : getCitizens();
    }

    @Override
    public List<ICitizenData> getCitizens()
    {
        return new ArrayList<>(citizens.values());
    }

    @Override
    public int getMaxCitizens()
    {
        return (int) Math.max(1, Math.min(maxCitizens, Math.min(maxCitizensFromResearch(), MineColonies.getConfig().getServer().maxCitizenPerColony.get())));
    }

    @Override
    public int getPotentialMaxCitizens()
    {
        return (int) Math.max(1, Math.min(potentialMaxCitizens, Math.min(maxCitizensFromResearch(), MineColonies.getConfig().getServer().maxCitizenPerColony.get())));
    }

    @Override
    public double maxCitizensFromResearch()
    {
        if (MinecoloniesAPIProxy.getInstance().getGlobalResearchTree().hasResearchEffect(CITIZEN_CAP))
        {
            final int max = Math.max(CitizenConstants.CITIZEN_LIMIT_DEFAULT, (int) colony.getResearchManager().getResearchEffects().getEffectStrength(CITIZEN_CAP));
            return Math.min(max, MineColonies.getConfig().getServer().maxCitizenPerColony.get());
        }
        else
        {
            return MineColonies.getConfig().getServer().maxCitizenPerColony.get();
        }
    }

    /**
     * Get the current amount of citizens, might be bigger then {@link #getMaxCitizens()}
     *
     * @return The current amount of citizens in the colony.
     */
    @Override
    public int getCurrentCitizenCount()
    {
        return citizens.size();
    }

    @Override
    public void setMaxCitizens(final int newMaxCitizens)
    {
        this.maxCitizens = newMaxCitizens;
    }

    @Override
    public void setPotentialMaxCitizens(final int newPotentialMax)
    {
        this.potentialMaxCitizens = newPotentialMax;
    }

    @Override
    public void injectModifier(final IHappinessModifier modifier)
    {
        for (final ICitizenData citizenData : citizens.values())
        {
            citizenData.getCitizenHappinessHandler().addModifier(modifier);
        }
    }

    @Override
    public void checkCitizensForHappiness()
    {
        for (final ICitizenData citizenData : citizens.values())
        {
            citizenData.getCitizenHappinessHandler().processDailyHappiness(citizenData);
        }
    }

    @Override
    public boolean tickCitizenData(final int tickRate)
    {
        for (ICitizenData iCitizenData : this.getCitizenSnapshot())
        {
            iCitizenData.update(tickRate);
        }
        return false;
    }

    /**
     * Updates the citizen entities when needed and spawn the initial citizens on colony tick.
     *
     * @param colony the colony being ticked.
     */
    @Override
    public void onColonyTick(final IColony colony)
    {
        if (colony.getServerBuildingManager().hasTownHall() && (citizenRespawnTimer -= 500) < 0)
        {
            citizenRespawnTimer = 5 * 60 * TICKS_SECOND;
            getCitizenSnapshot().stream().filter(Objects::nonNull).forEach(ICitizenData::updateEntityIfNecessary);
        }

        if (!startingCitizensDone && getCurrentCitizenCount() >= MineColonies.getConfig().getServer().initialCitizenAmount.get())
        {
            startingCitizensDone = true;
            colony.markDirty();
        }

        //  Spawn initial Citizens (the starting count once, then deaths are refilled up to the free floor)
        if (colony.getSettings().getSetting(BuildingTownHall.MOVE_IN).getValue() && colony.getServerBuildingManager().hasTownHall() && getCurrentCitizenCount() < getFreeCitizenTarget())
        {
            respawnInterval -= 500 + (SECONDS_A_MINUTE * colony.getServerBuildingManager().getTownHall().getBuildingLevel());

            if (respawnInterval <= 0)
            {
                respawnInterval = 60 * TICKS_SECOND;
                int femaleCount = 0;
                for (ICitizenData citizens : getCitizenSnapshot())
                {
                    femaleCount += citizens.isFemale() ? 1 : 0;
                }

                final boolean firstCitizen = getCurrentCitizenCount() == 0;
                final ICitizenData newCitizen = createAndRegisterCivilianData();
                if (firstCitizen)
                {
                    colony.getQuestManager().injectAvailableQuest(new QuestInstance(Identifier.fromNamespaceAndPath(MOD_ID, "tutorial/welcome"), colony, List.of(new CitizenTriggerReturnData(newCitizen))));
                }

                // For first citizen, give a random chance of male or female.
                if (getCurrentCitizenCount() == 1)
                {
                    newCitizen.setGenderAndGenerateName(random.nextBoolean());
                }
                // Otherwise, set the new colonist's gender to whatever gender is less common.
                // Use double division to avoid getting two male colonists in a row for the first set.
                else if (femaleCount < (getCurrentCitizenCount() - 1) / 2.0)
                {
                    newCitizen.setGenderAndGenerateName(true);
                }
                else
                {
                    newCitizen.setGenderAndGenerateName(false);
                }

                spawnOrCreateCivilian(newCitizen, colony.getWorld(), List.of(colony.getServerBuildingManager().getTownHall().getPosition()), true);

                IMinecoloniesAPI.getInstance().getEventBus().post(new CitizenAddedModEvent(newCitizen, CitizenAddedModEvent.CitizenAddedSource.INITIAL));
                colony.getEventDescriptionManager().addEventDescription(new CitizenSpawnedEvent(colony.getServerBuildingManager().getTownHall().getPosition(),
                      newCitizen.getName()));
            }
        }
    }

    @Override
    public void updateCitizenMourn(final ICitizenData data, final boolean mourn)
    {
        for (final ICitizenData citizen : getCitizenSnapshot())
        {
            if (mourn)
            {
                if (!(citizen.getJob() instanceof AbstractJobGuard) && !(citizen.getJob() instanceof JobUndertaker) && (citizen.isRelatedTo(data) || citizen.doesLiveWith(data)))
                {
                    citizen.getCitizenMournHandler().addDeceasedCitizen(data.getName());
                }
            }
            else
            {
                citizen.getCitizenMournHandler().removeDeceasedCitizen(data.getName());
            }
            citizen.onDeath(data.getId());
        }
    }

    @Override
    public ICitizenData getRandomCitizen()
    {
        final List<ICitizenData> roster = citizenSnapshot;
        return roster.get(random.nextInt(roster.size()));
    }

    @Override
    public void updateCitizenSleep(final boolean sleep)
    {
        this.areCitizensSleeping = sleep;
    }

    @Override
    public void onCitizenSleep()
    {
        for (final ICitizenData citizenData : citizens.values())
        {
            if (!(citizenData.isAsleep() || citizenData.getJob() instanceof AbstractJobGuard))
            {
                return;
            }
        }

        if (!this.areCitizensSleeping)
        {
            MessageUtils.format(ALL_CITIZENS_ARE_SLEEPING).sendTo(colony).forAllPlayers();
        }

        this.areCitizensSleeping = true;
    }

    @Override
    public void onWakeUp()
    {
        for (final ICitizenData citizenData : citizens.values())
        {
            citizenData.updateEntityIfNecessary();
            if (citizenData.getCitizenMournHandler().isMourning())
            {
                citizenData.getCitizenMournHandler().clearDeceasedCitizen();
                citizenData.getCitizenMournHandler().setMourning(false);
            }
            else
            {
                if (citizenData.getCitizenMournHandler().shouldMourn())
                {
                    citizenData.getCitizenMournHandler().setMourning(true);
                }
            }
        }
    }

    @Override
    public void afterBuildingLoad()
    {
        calculateMaxCitizens();

        for(final ICitizenData data: citizens.values())
        {
            data.onBuildingLoad();
        }
    }

    @Override
    public void onFlagChange()
    {
        for (ICitizenData citizen : this.getCitizenSnapshot())
        {
            if (citizen.getEntity().isPresent() && citizen.getJob() instanceof IJobWithColonyFlag flagUser)
            {
                flagUser.onColonyFlagChanged();
            }
        }
    }
}
