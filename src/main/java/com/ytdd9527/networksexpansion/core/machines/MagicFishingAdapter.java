package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.utils.SpeedHook;
import com.ytdd9527.networksexpansion.core.machines.CasePanel.Status;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.attributes.RecipeDisplayItem;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetComponent;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.plugin.Plugin;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Magic Fishing machines. The fish of the Fish Refinery and of the Magic Aquarium are catalysts, they are never
 * used up; the Aquarium uses Fish Pellets and makes one more of the two same parent fish.
 */
final class MagicFishingAdapter implements MachineAdapter {

    private static final String REFINERY = "MF_FISH_REFINERY_";
    private static final String AQUARIUM = "MF_MAGIC_AQUARIUM";
    private static final String PELLET = "MF_PELLET";
    private static final String FISH = "MF_FISH_";

    private static final int[] REFINERY_OUTPUTS = {13, 14, 15, 16, 22, 23, 24, 25, 31, 32, 33, 34, 40, 41, 42, 43};
    private static final int[] AQUARIUM_OUTPUTS =
        {30, 31, 32, 33, 34, 35, 39, 40, 41, 42, 43, 44, 48, 49, 50, 51, 52, 53};
    private static final int STATUS = 37;

    /** fish id of a refinery -> what it makes, read from the display recipes of the machine itself */
    private final Map<String, Map<String, ItemStack>> refineryRecipes = new HashMap<>();

    @Override
    public boolean supports(@NotNull SlimefunItem machine) {
        final String id = machine.getId();
        return id.equals(AQUARIUM) || (id.startsWith(REFINERY) && !id.contains("_X"));
    }

    private static boolean isAquarium(@NotNull SlimefunItem machine) {
        return machine.getId().equals(AQUARIUM);
    }

    private static @Nullable String idOf(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        final SlimefunItem item = SlimefunItem.getByItem(stack);
        return item == null ? null : item.getId();
    }

    private static boolean isFish(@Nullable ItemStack stack) {
        final String id = idOf(stack);
        return id != null && id.startsWith(FISH) && !id.startsWith(REFINERY);
    }

    private static boolean isPellet(@Nullable ItemStack stack) {
        return PELLET.equals(idOf(stack));
    }

    /** fish id -> output of the refinery, from its display recipes (pairs: fish, output) */
    private @NotNull Map<String, ItemStack> recipesOf(@NotNull SlimefunItem machine) {
        final Map<String, ItemStack> cached = refineryRecipes.get(machine.getId());
        if (cached != null) {
            return cached;
        }
        {
            final Map<String, ItemStack> map = new HashMap<>();
            if (machine instanceof RecipeDisplayItem display) {
                final List<ItemStack> recipes = display.getDisplayRecipes();
                for (int i = 0; i + 1 < recipes.size(); i += 2) {
                    final ItemStack fish = recipes.get(i);
                    final ItemStack output = recipes.get(i + 1);
                    final String id = idOf(fish);
                    if (id != null && output != null && output.getType() != Material.BARRIER) {
                        map.put(id, output.clone());
                    }
                }
            }
            if (!map.isEmpty()) {
                refineryRecipes.put(machine.getId(), map);
            }
            return map;
        }
    }

    @Override
    public @NotNull List<Input> inputs(@NotNull SlimefunItem machine) {
        if (isAquarium(machine)) {
            return List.of(
                new Input(10, MagicFishingAdapter::isFish, 1, false),
                new Input(16, MagicFishingAdapter::isFish, 1, false),
                new Input(13, MagicFishingAdapter::isPellet, pelletsPerFish(), true));
        }
        final Map<String, ItemStack> recipes = recipesOf(machine);
        return List.of(new Input(10, stack -> {
            final String id = idOf(stack);
            return id != null && recipes.containsKey(id);
        }, 1, false));
    }

    @Override
    public int @NotNull [] outputSlots(@NotNull SlimefunItem machine) {
        return isAquarium(machine) ? AQUARIUM_OUTPUTS : REFINERY_OUTPUTS;
    }

