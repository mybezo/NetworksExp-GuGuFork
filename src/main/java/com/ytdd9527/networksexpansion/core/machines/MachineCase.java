package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.CraftType;
import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.api.helpers.SupportedSupremeRecipes;
import com.balugaq.netex.utils.Lang;
import com.ytdd9527.networksexpansion.core.machines.CasePanel.Status;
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
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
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
 *   <li>The machines cannot be taken out while a craft runs. When the case is broken everything stays in the
 *   dropped item.</li>
 *   <li>What the network has no room for waits in the case and is sent again, the panel on top shows what the
 *   case does and what it made so far, and a button pauses it.</li>
 * </ul>
 */
public class MachineCase extends AutoCrafter {

    /** left: the blueprint ({@link #BLUEPRINT_SLOT}), middle: the progress, right: the machines */
    public static final int PROGRESS_SLOT = 13;
    public static final int MACHINE_SLOT = 16;
    private static final int BAR_LENGTH = 20;
    /** Slimefun ticks (0.5 s) to wait before looking at the network again after a failed attempt. */
    public static final int RETRY_TICKS = 10;

    private static final String PREFIX = "machine-case";
    private static final String MAX_KEY = "machine-case.max-machines";
    private static final String ALLOWED_KEY = "machine-case.machines";
    private static final int DEFAULT_MAX = 4096;
    private static final List<String> DEFAULT_ALLOWED =
        List.of("SUPREME_ELECTRIC_CORE_I", "SUPREME_ELECTRIC_CORE_II", "SUPREME_ELECTRIC_CORE_III");
    private static final List<String> DATA_KEYS = List.of(
        "case_machine_count", "case_machine_id", CasePanel.PAUSED_KEY, CasePanel.STAT_ITEMS_KEY,
        CasePanel.STAT_ENERGY_KEY, CasePending.KEY);

    private static final class State {
        /** ticks left of the current craft, only valid while {@link #working} */
        int remaining;
        /** ticks to wait before the next network access */
        int idle;
        /** failed attempts in a row */
        int fails;
        boolean working;
        @Nullable ItemStack blueprint;
        @Nullable BlueprintInstance instance;
        int amount = 1;
        /** ticks the running craft takes, for the progress */
        int total = 1;
        Status status = Status.IDLE;
        long a;
        long b;
        /** the last thing the crafter complained about, to tell what is missing */
        @Nullable FeedbackType feedback;
    }

