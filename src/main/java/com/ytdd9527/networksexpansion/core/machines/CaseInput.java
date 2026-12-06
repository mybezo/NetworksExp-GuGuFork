package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.utils.Lang;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.stackcaches.ItemRequest;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Base64;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/**
 * One input of the machine inside a {@link MachineCase}: a counter that holds many items, filled by hand or
 * registered to an item of the network. A registered input keeps {@code machines x perCraft} items in the case,
 * taken from the network and given back when there are fewer machines or when it is released. Nothing is destroyed.
 */
final class CaseInput {

    private static final String PREFIX = "machine-case-input";

    private final String key;
    private final String regKey;
    private final IntSupplier maxMachines;
    private final Predicate<Location> locked;

    CaseInput(int index, @NotNull IntSupplier maxMachines, @NotNull Predicate<Location> locked) {
        this.key = "case_in" + index;
        this.regKey = key + "_reg";
        this.maxMachines = maxMachines;
        this.locked = locked;
    }

    static @NotNull List<String> dataKeys(int inputs) {
        final java.util.ArrayList<String> keys = new java.util.ArrayList<>();
        for (int i = 0; i < inputs; i++) {
            keys.add("case_in" + i + "_count");
            keys.add("case_in" + i + "_id");
            keys.add("case_in" + i + "_reg");
        }
        return keys;
    }

    // ---- items as strings ----

    /** {@code sf:<id>} for a Slimefun item, {@code mc:<MATERIAL>} for a plain one, {@code b64:} for the rest */
    static @Nullable String encode(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        final SlimefunItem item = SlimefunItem.getByItem(stack);
        if (item != null) {
            return "sf:" + item.getId();
        }
        if (!stack.hasItemMeta()) {
            return "mc:" + stack.getType().name();
        }
        return "b64:" + Base64.getEncoder().encodeToString(stack.asOne().serializeAsBytes());
    }

    static @Nullable ItemStack decode(@Nullable String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        try {
            if (id.startsWith("sf:")) {
                final SlimefunItem item = SlimefunItem.getById(id.substring(3));
                return item == null ? null : item.getItem().clone();
            }
            if (id.startsWith("mc:")) {
                final Material material = Material.matchMaterial(id.substring(3));
                return material == null ? null : new ItemStack(material);
            }
            if (id.startsWith("b64:")) {
                return ItemStack.deserializeBytes(Base64.getDecoder().decode(id.substring(4)));
            }
        } catch (RuntimeException ignored) {
            // an item that no longer exists
        }
        return null;
    }

    // ---- the data ----

    private @NotNull CounterSlot counter(int slot, @NotNull Predicate<ItemStack> accepts, int perCraft) {
        return new CounterSlot(
            slot,
            key,
            PREFIX,
            stack -> accepts.test(stack) ? encode(stack) : null,
            CaseInput::decode,
            () -> (int) Math.min(Integer.MAX_VALUE, (long) maxMachines.getAsInt() * Math.max(1, perCraft)),
            locked);
    }

    int count(@NotNull Location location) {
        return counter(0, s -> false, 1).count(location);
    }

    @Nullable String id(@NotNull Location location) {
        return counter(0, s -> false, 1).id(location);
    }

    void set(@NotNull Location location, @Nullable String id, int amount) {
        counter(0, s -> false, 1).set(location, id, amount);
    }

    /** what the input holds, for the plan */
    MachineAdapter.@NotNull Held held(@NotNull Location location) {
        final int count = count(location);
        return count <= 0 ? new MachineAdapter.Held(null, 0) : new MachineAdapter.Held(decode(id(location)), count);
    }

    @Nullable String registered(@NotNull Location location) {
        final String value = StorageCacheUtils.getData(location, regKey);
        return value == null || value.isEmpty() ? null : value;
    }

    private void register(@NotNull Location location, @Nullable String id) {
        StorageCacheUtils.setData(location, regKey, id == null ? "" : id);
    }

    boolean isEmpty(@NotNull Location location) {
        return count(location) <= 0 && registered(location) == null;
    }

    // ---- the slot ----

