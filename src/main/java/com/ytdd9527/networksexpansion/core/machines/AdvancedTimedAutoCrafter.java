package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.CraftType;
import com.balugaq.netex.utils.Lang;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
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
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * A {@link TimedAutoCrafter} that holds a number of machines in its menu and crafts that many times in one go.
 *
 * <p>The machines are a counter, not items in a slot (like a drawer), so more than one stack fits: the limit is
 * {@code timed-crafter.max-machines} in config.yml, 4096 by default. A craft makes one item per machine, up to what
 * the ingredients, the energy and the machines allow. The ingredients and the energy are those of every craft
 * together, only the time of the whole batch is the time of one craft. The machines are not used up, but they cannot
 * be taken out while a craft runs, so the same machines cannot run several crafters.</p>
 *
 * <p>A single blueprint is enough, it only holds the recipe.</p>
 */
public class AdvancedTimedAutoCrafter extends TimedAutoCrafter {

    public static final int MACHINE_SLOT = 13;
    private static final String MACHINES_KEY = "timed_machines";
    private static final String MAX_KEY = "timed-crafter.max-machines";
    private static final int DEFAULT_MAX = 4096;

    private final @NotNull String machineItemId;

    /**
     * @param machineItemId the id of the Slimefun item that can be put in as machines (the basic crafter)
     */
    public AdvancedTimedAutoCrafter(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        int chargePerCraft,
        int seconds,
        @Nullable CraftType craftType,
        @Nullable String recipeMachineId,
        @NotNull String machineItemId) {
        super(itemGroup, item, recipeType, recipe, chargePerCraft, seconds, craftType, recipeMachineId, machineItemId);
        this.machineItemId = machineItemId;
    }

    /** the most machines a crafter holds */
    public static int maxMachines() {
        return Math.max(1, Networks.getInstance().getConfig().getInt(MAX_KEY, DEFAULT_MAX));
    }

    public static int machines(@NotNull Location location) {
        final String stored = StorageCacheUtils.getData(location, MACHINES_KEY);
        if (stored == null || stored.isEmpty()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(stored));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void setMachines(@NotNull Location location, int amount) {
        StorageCacheUtils.setData(location, MACHINES_KEY, Integer.toString(Math.max(0, amount)));
    }

    // ---- menu ----

    @Override
    protected void initMenu(@NotNull BlockMenuPreset preset) {
        preset.addItem(MACHINE_SLOT, counterIcon(0), (player, slot, item, action) -> false);
    }

    @Override
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
        menu.replaceExistingItem(MACHINE_SLOT, counterIcon(machines(menu.getLocation())));
        menu.addMenuClickHandler(MACHINE_SLOT, new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(
                @NotNull InventoryClickEvent event,
                @NotNull Player player,
                int slot,
                @Nullable ItemStack cursor,
                @NotNull ClickAction action) {
                clickMachines(player, menu, action);
                return false;
            }

            @Override
            public boolean onClick(@NotNull Player player, int slot, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    private @NotNull ItemStack counterIcon(int count) {
        final int max = maxMachines();
        return new CustomItemStack(
            Material.SHROOMLIGHT,
            String.format(Lang.getString("messages.timed-crafter.title"), count, max),
            Lang.getString("messages.timed-crafter.hint-add"),
            Lang.getString("messages.timed-crafter.hint-take"),
            String.format(Lang.getString("messages.timed-crafter.hint-batch"), count));
    }

    private boolean isMachine(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        final SlimefunItem item = SlimefunItem.getByItem(stack);
        return item != null && item.getId().equals(machineItemId);
    }

    private void clickMachines(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ClickAction action) {
        final Location location = menu.getLocation();
        final ItemStack cursor = player.getItemOnCursor();

        if (cursor != null && !cursor.getType().isAir()) {
            deposit(player, menu, cursor, action.isRightClicked());
        } else {
            withdraw(player, menu, action);
        }
        menu.replaceExistingItem(MACHINE_SLOT, counterIcon(machines(location)));
    }

    private void deposit(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ItemStack cursor, boolean one) {
        if (!isMachine(cursor)) {
            player.sendMessage(Lang.getString("messages.timed-crafter.invalid"));
            return;
        }

        final Location location = menu.getLocation();
        final int count = machines(location);
        final int space = maxMachines() - count;
        if (space <= 0) {
            player.sendMessage(String.format(Lang.getString("messages.timed-crafter.full"), maxMachines()));
            return;
        }

        final int amount = Math.min(one ? 1 : cursor.getAmount(), Math.min(space, cursor.getAmount()));
        setMachines(location, count + amount);
        final int left = cursor.getAmount() - amount;
        if (left <= 0) {
            player.setItemOnCursor(null);
        } else {
            cursor.setAmount(left);
            player.setItemOnCursor(cursor);
        }
    }

    private void withdraw(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ClickAction action) {
        final Location location = menu.getLocation();
        if (isWorking(location)) {
            player.sendMessage(Lang.getString("messages.timed-crafter.locked"));
            return;
        }

        final SlimefunItem machine = SlimefunItem.getById(machineItemId);
        int count = machines(location);
        if (machine == null || count <= 0) {
            return;
        }

        final int stack = machine.getItem().getMaxStackSize();
        do {
            final int amount = action.isRightClicked() ? 1 : Math.min(stack, count);
            final ItemStack give = machine.getItem().clone();
            give.setAmount(amount);
            final Map<Integer, ItemStack> leftover = player.getInventory().addItem(give);
            final int notGiven = leftover.values().stream().mapToInt(ItemStack::getAmount).sum();
            count -= amount - notGiven;
            setMachines(location, count);
            if (notGiven > 0) {
                player.sendMessage(Lang.getString("messages.timed-crafter.inventory-full"));
                return;
            }
        } while (action.isShiftClicked() && count > 0);
    }

    /** gives the machines back when the crafter is broken */
    @Override
    protected void onBreak(@NotNull BlockBreakEvent event) {
        final Location location = event.getBlock().getLocation();
        int count = machines(location);
        final SlimefunItem machine = SlimefunItem.getById(machineItemId);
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
    }

    // ---- crafting ----

    /** the ingredients of one craft: the clean item and how many one craft takes */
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

    @Override
    protected int planAmount(@NotNull BlockMenu blockMenu, @NotNull CraftContext context) {
        final int machines = machines(blockMenu.getLocation());
        if (machines <= 0) {
            return 0;
        }
        final long byPower = context.root().getRootPower() / Math.max(1, this.chargePerCraft);
        return (int) Math.min(Math.min(machines, byPower), ingredientCrafts(context.root(), context.instance()));
    }

    @Override
    protected boolean craft(@NotNull BlockMenu blockMenu, @NotNull CraftContext context, int paid) {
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
            root.addRootPower((long) (paid - crafts) * this.chargePerCraft);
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
                final ItemStack rest = com.balugaq.netex.utils.BlockMenuUtil.pushItem(blockMenu, part, OUTPUT_SLOT);
                if (rest != null && rest.getAmount() > 0 && location.getWorld() != null) {
                    location.getWorld().dropItemNaturally(location.clone().add(0.5, 1.1, 0.5), rest);
                }
            }
        }
        return true;
    }
}
