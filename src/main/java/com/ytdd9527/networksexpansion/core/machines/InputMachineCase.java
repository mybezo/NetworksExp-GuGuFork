package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.utils.Lang;
import com.ytdd9527.networksexpansion.core.machines.CasePanel.Status;
import com.ytdd9527.networksexpansion.core.managers.TimedCrafterStats;
import io.github.sefiraat.networks.NetworkStorage;
import io.github.sefiraat.networks.Networks;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.NodeDefinition;
import io.github.sefiraat.networks.network.stackcaches.ItemRequest;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.RecipeDisplayItem;
import io.github.thebusybiscuit.slimefun4.libraries.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.MachineRecipe;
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
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Like the {@link MachineCase}, for machines that take an item as input and make something from it, without a
 * blueprint. How the input is used depends on the machine:
 *
 * <ul>
 *   <li>a machine like the Virtual Garden does not use the input up, one machine runs for every input item;</li>
 *   <li>a machine like the Virtual Aquarium wears its input tool down, 2 durability per craft, and makes one of
 *   its results at random for every craft.</li>
 * </ul>
 *
 * <p>The left slot is the input. An item that the network holds is <b>registered</b>: the case reads the stock
 * from the network and takes what a batch needs when it ends, so nothing is parked in the case. An item that the
 * network does not hold is added to a counter by hand instead. The right slot is the counter of machines, the
 * middle one shows the progress. Both counters and the registration are locked while a craft runs, so the same
 * items cannot run several cases at once.</p>
 *
 * <p>What the network has no room for is kept in the case and sent again, and is saved with the block. The
 * contents stay in the dropped item when the block is broken.</p>
 */
public class InputMachineCase extends AutoCrafter {

    public static final int INPUT_SLOT = BLUEPRINT_SLOT;
    public static final int STATUS_SLOT = 4;
    public static final int PROGRESS_SLOT = MachineCase.PROGRESS_SLOT;
    public static final int MACHINE_SLOT = MachineCase.MACHINE_SLOT;
    public static final int DELIVERY_SLOT = 22;

    private static final String REG_KEY = "case_reg";
    private static final String POOL_KEY = "case_pool";
    private static final String POOL_ID_KEY = "case_pool_id";
    private static final String PENDING_KEY = "case_pending";
    private static final List<String> DATA_KEYS = List.of(
        "case_machine_count", "case_machine_id", "case_input_count", "case_input_id",
        REG_KEY, POOL_KEY, POOL_ID_KEY, PENDING_KEY,
        CasePanel.PAUSED_KEY, CasePanel.STAT_ITEMS_KEY, CasePanel.STAT_ENERGY_KEY);

    private static final String ALLOWED_KEY = "input-machine-case.machines";
    private static final List<String> DEFAULT_ALLOWED = List.of(
        "SUPREME_VIRTUAL_GARDEN_I", "SUPREME_VIRTUAL_GARDEN_II", "SUPREME_VIRTUAL_GARDEN_III",
        "SUPREME_VIRTUAL_AQUARIUM_I", "SUPREME_VIRTUAL_AQUARIUM_II", "SUPREME_VIRTUAL_AQUARIUM_III");
    private static final String PREFIX = "input-case";

    /** what a machine makes from an input: the results (a result is picked by weight when {@code weighted}) */
    private record Recipe(boolean weighted, List<ItemStack> outputs) {
    }

    /** machine id -> input material -> recipe */
    private static final Map<String, Map<Material, Recipe>> RECIPES = new ConcurrentHashMap<>();

    private static final class State {
        int remaining;
        int idle;
        int fails;
        boolean working;
        int amount = 1;
        int total = 1;
        @Nullable Material input;
        Status status = Status.IDLE;
        long a;
        long b;
    }

    private final Map<Location, State> states = new ConcurrentHashMap<>();