    /** draws the input and makes it react to clicks */
    void install(
        @NotNull BlockMenu menu,
        int slot,
        @NotNull Predicate<ItemStack> accepts,
        int perCraft,
        @NotNull java.util.function.Supplier<NetworkRoot> rootOf,
        @NotNull IntSupplier machines) {
        refresh(menu, slot, accepts, perCraft, rootOf);
        menu.addMenuClickHandler(slot, new me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(@NotNull org.bukkit.event.inventory.InventoryClickEvent event, @NotNull Player player,
                                   int s, @Nullable ItemStack cursor, @NotNull ClickAction action) {
                click(player, menu, slot, action, accepts, perCraft, rootOf, machines.getAsInt());
                return false;
            }

            @Override
            public boolean onClick(@NotNull Player player, int s, @Nullable ItemStack item, @NotNull ClickAction action) {
                return false;
            }
        });
    }

    void refresh(
        @NotNull BlockMenu menu,
        int slot,
        @NotNull Predicate<ItemStack> accepts,
        int perCraft,
        @NotNull java.util.function.Supplier<NetworkRoot> rootOf) {
        final Location location = menu.getLocation();
        final String reg = registered(location);
        final CounterSlot counter = counter(slot, accepts, perCraft);
        final ItemStack template = decode(reg);
        if (reg == null || template == null) {
            counter.refresh(menu);
            return;
        }
        final NetworkRoot root = rootOf.get();
        final int stock = root == null ? 0 : root.getAmount(template);
        final int held = reg.equals(id(location)) ? count(location) : 0;
        final ItemStack icon = template.clone();
        icon.setAmount(Math.max(1, Math.min(held, icon.getMaxStackSize())));
        final ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            final List<String> lore = meta.hasLore() && meta.getLore() != null
                ? new java.util.ArrayList<>(meta.getLore()) : new java.util.ArrayList<>();
            lore.add("");
            lore.add(text("registered"));
            lore.add(String.format(text("registered-held"), held, perCraft));
            lore.add(String.format(text("registered-stock"), stock));
            lore.add(text("registered-clear"));
            meta.setLore(lore);
            icon.setItemMeta(meta);
        }
        menu.replaceExistingItem(slot, icon);
    }

    private static @NotNull String text(@NotNull String key) {
        return Lang.getString("messages." + PREFIX + "." + key);
    }

    /**
     * An item the network holds is registered, one it does not hold goes to the counter. Right click on the
     * registered item clears it, the items go to the player.
     */
    private void click(
        @NotNull Player player,
        @NotNull BlockMenu menu,
        int slot,
        @NotNull ClickAction action,
        @NotNull Predicate<ItemStack> accepts,
        int perCraft,
        @NotNull java.util.function.Supplier<NetworkRoot> rootOf,
        int machines) {
        final Location location = menu.getLocation();
        final CounterSlot counter = counter(slot, accepts, perCraft);
        final ItemStack cursor = player.getItemOnCursor();
        final boolean hasCursor = cursor != null && !cursor.getType().isAir();
        final String registered = registered(location);

        if (registered != null) {
            if (locked.test(location)) {
                player.sendMessage(text("locked"));
            } else if (hasCursor) {
                final String id = accepts.test(cursor) ? encode(cursor) : null;
                final NetworkRoot root = rootOf.get();
                if (id != null && root != null && root.getAmount(cursor.asOne()) > 0) {
                    if (!id.equals(registered)) {
                        release(player, location, rootOf.get());
                        if (count(location) == 0) {
                            register(location, id);
                            sync(location, root, machines, perCraft);
                        }
                    }
                } else {
                    player.sendMessage(text("not-in-network"));
                }
            } else if (action.isRightClicked()) {
                release(player, location, rootOf.get());
            }
            refresh(menu, slot, accepts, perCraft, rootOf);
            return;
        }

        if (hasCursor && !(action.isRightClicked() && action.isShiftClicked())) {
            final String id = accepts.test(cursor) ? encode(cursor) : null;
            final NetworkRoot root = rootOf.get();
            if (id != null && count(location) == 0 && root != null && root.getAmount(cursor.asOne()) > 0) {
                register(location, id);
                sync(location, root, machines, perCraft);
                refresh(menu, slot, accepts, perCraft, rootOf);
                return;
            }
        }
        counter.click(player, menu, action);
        refresh(menu, slot, accepts, perCraft, rootOf);
    }

    /** keeps {@code machines x perCraft} items in a registered input: takes what is missing, gives back the rest */
    void sync(@NotNull Location location, @NotNull NetworkRoot root, int machines, int perCraft) {
        final String reg = registered(location);
        final ItemStack template = decode(reg);
        if (reg == null || template == null) {
            return;
        }
        final String id = id(location);
        if (id != null && !id.equals(reg) && count(location) > 0) {
            return;
        }
        final long wanted = (long) machines * Math.max(1, perCraft);
        final int target = (int) Math.min(Integer.MAX_VALUE, wanted);
        int have = reg.equals(id) ? count(location) : 0;
        if (have == target) {
            return;
        }
        if (have < target) {
            final ItemStack got = root.getItemStack(location, new ItemRequest(template.asOne(), target - have));
            if (got != null) {
                have += got.getAmount();
            }
        } else {
            have -= (have - target) - toNetwork(location, root, template, have - target);
        }
        set(location, have > 0 ? reg : null, have);
    }

    /** sends items to the network, returns how many did not fit */
    private static int toNetwork(
        @NotNull Location location, @NotNull NetworkRoot root, @NotNull ItemStack template, int amount) {
        int left = amount;
        while (left > 0) {
            final ItemStack part = template.asQuantity(Math.min(template.getMaxStackSize(), left));
            final int size = part.getAmount();
            root.addItemStack(location, part);
            left -= size - part.getAmount();
            if (part.getAmount() > 0) {
                break;
            }
        }
        return left;
    }

    /** ends the registration: the stock goes to the player, what does not fit goes to the network, then stays */
    private void release(@NotNull Player player, @NotNull Location location, @Nullable NetworkRoot root) {
        final String reg = registered(location);
        final ItemStack template = decode(reg);
        int left = reg != null && reg.equals(id(location)) ? count(location) : 0;
        if (template != null) {
            while (left > 0) {
                final int size = Math.min(template.getMaxStackSize(), left);
                final int notFit = player.getInventory().addItem(template.asQuantity(size)).values().stream()
                    .mapToInt(ItemStack::getAmount).sum();
                left -= size - notFit;
                if (notFit > 0) {
                    break;
                }
            }
            if (left > 0 && root != null) {
                left = toNetwork(location, root, template, left);
            }
        }
        set(location, left > 0 ? reg : null, left);
        register(location, null);
        if (left > 0) {
            player.sendMessage(text("inventory-full"));
        }
    }
}
