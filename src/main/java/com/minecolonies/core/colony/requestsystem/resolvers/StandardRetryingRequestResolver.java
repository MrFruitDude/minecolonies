package com.minecolonies.core.colony.requestsystem.resolvers;

import com.google.common.collect.ImmutableCollection;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.requestsystem.factory.IFactoryController;
import com.minecolonies.api.colony.requestsystem.location.ILocation;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IRetryable;
import com.minecolonies.api.colony.requestsystem.resolver.retrying.IRetryingRequestResolver;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.util.constant.TypeConstants;
import com.minecolonies.core.colony.requestsystem.RsFlags;
import com.minecolonies.core.colony.requestsystem.management.IStandardRequestManager;
import com.minecolonies.core.colony.requestsystem.wait.RequestWaitTracker;
import com.minecolonies.core.colony.requestsystem.wait.WaitDiagnosis;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Predicate;

import static com.minecolonies.api.util.constant.RSConstants.CONST_RETRYING_RESOLVER_PRIORITY;

public class StandardRetryingRequestResolver implements IRetryingRequestResolver
{

    private static final Integer CONST_RETRYING_ID_SCALE = -20000;
    private static final int MAX_RETRIES = 3;
    private static final int RETRY_DELAY = 1200;

    /**
     * RS2 fallback back-off, in request-system ticks (11 game ticks each): the first retry after 20 (220 game ticks), then
     * twice as long each time, at most 600 (6600 game ticks). Events retry sooner.
     */
    private static final int BACKOFF_FIRST = 20;
    private static final int BACKOFF_MAX   = 600;

    private       IRequestManager             manager;
    private final ILocation                   location;
    private final IToken<?>                   id;
    private       IToken<?>                   current;
    private       int                         currentAttempt = -1;
    private final HashMap<IToken<?>, Integer> delays           = new HashMap<>();
    private final HashMap<IToken<?>, Integer> assignedRequests = new HashMap<>();

    /**
     * Counts every change of what a client can see of this resolver ({@link #viewVersion()}): which requests it holds and how many attempts each
     * had. The delays are not part of it: they count down every request-system tick, nothing on a client reads them (they are not sent, see the
     * factory's wire serializer) and a version that moved with them made the view sync serialize this entry again in every snapshot while any request
     * waited. The map of held requests is only changed in this class, and every change goes with a {@link #touch()}; what the getters hand out cannot
     * be changed.
     */
    private long viewVersion;

    private final Map<IToken<?>, Integer> delaysView           = Collections.unmodifiableMap(delays);
    private final Map<IToken<?>, Integer> assignedRequestsView = Collections.unmodifiableMap(assignedRequests);

    private void touch()
    {
        viewVersion++;
    }

    @Override
    public long viewVersion()
    {
        return viewVersion;
    }

    public StandardRetryingRequestResolver(final IFactoryController factoryController, final IRequestManager manager)
    {
        this.updateManager(manager);

        this.id = factoryController.getNewInstance(TypeConstants.ITOKEN, manager.getColony().getID() * CONST_RETRYING_ID_SCALE);
        this.location = factoryController.getNewInstance(TypeConstants.ILOCATION, manager.getColony().getCenter(), manager.getColony().getDimension());
    }

    public StandardRetryingRequestResolver(final IToken<?> id, final ILocation location)
    {
        this.id = id;
        this.location = location;
    }

    @Override
    public void updateManager(final IRequestManager manager)
    {
        this.manager = manager;
    }

    @Override
    public int getMaximalTries()
    {
        return MAX_RETRIES;
    }

    @Override
    public int getMaximalDelayBetweenRetriesInTicks()
    {
        return RETRY_DELAY;
    }

    @Override
    public int getCurrentReassignmentAttempt()
    {
        return currentAttempt;
    }

    @Nullable
    @Override
    public IToken<?> getCurrentlyBeingReassignedRequest()
    {
        return current;
    }

    @Override
    public TypeToken<? extends IRetryable> getRequestType()
    {
        return TypeConstants.RETRYABLE;
    }

    @Override
    public boolean canResolveRequest(@NotNull final IRequestManager manager, final IRequest<? extends IRetryable> requestToCheck)
    {
        if (RsFlags.smartRetry())
        {
            // Wait for anything that something in the colony can still make or gather; only the rest goes to the player.
            return !WaitDiagnosis.neverProducible(manager, requestToCheck);
        }
        return current == null || !current.equals(requestToCheck.getId()) || currentAttempt < getMaximalTries();
    }

