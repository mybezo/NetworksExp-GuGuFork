package com.ytdd9527.networksexpansion.core.machines;

import io.github.sefiraat.networks.network.NetworkRoot;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The results a network had no room for, kept in the data of the block (so they survive a restart and go with the
 * item when the case is broken) and sent again later. Nothing is dropped or deleted.
 */
final class CasePending {

    static final String KEY = "case_pending";

    record Entry(@NotNull ItemStack item, int count) {
    }

    private CasePending() {
    }

    static @NotNull List<Entry> read(@NotNull Location location) {
        final List<Entry> list = new ArrayList<>();
        final String value = CaseData.get(location, KEY);
        if (value.isEmpty()) {
            return list;
        }
        for (String part : value.split(";")) {
            final int at = part.indexOf(':');
            if (at <= 0) {
                continue;
            }
            try {
                final ItemStack item = ItemStack.deserializeBytes(Base64.getDecoder().decode(part.substring(0, at)));
                final int count = Integer.parseInt(part.substring(at + 1));
                if (count > 0) {
                    list.add(new Entry(item, count));
                }
            } catch (IllegalArgumentException | RuntimeException ignored) {
                // a broken entry is dropped
            }
        }
        return list;
    }

    static void write(@NotNull Location location, @NotNull List<Entry> entries) {
        final StringBuilder value = new StringBuilder();
        for (Entry entry : entries) {
            if (entry.count() > 0) {
                value.append(Base64.getEncoder().encodeToString(entry.item().asOne().serializeAsBytes()))
                    .append(':').append(entry.count()).append(';');
            }
        }
        com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils.setData(location, KEY, value.toString());
    }

    static int total(@NotNull Location location) {
        return read(location).stream().mapToInt(Entry::count).sum();
    }

    static void add(@NotNull Location location, @NotNull ItemStack item, int count) {
        final List<Entry> list = read(location);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).item().isSimilar(item)) {
                list.set(i, new Entry(list.get(i).item(), list.get(i).count() + count));
                write(location, list);
                return;
            }
        }
        list.add(new Entry(item.asOne(), count));
        write(location, list);
    }

    /** sends what is waiting to the network, what does not fit stays */
    static void deliver(@NotNull Location location, @NotNull NetworkRoot root) {
        final List<Entry> list = read(location);
        if (list.isEmpty()) {
            return;
        }
        final List<Entry> rest = new ArrayList<>();
        for (Entry entry : list) {
            int left = entry.count();
            final int stack = entry.item().getMaxStackSize();
            while (left > 0) {
                final ItemStack part = entry.item().asQuantity(Math.min(stack, left));
                final int size = part.getAmount();
                root.addItemStack(location, part);
                left -= size - part.getAmount();
                if (part.getAmount() > 0) {
                    break;
                }
            }
            if (left > 0) {
                rest.add(new Entry(entry.item(), left));
            }
        }
        write(location, rest);
    }
}