    private final Map<Location, State> states = new ConcurrentHashMap<>();
    private final CounterSlot machineSlot = new CounterSlot(
        MACHINE_SLOT,
        "case_machine",
        PREFIX,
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

    /** there is no slot for what the network cannot take, it waits in the block data instead */
    @Override
    protected int outputSlot() {
        return -1;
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
        preset.addItem(CasePanel.STATUS_SLOT, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
        preset.addItem(CasePanel.PAUSE_SLOT, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
        preset.addItem(CasePanel.DELIVERY_SLOT, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        final Location location = menu.getLocation();
        final State state = states.get(location);
        menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        menu.replaceExistingItem(CasePanel.STATUS_SLOT, statusIcon(location, state));
        menu.replaceExistingItem(CasePanel.PAUSE_SLOT, CasePanel.pauseIcon(PREFIX, CasePanel.isPaused(location)));
        menu.addMenuClickHandler(CasePanel.PAUSE_SLOT, (player, slot, item, action) -> {
            final boolean paused = CasePanel.togglePause(location);
            menu.replaceExistingItem(CasePanel.PAUSE_SLOT, CasePanel.pauseIcon(PREFIX, paused));
            return false;
        });
        showDelivery(menu);
        machineSlot.install(menu);
    }

    private @NotNull ItemStack progressIcon(@Nullable State state) {
        if (state == null || !state.working) {
            return idleIcon(PREFIX);
        }
        return progressBar(PREFIX, state.total, state.remaining, state.amount);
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

    private @NotNull ItemStack statusIcon(@NotNull Location location, @Nullable State state) {
        return state == null
            ? CasePanel.statusIcon(PREFIX, Status.IDLE, 0, 0, location)
            : CasePanel.statusIcon(PREFIX, state.status, state.a, state.b, location);
    }

    private void showProgress(@NotNull BlockMenu menu, @Nullable State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        }
    }

    private void showStatus(@NotNull BlockMenu menu, @NotNull State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(CasePanel.STATUS_SLOT, statusIcon(menu.getLocation(), state));
        }
    }

    private void setStatus(@NotNull BlockMenu menu, @NotNull State state, @NotNull Status status, long a, long b) {
        if (state.status == status && state.a == a && state.b == b) {
            return;
        }
        state.status = status;
        state.a = a;
        state.b = b;
        showStatus(menu, state);
    }

    /** the results that wait for room in the network */
    private void showDelivery(@NotNull BlockMenu menu) {
        if (!menu.hasViewer()) {
            return;
        }
        final List<CasePending.Entry> entries = CasePending.read(menu.getLocation());
        if (entries.isEmpty()) {
            menu.replaceExistingItem(CasePanel.DELIVERY_SLOT, ChestMenuUtils.getBackground());
            return;
        }
        final List<String> lore = new ArrayList<>();
        for (CasePending.Entry entry : entries) {
            final ItemMeta meta = entry.item().getItemMeta();
            final String name = meta != null && meta.hasDisplayName() ? meta.getDisplayName() : entry.item().getType().name();
            lore.add(String.format(Lang.getString("messages." + PREFIX + ".delivery-line"), name, entry.count()));
        }
        menu.replaceExistingItem(
            CasePanel.DELIVERY_SLOT,
            new CustomItemStack(
                Material.ORANGE_STAINED_GLASS_PANE,
                Lang.getString("messages." + PREFIX + ".delivery-title"),
                lore.toArray(new String[0])));
    }

    // ---- break and place ----

    @Override
    protected void onBreak(@NotNull BlockBreakEvent event) {
        final Location location = event.getBlock().getLocation();
        final ItemStack packed = CaseData.pack(getItem(), location, DATA_KEYS, summary(location));
        if (packed != null && location.getWorld() != null) {
            // the contents stay in the item, like the quantum storage
            location.getWorld().dropItem(location.clone().add(0.5, 0.5, 0.5), packed);
            event.setDropItems(false);
        }
        super.onBreak(event);
        states.remove(location);
    }

    @Override
    protected void onPlace(@NotNull BlockPlaceEvent event) {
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

    // ---- crafting ----

    /** remembers what the crafter complains about, the panel tells it */
    @Override
    public void sendFeedback(Location location, FeedbackType type) {
        final State state = location == null ? null : states.get(location);
        if (state != null) {
            state.feedback = type;
        }
        super.sendFeedback(location, type);
    }

    private static @NotNull Status statusOf(@Nullable FeedbackType type) {
        if (type == null) {
            return Status.IDLE;
        }
        return switch (type) {
            case NO_NETWORK_FOUND -> Status.NO_NETWORK;
            case NO_BLUEPRINT_FOUND -> Status.NO_BLUEPRINT;
            case INVALID_BLUEPRINT, BROKEN_BLUEPRINT, NO_BLUEPRINT_INSTANCE_FOUND -> Status.INVALID_BLUEPRINT;
            case NOT_ENOUGH_POWER -> Status.NO_POWER;
            case NOT_ENOUGH_ITEMS_IN_NETWORK -> Status.NO_INGREDIENTS;
            default -> Status.IDLE;
        };
    }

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
        final Location location = blockMenu.getLocation();
        final State state = states.computeIfAbsent(location.clone(), MachineCase::newState);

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
                state.idle = CasePanel.backoff(++state.fails, blockMenu.hasViewer());
                return TimedCrafterStats.Kind.FAIL;
            }
            state.working = false;
            state.fails = 0;
            showProgress(blockMenu, state);
            showStatus(blockMenu, state);
            return TimedCrafterStats.Kind.FINISH;
        }

        // results the network had no room for go first
        if (CasePending.total(location) > 0) {
            final NetworkRoot root = connect(blockMenu);
            if (root == null) {
                setStatus(blockMenu, state, Status.NO_NETWORK, 0, 0);
            } else {
                CasePending.deliver(location, root);
                showDelivery(blockMenu);
                final int left = CasePending.total(location);
                if (left > 0) {
                    setStatus(blockMenu, state, Status.WAITING, left, 0);
                }
            }
            if (CasePending.total(location) > 0) {
                state.idle = CasePanel.backoff(++state.fails, blockMenu.hasViewer());
                return TimedCrafterStats.Kind.FAIL;
            }
        }

        if (CasePanel.isPaused(location)) {
            setStatus(blockMenu, state, Status.PAUSED, 0, 0);
            state.idle = RETRY_TICKS;
            return TimedCrafterStats.Kind.IDLE;
        }

        state.feedback = null;
        if (!start(blockMenu, state)) {
            state.idle = CasePanel.backoff(++state.fails, blockMenu.hasViewer());
            return TimedCrafterStats.Kind.FAIL;
        }
        state.fails = 0;
        return TimedCrafterStats.Kind.START;
    }

    private boolean start(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final Location location = blockMenu.getLocation();
        final int machines = machineSlot.count(location);
        final String id = machineSlot.id(location);
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        if (machines <= 0 || machine == null) {
            // nothing inside: do not even look at the network
            setStatus(blockMenu, state, Status.NO_MACHINES, 0, 0);
            return false;
        }

        final CraftContext context = prepare(blockMenu, false);
        if (context == null) {
            final Status why = statusOf(state.feedback);
            setStatus(blockMenu, state, why == Status.IDLE ? Status.NO_NETWORK : why, 0, 0);
            return false;
        }

        // the blueprint must make something this machine makes
        final ItemStack result = context.instance().getItemStack();
        final SlimefunItem resultItem = result == null ? null : SlimefunItem.getByItem(result);
        if (resultItem == null || !SupportedSupremeRecipes.outputsOf(id).contains(resultItem.getId())) {
            sendFeedback(location, FeedbackType.INVALID_BLUEPRINT);
            setStatus(blockMenu, state, Status.INVALID_BLUEPRINT, 0, 0);
            return false;
        }

        final int ticks = MachineTiming.ticksOf(machine);
        final long charge = MachineTiming.chargeOf(machine, ticks);
        final long power = context.root().getRootPower();
        final long byPower = charge <= 0 ? machines : power / charge;
        final int amount = (int) Math.min(Math.min(machines, byPower), ingredientCrafts(context.root(), context.instance()));
        if (amount <= 0) {
            if (byPower <= 0) {
                sendFeedback(location, FeedbackType.NOT_ENOUGH_POWER);
                setStatus(blockMenu, state, Status.NO_POWER, charge, power);
            } else {
                setStatus(blockMenu, state, Status.NO_INGREDIENTS, 0, 0);
            }
            return false;
        }

        final long total = charge * amount;
        if (!hasIngredients(blockMenu, context.instance(), context.root(), amount)) {
            setStatus(blockMenu, state, Status.NO_INGREDIENTS, 0, 0);
            return false;
        }

        state.blueprint = context.blueprint().clone();
        state.instance = context.instance();
        state.amount = amount;
        context.root().removeRootPower(total);
        state.remaining = ticks;
        state.total = ticks;
        state.working = true;
        setStatus(blockMenu, state, Status.WORKING, amount, 0);
        showProgress(blockMenu, state);
        sendFeedback(location, FeedbackType.WORKING);
        return true;
    }

    private boolean finish(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final CraftContext context = prepare(blockMenu, false, state.blueprint, state.instance, state.amount);
        if (context == null) {
            return false;
        }
        final boolean done = craft(blockMenu, context, state, chargeFor(blockMenu));
        if (done) {
            setStatus(blockMenu, state, Status.IDLE, 0, 0);
            showDelivery(blockMenu);
        }
        return done;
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
        // what the network cannot take waits in the case and is sent again
        CasePending.add(location, result, total);
        CasePanel.addStats(location, total, crafts * chargePerCraft);
        CasePending.deliver(location, root);
        return true;
    }

    /** spreads the first look at the network of cases that are placed together over several ticks */
    private static State newState(@NotNull Location location) {
        final State state = new State();
        state.idle = Math.floorMod(location.hashCode(), RETRY_TICKS);
        return state;
    }
}
