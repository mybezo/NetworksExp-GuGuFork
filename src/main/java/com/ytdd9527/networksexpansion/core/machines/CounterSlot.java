package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.utils.Lang;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.libraries.dough.items.CustomItemStack;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/**
 * A slot of a menu that holds items as a counter (like a drawer) instead of as a stack, so more than a stack fits.
 *
 * <p>One kind of item at a time, identified by a string. left click: put the cursor in / take one stack out; right
 * click: put one in / take all out (until the inventory is full); shift + right click: put every fitting item of
 * the inventory in. Texts are {@code messages.<prefix>.*}.</p>
 */
final class CounterSlot {

    private final int slot;
    private final String countKey;
    private final String idKey;
    private final String prefix;
    private final Function<ItemStack, String> idOf;
    private final Function<String, ItemStack> stackOf;
    private final IntSupplier max;
    private final Predicate<Location> locked;

    /**
     * @param idOf    the id of an item that may go in, {@code null} for one that may not
     * @param stackOf the item for an id, as it is given back
     * @param locked  whether nothing may be taken out right now
     */
    CounterSlot(
        int slot,
        @NotNull String key,
        @NotNull String prefix,
        @NotNull Function<ItemStack, String> idOf,
        @NotNull Function<String, ItemStack> stackOf,
        @NotNull IntSupplier max,
        @NotNull Predicate<Location> locked) {
        this.slot = slot;
        this.countKey = key + "_count";
        this.idKey = key + "_id";
        this.prefix = prefix;
        this.idOf = idOf;
        this.stackOf = stackOf;
        this.max = max;
        this.locked = locked;
    }

    int count(@NotNull Location location) {
        final String stored = StorageCacheUtils.getData(location, countKey);
        if (stored == null || stored.isEmpty()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(stored));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Nullable String id(@NotNull Location location) {
        final String id = StorageCacheUtils.getData(location, idKey);
        return id == null || id.isEmpty() ? null : id;
    }

    private void store(@NotNull Location location, @Nullable String id, int amount) {
        final int count = Math.max(0, amount);
        StorageCacheUtils.setData(location, countKey, Integer.toString(count));
        StorageCacheUtils.setData(location, idKey, count == 0 || id == null ? "" : id);
    }

    void initPreset(@NotNull BlockMenuPreset preset) {
        preset.addItem(slot, icon(null, 0), (player, s, item, action) -> false);
    }

    void install(@NotNull BlockMenu menu) {
        refresh(menu);
        menu.addMenuClickHandler(slot, new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(@NotNull InventoryClickEvent event, @NotNull Player player, int s,
                                   @Nullable ItemStack cursor, @NotNull ClickAction action) {
                click(player, menu, action);
                return false;
            }

            @Override
            public boolean onClick(@NotNull Player player, int s, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    void refresh(@NotNull BlockMenu menu) {
        menu.replaceExistingItem(slot, icon(id(menu.getLocation()), count(menu.getLocation())));
    }

    /** gives the items back on the ground, for a broken block */
    void dropAll(@NotNull Location location) {
        int count = count(location);
        final String id = id(location);
        final ItemStack template = id == null ? null : stackOf.apply(id);
        if (template != null && location.getWorld() != null) {
            final Location at = location.clone().add(0.5, 0.5, 0.5);
            while (count > 0) {
                final ItemStack drop = template.clone();
                drop.setAmount(Math.min(template.getMaxStackSize(), count));
                count -= drop.getAmount();
                location.getWorld().dropItemNaturally(at, drop);
            }
        }
    }

    /** a barrier while empty, the item itself with the counter in its lore once filled */
    private @NotNull ItemStack icon(@Nullable String id, int count) {
        final ItemStack template = id == null || count <= 0 ? null : stackOf.apply(id);
        if (template == null) {
            return new CustomItemStack(
                Material.BARRIER, text("empty"), text("hint-add"), text("hint-take"), text("hint-all"));
        }
        final ItemStack icon = template.clone();
        icon.setAmount(1);
        final ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            final List<String> lore =
                meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add("");
            lore.add(String.format(text("title"), count, max.getAsInt()));
            lore.add(text("hint-add"));
            lore.add(text("hint-take"));
            lore.add(text("hint-all"));
            lore.add(String.format(text("hint-batch"), count));
            meta.setLore(lore);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private @NotNull String text(@NotNull String key) {
        return Lang.getString("messages." + prefix + "." + key);
    }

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
        int count = count(location);
        String id = count > 0 ? id(location) : null;
        final int limit = max.getAsInt();
        boolean found = false;
        final ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length && count < limit; i++) {
            final String stackId = idOf.apply(contents[i]);
            if (stackId == null || (id != null && !id.equals(stackId))) {
                continue;
            }
            id = stackId;
            found = true;
            final int amount = Math.min(contents[i].getAmount(), limit - count);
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
            if (count >= limit) {
                player.sendMessage(String.format(text("full"), limit));
            }
        } else {
            player.sendMessage(text("invalid"));
        }
    }

    private void deposit(@NotNull Player player, @NotNull BlockMenu menu, @NotNull ItemStack cursor, boolean one) {
        final String id = idOf.apply(cursor);
        if (id == null) {
            player.sendMessage(text("invalid"));
            return;
        }

        final Location location = menu.getLocation();
        final int count = count(location);
        final String held = id(location);
        if (count > 0 && held != null && !held.equals(id)) {
            player.sendMessage(text("other"));
            return;
        }
        final int space = max.getAsInt() - count;
        if (space <= 0) {
            player.sendMessage(String.format(text("full"), max.getAsInt()));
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
        if (locked.test(location)) {
            player.sendMessage(text("locked"));
            return;
        }

        final String id = id(location);
        final ItemStack template = id == null ? null : stackOf.apply(id);
        int count = count(location);
        if (template == null || count <= 0) {
            return;
        }

        do {
            final int amount = Math.min(template.getMaxStackSize(), count);
            final ItemStack give = template.clone();
            give.setAmount(amount);
            final Map<Integer, ItemStack> leftover = player.getInventory().addItem(give);
            final int notGiven = leftover.values().stream().mapToInt(ItemStack::getAmount).sum();
            count -= amount - notGiven;
            store(location, id, count);
            if (notGiven > 0) {
                player.sendMessage(text("inventory-full"));
                return;
            }
        } while (all && count > 0);
    }
}
