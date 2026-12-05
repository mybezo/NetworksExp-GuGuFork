package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.CraftType;
import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.api.helpers.SupportedSupremeRecipes;
import com.balugaq.netex.utils.BlockMenuUtil;
import com.balugaq.netex.utils.Lang;
import com.balugaq.netex.utils.SpeedHook;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import com.ytdd9527.networksexpansion.core.managers.TimedCrafterStats;
import io.github.sefiraat.networks.Networks;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.stackcaches.BlueprintInstance;
import io.github.sefiraat.networks.network.stackcaches.ItemRequest;
import io.github.sefiraat.networks.utils.StackUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.libraries.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AContainer;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds up to {@code machine-case.max-machines} regular machines (a counter like a drawer, not slots) and crafts
 * what a blueprint says once per machine in one go, so a whole farm of one machine is a single ticking block.
 *
 * <ul>
 *   <li>Only the machines listed in {@code machine-case.machines} are accepted, one kind per case. An empty
 *   case shows a barrier.</li>
 *   <li>A craft goes through start (checks, energy), wait (a counter) and finish (ingredients, result), so a
 *   restart in the middle never loses items.</li>
 *   <li>The duration and the energy of one craft are those of the machine inside, speed included, so every
 *   product costs the energy it costs in the standalone machine.</li>
 *   <li>The machines cannot be taken out while a craft runs, and drop when the case is broken.</li>
 *   <li>One blueprint is enough, it only holds the recipe, and it must make something the machine makes.</li>
 * </ul>
 */
public class MachineCase extends AutoCrafter {

    /** left: the blueprint ({@link #BLUEPRINT_SLOT}), middle: the progress, right: the machines */
    public static final int PROGRESS_SLOT = 13;
    public static final int MACHINE_SLOT = 16;
    /** holds what did not fit in a full network, under the progress */
    public static final int OVERFLOW_SLOT = 22;
    private static final int BAR_LENGTH = 20;
    /** Slimefun ticks (0.5 s) to wait before looking at the network again after a failed attempt. */
    public static final int RETRY_TICKS = 10;

    private static final String MAX_KEY = "machine-case.max-machines";
    private static final String ALLOWED_KEY = "machine-case.machines";
    private static final int DEFAULT_MAX = 4096;
    private static final List<String> DEFAULT_ALLOWED =
        List.of("SUPREME_ELECTRIC_CORE_I", "SUPREME_ELECTRIC_CORE_II", "SUPREME_ELECTRIC_CORE_III");

    private static final class State {
        /** ticks left of the current craft, only valid while {@link #working} */
        int remaining;
        /** ticks to wait before the next network access */
        int idle;
        boolean working;
        @Nullable ItemStack blueprint;
        @Nullable BlueprintInstance instance;
        int amount = 1;
        /** ticks the running craft takes, for the progress */
        int total = 1;
    }

    private final Map<Location, State> states = new ConcurrentHashMap<>();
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

    public MachineCase(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        @Nullable CraftType craftType) {
        super(itemGroup, item, recipeType, recipe, 0, false, craftType);
    }

    @Override
    protected int outputSlot() {
        return OVERFLOW_SLOT;
    }

    // ---- config ----

    public static int maxMachines() {
        return Math.max(1, Networks.getInstance().getConfig().getInt(MAX_KEY, DEFAULT_MAX));
    }

    public static @NotNull List<String> allowedMachines() {
        final List<String> list = Networks.getInstance().getConfig().getStringList(ALLOWED_KEY);
        return list.isEmpty() ? DEFAULT_ALLOWED : list;
    }

    // ---- menu ----

