package com.ytdd9527.networksexpansion.core.machines;

import com.ytdd9527.networksexpansion.core.machines.CasePanel.Status;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Predicate;

/**
 * Tells the {@link MachineCase} how one kind of machine works: where its slots are and what one craft needs and
 * makes. A machine with special logic (a catalyst that is never used up, a tool that wears) has an adapter of its own.
 */
interface MachineAdapter {

    /** one input slot of the machine; {@code perCraft} items are needed per craft, they are used up if {@code consumed} */
    record Input(int slot, @NotNull Predicate<ItemStack> accepts, int perCraft, boolean consumed) {
    }

    /** what the case holds in an input: a template of the item and how many */
    record Held(@Nullable ItemStack item, int count) {
    }

    /**
     * What the case can do now.
     *
     * @param crafts          how many crafts run at once (0: none, see {@code problem})
     * @param ticks           ticks one craft takes (speed included)
     * @param chargePerCraft  energy one craft costs
     * @param outputs         what one craft makes (the amount of each stack counts)
     * @param consumePerCraft per input, how many items one craft uses up
     */
    record Batch(
        int crafts,
        int ticks,
        long chargePerCraft,
        @NotNull List<ItemStack> outputs,
        int @NotNull [] consumePerCraft,
        @NotNull Status problem) {
    }

    boolean supports(@NotNull SlimefunItem machine);

    @NotNull List<Input> inputs(@NotNull SlimefunItem machine);

    int @NotNull [] outputSlots(@NotNull SlimefunItem machine);

    int statusSlot(@NotNull SlimefunItem machine);

    /** plans what {@code machines} machines make with what the inputs hold (same order as {@link #inputs}) */
    @NotNull Batch plan(@NotNull SlimefunItem machine, @NotNull List<Held> held, int machines);
}
