package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.utils.Lang;
import io.github.thebusybiscuit.slimefun4.libraries.dough.items.CustomItemStack;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/** What the two cases share: the status panel, the pause button, the statistics and the waiting time. */
final class CasePanel {

    static final int STATUS_SLOT = 4;
    static final int PAUSE_SLOT = 20;
    static final int DELIVERY_SLOT = 22;

    static final String PAUSED_KEY = "case_paused";
    static final String STAT_ITEMS_KEY = "case_stat_items";
    static final String STAT_ENERGY_KEY = "case_stat_energy";

    enum Status { IDLE, WORKING, PAUSED, NO_MACHINES, NO_BLUEPRINT, INVALID_BLUEPRINT, NO_INPUT, NO_INGREDIENTS,
        NO_POWER, NO_NETWORK, WAITING }

    private CasePanel() {
    }

    private static @NotNull String text(@NotNull String prefix, @NotNull String key) {
        return Lang.getString("messages." + prefix + "." + key);
    }

    /** the panel in the top middle: what the case does now, and what it made so far */
    static @NotNull ItemStack statusIcon(
        @NotNull String prefix, @NotNull Status status, long a, long b, @NotNull Location location) {
        final String name;
        final Material material;
        final List<String> lore = new ArrayList<>();
        switch (status) {
            case WORKING -> {
                material = Material.LIGHT_BLUE_STAINED_GLASS_PANE;
                name = String.format(text(prefix, "status-working"), a);
            }
            case PAUSED -> {
                material = Material.YELLOW_STAINED_GLASS_PANE;
                name = text(prefix, "status-paused");
            }
            case NO_MACHINES -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-no-machines");
            }
            case NO_BLUEPRINT -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-no-blueprint");
            }
            case INVALID_BLUEPRINT -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-invalid-blueprint");
            }
            case NO_INPUT -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-no-input");
            }
            case NO_INGREDIENTS -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-no-ingredients");
            }
            case NO_NETWORK -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-no-network");
            }
            case NO_POWER -> {
                material = Material.RED_STAINED_GLASS_PANE;
                name = text(prefix, "status-no-power");
                lore.add(String.format(text(prefix, "status-no-power-info"), a, b));
            }
            case WAITING -> {
                material = Material.ORANGE_STAINED_GLASS_PANE;
                name = text(prefix, "status-waiting");
                lore.add(String.format(text(prefix, "status-waiting-info"), a));
            }
            default -> {
                material = Material.GRAY_STAINED_GLASS_PANE;
                name = text(prefix, "status-idle");
            }
        }
        final long produced = CaseData.getLong(location, STAT_ITEMS_KEY);
        final long energy = CaseData.getLong(location, STAT_ENERGY_KEY);
        if (produced > 0 || energy > 0) {
            lore.add("");
            lore.add(String.format(text(prefix, "stat-produced"), produced));
            lore.add(String.format(text(prefix, "stat-energy"), energy));
        }
        return new CustomItemStack(material, name, lore.toArray(new String[0]));
    }

    static boolean isPaused(@NotNull Location location) {
        return !CaseData.get(location, PAUSED_KEY).isEmpty();
    }

    /** flips the pause, returns whether the case is paused now */
    static boolean togglePause(@NotNull Location location) {
        final boolean paused = !isPaused(location);
        com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils.setData(
            location, PAUSED_KEY, paused ? "1" : "");
        return paused;
    }

    static @NotNull ItemStack pauseIcon(@NotNull String prefix, boolean paused) {
        return paused
            ? new CustomItemStack(Material.RED_DYE, text(prefix, "pause-paused"), text(prefix, "pause-hint-resume"))
            : new CustomItemStack(Material.LIME_DYE, text(prefix, "pause-running"), text(prefix, "pause-hint-pause"));
    }

    static void addStats(@NotNull Location location, long items, long energy) {
        CaseData.addLong(location, STAT_ITEMS_KEY, items);
        CaseData.addLong(location, STAT_ENERGY_KEY, energy);
    }

    /** ticks to wait after a failed attempt: a case that has been idle for a minute looks less often */
    static int backoff(int fails, boolean viewed) {
        return viewed || fails < 12 ? MachineCase.RETRY_TICKS : MachineCase.RETRY_TICKS * 2;
    }
}
