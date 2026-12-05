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

    private static final String COUNT_KEY = "case_machines";
    private static final String ID_KEY = "case_machine_id";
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

    // ---- stored data ----

    public static int machines(@NotNull Location location) {
        final String stored = StorageCacheUtils.getData(location, COUNT_KEY);
        if (stored == null || stored.isEmpty()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(stored));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static @Nullable String machineId(@NotNull Location location) {
        final String id = StorageCacheUtils.getData(location, ID_KEY);
        return id == null || id.isEmpty() ? null : id;
    }

    private static void store(@NotNull Location location, @Nullable String id, int amount) {
        final int count = Math.max(0, amount);
        StorageCacheUtils.setData(location, COUNT_KEY, Integer.toString(count));
        StorageCacheUtils.setData(location, ID_KEY, count == 0 || id == null ? "" : id);
    }

    // ---- menu ----

    @Override
    protected void initMenu(@NotNull BlockMenuPreset preset) {
        preset.addItem(MACHINE_SLOT, icon(null, 0), (player, slot, item, action) -> false);
        preset.addItem(PROGRESS_SLOT, progressIcon(null), (player, slot, item, action) -> false);
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        refresh(menu);
        menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(states.get(menu.getLocation())));
        // the overflow slot is an empty slot, not the background pane of the preset, so the pane cannot be taken;
        // items can be taken out of it, nothing can be put in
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
        menu.addMenuClickHandler(MACHINE_SLOT, new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(
                @NotNull InventoryClickEvent event,
                @NotNull Player player,
                int slot,
                @Nullable ItemStack cursor,
                @NotNull ClickAction action) {
                click(player, menu, action);
                return false;
            }

            @Override
            public boolean onClick(@NotNull Player player, int slot, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    private void refresh(@NotNull BlockMenu menu) {
        menu.replaceExistingItem(MACHINE_SLOT, icon(machineId(menu.getLocation()), machines(menu.getLocation())));
    }

    /** a barrier while empty, the machine itself with the counter in its lore once filled */
    private @NotNull ItemStack icon(@Nullable String id, int count) {
        final int max = maxMachines();
        final SlimefunItem machine = id == null || count <= 0 ? null : SlimefunItem.getById(id);
        if (machine == null) {
            return new CustomItemStack(
                Material.BARRIER,
                Lang.getString("messages.machine-case.empty"),
                Lang.getString("messages.machine-case.hint-add"));
        }
        final ItemStack icon = machine.getItem().clone();
        icon.setAmount(1);
        final ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            final List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add("");
            lore.add(String.format(Lang.getString("messages.machine-case.title"), count, max));
            lore.add(Lang.getString("messages.machine-case.hint-add"));
            lore.add(Lang.getString("messages.machine-case.hint-take"));
            lore.add(Lang.getString("messages.machine-case.hint-all"));
            lore.add(String.format(Lang.getString("messages.machine-case.hint-batch"), count));
            meta.setLore(lore);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private @NotNull ItemStack progressIcon(@Nullable State state) {
        if (state == null || !state.working) {
            return new CustomItemStack(Material.GRAY_STAINED_GLASS_PANE, Lang.getString("messages.machine-case.idle"));
        }
        final int done = Math.max(0, state.total - state.remaining);
        final int percent = Math.min(100, done * 100 / Math.max(1, state.total));
        final int filled = percent * BAR_LENGTH / 100;
        final StringBuilder bar = new StringBuilder("&a");
        for (int i = 0; i < BAR_LENGTH; i++) {
            if (i == filled) {
                bar.append("&8");
            }
            bar.append('▌');
        }
        return new CustomItemStack(
            Material.LIME_STAINED_GLASS_PANE,
            bar + " &f" + percent + "%",
            String.format(Lang.getString("messages.machine-case.progress-info"), state.amount));
    }

    private void showProgress(@NotNull BlockMenu menu, @Nullable State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        }
    }

    private static @Nullable String allowedIdOf(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        final SlimefunItem item = SlimefunItem.getByItem(stack);
        return item != null && allowedMachines().contains(item.getId()) ? item.getId() : null;
    }

    /**
     * left click: put the machines of the cursor in / take one stack out; right click: put one in / take all out
     * (until the inventory is full); shift + right click: put in every machine of the inventory.
     */
    private void click(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ClickAction action) {
        final ItemStack cursor = player.getItemOnCursor();
        final boolean hasCursor = cursor != null && !cursor.getType().isAir();
        if (action.isRightClicked() && action.isShiftClicked()) {
            depositInventory(player, menu);
        } else if (hasCursor) {
            deposit(player, menu, cursor, action.isRightClicked());
        } else {
            withdraw(player, menu, action.isRightClicked());
        }
        refresh(menu);
    }

    private void depositInventory(@NotNull Player player, @NotNull BlockMenu menu) {
        final Location location = menu.getLocation();
        String id = machines(location) > 0 ? machineId(location) : null;
        int count = machines(location);
        final int max = maxMachines();
        boolean found = false;
        final ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length && count < max; i++) {
            final String stackId = allowedIdOf(contents[i]);
            if (stackId == null || (id != null && !id.equals(stackId))) {
                continue;
            }
            id = stackId;
            found = true;
            final int amount = Math.min(contents[i].getAmount(), max - count);
            count += amount;
            if (amount >= contents[i].getAmount()) {
                player.getInventory().setItem(i, null);
            } else {
                contents[i].setAmount(contents[i].getAmount() - amount);
                player.getInventory().setItem(i, contents[i]);
            }
        }
        if (found) {
            store(location, id, count);
            if (count >= max) {
                player.sendMessage(String.format(Lang.getString("messages.machine-case.full"), max));
            }
        } else {
            player.sendMessage(Lang.getString("messages.machine-case.invalid"));
        }
    }

    private void deposit(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ItemStack cursor, boolean one) {
        final String id = allowedIdOf(cursor);
        if (id == null) {
            player.sendMessage(Lang.getString("messages.machine-case.invalid"));
            return;
        }

        final Location location = menu.getLocation();
        final int count = machines(location);
        final String held = machineId(location);
        if (count > 0 && held != null && !held.equals(id)) {
            player.sendMessage(Lang.getString("messages.machine-case.other"));
            return;
        }
        final int space = maxMachines() - count;
        if (space <= 0) {
            player.sendMessage(String.format(Lang.getString("messages.machine-case.full"), maxMachines()));
            return;
        }

        final int amount = Math.min(one ? 1 : cursor.getAmount(), Math.min(space, cursor.getAmount()));
        store(location, id, count + amount);
        final int left = cursor.getAmount() - amount;
        if (left <= 0) {
            player.setItemOnCursor(null);
        } else {
            cursor.setAmount(left);
            player.setItemOnCursor(cursor);
        }
    }

    private void withdraw(@NotNull Player player, @NotNull BlockMenu menu, boolean all) {
        final Location location = menu.getLocation();
        if (isWorking(location)) {
            player.sendMessage(Lang.getString("messages.machine-case.locked"));
            return;
        }

        final String id = machineId(location);
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        int count = machines(location);
        if (machine == null || count <= 0) {
            return;
        }

        final int stack = machine.getItem().getMaxStackSize();
        do {
            final int amount = Math.min(stack, count);
            final ItemStack give = machine.getItem().clone();
            give.setAmount(amount);
            final Map<Integer, ItemStack> leftover = player.getInventory().addItem(give);
            final int notGiven = leftover.values().stream().mapToInt(ItemStack::getAmount).sum();
            count -= amount - notGiven;
            store(location, id, count);
            if (notGiven > 0) {
                player.sendMessage(Lang.getString("messages.machine-case.inventory-full"));
                return;
            }
        } while (all && count > 0);
    }

    @Override
    protected void onBreak(@NotNull BlockBreakEvent event) {
        final Location location = event.getBlock().getLocation();
        int count = machines(location);
        final String id = machineId(location);
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        if (machine != null && location.getWorld() != null) {
            final int stack = machine.getItem().getMaxStackSize();
            final Location at = location.clone().add(0.5, 0.5, 0.5);
            while (count > 0) {
                final ItemStack drop = machine.getItem().clone();
                drop.setAmount(Math.min(stack, count));
                count -= drop.getAmount();
                location.getWorld().dropItemNaturally(at, drop);
            }
        }
        super.onBreak(event);
        states.remove(location);
    }

    /** whether a craft is running (paid for and not delivered), the machines must not be taken out then */
    public boolean isWorking(@NotNull Location location) {
        final State state = states.get(location);
        return state != null && state.working;
    }

    // ---- the machine inside: time and energy ----

    /** ticks one craft takes in the machine: its own time, the speed of machine-speed.yml and its processing speed */
    private static int ticksOf(@NotNull SlimefunItem machine) {
        int speed = 1;
        String speedId = machine.getId();
        int seconds = 15;
        if (machine instanceof AContainer container) {
            speed = Math.max(1, container.getSpeed());
        }
        try {
            seconds = (int) machine.getClass().getMethod("getTimeProcess").invoke(machine);
            speedId = (String) machine.getClass().getMethod("getSpeedId").invoke(machine);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // a machine without these is treated as the default
        }
        final int ticks = Math.max(1, SpeedHook.ticks(speedId, Math.max(1, seconds) * 2));
        return Math.max(1, (ticks + speed - 1) / speed);
    }

    /** energy one craft costs in the machine: its energy per tick for every tick it runs */
    private static long chargeOf(@NotNull SlimefunItem machine, int ticks) {
        return machine instanceof AContainer container ? (long) container.getEnergyConsumption() * ticks : 0L;
    }

    // ---- crafting ----

    @Override
    protected void craftPreFlight(@NotNull BlockMenu blockMenu) {
        final long begin = System.nanoTime();
        final TimedCrafterStats.Kind kind = tick(blockMenu);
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
        final int machines = machines(location);
        final String id = machineId(location);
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

        final int ticks = ticksOf(machine);
        final long charge = chargeOf(machine, ticks);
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
        return craft(blockMenu, context, state.amount, chargeFor(blockMenu));
    }

    private long chargeFor(@NotNull BlockMenu blockMenu) {
        final String id = machineId(blockMenu.getLocation());
        final SlimefunItem machine = id == null ? null : SlimefunItem.getById(id);
        return machine == null ? 0 : chargeOf(machine, ticksOf(machine));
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

    private boolean craft(@NotNull BlockMenu blockMenu, @NotNull CraftContext context, int paid, long chargePerCraft) {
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
                if (rest != null && rest.getAmount() > 0 && location.getWorld() != null) {
                    location.getWorld().dropItemNaturally(location.clone().add(0.5, 1.1, 0.5), rest);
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