    @Override
    protected void initMenu(@NotNull BlockMenuPreset preset) {
        machineSlot.initPreset(preset);
        preset.addItem(PROGRESS_SLOT, progressIcon(null), (player, slot, item, action) -> false);
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(states.get(menu.getLocation())));
        protectOverflow(menu);
        machineSlot.install(menu);
    }

    private @NotNull ItemStack progressIcon(@Nullable State state) {
        if (state == null || !state.working) {
            return idleIcon("machine-case");
        }
        return progressBar("machine-case", state.total, state.remaining, state.amount);
    }

    static @NotNull ItemStack idleIcon(@NotNull String prefix) {
        return new CustomItemStack(Material.GRAY_STAINED_GLASS_PANE, Lang.getString("messages." + prefix + ".idle"));
    }

    /** a text bar of the progress of a craft, no timer */
    static @NotNull ItemStack progressBar(@NotNull String prefix, int total, int remaining, int amount) {
        final int done = Math.max(0, total - remaining);
        final int filled = Math.min(BAR_LENGTH, done * BAR_LENGTH / Math.max(1, total));
        final StringBuilder bar = new StringBuilder("&a");
        for (int i = 0; i < BAR_LENGTH; i++) {
            if (i == filled) {
                bar.append("&8");
            }
            bar.append('▌');
        }
        return new CustomItemStack(
            Material.LIME_STAINED_GLASS_PANE,
            bar.toString(),
            String.format(Lang.getString("messages." + prefix + ".progress-info"), amount));
    }

    /**
     * The overflow slot is an empty slot, not the background pane of the preset, so the pane cannot be taken;
     * items can be taken out of it, nothing can be put in.
     */
    static void protectOverflow(@NotNull BlockMenu menu) {
        final ItemStack overflow = menu.getItemInSlot(OVERFLOW_SLOT);
        if (overflow != null && ChestMenuUtils.getBackground().isSimilar(overflow)) {
            menu.replaceExistingItem(OVERFLOW_SLOT, null);
        }
        menu.addMenuClickHandler(OVERFLOW_SLOT, new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(@NotNull InventoryClickEvent event, @NotNull Player player, int slot,
                                   @Nullable ItemStack cursor, @NotNull ClickAction action) {
                final ItemStack held = menu.getItemInSlot(OVERFLOW_SLOT);
                return (cursor == null || cursor.getType().isAir())
                    && held != null && !held.getType().isAir() && !ChestMenuUtils.getBackground().isSimilar(held);
            }

            @Override
            public boolean onClick(@NotNull Player player, int slot, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    private void showProgress(@NotNull BlockMenu menu, @Nullable State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        }
    }

        /**
     * left click: put the machines of the cursor in / take one stack out; right click: put one in / take all out
     * (until the inventory is full); shift + right click: put in every machine of the inventory.
     */
                    @Override
    protected void onBreak(@NotNull BlockBreakEvent event) {
        final Location location = event.getBlock().getLocation();
        final ItemStack packed = CaseData.pack(
            getItem(), location, List.of("case_machine_count", "case_machine_id"), summary(location));
        if (packed != null && location.getWorld() != null) {
            // the contents stay in the item, like the quantum storage
            location.getWorld().dropItem(location.clone().add(0.5, 0.5, 0.5), packed);
            event.setDropItems(false);
        }
        super.onBreak(event);
        states.remove(location);
    }

    @Override
    protected void onPlace(@NotNull org.bukkit.event.block.BlockPlaceEvent event) {
        super.onPlace(event);
        CaseData.unpack(event.getItemInHand(), event.getBlock().getLocation());
    }

    private @NotNull List<String> summary(@NotNull Location location) {
        final String id = machineSlot.id(location);
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        return machine == null
            ? List.of()
            : List.of(String.format(
                Lang.getString("messages.machine-case.packed"), machine.getItemName(), machineSlot.count(location)));
    }

    /** whether a craft is running (paid for and not delivered), the machines must not be taken out then */
    public boolean isWorking(@NotNull Location location) {
        final State state = states.get(location);
        return state != null && state.working;
    }

    // ---- the machine inside: time and energy ----

    /** ticks one craft takes in the machine: its own time, the speed of machine-speed.yml and its processing speed */
        /** energy one craft costs in the machine: its energy per tick for every tick it runs */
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
                state.idle = RETRY_TICKS;
            }
            kind = TimedCrafterStats.Kind.FAIL;
        }
        TimedCrafterStats.record(kind, System.nanoTime() - begin);
    }

    private TimedCrafterStats.Kind tick(@NotNull BlockMenu blockMenu) {
        final State state = states.computeIfAbsent(blockMenu.getLocation().clone(), MachineCase::newState);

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
                state.idle = RETRY_TICKS;
                return TimedCrafterStats.Kind.FAIL;
            }
            state.working = false;
            showProgress(blockMenu, state);
            return TimedCrafterStats.Kind.FINISH;
        }

        if (!start(blockMenu, state)) {
            state.idle = RETRY_TICKS;
            return TimedCrafterStats.Kind.FAIL;
        }
        return TimedCrafterStats.Kind.START;
    }

    private boolean start(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final Location location = blockMenu.getLocation();
        final int machines = machineSlot.count(location);
        final String id = machineSlot.id(location);
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        if (machines <= 0 || machine == null) {
            // nothing inside: do not even look at the network
            return false;
        }

        final CraftContext context = prepare(blockMenu, false);
        if (context == null) {
            return false;
        }

        // the blueprint must make something this machine makes
        final ItemStack result = context.instance().getItemStack();
        final SlimefunItem resultItem = result == null ? null : SlimefunItem.getByItem(result);
        if (resultItem == null || !SupportedSupremeRecipes.outputsOf(id).contains(resultItem.getId())) {
            sendFeedback(location, FeedbackType.INVALID_BLUEPRINT);
            return false;
        }

        final int ticks = MachineTiming.ticksOf(machine);
        final long charge = MachineTiming.chargeOf(machine, ticks);
        final long byPower = charge <= 0 ? machines : context.root().getRootPower() / charge;
        final int amount = (int) Math.min(Math.min(machines, byPower), ingredientCrafts(context.root(), context.instance()));
        if (amount <= 0) {
            if (byPower <= 0) {
                sendFeedback(location, FeedbackType.NOT_ENOUGH_POWER);
            }
            return false;
        }

        final long total = charge * amount;
        if (!hasIngredients(blockMenu, context.instance(), context.root(), amount)) {
            return false;
        }

        state.blueprint = context.blueprint().clone();
        state.instance = context.instance();
        state.amount = amount;
        context.root().removeRootPower(total);
        state.remaining = ticks;
        state.total = ticks;
        state.working = true;
        showProgress(blockMenu, state);
        sendFeedback(location, FeedbackType.WORKING);
        return true;
    }

    private boolean finish(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final CraftContext context = prepare(blockMenu, false, state.blueprint, state.instance, state.amount);
        if (context == null) {
            return false;
        }
        return craft(blockMenu, context, state, chargeFor(blockMenu));
    }

    private long chargeFor(@NotNull BlockMenu blockMenu) {
        final String id = machineSlot.id(blockMenu.getLocation());
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        return machine == null ? 0 : MachineTiming.chargeOf(machine, MachineTiming.ticksOf(machine));
    }

    private static @NotNull Map<ItemStack, Integer> perCraft(@NotNull BlueprintInstance instance) {
        final Map<ItemStack, Integer> required = new HashMap<>();
        for (ItemStack requested : instance.getRecipeItems()) {
            if (requested != null) {
                required.merge(StackUtils.getAsQuantity(requested, 1), requested.getAmount(), Integer::sum);
            }
        }
        return required;
    }

    private int ingredientCrafts(@NotNull NetworkRoot root, @NotNull BlueprintInstance instance) {
        int crafts = Integer.MAX_VALUE;
        for (Map.Entry<ItemStack, Integer> entry : perCraft(instance).entrySet()) {
            crafts = Math.min(crafts, root.getAmount(entry.getKey()) / Math.max(1, entry.getValue()));
        }
        return crafts == Integer.MAX_VALUE ? 0 : crafts;
    }

    private boolean craft(@NotNull BlockMenu blockMenu, @NotNull CraftContext context, @NotNull State state, long chargePerCraft) {
        final int paid = state.amount;
        final NetworkRoot root = context.root();
        final Location location = blockMenu.getLocation();

        // the ingredients can have been used by something else while the craft ran
        final int crafts = Math.min(paid, ingredientCrafts(root, context.instance()));
        if (crafts <= 0) {
            return false;
        }

        final ItemStack[] recipe = context.instance().getRecipeItems();
        final ItemStack[] fetched = new ItemStack[recipe.length];
        for (int i = 0; i < recipe.length; i++) {
            final ItemStack requested = recipe[i];
            if (requested == null) {
                continue;
            }
            final int wanted = requested.getAmount() * crafts;
            fetched[i] = root.getItemStack(location, new ItemRequest(requested, wanted));
            if (fetched[i] == null || fetched[i].getAmount() < wanted) {
                returnItems(root, fetched, blockMenu);
                return false;
            }
        }

        // from here the craft is over, a retry must not deliver it twice
        state.working = false;

        // the energy of the crafts that could not be made is given back
        if (crafts < paid) {
            root.addRootPower((paid - crafts) * chargePerCraft);
        }

        final ItemStack result = context.instance().getItemStack();
        final int total = result.getAmount() * crafts;
        final int stack = result.getMaxStackSize();
        for (int left = total; left > 0; left -= stack) {
            final ItemStack part = result.clone();
            part.setAmount(Math.min(stack, left));
            root.addItemStack(location, part);
            if (part.getAmount() > 0) {
                // the network is full: keep what is left in the output slot, and on the ground if that is full too
                final ItemStack rest = BlockMenuUtil.pushItem(blockMenu, part, OUTPUT_SLOT);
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
        state.idle = Math.floorMod(location.hashCode(), RETRY_TICKS);
        return state;
    }
}
