package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.utils.Lang;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import com.ytdd9527.networksexpansion.core.machines.CasePanel.Status;
import io.github.sefiraat.networks.NetworkStorage;
import io.github.sefiraat.networks.Networks;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.NodeDefinition;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.libraries.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * The Network Machine Case: holds many copies of one machine (a counter, like a drawer) and runs them all as one
 * block.
 *
 * <ul>
 *   <li>The menu first shows one slot for the machine. Once machines are inside it shows the menu of the machine
 *   itself, with counters as inputs. Shift + left click on the status icon switches between that and the case.</li>
 *   <li>Inputs are filled by hand or registered to an item of the network (kept at machines x per craft, taken from
 *   and given back to the network).</li>
 *   <li>The results go straight to the network; what does not fit waits in the case and is sent again.</li>
 *   <li>The time and the energy of one product are those of the standalone machine, speed included.</li>
 *   <li>Machines with special logic need an {@link MachineAdapter}; only machines with an adapter are accepted.</li>
 * </ul>
 */
public class MachineCase extends AutoCrafter {

    /** Slimefun ticks (0.5 s) to wait before looking at the network again after a failed attempt. */
    public static final int RETRY_TICKS = 10;

    private static final int SIZE = 54;
    private static final int MACHINE_SLOT = 13;
    private static final int INPUT_COUNT = 3;

    private static final String PREFIX = "machine-case";
    private static final String MAX_KEY = "machine-case.max-machines";
    private static final int DEFAULT_MAX = 4096;
    private static final String VIEW_KEY = "case_view";
    private static final String OWNER_KEY = "case_input_owner";

    private static final List<MachineAdapter> ADAPTERS = List.of(new MagicFishingAdapter());

    private static final List<String> DATA_KEYS = buildKeys();

    private static List<String> buildKeys() {
        final List<String> keys = new ArrayList<>(List.of(
            "case_machine_count", "case_machine_id", VIEW_KEY, OWNER_KEY, CasePanel.PAUSED_KEY,
            CasePanel.STAT_ITEMS_KEY, CasePanel.STAT_ENERGY_KEY, CasePending.KEY));
        keys.addAll(CaseInput.dataKeys(INPUT_COUNT));
        return keys;
    }

    private static final class State {
        /** ticks left of the current craft, only valid while {@link #working} */
        int remaining;
        /** ticks to wait before the next network access */
        int idle;
        /** failed attempts in a row */
        int fails;
        boolean working;
        /** machines that work in the running craft */
        int crafts = 1;
        Status status = Status.IDLE;
        long a;
        long b;
    }