    @Override
    public int statusSlot(@NotNull SlimefunItem machine) {
        return STATUS;
    }

    @Override
    public @NotNull Batch plan(@NotNull SlimefunItem machine, @NotNull List<Held> held, int machines) {
        final int baseTicks = baseTicks(machine);
        final int ticks = Math.max(1, SpeedHook.ticks(machine.getId(), baseTicks));
        final long charge = chargePerTick(machine) * baseTicks;

        if (isAquarium(machine)) {
            final Held a = held.get(0);
            final Held b = held.get(1);
            final Held pellets = held.get(2);
            if (a.item() == null || b.item() == null || a.count() <= 0 || b.count() <= 0) {
                return none(ticks, charge, 3, Status.NO_INPUT);
            }
            final String idA = idOf(a.item());
            if (idA == null || !idA.equals(idOf(b.item()))) {
                return none(ticks, charge, 3, Status.INVALID_BLUEPRINT);
            }
            final int per = pelletsPerFish();
            final int crafts = Math.min(Math.min(machines, a.count()), Math.min(b.count(), pellets.count() / per));
            if (crafts <= 0) {
                return none(ticks, charge, 3, Status.NO_INPUT);
            }
            final ItemStack fish = a.item().clone();
            fish.setAmount(1);
            return new Batch(crafts, ticks, charge, List.of(fish), new int[]{0, 0, per}, Status.IDLE);
        }

        final Held fish = held.get(0);
        final String id = fish.item() == null ? null : idOf(fish.item());
        final ItemStack output = id == null ? null : recipesOf(machine).get(id);
        final int crafts = output == null ? 0 : Math.min(machines, fish.count());
        if (crafts <= 0) {
            return none(ticks, charge, 1, Status.NO_INPUT);
        }
        return new Batch(crafts, ticks, charge, List.of(output.clone()), new int[]{0}, Status.IDLE);
    }

    private static @NotNull Batch none(int ticks, long charge, int inputs, @NotNull Status problem) {
        return new Batch(0, ticks, charge, List.of(), new int[inputs], problem);
    }

    // ---- numbers of the standalone machine ----

    /** ticks of one craft at speed 1, as the standalone machine counts them (Slimefun ticks) */
    private static int baseTicks(@NotNull SlimefunItem machine) {
        final int rate = Math.max(1, Slimefun.getTickerTask().getTickRate());
        return Math.max(1, (int) Math.round(baseSeconds(machine.getId()) * 20.0 / rate));
    }

    /** energy per Slimefun tick of the machine (half the capacity, as the addon sets it) */
    private static long chargePerTick(@NotNull SlimefunItem machine) {
        return machine instanceof EnergyNetComponent component ? Math.max(0, component.getCapacity() / 2) : 0;
    }

    private static double baseSeconds(@NotNull String id) {
        try {
            final Plugin plugin = Bukkit.getPluginManager().getPlugin("MagicFishing");
            if (plugin != null) {
                final Class<?> type = plugin.getClass().getClassLoader().loadClass("id.irwan.magicfishing.MachineSpeed");
                final Object instance = type.getField("INSTANCE").get(null);
                final Object seconds = type.getMethod("baseSeconds", String.class).invoke(instance, id);
                if (seconds instanceof Number number && number.doubleValue() > 0) {
                    return number.doubleValue();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // the defaults below
        }
        return switch (id) {
            case "MF_FISH_REFINERY_1" -> 15.0;
            case "MF_FISH_REFINERY_2" -> 10.0;
            case "MF_FISH_REFINERY_3" -> 5.0;
            case AQUARIUM -> 180.0;
            default -> 1.0;
        };
    }

    private static int pelletsPerFish() {
        final Plugin plugin = Bukkit.getPluginManager().getPlugin("MagicFishing");
        return plugin == null ? 16 : Math.max(1, plugin.getConfig().getInt("machines.MF_MAGIC_AQUARIUM.pellets-per-fish", 16));
    }
}
