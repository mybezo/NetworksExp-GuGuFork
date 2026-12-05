package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.utils.SpeedHook;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AContainer;
import org.jetbrains.annotations.NotNull;

/** The duration and the energy of one operation of a machine, read from the machine itself. */
final class MachineTiming {

    private MachineTiming() {
    }

    /** ticks one craft takes in the machine: its own time, the speed of machine-speed.yml and its processing speed */
    static int ticksOf(@NotNull SlimefunItem machine) {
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
    static long chargeOf(@NotNull SlimefunItem machine, int ticks) {
        return machine instanceof AContainer container ? (long) container.getEnergyConsumption() * ticks : 0L;
    }
}
