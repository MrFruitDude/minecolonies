package com.minecolonies.core.colony.crafting;

import com.ldtteam.domumornamentum.block.IMateriallyTexturedBlock;
import com.minecolonies.api.crafting.GenericRecipe;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.crafting.IRecipeStorage;
import com.minecolonies.api.research.IGlobalResearch;
import com.minecolonies.api.research.IGlobalResearchTree;
import com.minecolonies.api.util.OptionalPredicate;
import com.minecolonies.api.util.constant.TranslationConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.minecolonies.api.util.constant.BuildingConstants.CONST_DEFAULT_MAX_BUILDING_LEVEL;

/**
 * Provides some utility methods to help build more complex {@link GenericRecipe}s.
 */
public final class GenericRecipeUtils
{
    private GenericRecipeUtils() { }

    @NotNull
    public static List<Component> calculateRestrictions(@NotNull final CustomRecipe customRecipe)
    {
        final List<Component> restrictions = new ArrayList<>();
        if (customRecipe.getMinBuildingLevel() == customRecipe.getMaxBuildingLevel())
        {
            restrictions.add(Component.translatableEscape(TranslationConstants.PARTIAL_JEI_INFO + "onelevelrestriction",
                    customRecipe.getMinBuildingLevel()));
        }
        else if (customRecipe.getMinBuildingLevel() > 1 || customRecipe.getMaxBuildingLevel() < CONST_DEFAULT_MAX_BUILDING_LEVEL)
        {
            restrictions.add(Component.translatableEscape(TranslationConstants.PARTIAL_JEI_INFO + "levelrestriction",
                    customRecipe.getMinBuildingLevel(), customRecipe.getMaxBuildingLevel()));
        }
        for (final Identifier researchId : customRecipe.getRequiredResearchIds())
        {
            final Component researchName = getResearchDisplayName(researchId);
            restrictions.add(Component.translatableEscape(TranslationConstants.PARTIAL_JEI_INFO + "minresearch",
                    researchName));
        }
        for (final Identifier researchId : customRecipe.getExcludedResearchIds())
        {
            final Component researchName = getResearchDisplayName(researchId);
            restrictions.add(Component.translatableEscape(TranslationConstants.PARTIAL_JEI_INFO + "maxresearch",
                    researchName));
        }
        return restrictions;
    }

    @NotNull
    public static IGenericRecipe create(@NotNull final CustomRecipe customRecipe, @NotNull final IRecipeStorage storage)
    {
        return GenericRecipe.builder(storage)
                .withRestrictions(calculateRestrictions(customRecipe))
                .withLevelSort(customRecipe.getMinBuildingLevel())
                .build();
    }

    /**
     * Exclude input ingredients that fail the supplied predicate.
     *
     * @param recipe the original recipe
     * @param predicate an ingredient predicate that returns false to reject an ingredient
     * @return the original recipe, if there were no problems.
     *         or a modified recipe, if some ingredients were banned but alternates were acceptable.
     *         some slots might still contain banned ingredients if there were no valid alternatives.
     */
    @NotNull
    public static IGenericRecipe filterInputs(@NotNull IGenericRecipe recipe,
                                              @NotNull OptionalPredicate<ItemStack> predicate)
    {
        // for filtering purposes, most recipes want to treat null/don't-care in the ingredient filter as
        // acceptable (don't remove the item from the recipe).  DO recipes, though, have a massive
        // alternate-ingredient stack for the same recipe and we do want to only show in JEI the inputs
        // that explicitly pass the filter, not merely those that don't fail it.
        final boolean fallbackAccept = !isDomumRecipe(recipe);
        final List<List<ItemStack>> newInputs = filterSlots(recipe.getInputs(), predicate, fallbackAccept);
        return newInputs == null ? recipe : GenericRecipe.builder(recipe).withInputs(newInputs).build();
    }

    @Nullable
    static <T> List<List<T>> filterSlots(final List<List<T>> inputs, final OptionalPredicate<T> predicate, final boolean fallbackAccept)
    {
        final List<List<T>> filtered = new ArrayList<>(inputs.size());
        boolean modified = false;
        for (final List<T> slot : inputs)
        {
            final List<T> retained = filterSlot(slot, predicate, fallbackAccept);
            // Keep the full slot when every alternative was rejected. Another rule may still allow the recipe.
            modified |= retained != null && !retained.isEmpty();
            filtered.add(retained != null && retained.isEmpty() ? slot : retained);
        }
        if (!modified)
        {
            return null;
        }
        // Preserve independent mutable copies of accepted slots when building a replacement recipe.
        int index = 0;
        for (final List<T> slot : inputs)
        {
            if (filtered.get(index) == null)
            {
                filtered.set(index, new ArrayList<>(slot));
            }
            index++;
        }
        return filtered;
    }

    /** Null means the predicate accepted every item. Allocate a list only after the first rejection. */
    @Nullable
    private static <T> List<T> filterSlot(final List<T> input, final OptionalPredicate<T> predicate, final boolean fallbackAccept)
    {
        List<T> retained = null;
        int prefix = 0;
        for (final T stack : input)
        {
            if (predicate.test(stack).orElse(fallbackAccept))
            {
                if (retained != null)
                {
                    retained.add(stack);
                }
            }
            else if (retained == null)
            {
                retained = new ArrayList<>(input.subList(0, prefix));
            }
            prefix++;
        }
        return retained;
    }

    private static boolean isDomumRecipe(@NotNull final IGenericRecipe recipe)
    {
        final ItemStack output = recipe.getPrimaryOutput();
        if (output.isEmpty()) return false;

        if (output.getItem() instanceof BlockItem blockItem)
        {
            return blockItem.getBlock() instanceof IMateriallyTexturedBlock;
        }
        return false;
    }

    @NotNull
    private static Component getResearchDisplayName(@NotNull final Identifier researchId)
    {
        final IGlobalResearchTree researchTree = IGlobalResearchTree.getInstance();

        // first, try to see if this is a research id
        final IGlobalResearch research = researchTree.getResearch(researchId);
        if (research != null)
        {
            return MutableComponent.create(research.getName());
        }

        // next, see if it's an effect id
        final Set<IGlobalResearch> researches = researchTree.getResearchForEffect(researchId);
        if (researches != null && !researches.isEmpty())
        {
            // there might be more than one, but this should be sufficient for now
            return MutableComponent.create(researches.iterator().next().getName());
        }

        // otherwise it may be an effect with no research (perhaps disabled via datapack)
        return Component.literal("???");
    }
}