    @Nullable
    @Override
    public List<IToken<?>> attemptResolveRequest(@NotNull final IRequestManager manager, @NotNull final IRequest<? extends IRetryable> request)
    {
        return ImmutableList.of();
    }

    @Override
    public void resolveRequest(@NotNull final IRequestManager manager, @NotNull final IRequest<? extends IRetryable> request) throws RuntimeException
    {
        final int attempt = assignedRequests.containsKey(request.getId()) ? assignedRequests.get(request.getId()) + 1 : 1;
        assignedRequests.put(request.getId(), attempt);
        touch();
        if (RsFlags.smartRetry())
        {
            delays.put(request.getId(), backoff(attempt));
            final RequestWaitTracker tracker = RequestWaitTracker.of(manager);
            if (tracker != null)
            {
                tracker.register(request, RequestWaitTracker.Holder.RETRYING, WaitDiagnosis.forStarvedRequest(manager, request));
            }
            return;
        }
        delays.put(request.getId(), getMaximalDelayBetweenRetriesInTicks());
    }

    /**
     * @param attempt the number of the attempt that just failed (1 for the first).
     * @return the request-system ticks to wait before the next one.
     */
    static int backoff(final int attempt)
    {
        return (int) Math.min(BACKOFF_MAX, (long) BACKOFF_FIRST << Math.min(Math.max(attempt - 1, 0), 10));
    }

    /**
     * RS2: an event could have unblocked this request: retry it on the next tick instead of when its delay runs out.
     *
     * @param token the request token.
     */
    public void expedite(@NotNull final IToken<?> token)
    {
        if (assignedRequests.containsKey(token))
        {
            delays.put(token, 1);
        }
    }

    /**
     * @param token a request token.
     * @return true when this resolver currently holds the request.
     */
    public boolean isHolding(@NotNull final IToken<?> token)
    {
        return assignedRequests.containsKey(token);
    }

    @Nullable
    @Override
    public List<IRequest<?>> getFollowupRequestForCompletion(@NotNull final IRequestManager manager, @NotNull final IRequest<? extends IRetryable> completedRequest)
    {
        //Gets never called, since these will never get completed, only overruled or reassigned.
        return null;
    }

    @Nullable
    @Override
    public void onAssignedRequestBeingCancelled(@NotNull final IRequestManager manager, @NotNull final IRequest<? extends IRetryable> request)
    {
        releaseRequest(request.getId());
    }

    private void releaseRequest(final IToken<?> token)
    {
        delays.remove(token);
        if (assignedRequests.remove(token) != null)
        {
            touch();
        }
    }

    @Override
    public void onAssignedRequestCancelled(
      @NotNull final IRequestManager manager, @NotNull final IRequest<? extends IRetryable> request)
    {

    }

    @Override
    public int getPriority()
    {
        return CONST_RETRYING_RESOLVER_PRIORITY;
    }

    @Override
    public void tick()
    {
        manager.log("Starting reassignment.");

        // Preserve the delay map's remove/reinsert order for requests that expire together.
        for (final IToken<?> token : assignedRequests.keySet())
        {
            final Integer remaining = delays.remove(token);
            // An older save may contain an assignment whose delay was cleared during cancellation.
            delays.put(token, remaining == null ? 0 : remaining - 1);
        }

        Set<IToken<?>> due = null;
        for (final Map.Entry<IToken<?>, Integer> entry : delays.entrySet())
        {
            if (entry.getValue() == 0)
            {
                if (due == null)
                {
                    due = new HashSet<>();
                }
                due.add(entry.getKey());
            }
        }

        if (due != null)
        {
            List<IToken<?>> failed = null;
            for (final IToken<?> token : due)
            {
                if (!retry(token))
                {
                    if (failed == null)
                    {
                        failed = new ArrayList<>();
                    }
                    failed.add(token);
                }
            }
            if (failed != null)
            {
                for (final IToken<?> token : failed)
                {
                    manager.log("Failed to reassign a retryable request: " + token);
                }
            }
        }

        manager.log("Finished reassignment.");
    }

