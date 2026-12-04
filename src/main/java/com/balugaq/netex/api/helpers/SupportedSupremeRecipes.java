package com.balugaq.netex.api.helpers;

import io.github.sefiraat.networks.utils.StackUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import lombok.experimental.UtilityClass;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

/**
 * The recipes of the machines of the Supreme addon, so they can be encoded into blueprints.
 *
 * <p>Supreme keeps the recipes of a machine in its public {@code machineRecipes} list (objects with
 * {@code getInput()} and {@code getOutput()}). They are read with reflection, because Networks is not compiled
 * against Supreme: without Supreme this type simply has no recipes. Only recipes with at most 9 ingredients and
 * one result are taken, because a blueprint holds a 3x3 grid and one result.</p>
 */
@UtilityClass
public final class SupportedSupremeRecipes {

    private static final String RECIPES_FIELD = "machineRecipes";
    private static final Map<ItemStack[], ItemStack> RECIPES = new LinkedHashMap<>();

    static {
        final Set<String> seen = new HashSet<>();
        try {
            for (SlimefunItem item : Slimefun.getRegistry().getEnabledSlimefunItems()) {
                if (!item.getClass().getName().startsWith("com.github.relativobr.supreme.")) {
                    continue;
                }
                final List<?> recipes = recipesOf(item);
                if (recipes == null) {
                    continue;
                }
                for (Object recipe : recipes) {
                    read(recipe, seen);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            java.util.logging.Logger.getLogger("Networks")
                .log(Level.WARNING, "Could not read the Supreme machine recipes", e);
        }
    }

    private static List<?> recipesOf(@NotNull SlimefunItem item) throws IllegalAccessException {
        try {
            final Field field = item.getClass().getField(RECIPES_FIELD);
            return field.get(item) instanceof List<?> list ? list : null;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    private static void read(Object recipe, @NotNull Set<String> seen) throws ReflectiveOperationException {
        final Method getInput = recipe.getClass().getMethod("getInput");
        final Method getOutput = recipe.getClass().getMethod("getOutput");
        final ItemStack[] rawInput = (ItemStack[]) getInput.invoke(recipe);
        final ItemStack[] rawOutput = (ItemStack[]) getOutput.invoke(recipe);
        if (rawInput == null || rawOutput == null || rawInput.length > 9) {
            return;
        }

        ItemStack output = null;
        for (ItemStack stack : rawOutput) {
            if (stack != null) {
                if (output != null) {
                    return;
                }
                output = stack;
            }
        }
        if (output == null) {
            return;
        }

        final ItemStack[] input = new ItemStack[9];
        final StringBuilder key = new StringBuilder(String.valueOf(output.hashCode()));
        for (int i = 0; i < rawInput.length; i++) {
            input[i] = rawInput[i] == null ? null : rawInput[i].clone();
            key.append(';').append(input[i] == null ? 0 : input[i].hashCode());
        }

        // compressed machines repeat the recipes of the machine they are made from
        if (seen.add(key.toString())) {
            RECIPES.put(input, output.clone());
        }
    }

    public static @NotNull Map<ItemStack[], ItemStack> getRecipes() {
        return RECIPES;
    }

    public static boolean testRecipe(@NotNull ItemStack[] input, @NotNull ItemStack @NotNull [] recipe) {
        for (int test = 0; test < recipe.length; test++) {
            // the amounts are not compared: the machine needs full stacks, the encoder only needs one of each
            if (!StackUtils.itemsMatch(input[test], recipe[test], false, false)) {
                return false;
            }
        }
        return true;
    }
}
