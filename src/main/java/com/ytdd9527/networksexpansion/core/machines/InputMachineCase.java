package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.utils.BlockMenuUtil;
import com.ytdd9527.networksexpansion.core.managers.TimedCrafterStats;
import io.github.sefiraat.networks.Networks;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.core.attributes.RecipeDisplayItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Like the {@link MachineCase}, for machines that take an item as input and make something from it (a Virtual
 * Garden: a carrot makes a carrot) instead of crafting from a blueprint.
 *
 * <p>The left slot is a counter of that input, the right one of the machines, the middle shows the progress. Like
 * in the machine, the input is not used up: a machine runs for every input item, so with 100 machines and 60
 * inputs 60 of them run. Both counters are locked while a craft runs, so the same items cannot run several cases
 * at once.</p>
 */
public class InputMachineCase extends AutoCrafter {

    public static final int INPUT_SLOT = BLUEPRINT_SLOT;
    public static final int PROGRESS_SLOT = MachineCase.PROGRESS_SLOT;
    public static final int MACHINE_SLOT = MachineCase.MACHINE_SLOT;
    public static final int OVERFLOW_SLOT = MachineCase.OVERFLOW_SLOT;

    private static final String ALLOWED_KEY = "input-machine-case.machines";
    private static final List<String> DEFAULT_ALLOWED =
        List.of("SUPREME_VIRTUAL_GARDEN_I", "SUPREME_VIRTUAL_GARDEN_II", "SUPREME_VIRTUAL_GARDEN_III");
    private static final String PREFIX = "input-case";

    /** machine id -> what its recipes make from an input material */
    private static final Map<String, Map<Material, ItemStack>> RECIPES = new ConcurrentHashMap<>();

    private static final class State {
        int remaining;
        int idle;
        boolean working;
        int amount = 1;
        int total = 1;
        @Nullable Material input;
    }

    private final Map<Location, State> states = new ConcurrentHashMap<>();

    private final CounterSlot inputSlot = new CounterSlot(
        INPUT_SLOT,
        "case_input",
        PREFIX,
        InputMachineCase::inputIdOf,
        id -> {
            try {
                return new ItemStack(Material.valueOf(id));
            } catch (IllegalArgumentException e) {
                return null;
            }
        },
        MachineCase::maxMachines,
        this::isWorking);

    private final CounterSlot machineSlot = new CounterSlot(
        MACHINE_SLOT,
        "case_machine",
        "machine-case",
        stack -> {
            if (stack == null || stack.getType().isAir()) {
                return null;
            }
            final SlimefunItem item = SlimefunItem.getByItem(stack);
            return item != null && allowedMachines().contains(item.getId()) ? item.getId() : null;
        },
        id -> {
            final SlimefunItem item = SlimefunItem.getById(id);
            return item == null ? null : item.getItem();
        },
        MachineCase::maxMachines,
        this::isWorking);

    public InputMachineCase(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe) {
        super(itemGroup, item, recipeType, recipe, 0, false, null);
    }

    @Override
    protected boolean usesBlueprintSlot() {
        return false;
    }

    @Override
    protected int outputSlot() {
        return OVERFLOW_SLOT;
    }

    public static @NotNull List<String> allowedMachines() {
        final List<String> list = Networks.getInstance().getConfig().getStringList(ALLOWED_KEY);
        return list.isEmpty() ? DEFAULT_ALLOWED : list;
    }

    // ---- the recipes of the machines ----

    /** what the machine makes from each input material, read from the display recipes (input, output, ...) */
    private static @NotNull Map<Material, ItemStack> recipesOf(@NotNull String machineId) {
        return RECIPES.computeIfAbsent(machineId, id -> {
            final Map<Material, ItemStack> map = new HashMap<>();
            final SlimefunItem machine = SlimefunItem.getById(id);
            if (machine instanceof RecipeDisplayItem displayItem) {
                final List<ItemStack> display = displayItem.getDisplayRecipes();
                for (int i = 0; i + 1 < display.size(); i += 2) {
                    final ItemStack in = display.get(i);
                    final ItemStack out = display.get(i + 1);
                    if (in != null && out != null) {
                        final ItemStack result = new ItemStack(out.getType());
                        map.putIfAbsent(in.getType(), result);
                    }
                }
            }
            return map;
        });
    }

