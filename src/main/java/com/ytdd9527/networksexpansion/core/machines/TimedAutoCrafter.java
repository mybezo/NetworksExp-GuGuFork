package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.CraftType;
import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.api.helpers.SupportedSupremeRecipes;
import com.balugaq.netex.utils.SpeedHook;
import com.ytdd9527.networksexpansion.core.managers.TimedCrafterStats;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.stackcaches.BlueprintInstance;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An {@link AutoCrafter} that takes a fixed time per craft instead of crafting on every tick, so a machine that
 * is normally a standalone block can be fed by the network without separate pushers and grabbers.
 *
 * <p>A craft goes through three steps and only the first and the last touch the network:</p>
 * <ol>
 *     <li><b>start</b> checks the blueprint, the output and that the network holds the ingredients, then takes the
 *     energy of the whole craft (it does not depend on the speed);</li>
 *     <li><b>wait</b> counts the ticks, which is only an integer decrement;</li>
 *     <li><b>finish</b> takes the ingredients and delivers the result. The ingredients are taken here and not at the
 *     start, so a restart in the middle of a craft never loses items.</li>
 * </ol>
 *
 * <p>The duration is {@code seconds} in the recipe and goes through the machine speed service ({@code
 * machine-speed.yml}, {@code /sf tick speed}) like the standalone machines. A crafter that finds nothing to do
 * waits {@link #RETRY_TICKS} ticks before looking at the network again.</p>
 */
public class TimedAutoCrafter extends AutoCrafter {

    /** Slimefun ticks (0.5 s) to wait before looking at the network again after a failed attempt. */
    public static final int RETRY_TICKS = 10;

    private static final class State {
        /** ticks left of the current craft, only valid while {@link #working} */
        int remaining;
        /** ticks to wait before the next network access */
        int idle;
        /** the craft is paid for and runs or waits to be delivered */
        boolean working;
        /** the blueprint of the running craft and its recipe, so it is not read again when the craft ends */
        @Nullable ItemStack blueprint;
        @Nullable BlueprintInstance instance;
        /** the number of crafts that was paid for */
        int amount = 1;
    }

    private final Map<Location, State> states = new ConcurrentHashMap<>();
    private final int seconds;
    private final @Nullable String recipeMachineId;
    private final @NotNull String speedId;

    public TimedAutoCrafter(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        int chargePerCraft,
        int seconds,
        @Nullable CraftType craftType,
        @Nullable String recipeMachineId) {
        this(itemGroup, item, recipeType, recipe, chargePerCraft, seconds, craftType, recipeMachineId, null);
    }

    /**
     * @param speedId the id used in {@code machine-speed.yml}, the id of the item if {@code null} (a stronger version
     *                of a crafter uses the id of the first one, so both always have the same speed)
     */
    public TimedAutoCrafter(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        int chargePerCraft,
        int seconds,
        @Nullable CraftType craftType,
        @Nullable String recipeMachineId,
        @Nullable String speedId) {
        super(itemGroup, item, recipeType, recipe, chargePerCraft, false, craftType);
        this.seconds = Math.max(1, seconds);
        this.recipeMachineId = recipeMachineId;
        this.speedId = speedId == null ? item.getItemId() : speedId;
    }

    /**
     * Only the items that the machine with {@code recipeMachineId} makes can be crafted here (every blueprint is
     * accepted if the crafter has no such machine).
     */
    @Override
    protected boolean acceptsInstance(@NotNull BlueprintInstance instance) {
        if (recipeMachineId == null) {
            return true;
        }
        final ItemStack result = instance.getItemStack();
        final SlimefunItem resultItem = result == null ? null : SlimefunItem.getByItem(result);
        return resultItem != null && SupportedSupremeRecipes.outputsOf(recipeMachineId).contains(resultItem.getId());
    }

    @Override
    public void postRegister() {
        super.postRegister();
        SpeedHook.register(speedId);
    }

    @Override
    protected void craftPreFlight(@NotNull BlockMenu blockMenu) {
        final long begin = System.nanoTime();
        final TimedCrafterStats.Kind kind = tickCraft(blockMenu);
        TimedCrafterStats.record(kind, System.nanoTime() - begin);
    }

    private TimedCrafterStats.Kind tickCraft(@NotNull BlockMenu blockMenu) {
        final State state = states.computeIfAbsent(blockMenu.getLocation().clone(), TimedAutoCrafter::newState);

        if (state.idle > 0) {
            state.idle--;
            return TimedCrafterStats.Kind.IDLE;
        }

        if (state.working) {
            if (state.remaining > 0) {
                state.remaining--;
            }
            if (state.remaining > 0) {
                return TimedCrafterStats.Kind.COUNT;
            }
            if (!finish(blockMenu, state)) {
                state.idle = RETRY_TICKS;
                return TimedCrafterStats.Kind.FAIL;
            }
            state.working = false;
            return TimedCrafterStats.Kind.FINISH;
        }

        if (!start(blockMenu, state)) {
            state.idle = RETRY_TICKS;
            return TimedCrafterStats.Kind.FAIL;
        }
        return TimedCrafterStats.Kind.START;
    }

    private boolean start(@NotNull BlockMenu blockMenu, @NotNull State state) {
        final CraftContext context = prepare(blockMenu, false);
        if (context == null) {
            return false;
        }

        // the energy of every craft of the stack, whatever the speed is
        final long charge = (long) this.chargePerCraft * context.blueprintAmount();
        if (context.root().getRootPower() < charge) {
            sendFeedback(blockMenu.getLocation(), FeedbackType.NOT_ENOUGH_POWER);
            return false;
        }

        if (!hasIngredients(blockMenu, context.instance(), context.root(), context.blueprintAmount())) {
            return false;
        }

        state.blueprint = context.blueprint().clone();
        state.instance = context.instance();
        state.amount = context.blueprintAmount();
        context.root().removeRootPower(charge);
        // two ticks per second, the same conversion the machine recipes use
        state.remaining = Math.max(1, SpeedHook.ticks(speedId, seconds * 2));
        state.working = true;
        sendFeedback(blockMenu.getLocation(), FeedbackType.WORKING);
        return true;
    }

    private boolean finish(@NotNull BlockMenu blockMenu, @NotNull State state) {
        // the energy was paid when the craft started
        final CraftContext context = prepare(blockMenu, false, state.blueprint, state.instance, state.amount);
        if (context == null) {
            return false;
        }

        final NetworkRoot root = context.root();
        return tryCraft(blockMenu, context.instance(), root, context.blueprintAmount(), context.output());
    }

    /**
     * Spreads the first look at the network of crafters that are placed together over several ticks.
     */
    private static State newState(@NotNull Location location) {
        final State state = new State();
        state.idle = Math.floorMod(location.hashCode(), RETRY_TICKS);
        return state;
    }
}