    private final CounterSlot inputSlot = new CounterSlot(
        INPUT_SLOT,
        "case_input",
        PREFIX,
        stack -> {
            final Material material = allowedInput(stack);
            return material == null ? null : material.name();
        },
        id -> {
            final Material material = Material.getMaterial(id);
            return material == null ? null : new ItemStack(material);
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

    /** there is no slot for what the network cannot take, it is kept in the block data instead */
    @Override
    protected int outputSlot() {
        return -1;
    }

    public static @NotNull List<String> allowedMachines() {
        // the defaults always count, so machines added in an update work with an older config.yml
        final List<String> list = new ArrayList<>(DEFAULT_ALLOWED);
        for (String id : Networks.getInstance().getConfig().getStringList(ALLOWED_KEY)) {
            if (!list.contains(id)) {
                list.add(id);
            }
        }
        return list;
    }

    // ---- the recipes of the machines ----

    private static boolean isAquarium(@NotNull String machineId) {
        return machineId.contains("AQUARIUM");
    }

    private static @NotNull Map<Material, Recipe> recipesOf(@NotNull String machineId) {
        return RECIPES.computeIfAbsent(machineId, id -> {
            final Map<Material, Recipe> map = new HashMap<>();
            final SlimefunItem machine = SlimefunItem.getById(id);
            if (machine == null) {
                return map;
            }
            if (isAquarium(id)) {
                readAquarium(machine, map);
            } else if (machine instanceof RecipeDisplayItem displayItem) {
                // display recipes: input, output, input, output, ...
                final List<ItemStack> display = displayItem.getDisplayRecipes();
                for (int i = 0; i + 1 < display.size(); i += 2) {
                    final ItemStack in = display.get(i);
                    final ItemStack out = display.get(i + 1);
                    if (in != null && out != null) {
                        map.putIfAbsent(in.getType(), new Recipe(false, List.of(new ItemStack(out.getType()))));
                    }
                }
            }
            return map;
        });
    }

    /** the recipes of the aquarium are in a private set of the machine: input tool, results with their weight */
    private static void readAquarium(@NotNull SlimefunItem machine, @NotNull Map<Material, Recipe> map) {
        try {
            Field field = null;
            for (Class<?> type = machine.getClass(); type != null && field == null; type = type.getSuperclass()) {
                try {
                    field = type.getDeclaredField("virtualAquariumMachineRecipe");
                } catch (NoSuchFieldException ignored) {
                    // look in the parent
                }
            }
            if (field == null) {
                return;
            }
            field.setAccessible(true);
            for (Object entry : (Set<?>) field.get(machine)) {
                final MachineRecipe recipe = (MachineRecipe) entry;
                if (recipe.getInput().length == 0 || recipe.getInput()[0] == null) {
                    continue;
                }
                final List<ItemStack> outputs = new ArrayList<>();
                for (ItemStack out : recipe.getOutput()) {
                    if (out != null) {
                        outputs.add(out.clone());
                    }
                }
                map.putIfAbsent(recipe.getInput()[0].getType(), new Recipe(true, outputs));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Networks.getInstance().getLogger().log(java.util.logging.Level.WARNING,
                "Could not read the recipes of the " + machine.getId(), e);
        }
    }

    /** a plain item (no name, no lore, no Slimefun item) that a machine of the list can use */
    private static @Nullable Material allowedInput(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.hasItemMeta() || SlimefunItem.getByItem(stack) != null) {
            return null;
        }
        for (String machine : allowedMachines()) {
            if (recipesOf(machine).containsKey(stack.getType())) {
                return stack.getType();
            }
        }
        return null;
    }

    // ---- the network ----

    private static @Nullable NetworkRoot rootOf(@NotNull Location location) {
        final NodeDefinition definition = NetworkStorage.getNode(location);
        return definition == null || definition.getNode() == null ? null : definition.getNode().getRoot();
    }

    // ---- the registered input and the durability pool ----

    private static @Nullable Material registered(@NotNull Location location) {
        final String value = CaseData.get(location, REG_KEY);
        return value.isEmpty() ? null : Material.getMaterial(value);
    }

    private static long poolFor(@NotNull Location location, @NotNull Material material) {
        if (!CaseData.get(location, POOL_ID_KEY).equals(material.name())) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(CaseData.get(location, POOL_KEY)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void setPool(@NotNull Location location, @NotNull Material material, long value) {
        com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils.setData(
            location, POOL_KEY, Long.toString(Math.max(0, value)));
        com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils.setData(
            location, POOL_ID_KEY, value > 0 ? material.name() : "");
    }

    /** gives the rest of the durability of the last tool back, as one worn tool */
    private static void returnPool(@NotNull Player player, @NotNull Location location) {
        final String id = CaseData.get(location, POOL_ID_KEY);
        final Material material = id.isEmpty() ? null : Material.getMaterial(id);
        if (material == null || material.getMaxDurability() <= 0) {
            return;
        }
        long pool = poolFor(location, material);
        final int max = material.getMaxDurability();
        while (pool > 0) {
            final int take = (int) Math.min(pool, max);
            final ItemStack tool = new ItemStack(material);
            final ItemMeta meta = tool.getItemMeta();
            if (meta instanceof Damageable damageable) {
                damageable.setDamage(max - take);
                tool.setItemMeta(meta);
            }
            player.getInventory().addItem(tool).values()
                .forEach(rest -> player.getWorld().dropItemNaturally(player.getLocation(), rest));
            pool -= take;
        }
        setPool(location, material, 0);
    }

    private static void register(@NotNull Location location, @Nullable Material material) {
        com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils.setData(
            location, REG_KEY, material == null ? "" : material.name());
    }

    // ---- what the network has no room for ----

    private static @NotNull Map<Material, Integer> pending(@NotNull Location location) {
        final Map<Material, Integer> map = new LinkedHashMap<>();
        final String value = CaseData.get(location, PENDING_KEY);
        if (value.isEmpty()) {
            return map;
        }
        for (String part : value.split(";")) {
            final int at = part.indexOf(':');
            if (at > 0) {
                final Material material = Material.getMaterial(part.substring(0, at));
                try {
                    final int count = Integer.parseInt(part.substring(at + 1));
                    if (material != null && count > 0) {
                        map.merge(material, count, Integer::sum);
                    }
                } catch (NumberFormatException ignored) {
                    // a broken entry is dropped
                }
            }
        }
        return map;
    }

    private static void setPending(@NotNull Location location, @NotNull Map<Material, Integer> map) {
        final StringBuilder value = new StringBuilder();
        map.forEach((material, count) -> {
            if (count > 0) {
                value.append(material.name()).append(':').append(count).append(';');
            }
        });
        com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils.setData(
            location, PENDING_KEY, value.toString());
    }

    /** sends the pending results to the network, what does not fit stays */
    private void deliverPending(@NotNull BlockMenu menu, @NotNull NetworkRoot root) {
        final Location location = menu.getLocation();
        final Map<Material, Integer> map = pending(location);
        if (map.isEmpty()) {
            return;
        }
        for (Map.Entry<Material, Integer> entry : map.entrySet()) {
            int left = entry.getValue();
            final int stack = entry.getKey().getMaxStackSize();
            while (left > 0) {
                final int size = Math.min(stack, left);
                final ItemStack part = new ItemStack(entry.getKey(), size);
                root.addItemStack(location, part);
                final int rest = part.getAmount();
                left -= size - rest;
                if (rest > 0) {
                    break;
                }
            }
            entry.setValue(left);
        }
        map.values().removeIf(count -> count <= 0);
        setPending(location, map);
        showDelivery(menu);
    }

    // ---- menu ----

    @Override
    protected void initMenu(@NotNull BlockMenuPreset preset) {
        inputSlot.initPreset(preset);
        machineSlot.initPreset(preset);
        preset.addItem(PROGRESS_SLOT, MachineCase.idleIcon(PREFIX), (player, slot, item, action) -> false);
        preset.addItem(STATUS_SLOT, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
        preset.addItem(CasePanel.PAUSE_SLOT, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
        preset.addItem(DELIVERY_SLOT, ChestMenuUtils.getBackground(), (player, slot, item, action) -> false);
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        final State state = states.get(menu.getLocation());
        menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        menu.replaceExistingItem(STATUS_SLOT, statusIcon(state, menu.getLocation()));
        menu.replaceExistingItem(CasePanel.PAUSE_SLOT, CasePanel.pauseIcon(PREFIX, CasePanel.isPaused(menu.getLocation())));
        menu.addMenuClickHandler(CasePanel.PAUSE_SLOT, (player, slot, item, action) -> {
            final boolean paused = CasePanel.togglePause(menu.getLocation());
            menu.replaceExistingItem(CasePanel.PAUSE_SLOT, CasePanel.pauseIcon(PREFIX, paused));
            return false;
        });
        showDelivery(menu);
        machineSlot.install(menu);
        inputSlot.install(menu);
        refreshInput(menu);
        menu.addMenuClickHandler(INPUT_SLOT, new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(@NotNull InventoryClickEvent event, @NotNull Player player, int slot,
                                   @Nullable ItemStack cursor, @NotNull ClickAction action) {
                clickInput(player, menu, action);
                return false;
            }

            @Override
            public boolean onClick(@NotNull Player player, int slot, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    private @NotNull ItemStack progressIcon(@Nullable State state) {
        if (state == null || !state.working) {
            return MachineCase.idleIcon(PREFIX);
        }
        return MachineCase.progressBar(PREFIX, state.total, state.remaining, state.amount);
    }

    private static @NotNull String text(@NotNull String key) {
        return Lang.getString("messages." + PREFIX + "." + key);
    }

    private @NotNull ItemStack statusIcon(@Nullable State state, @Nullable Location location) {
        if (location == null) {
            return ChestMenuUtils.getBackground();
        }
        return state == null
            ? CasePanel.statusIcon(PREFIX, Status.IDLE, 0, 0, location)
            : CasePanel.statusIcon(PREFIX, state.status, state.a, state.b, location);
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

    private void showStatus(@NotNull BlockMenu menu, @NotNull State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(STATUS_SLOT, statusIcon(state, menu.getLocation()));
        }
    }

    private void showDelivery(@NotNull BlockMenu menu) {
        if (!menu.hasViewer()) {
            return;
        }
        final Map<Material, Integer> map = pending(menu.getLocation());
        if (map.isEmpty()) {
            menu.replaceExistingItem(DELIVERY_SLOT, ChestMenuUtils.getBackground());
            return;
        }
        final List<String> lore = new ArrayList<>();
        map.forEach((material, count) -> lore.add(String.format(text("delivery-line"), material.name(), count)));
        menu.replaceExistingItem(
            DELIVERY_SLOT,
            new CustomItemStack(Material.ORANGE_STAINED_GLASS_PANE, text("delivery-title"), lore.toArray(new String[0])));
    }

    private void showProgress(@NotNull BlockMenu menu, @Nullable State state) {
        if (menu.hasViewer()) {
            menu.replaceExistingItem(PROGRESS_SLOT, progressIcon(state));
        }
    }

    /** the registered item shows what the case holds and what the network has */
    private void refreshInput(@NotNull BlockMenu menu) {
        final Location location = menu.getLocation();
        final Material material = registered(location);
        if (material == null) {
            inputSlot.refresh(menu);
            return;
        }
        final NetworkRoot root = rootOf(location);
        final int stock = root == null ? 0 : root.getAmount(new ItemStack(material));
        final int held = material.name().equals(inputSlot.id(location)) ? inputSlot.count(location) : 0;
        final ItemStack icon = new ItemStack(material, Math.max(1, Math.min(held, material.getMaxStackSize())));
        final ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.setLore(List.of(
                "",
                text("registered"),
                String.format(text("registered-held"), held),
                String.format(text("registered-stock"), stock),
                text("registered-clear")));
            icon.setItemMeta(meta);
        }
        menu.replaceExistingItem(INPUT_SLOT, icon);
    }

    /** keeps one input item per machine in the case: takes what is missing from the network, gives back the rest */
    private void sync(@NotNull Location location, @NotNull Material material, int target) {
        final String id = inputSlot.id(location);
        if (id != null && !id.equals(material.name()) && inputSlot.count(location) > 0) {
            return;
        }
        int have = material.name().equals(id) ? inputSlot.count(location) : 0;
        if (have == target) {
            return;
        }
        final NetworkRoot root = rootOf(location);
        if (root == null) {
            return;
        }
        if (have < target) {
            final ItemStack got = root.getItemStack(location, new ItemRequest(new ItemStack(material), target - have));
            if (got != null) {
                have += got.getAmount();
            }
        } else {
            have -= (have - target) - returnToNetwork(location, root, material, have - target);
        }
        inputSlot.set(location, have > 0 ? material.name() : null, have);
    }

    /** sends items to the network, returns how many did not fit */
    private static int returnToNetwork(
        @NotNull Location location, @NotNull NetworkRoot root, @NotNull Material material, int amount) {
        int left = amount;
        while (left > 0) {
            final ItemStack part = new ItemStack(material, Math.min(material.getMaxStackSize(), left));
            final int size = part.getAmount();
            root.addItemStack(location, part);
            left -= size - part.getAmount();
            if (part.getAmount() > 0) {
                break;
            }
        }
        return left;
    }

    /** ends the registration: the worn tool and the stock go to the player, what does not fit goes to the network */
    private void release(@NotNull Player player, @NotNull Location location, @NotNull Material material) {
        returnPool(player, location);
        int left = material.name().equals(inputSlot.id(location)) ? inputSlot.count(location) : 0;
        while (left > 0) {
            final int size = Math.min(material.getMaxStackSize(), left);
            final int notFit = player.getInventory().addItem(new ItemStack(material, size)).values().stream()
                .mapToInt(ItemStack::getAmount).sum();
            left -= size - notFit;
            if (notFit > 0) {
                break;
            }
        }
        if (left > 0) {
            final NetworkRoot root = rootOf(location);
            if (root != null) {
                left = returnToNetwork(location, root, material, left);
            }
        }
        inputSlot.set(location, left > 0 ? material.name() : null, left);
        register(location, null);
        if (left > 0) {
            player.sendMessage(text("inventory-full"));
        }
    }

    /**
     * An item the network holds is registered, one it does not hold goes to the counter. Right click on the
     * registered item clears it.
     */
    private void clickInput(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ClickAction action) {
        final Location location = menu.getLocation();
        final ItemStack cursor = player.getItemOnCursor();
        final boolean hasCursor = cursor != null && !cursor.getType().isAir();
        final Material held = registered(location);

        if (held != null) {
            if (isWorking(location)) {
                player.sendMessage(text("locked"));
            } else if (hasCursor) {
                final Material material = allowedInput(cursor);
                final NetworkRoot root = rootOf(location);
                if (material != null && root != null && root.getAmount(new ItemStack(material)) > 0) {
                    if (material != held) {
                        release(player, location, held);
                        if (inputSlot.count(location) == 0) {
                            register(location, material);
                            sync(location, material, machineSlot.count(location));
                        }
                    }
                } else {
                    player.sendMessage(text("not-in-network"));
                }
            } else if (action.isRightClicked()) {
                release(player, location, held);
            }
            refreshInput(menu);
            return;
        }

        if (hasCursor && !(action.isRightClicked() && action.isShiftClicked())) {
            final Material material = allowedInput(cursor);
            final NetworkRoot root = rootOf(location);
            if (material != null
                && inputSlot.count(location) == 0
                && root != null
                && root.getAmount(new ItemStack(material)) > 0) {
                register(location, material);
                sync(location, material, machineSlot.count(location));
                refreshInput(menu);
                return;
            }
        }
        inputSlot.click(player, menu, action);
        refreshInput(menu);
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
        final List<String> lines = new ArrayList<>();
        final String machineId = machineSlot.id(location);
        final SlimefunItem machine = machineId == null ? null : SlimefunItem.getById(machineId);
        if (machine != null) {
            lines.add(String.format(
                Lang.getString("messages.machine-case.packed"), machine.getItemName(), machineSlot.count(location)));
        }
        final Material material = registered(location);
        if (material != null) {
            lines.add(String.format(text("packed-registered"), material.name()));
        } else if (inputSlot.count(location) > 0 && inputSlot.id(location) != null) {
            lines.add(String.format(text("packed-input"), inputSlot.id(location), inputSlot.count(location)));
        }
        return lines;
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
        final Location location = blockMenu.getLocation();
        final State state = states.computeIfAbsent(location.clone(), InputMachineCase::newState);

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
            state.fails = 0;
            showProgress(blockMenu, state);
            showStatus(blockMenu, state);
            return TimedCrafterStats.Kind.FINISH;
        }

        // results the network had no room for go first
        if (!pending(location).isEmpty()) {
            final NetworkRoot root = connect(blockMenu);
            if (root == null) {
                setStatus(blockMenu, state, Status.NO_NETWORK, 0, 0);
            } else {
                deliverPending(blockMenu, root);
                final int left = pending(location).values().stream().mapToInt(Integer::intValue).sum();
                if (left > 0) {
                    setStatus(blockMenu, state, Status.WAITING, left, 0);
                }
            }
            if (!pending(location).isEmpty()) {
                state.idle = CasePanel.backoff(++state.fails, blockMenu.hasViewer());
                return TimedCrafterStats.Kind.FAIL;
            }
        }

        if (CasePanel.isPaused(location)) {
            setStatus(blockMenu, state, Status.PAUSED, 0, 0);
            state.idle = MachineCase.RETRY_TICKS;
            return TimedCrafterStats.Kind.IDLE;
        }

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
        final String machineId = machineSlot.id(location);
        final SlimefunItem machine = machineId == null ? null : SlimefunItem.getById(machineId);
        if (machines <= 0 || machine == null) {
            // nothing to do: do not even look at the network
            setStatus(blockMenu, state, Status.NO_MACHINES, 0, 0);
            return false;
        }

        final Material registeredInput = registered(location);
        if (registeredInput != null) {
            sync(location, registeredInput, machines);
        }
        final String manualId = inputSlot.id(location);
        final Material input = registeredInput != null ? registeredInput : manualId == null ? null : Material.getMaterial(manualId);
        final Recipe recipe = input == null ? null : recipesOf(machineId).get(input);
        if (input == null || recipe == null) {
            setStatus(blockMenu, state, Status.NO_INPUT, 0, 0);
            return false;
        }

        final NetworkRoot root = connect(blockMenu);
        if (root == null) {
            setStatus(blockMenu, state, Status.NO_NETWORK, 0, 0);
            return false;
        }

        final long available = input.name().equals(inputSlot.id(location)) ? inputSlot.count(location) : 0;
        final long units;
        if (isAquarium(machineId)) {
            // 2 durability per craft, the part of a tool that is left counts too
            units = (available * input.getMaxDurability() + poolFor(location, input)) / 2;
        } else {
            units = available;
        }
        if (units <= 0) {
            setStatus(blockMenu, state, Status.NO_INPUT, 0, 0);
            return false;
        }

        final int ticks = MachineTiming.ticksOf(machine);
        final long charge = MachineTiming.chargeOf(machine, ticks);
        final long power = root.getRootPower();
        final long byPower = charge <= 0 ? machines : power / charge;
        final int amount = (int) Math.min(Math.min(machines, units), byPower);
        if (amount <= 0) {
            setStatus(blockMenu, state, Status.NO_POWER, charge, power);
            sendFeedback(location, FeedbackType.NOT_ENOUGH_POWER);
            return false;
        }

        root.removeRootPower(charge * amount);
        state.input = input;
        state.amount = amount;
        state.remaining = ticks;
        state.total = ticks;
        state.working = true;
        setStatus(blockMenu, state, Status.WORKING, amount, 0);
        showProgress(blockMenu, state);
        sendFeedback(location, FeedbackType.WORKING);
        return true;
    }

    private boolean finish(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final Location location = blockMenu.getLocation();
        final String machineId = machineSlot.id(location);
        final Recipe recipe = machineId == null || state.input == null ? null : recipesOf(machineId).get(state.input);
        final NetworkRoot root = connect(blockMenu);
        if (recipe == null || root == null) {
            return false;
        }

        if (isAquarium(machineId) && !useDurability(location, root, state.input, state.amount * 2L)) {
            return false;
        }

        // from here the craft is over, a retry must not make it twice
        state.working = false;
        final Map<Material, Integer> made = roll(recipe, state.amount);
        final SlimefunItem machine = SlimefunItem.getById(machineId);
        CasePanel.addStats(
            location,
            made.values().stream().mapToLong(Integer::longValue).sum(),
            machine == null ? 0 : MachineTiming.chargeOf(machine, MachineTiming.ticksOf(machine)) * state.amount);
        final Map<Material, Integer> map = pending(location);
        made.forEach((material, count) -> map.merge(material, count, Integer::sum));
        setPending(location, map);
        setStatus(blockMenu, state, Status.IDLE, 0, 0);
        deliverPending(blockMenu, root);
        return true;
    }

    /** takes the durability of a batch from the part of a tool that is left, then from whole tools */
    private boolean useDurability(
        @NotNull Location location, @NotNull NetworkRoot root, @NotNull Material material, long need) {
        final int max = material.getMaxDurability();
        final long pool = poolFor(location, material);
        if (pool >= need) {
            setPool(location, material, pool - need);
            return true;
        }

        final int tools = (int) ((need - pool + max - 1) / max);
        final int have = material.name().equals(inputSlot.id(location)) ? inputSlot.count(location) : 0;
        if (have < tools) {
            return false;
        }
        inputSlot.set(location, material.name(), have - tools);
        setPool(location, material, pool + (long) tools * max - need);
        return true;
    }

    /** what a batch makes: one result per craft, picked by weight when the machine works like that */
    private static @NotNull Map<Material, Integer> roll(@NotNull Recipe recipe, int crafts) {
        final Map<Material, Integer> made = new LinkedHashMap<>();
        if (!recipe.weighted()) {
            for (ItemStack out : recipe.outputs()) {
                made.merge(out.getType(), out.getAmount() * crafts, Integer::sum);
            }
            return made;
        }
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < crafts; i++) {
            final int roll = random.nextInt(1, 101);
            int from = 0;
            for (ItemStack out : recipe.outputs()) {
                final int to = from + out.getAmount();
                if (roll > from && roll <= to) {
                    made.merge(out.getType(), 1, Integer::sum);
                    break;
                }
                from = to;
            }
        }
        return made;
    }

    /** spreads the first look at the network of cases that are placed together over several ticks */
    private static State newState(@NotNull Location location) {
        final State state = new State();
        state.idle = Math.floorMod(location.hashCode(), MachineCase.RETRY_TICKS);
        return state;
    }
}
