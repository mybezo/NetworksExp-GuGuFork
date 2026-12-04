package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.CraftType;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A {@link TimedAutoCrafter} that crafts as many times as there are blueprints in the stack in its slot (up to 64)
 * in one go. The ingredients and the energy are those of all the crafts together, only the time of the whole stack is
 * the time of one craft.
 */
public class AdvancedTimedAutoCrafter extends TimedAutoCrafter {

    public AdvancedTimedAutoCrafter(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        int chargePerCraft,
        int seconds,
        @Nullable CraftType craftType,
        @Nullable String recipeMachineId,
        @Nullable String speedId) {
        super(itemGroup, item, recipeType, recipe, chargePerCraft, seconds, craftType, recipeMachineId, speedId);
    }

    @Override
    public boolean canBlueprintStack() {
        return true;
    }
}
