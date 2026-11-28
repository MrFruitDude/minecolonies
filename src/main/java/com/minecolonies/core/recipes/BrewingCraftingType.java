package com.minecolonies.core.recipes;

import com.minecolonies.api.MinecoloniesAPIProxy;
import com.minecolonies.api.compatibility.ICompatibilityManager;
import com.minecolonies.api.crafting.GenericRecipe;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.crafting.ModCraftingTypes;
import com.minecolonies.api.crafting.registry.CraftingType;
import com.minecolonies.api.util.BrewingUtils;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.BrewingInput;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.PotionIngredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * A crafting type for brewing recipes
 */
public class BrewingCraftingType extends CraftingType
{
    public BrewingCraftingType()
    {
        super(ModCraftingTypes.BREWING_ID);
    }

    @Override
    @NotNull
    public List<IGenericRecipe> findRecipes(@NotNull RecipeManager recipeManager, @Nullable Level world)
    {
        return findRecipes(world);
    }

    @Override
    @NotNull
    public List<IGenericRecipe> findRecipes(@NotNull final Collection<RecipeHolder<?>> recipeHolders, @Nullable final Level world)
    {
        return findRecipes(world);
    }

    private List<IGenericRecipe> findRecipes(@Nullable final Level world)
    {
        if (world == null)
        {
            return List.of();
        }

        final List<IGenericRecipe> recipes = new ArrayList<>();
        final ICompatibilityManager compatibilityManager = MinecoloniesAPIProxy.getInstance().getColonyManager().getCompatibilityManager();

        final List<ItemStack> containers = compatibilityManager.getListOfAllItems().stream()
                .filter(stack -> BrewingUtils.isInput(world, stack))
                .toList();
        final List<ItemStack> ingredients = compatibilityManager.getListOfAllItems().stream()
                .filter(stack -> BrewingUtils.isIngredient(world, stack))
                .toList();

        if (containers.isEmpty() || ingredients.isEmpty())
        {
            return recipes;
        }
        final List<BrewingRecipe> vanilla = orderedVanillaRecipes(world);
        final List<BrewingRecipe> candidates = new ArrayList<>();
        for (final ItemStack container : containers)
        {
            if (vanilla != null)
            {
                candidates.clear();
                for (final BrewingRecipe recipe : vanilla)
                {
                    if (recipe.getInput().test(container))
                    {
                        candidates.add(recipe);
                    }
                }
            }
            for (final ItemStack ingredient : ingredients)
            {
                final ItemStack output = vanilla == null ? BrewingUtils.mix(world, ingredient, container)
                    : firstMatch(candidates, container, ingredient);
                if (!output.isEmpty() && output != container)
                {
                    recipes.add(GenericRecipe.builder()
                            .withOutput(output.copyWithCount(3))
                            .withInputs(List.of(List.of(ingredient), List.of(container.copyWithCount(3))))
                            .withIntermediate(Blocks.BREWING_STAND)
                            .build());
                }
            }
        }

        return recipes;
    }

    /** RecipeManager uses the first matching holder in this priority-ordered collection. */
    @Nullable
    private static List<BrewingRecipe> orderedVanillaRecipes(final Level world)
    {
        if (!(world instanceof final ServerLevel server) || !server.getServer().isSameThread())
        {
            return null;
        }
        final RecipeManager manager = server.recipeAccess();
        if (manager.getClass() != RecipeManager.class)
        {
            return null;
        }
        final RecipeMap map = manager.recipeMap();
        if (map.getClass() != RecipeMap.class)
        {
            return null;
        }

        final List<BrewingRecipe> ordered = new ArrayList<>();
        for (final RecipeHolder<?> holder : map.byType(RecipeType.BREWING))
        {
            // An extension may inspect the world, mutate either input, or implement a stateful predicate.
            if (!(holder.value() instanceof final BrewingRecipe recipe) || recipe.getClass() != BrewingRecipe.class
                || !plain(recipe.getInput()) || !plain(recipe.getReagent()))
            {
                return null;
            }
            ordered.add(recipe);
        }
        return ordered;
    }

    private static boolean plain(final PotionIngredient ingredient)
    {
        if (ingredient.ingredient().isCustom() || !vanillaSet(ingredient.ingredient().getValues()))
        {
            return false;
        }
        if (ingredient.potions().isEmpty())
        {
            return true;
        }
        final var predicate = ingredient.potions().get();
        return predicate.effects().isEmpty() && predicate.potions().map(BrewingCraftingType::vanillaSet).orElse(true);
    }

    private static boolean vanillaSet(final HolderSet<?> values)
    {
        return values.getClass() == HolderSet.Direct.class || values.getClass() == HolderSet.Named.class;
    }

    private static ItemStack firstMatch(final List<BrewingRecipe> candidates, final ItemStack container, final ItemStack reagent)
    {
        for (final BrewingRecipe recipe : candidates)
        {
            if (recipe.getReagent().test(reagent))
            {
                return recipe.assemble(new BrewingInput(container, reagent));
            }
        }
        return container;
    }
}