    private boolean retry(final IToken<?> token)
    {
        final Integer attempts = assignedRequests.get(token);
        if (attempts == null)
        {
            // Another reassignment may have cancelled this request since the due set was collected.
            delays.remove(token);
            return true;
        }
        final Set<IToken<?>> blacklist = RsFlags.smartRetry() || attempts < getMaximalTries() ? ImmutableSet.of() : ImmutableSet.of(id);

        final IToken<?> previous = current;
        final int previousAttempt = currentAttempt;
        setCurrent(token);
        final IToken<?> resultingResolver;
        try
        {
            resultingResolver = manager.reassignRequest(token, blacklist);
        }
        catch (final Exception ex)
        {
            releaseRequest(token);
            return false;
        }
        finally
        {
            current = previous;
            currentAttempt = previousAttempt;
        }

        if (!getId().equals(resultingResolver))
        {
            releaseRequest(token);
            return resultingResolver != null;
        }

        final int attempt = attempts + 1;
        assignedRequests.put(token, attempt);
        touch();
        if (RsFlags.smartRetry())
        {
            // Events can still wake the request before its next fallback retry.
            delays.put(token, backoff(attempt));
        }
        return true;
    }

    @Override
    public ImmutableList<IToken<?>> getAllAssignedRequests()
    {
        return ImmutableList.copyOf(assignedRequests.keySet());
    }

    @Override
    public void onSystemReset()
    {
        setCurrent(null);
        assignedRequests.clear();
        delays.clear();
        touch();
    }

    public void setCurrent(@Nullable final IToken<?> token)
    {
        current = token;
        // Reassignment cancels the old resolver first and can remove its stored count.
        currentAttempt = token == null ? -1 : assignedRequests.getOrDefault(token, 0) + 1;
    }

    @Override
    public IToken<?> getId()
    {
        return id;
    }

    @NotNull
    @Override
    public ILocation getLocation()
    {
        return location;
    }

    @Override
    public void onRequestedRequestComplete(@NotNull final IRequestManager manager, @NotNull final IRequest<?> request)
    {
        //Noop, we do not schedule child requests. So this is never called.
    }

    @Override
    public void onRequestedRequestCancelled(@NotNull final IRequestManager manager, @NotNull final IRequest<?> request)
    {
        //Noop, see onRequestComplete.
    }

    @NotNull
    @Override
    public MutableComponent getRequesterDisplayName(@NotNull final IRequestManager manager, @NotNull final IRequest<?> request)
    {
        return Component.literal("Player");
    }

    public void updateData(@NotNull final Map<IToken<?>, Integer> newAssignedRequests, @NotNull final Map<IToken<?>, Integer> newDelays)
    {
        this.assignedRequests.clear();
        this.assignedRequests.putAll(newAssignedRequests);

        this.delays.clear();
        this.delays.putAll(newDelays);
        touch();
    }

    /**
     * @return the delays of the held requests, as they are now (read only).
     */
    public Map<IToken<?>, Integer> getDelays()
    {
        return delaysView;
    }

    /**
     * @return the attempt counts of the held requests (read only).
     */
    public Map<IToken<?>, Integer> getAssignedRequests()
    {
        return assignedRequestsView;
    }

    @Override
    public void onColonyUpdate(@NotNull final IRequestManager manager, @NotNull final Predicate<IRequest<?>> shouldTriggerReassign)
    {
        new ArrayList<>(assignedRequests.keySet()).stream()
          .map(manager::getRequestForToken)
          .forEach(request ->
          {
              if (request != null)
              {
                  if (shouldTriggerReassign.test(request))
                  {
                      // RS2: a request that still cannot be served stays here, instead of being handed to the player.
                      final IToken<?> newResolverToken = manager.reassignRequest(request.getId(), RsFlags.smartRetry() ? ImmutableList.of() : ImmutableList.of(getId()));
                      if (newResolverToken != null && !newResolverToken.equals(getId()))
                      {
                          releaseRequest(request.getId());
                      }
                  }
                  else
                  {
                      IRequest<?> req = request;
                      while (req.hasParent())
                      {
                          req = manager.getRequestForToken(req.getParent());
                          if (req != null && shouldTriggerReassign.test(req))
                          {
                              if (req.hasChildren())
                              {
                                  final ImmutableCollection<IToken<?>> currentChildren = req.getChildren();
                                  currentChildren.forEach(((IStandardRequestManager) manager).getRequestHandler()::onRequestCancelledDirectly);
                              }

                              IToken<?> newResolverToken = manager.reassignRequest(req.getId(), ImmutableList.of(getId()));
                              if (!getId().equals(newResolverToken))
                              {
                                  releaseRequest(request.getId());
                                  break;
                              }
                          }
                      }
                  }
              }
          });
    }

    @Override
    public boolean isValid()
    {
        // Always valid
        return true;
    }
}