    private final Map<Location, State> states = new ConcurrentHashMap<>();
    private final CaseInput[] inputs = new CaseInput[INPUT_COUNT];
    private final CounterSlot machineSlot = new CounterSlot(
        MACHINE_SLOT,
        "case_machine",
        PREFIX,
        stack -> {
            if (stack == null || stack.getType().isAir()) {
                return null;
            }
            final SlimefunItem item = SlimefunItem.getByItem(stack);
            return item != null && adapterOf(item) != null ? item.getId() : null;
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
        ItemStack @NotNull [] recipe) {
        super(itemGroup, item, recipeType, recipe, 0, false, null);
        for (int i = 0; i < INPUT_COUNT; i++) {
            inputs[i] = new CaseInput(i, MachineCase::maxMachines, this::isWorking);
        }
    }

    /** there is no slot for what the network cannot take, it waits in the block data instead */
    @Override
    protected int outputSlot() {
        return -1;
    }

    @Override
    protected boolean usesBlueprintSlot() {
        return false;
    }

    // ---- config and lookups ----

    public static int maxMachines() {
        return Math.max(1, Networks.getInstance().getConfig().getInt(MAX_KEY, DEFAULT_MAX));
    }

    private static @Nullable MachineAdapter adapterOf(@Nullable SlimefunItem machine) {
        if (machine == null) {
            return null;
        }
        for (MachineAdapter adapter : ADAPTERS) {
            if (adapter.supports(machine)) {
                return adapter;
            }
        }
        return null;
    }

    private @Nullable SlimefunItem machineOf(@NotNull Location location) {
        final String id = machineSlot.id(location);
        return id == null || machineSlot.count(location) <= 0 ? null : SlimefunItem.getById(id);
    }

    private static @Nullable NetworkRoot rootOf(@NotNull Location location) {
        final NodeDefinition definition = NetworkStorage.getNode(location);
        return definition == null || definition.getNode() == null ? null : definition.getNode().getRoot();
    }

    private boolean inputsHeld(@NotNull Location location) {
        for (CaseInput input : inputs) {
            if (!input.isEmpty(location)) {
                return true;
            }
        }
        return false;
    }

    /** whether the player switched to the case (the menu shows the machine otherwise, if there is one) */
    private static boolean caseFlag(@NotNull Location location) {
        return "case".equals(StorageCacheUtils.getData(location, VIEW_KEY));
    }

    // ---- menu ----

    @Override
    protected void initMenu(@NotNull BlockMenuPreset preset) {
        // the menu is six rows: its size is that of the highest slot drawn
        for (int i = 0; i < SIZE; i++) {
            preset.addItem(i, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
        }
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        render(menu);
    }

    /** draws the whole menu: the machine slot, or the menu of the machine inside */
    private void render(@NotNull BlockMenu menu) {
        final Location location = menu.getLocation();
        final SlimefunItem machine = machineOf(location);
        final MachineAdapter adapter = adapterOf(machine);
        final boolean showCase = machine == null || adapter == null || caseFlag(location);

        for (int i = 0; i < SIZE; i++) {
            menu.replaceExistingItem(i, ChestMenuUtils.getBackground());
            menu.addMenuClickHandler(i, ChestMenuUtils.getEmptyClickHandler());
        }
        if (showCase) {
            renderCase(menu);
        } else {
            renderMachine(menu, machine, adapter);
        }
    }

    private void renderCase(@NotNull BlockMenu menu) {
        final Location location = menu.getLocation();
        installStatus(menu, CasePanel.STATUS_SLOT);
        installMachineSlot(menu);
        menu.replaceExistingItem(CasePanel.PAUSE_SLOT, CasePanel.pauseIcon(PREFIX, CasePanel.isPaused(location)));
        menu.addMenuClickHandler(CasePanel.PAUSE_SLOT, (player, slot, item, action) -> {
            final boolean paused = CasePanel.togglePause(location);
            menu.replaceExistingItem(CasePanel.PAUSE_SLOT, CasePanel.pauseIcon(PREFIX, paused));
            return false;
        });
        showDelivery(menu);
    }

    private void renderMachine(@NotNull BlockMenu menu, @NotNull SlimefunItem machine, @NotNull MachineAdapter adapter) {
        final Location location = menu.getLocation();

        // the decorations of the machine itself
        final BlockMenuPreset preset = BlockMenuPreset.getPreset(machine.getId());
        if (preset != null) {
            for (int i = 0; i < Math.min(SIZE, preset.getSize()); i++) {
                final ItemStack decoration = preset.getItemInSlot(i);
                if (decoration != null) {
                    menu.replaceExistingItem(i, decoration);
                }
            }
        }

        final ItemStack output = new CustomItemStack(
            Material.CYAN_STAINED_GLASS_PANE, text("output-title"), text("output-hint"));
        for (int slot : adapter.outputSlots(machine)) {
            menu.replaceExistingItem(slot, output);
            menu.addMenuClickHandler(slot, ChestMenuUtils.getEmptyClickHandler());
        }

        final List<MachineAdapter.Input> specs = adapter.inputs(machine);
        for (int i = 0; i < specs.size() && i < INPUT_COUNT; i++) {
            final MachineAdapter.Input spec = specs.get(i);
            inputs[i].install(menu, spec.slot(), spec.accepts(), spec.perCraft(),
                () -> rootOf(location), () -> machineSlot.count(location));
        }

        installStatus(menu, adapter.statusSlot(machine));
    }

    private static @NotNull String text(@NotNull String key) {
        return Lang.getString("messages." + PREFIX + "." + key);
    }

    /** the status icon, a shift + left click on it switches between the machine and the case */
    private void installStatus(@NotNull BlockMenu menu, int slot) {
        showStatus(menu);
        menu.addMenuClickHandler(slot, (player, s, item, action) -> {
            final Location location = menu.getLocation();
            if (action.isShiftClicked() && !action.isRightClicked() && machineOf(location) != null) {
                StorageCacheUtils.setData(
                    location, VIEW_KEY, "case".equals(StorageCacheUtils.getData(location, VIEW_KEY)) ? "" : "case");
                render(menu);
            }
            return false;
        });
    }

    private void installMachineSlot(@NotNull BlockMenu menu) {
        machineSlot.refresh(menu);
        menu.addMenuClickHandler(MACHINE_SLOT, new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(@NotNull InventoryClickEvent event, @NotNull Player player, int slot,
                                   @Nullable ItemStack cursor, @NotNull ClickAction action) {
                clickMachine(player, menu, action);
                return false;
            }

            @Override
            public boolean onClick(@NotNull Player player, int slot, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    private void clickMachine(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ClickAction action) {
        final Location location = menu.getLocation();
        final int before = machineSlot.count(location);
        final ItemStack cursor = player.getItemOnCursor();
        if (before == 0 && cursor != null && !cursor.getType().isAir() && inputsHeld(location)) {
            // the inputs of the machine that was inside must not end up in another kind
            final SlimefunItem item = SlimefunItem.getByItem(cursor);
            final String owner = CaseData.get(location, OWNER_KEY);
            if (item != null && !owner.isEmpty() && !owner.equals(item.getId())) {
                player.sendMessage(text("release-first"));
                return;
            }
        }
        machineSlot.click(player, menu, action);
        final int after = machineSlot.count(location);
        if (after > 0) {
            StorageCacheUtils.setData(location, OWNER_KEY, machineSlot.id(location));
        }
        if (before == 0 && after > 0) {
            // the menu turns into the menu of the machine
            StorageCacheUtils.setData(location, VIEW_KEY, "");
        }
        render(menu);
    }

    private @NotNull ItemStack statusIcon(@NotNull Location location, @Nullable State state) {
        final ItemStack icon = state == null
            ? CasePanel.statusIcon(PREFIX, Status.IDLE, 0, 0, location)
            : CasePanel.statusIcon(PREFIX, state.status, state.a, state.b, location);
        final ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            final List<String> lore = meta.hasLore() && meta.getLore() != null
                ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add("");
            lore.add(text("hint-toggle"));
            meta.setLore(lore);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private void showStatus(@NotNull BlockMenu menu) {
        if (!menu.hasViewer()) {
            return;
        }
        final Location location = menu.getLocation();
        final SlimefunItem machine = machineOf(location);
        final MachineAdapter adapter = adapterOf(machine);
        final boolean showCase = machine == null || adapter == null || caseFlag(location);
        final int slot = showCase ? CasePanel.STATUS_SLOT : adapter.statusSlot(machine);
        menu.replaceExistingItem(slot, statusIcon(location, states.get(location)));
    }

    private void setStatus(@NotNull BlockMenu menu, @NotNull State state, @NotNull Status status, long a, long b) {
        if (state.status == status && state.a == a && state.b == b) {
            return;
        }
        state.status = status;
        state.a = a;
        state.b = b;
        showStatus(menu);
    }

    /** the results that wait for room in the network */
    private void showDelivery(@NotNull BlockMenu menu) {
        if (!menu.hasViewer()) {
            return;
        }
        final Location location = menu.getLocation();
        final SlimefunItem machine = machineOf(location);
        if (machine != null && adapterOf(machine) != null && !caseFlag(location)) {
            // the slot belongs to the menu of the machine
            return;
        }
        final List<CasePending.Entry> entries = CasePending.read(location);
        if (entries.isEmpty()) {
            menu.replaceExistingItem(CasePanel.DELIVERY_SLOT, ChestMenuUtils.getBackground());
            return;
        }
        final List<String> lore = new ArrayList<>();
        for (CasePending.Entry entry : entries) {
            final ItemMeta meta = entry.item().getItemMeta();
            final String name = meta != null && meta.hasDisplayName() ? meta.getDisplayName() : entry.item().getType().name();
            lore.add(String.format(text("delivery-line"), name, entry.count()));
        }
        menu.replaceExistingItem(
            CasePanel.DELIVERY_SLOT,
            new CustomItemStack(Material.ORANGE_STAINED_GLASS_PANE, text("delivery-title"), lore.toArray(new String[0])));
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
        final SlimefunItem machine = machineOf(location);
        return machine == null
            ? List.of()
            : List.of(String.format(text("packed"), machine.getItemName(), machineSlot.count(location)));
    }

    /** whether a craft is running (paid for and not delivered), the machines and inputs must not be taken out then */
    public boolean isWorking(@NotNull Location location) {
        final State state = states.get(location);
        return state != null && state.working;
    }

    // ---- crafting ----

    @Override
    protected void craftPreFlight(@NotNull BlockMenu blockMenu) {
        try {
            tick(blockMenu);
        } catch (RuntimeException e) {
            // an error here would make Slimefun disable the block after a few ticks
            Networks.getInstance().getLogger().log(Level.WARNING,
                "Error in the machine case at " + blockMenu.getLocation(), e);
            final State state = states.get(blockMenu.getLocation());
            if (state != null) {
                state.idle = RETRY_TICKS;
            }
        }
    }

    private void tick(@NotNull BlockMenu menu) {
        final Location location = menu.getLocation();
        final State state = states.computeIfAbsent(location.clone(), MachineCase::newState);

        if (state.idle > 0) {
            state.idle--;
            return;
        }

        if (state.working) {
            if (state.remaining > 0) {
                state.remaining--;
            }
            if (state.remaining > 0) {
                return;
            }
            if (!finish(menu, state)) {
                state.idle = CasePanel.backoff(++state.fails, menu.hasViewer());
                return;
            }
            state.working = false;
            state.fails = 0;
            setStatus(menu, state, Status.IDLE, 0, 0);
            refreshLive(menu);
            return;
        }

        // results the network had no room for go first
        if (CasePending.total(location) > 0) {
            final NetworkRoot root = connect(menu);
            if (root == null) {
                setStatus(menu, state, Status.NO_NETWORK, 0, 0);
            } else {
                CasePending.deliver(location, root);
                final int left = CasePending.total(location);
                if (left > 0) {
                    setStatus(menu, state, Status.WAITING, left, 0);
                }
                showDelivery(menu);
            }
            if (CasePending.total(location) > 0) {
                state.idle = CasePanel.backoff(++state.fails, menu.hasViewer());
                return;
            }
        }

        if (CasePanel.isPaused(location)) {
            setStatus(menu, state, Status.PAUSED, 0, 0);
            state.idle = RETRY_TICKS;
            return;
        }

        if (!start(menu, state)) {
            state.idle = CasePanel.backoff(++state.fails, menu.hasViewer());
            return;
        }
        state.fails = 0;
        refreshLive(menu);
    }

    /** redraws the counters and the status for a player who looks at the menu */
    private void refreshLive(@NotNull BlockMenu menu) {
        if (menu.hasViewer()) {
            render(menu);
        }
    }

    private @NotNull List<MachineAdapter.Held> heldOf(@NotNull Location location, int count) {
        final List<MachineAdapter.Held> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(inputs[i].held(location));
        }
        return list;
    }

    private boolean start(@NotNull BlockMenu menu, @NotNull State state) {
        final Location location = menu.getLocation();
        final int machines = machineSlot.count(location);
        final SlimefunItem machine = machineOf(location);
        final MachineAdapter adapter = adapterOf(machine);
        if (machines <= 0 || machine == null || adapter == null) {
            // nothing inside: do not even look at the network
            setStatus(menu, state, Status.NO_MACHINES, 0, 0);
            return false;
        }

        final NetworkRoot root = connect(menu);
        if (root == null) {
            setStatus(menu, state, Status.NO_NETWORK, 0, 0);
            return false;
        }

        // registered inputs are kept at machines x per craft
        final List<MachineAdapter.Input> specs = adapter.inputs(machine);
        for (int i = 0; i < specs.size() && i < INPUT_COUNT; i++) {
            inputs[i].sync(location, root, machines, specs.get(i).perCraft());
        }

        final MachineAdapter.Batch plan = adapter.plan(machine, heldOf(location, specs.size()), machines);
        if (plan.crafts() <= 0) {
            setStatus(menu, state, plan.problem() == Status.IDLE ? Status.NO_INPUT : plan.problem(), 0, 0);
            return false;
        }

        final long charge = plan.chargePerCraft();
        final long power = root.getRootPower();
        final long byPower = charge <= 0 ? plan.crafts() : power / charge;
        final int amount = (int) Math.min(plan.crafts(), byPower);
        if (amount <= 0) {
            sendFeedback(location, FeedbackType.NOT_ENOUGH_POWER);
            setStatus(menu, state, Status.NO_POWER, charge, power);
            return false;
        }

        root.removeRootPower(charge * amount);
        state.crafts = amount;
        state.remaining = plan.ticks();
        state.working = true;
        setStatus(menu, state, Status.WORKING, amount, 0);
        sendFeedback(location, FeedbackType.WORKING);
        return true;
    }

    private boolean finish(@NotNull BlockMenu menu, @NotNull State state) {
        final Location location = menu.getLocation();
        final SlimefunItem machine = machineOf(location);
        final MachineAdapter adapter = adapterOf(machine);
        if (machine == null || adapter == null) {
            return true;
        }
        final NetworkRoot root = connect(menu);
        if (root == null) {
            return false;
        }

        final List<MachineAdapter.Input> specs = adapter.inputs(machine);
        final MachineAdapter.Batch plan =
            adapter.plan(machine, heldOf(location, specs.size()), machineSlot.count(location));
        final int crafts = Math.min(state.crafts, plan.crafts());
        final long charge = plan.chargePerCraft();

        // the energy of the crafts that could not be made is given back
        if (crafts < state.crafts) {
            root.addRootPower((state.crafts - crafts) * charge);
        }
        if (crafts > 0) {
            for (int i = 0; i < specs.size() && i < INPUT_COUNT; i++) {
                final int use = plan.consumePerCraft()[i] * crafts;
                if (use > 0) {
                    final int left = Math.max(0, inputs[i].count(location) - use);
                    inputs[i].set(location, left > 0 ? inputs[i].id(location) : null, left);
                }
            }
            long items = 0;
            for (ItemStack output : plan.outputs()) {
                final int total = output.getAmount() * crafts;
                // what the network cannot take waits in the case and is sent again
                CasePending.add(location, output, total);
                items += total;
            }
            CasePanel.addStats(location, items, crafts * charge);
        }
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
