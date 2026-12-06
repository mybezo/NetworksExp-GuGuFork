package com.ytdd9527.networksexpansion.core.machines;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.sefiraat.networks.utils.Keys;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the contents of a case in the item it drops, like the quantum storage: the data of the block is written
 * into the item when the block is broken and back into the block when the item is placed, so a case with
 * thousands of machines never throws them on the ground.
 */
final class CaseData {

    private static final NamespacedKey KEY = Keys.newKey("case_data");

    private CaseData() {
    }

    /** the stored value of a key, empty if there is none */
    static @NotNull String get(@NotNull Location location, @NotNull String key) {
        final String value = StorageCacheUtils.getData(location, key);
        return value == null ? "" : value;
    }

    /** adds to a number kept in the block data (statistics) */
    static void addLong(@NotNull Location location, @NotNull String key, long delta) {
        if (delta == 0) {
            return;
        }
        long value = 0;
        try {
            value = Long.parseLong(get(location, key));
        } catch (NumberFormatException ignored) {
            // starts at 0
        }
        StorageCacheUtils.setData(location, key, Long.toString(Math.max(0, value + delta)));
    }

    static long getLong(@NotNull Location location, @NotNull String key) {
        try {
            return Long.parseLong(get(location, key));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * @return the item to drop with the data of {@code keys} and {@code summary} as its lore, or {@code null} if
     *     the case holds nothing and drops as usual
     */
    static @Nullable ItemStack pack(
        @NotNull ItemStack base, @NotNull Location location, @NotNull List<String> keys, @NotNull List<String> summary) {
        final StringBuilder data = new StringBuilder();
        boolean any = false;
        for (String key : keys) {
            final String value = get(location, key);
            if (!value.isEmpty() && !value.equals("0")) {
                any = true;
            }
            data.append(key).append('=').append(value.replace('\n', ' ')).append('\n');
        }
        if (!any) {
            return null;
        }

        final ItemStack item = base.clone();
        final ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return null;
        }
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, data.toString());
        final List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
        lore.add("");
        lore.addAll(summary);
        meta.setLore(lore);
        item.setItemMeta(meta);
        return item;
    }

    /** writes the data of a placed item into the block, if the item holds any */
    static void unpack(@Nullable ItemStack placed, @NotNull Location location) {
        if (placed == null || !placed.hasItemMeta()) {
            return;
        }
        final String data = placed.getItemMeta().getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if (data == null) {
            return;
        }
        for (String line : data.split("\n")) {
            final int at = line.indexOf('=');
            if (at > 0) {
                StorageCacheUtils.setData(location, line.substring(0, at), line.substring(at + 1));
            }
        }
    }
}