    /** a plain item (no name, no lore, no Slimefun item) that a machine of the list can use */
    private static @Nullable String inputIdOf(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.hasItemMeta() || SlimefunItem.getByItem(stack) != null) {
            return null;
        }
        for (String machine : allowedMachines()) {
            if (recipesOf(machine).containsKey(stack.getType())) {
                return stack.getType().name();
            }
        }
        return null;
    }

    // ---- menu ----

    @Override
    protected void initMenu(@NotNull BlockMenuPreset preset) {
        inputSlot.initPreset(preset);
        machineSlot.initPreset(preset);
        preset.addItem(PROGRESS_SLOT, MachineCase.idleIcon(PREFIX), (player, slot, item, action) -> false);
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        final State state = states.get(menu.getLocation());
        menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        MachineCase.protectOverflow(menu);
        inputSlot.install(menu);
        machineSlot.install(menu);
    }

    private @NotNull ItemStack progressIcon(@Nullable State state) {
        if (state == null || !state.working) {
            return MachineCase.idleIcon(PREFIX);
        }
        return MachineCase.progressBar(PREFIX, state.total, state.remaining, state.amount);
    }

    private void showProgress(@NotNull BlockMenu menu, @Nullable State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        }
    }

    @Override
    protected void onBreak(@NotNull BlockBreakEvent event) {
        final Location location = event.getBlock().getLocation();
        inputSlot.dropAll(location);
        machineSlot.dropAll(location);
        super.onBreak(event);
        states.remove(location);
    }

    public boolean isWorking(@NotNull Location location) {
        final State state = states.get(location);
        return state != null && state.working;
    }

    // ---- crafting ----

    @Override
    protected void craftPreFlight(@NotNull BlockMenu blockMenu) {
        final long begin = System.nanoTime();
        TimedCrafterStats.Kind kind;
        try {
            kind = tick(blockMenu);
        } catch (RuntimeException e) {
            // an error here would make Slimefun disable the block after a few ticks
            Networks.getInstance().getLogger().log(java.util.logging.Level.WARNING,
                "Error in the machine case at " + blockMenu.getLocation(), e);
            final State state = states.get(blockMenu.getLocation());
            if (state != null) {
                state.idle = MachineCase.RETRY_TICKS;
            }
            kind = TimedCrafterStats.Kind.FAIL;
        }
        TimedCrafterStats.record(kind, System.nanoTime() - begin);
    }

    private TimedCrafterStats.Kind tick(@NotNull BlockMenu blockMenu) {
        final State state = states.computeIfAbsent(blockMenu.getLocation().clone(), InputMachineCase::newState);

        if (state.idle > 0) {
            state.idle--;
            return TimedCrafterStats.Kind.IDLE;
        }

        if (state.working) {
            if (state.remaining > 0) {
                state.remaining--;
            }
            if (state.remaining > 0) {
                showProgress(blockMenu, state);
                return TimedCrafterStats.Kind.COUNT;
            }
            if (!finish(blockMenu, state)) {
                state.idle = MachineCase.RETRY_TICKS;
                return TimedCrafterStats.Kind.FAIL;
            }
            state.working = false;
            showProgress(blockMenu, state);
            return TimedCrafterStats.Kind.FINISH;
        }

        if (!start(blockMenu, state)) {
            state.idle = MachineCase.RETRY_TICKS;
            return TimedCrafterStats.Kind.FAIL;
        }
        return TimedCrafterStats.Kind.START;
    }

    private boolean start(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final Location location = blockMenu.getLocation();
        final int machines = machineSlot.count(location);
        final int inputs = inputSlot.count(location);
        final String machineId = machineSlot.id(location);
        final String inputId = inputSlot.id(location);
        final SlimefunItem machine = machineId == null ? null : SlimefunItem.getById(machineId);
        if (machines <= 0 || inputs <= 0 || machine == null || inputId == null) {
            // nothing to do: do not even look at the network
            return false;
        }

        final Material input = Material.getMaterial(inputId);
        if (input == null || !recipesOf(machineId).containsKey(input)) {
            sendFeedback(location, FeedbackType.INVALID_BLUEPRINT);
            return false;
        }

        final NetworkRoot root = connect(blockMenu);
        if (root == null) {
            return false;
        }

        final int ticks = MachineTiming.ticksOf(machine);
        final long charge = MachineTiming.chargeOf(machine, ticks);
        final long byPower = charge <= 0 ? machines : root.getRootPower() / charge;
        final int amount = (int) Math.min(Math.min(machines, inputs), byPower);
        if (amount <= 0) {
            sendFeedback(location, FeedbackType.NOT_ENOUGH_POWER);
            return false;
        }

        root.removeRootPower(charge * amount);
        state.input = input;
        state.amount = amount;
        state.remaining = ticks;
        state.total = ticks;
        state.working = true;
        showProgress(blockMenu, state);
        sendFeedback(location, FeedbackType.WORKING);
        return true;
    }

    private boolean finish(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final Location location = blockMenu.getLocation();
        final String machineId = machineSlot.id(location);
        final ItemStack result = machineId == null || state.input == null ? null : recipesOf(machineId).get(state.input);
        final NetworkRoot root = connect(blockMenu);
        if (result == null || root == null) {
            return false;
        }

        // from here the craft is over, a retry must not deliver it twice
        state.working = false;
        final int stack = result.getMaxStackSize();
        for (int left = state.amount; left > 0; left -= stack) {
            final ItemStack part = result.clone();
            part.setAmount(Math.min(stack, left));
            root.addItemStack(location, part);
            if (part.getAmount() > 0) {
                // the network is full: keep what is left in the overflow slot, and on the ground if that is full too
                final ItemStack rest = BlockMenuUtil.pushItem(blockMenu, part, OVERFLOW_SLOT);
                if (rest != null && rest.getAmount() > 0) {
                    dropSoon(location, rest);
                }
            }
        }
        return true;
    }

    /** spreads the first look at the network of cases that are placed together over several ticks */
    private static State newState(@NotNull Location location) {
        final State state = new State();
        state.idle = Math.floorMod(location.hashCode(), MachineCase.RETRY_TICKS);
        return state;
    }
}
