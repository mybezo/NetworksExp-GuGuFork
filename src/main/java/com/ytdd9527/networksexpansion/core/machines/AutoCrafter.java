package com.ytdd9527.networksexpansion.core.machines;

import com.balugaq.netex.api.enums.CraftType;
import com.balugaq.netex.api.enums.FeedbackType;
import com.balugaq.netex.api.helpers.Icon;
import com.balugaq.netex.api.interfaces.CraftTyped;
import com.balugaq.netex.api.interfaces.SoftCellBannable;
import com.balugaq.netex.utils.BlockMenuUtil;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.ytdd9527.networksexpansion.core.items.Blueprint;
import com.ytdd9527.networksexpansion.core.managers.TickIntervalManager;
import io.github.sefiraat.networks.NetworkStorage;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.NodeDefinition;
import io.github.sefiraat.networks.network.NodeType;
import io.github.sefiraat.networks.network.stackcaches.BlueprintInstance;
import io.github.sefiraat.networks.network.stackcaches.ItemRequest;
import io.github.sefiraat.networks.slimefun.network.NetworkObject;
import io.github.sefiraat.networks.utils.Keys;
import io.github.sefiraat.networks.utils.StackUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.libraries.dough.protection.Interaction;
import me.mrCookieSlime.Slimefun.Objects.handlers.BlockTicker;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

@SuppressWarnings("DuplicatedCode")
public class AutoCrafter extends NetworkObject implements SoftCellBannable, CraftTyped {
    public static final int BLUEPRINT_SLOT = 10;
    public static final int OUTPUT_SLOT = 16;
    public static final Map<Location, BlueprintInstance> INSTANCE_MAP = new HashMap<>();
    private static final int[] BACKGROUND_SLOTS = new int[]{3, 4, 5, 12, 13, 14, 21, 22, 23};
    private static final int[] BLUEPRINT_BACKGROUND = new int[]{0, 1, 2, 9, 11, 18, 19, 20};
    private static final int[] OUTPUT_BACKGROUND = new int[]{6, 7, 8, 15, 17, 24, 25, 26};
    protected final int chargePerCraft;
    protected final boolean withholding;
    protected final @Nullable CraftType craftType;

    public AutoCrafter(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        int chargePerCraft,
        boolean withholding) {
        this(itemGroup, item, recipeType, recipe, chargePerCraft, withholding, null);
    }

    /**
     * @param craftType the only blueprint type this crafter accepts; {@code null} accepts every blueprint type
     */
    public AutoCrafter(
        @NotNull ItemGroup itemGroup,
        @NotNull SlimefunItemStack item,
        @NotNull RecipeType recipeType,
        ItemStack @NotNull [] recipe,
        int chargePerCraft,
        boolean withholding,
        @Nullable CraftType craftType) {
        super(itemGroup, item, recipeType, recipe, NodeType.CRAFTER);
        this.craftType = craftType;

        this.chargePerCraft = chargePerCraft;
        this.withholding = withholding;

        if (usesBlueprintSlot()) {
            this.getSlotsToDrop().add(BLUEPRINT_SLOT);
        }
        if (outputSlot() >= 0) {
            this.getSlotsToDrop().add(outputSlot());
        }

        addItemHandler(new BlockTicker() {
            @Override
            public boolean isSynchronized() {
                return false;
            }

            @Override
            public void tick(@NotNull Block block, SlimefunItem slimefunItem, @NotNull SlimefunBlockData data) {
                if (TickIntervalManager.shouldSkip(slimefunItem)) {
                    return;
                }
                BlockMenu blockMenu = data.getBlockMenu();
                if (blockMenu != null) {
                    addToRegistry(block);
                    craftPreFlight(blockMenu);
                }
            }
        });
    }

    public static void updateCache(@NotNull BlockMenu blockMenu) {
        AutoCrafter.INSTANCE_MAP.remove(blockMenu.getLocation());
    }

    protected void craftPreFlight(@NotNull BlockMenu blockMenu) {
        final CraftContext context = prepare(blockMenu, true);
        if (context == null) {
            return;
        }

        if (tryCraft(blockMenu, context.instance(), context.root(), context.blueprintAmount(), context.output())) {
            context.root().removeRootPower(this.chargePerCraft);
        }
    }

    /**
     * Everything that has to be true before a craft: network, blueprint, power and room in the output.
     *
     * @param checkPower whether the network must hold {@code chargePerCraft} (a crafter that already paid for the
     *                   craft skips it)
     * @return the checked state, or {@code null} after sending the feedback of the first thing that is missing
     */
    protected @Nullable CraftContext prepare(@NotNull BlockMenu blockMenu, boolean checkPower) {
        return prepare(blockMenu, checkPower, null, null);
    }

    /**
     * @param knownBlueprint the blueprint a caller already read, with {@code knownInstance} its recipe: as long as
     *                       the blueprint in the slot is still the same item the slow reading of the blueprint
     *                       is skipped
     */
    protected @Nullable CraftContext prepare(
        @NotNull BlockMenu blockMenu,
        boolean checkPower,
        @Nullable ItemStack knownBlueprint,
        @Nullable BlueprintInstance knownInstance) {
        return prepare(blockMenu, checkPower, knownBlueprint, knownInstance, 0);
    }

    /**
     * @param forcedAmount how many crafts to prepare for, or 0 to take it from the blueprints in the slot (a crafter
     *                     that was already paid for a number of crafts must not craft more if the stack grew since)
     */
    protected @Nullable CraftContext prepare(
        @NotNull BlockMenu blockMenu,
        boolean checkPower,
        @Nullable ItemStack knownBlueprint,
        @Nullable BlueprintInstance knownInstance,
        int forcedAmount) {

        releaseCache(blockMenu);

        final NodeDefinition definition = NetworkStorage.getNode(blockMenu.getLocation());

        if (definition == null || definition.getNode() == null) {
            sendFeedback(blockMenu.getLocation(), FeedbackType.NO_NETWORK_FOUND);
            return null;
        }

        final NetworkRoot root = definition.getNode().getRoot();

        if (checkSoftCellBan(blockMenu.getLocation(), root)) {
            return null;
        }

        if (!withholding && outputSlot() >= 0) {
            final ItemStack stored = blockMenu.getItemInSlot(outputSlot());
            if (stored != null && stored.getType() != Material.AIR) {
                root.addItemStack(blockMenu.getLocation(), stored);
            }
        }

        final ItemStack blueprint = blockMenu.getItemInSlot(BLUEPRINT_SLOT);

        if (blueprint == null || blueprint.getType() == Material.AIR) {
            sendFeedback(blockMenu.getLocation(), FeedbackType.NO_BLUEPRINT_FOUND);
            return null;
        }

        if (checkPower) {
            final long networkCharge = root.getRootPower();

            if (networkCharge < this.chargePerCraft) {
                sendFeedback(blockMenu.getLocation(), FeedbackType.NOT_ENOUGH_POWER);
                return null;
            }
        }

        BlueprintInstance instance;
        boolean known = false;
        if (knownInstance != null && knownBlueprint != null && blueprint.isSimilar(knownBlueprint)) {
            known = true;
            instance = knownInstance;
        } else {
            final SlimefunItem item = SlimefunItem.getByItem(blueprint);

            if (!isValidBlueprint(item)) {
                sendFeedback(blockMenu.getLocation(), FeedbackType.INVALID_BLUEPRINT);
                return null;
            }

            instance = AutoCrafter.INSTANCE_MAP.get(blockMenu.getLocation());
        }

        if (instance == null) {
            final ItemMeta blueprintMeta = blueprint.getItemMeta();
            BlueprintInstance instance2 = Keys.getBlueprintInstance(blueprintMeta);
            if (instance2 == null) {
                sendFeedback(blockMenu.getLocation(), FeedbackType.NO_BLUEPRINT_INSTANCE_FOUND);
                return null;
            }

            if (instance2 == BlueprintInstance.INVALID) {
                sendFeedback(blockMenu.getLocation(), FeedbackType.BROKEN_BLUEPRINT);
                return null;
            }

            setCache(blockMenu, instance2);
            instance = instance2;
        }

        if (!known && !acceptsInstance(instance)) {
            sendFeedback(blockMenu.getLocation(), FeedbackType.INVALID_BLUEPRINT);
            return null;
        }

        final ItemStack output = outputSlot() >= 0 ? blockMenu.getItemInSlot(outputSlot()) : null;
        int blueprintAmount = forcedAmount > 0 ? forcedAmount : canBlueprintStack() ? blueprint.getAmount() : 1;

        ItemStack targetOutput = instance.getItemStack();
        if (output != null
            && output.getType() != Material.AIR
            && targetOutput != null
            && (output.getAmount() + targetOutput.getAmount() * blueprintAmount > output.getMaxStackSize()
            || !StackUtils.itemsMatch(targetOutput, output))) {
            sendFeedback(blockMenu.getLocation(), FeedbackType.OUTPUT_FULL);
            return null;
        }

        return new CraftContext(root, instance, blueprintAmount, output, blueprint);
    }

    protected record CraftContext(
        @NotNull NetworkRoot root,
        @NotNull BlueprintInstance instance,
        int blueprintAmount,
        @Nullable ItemStack output,
        @NotNull ItemStack blueprint) {
    }

    @SuppressWarnings("DataFlowIssue")
    protected boolean tryCraft(
        @NotNull BlockMenu blockMenu,
        @NotNull BlueprintInstance instance,
        @NotNull NetworkRoot root,
        int blueprintAmount,
        @Nullable ItemStack existing) {
        if (!hasIngredients(blockMenu, instance, root, blueprintAmount)) {
            return false;
        }

        ItemStack[] fetcheds = new ItemStack[instance.getRecipeItems().length];

        // Then fetch the actual items
        for (int i = 0; i < instance.getRecipeItems().length; i++) {
            final ItemStack requested = instance.getRecipeItems()[i];
            if (requested != null) {
                final ItemStack fetched = root.getItemStack(
                    blockMenu.getLocation(), new ItemRequest(requested, requested.getAmount() * blueprintAmount));
                fetcheds[i] = fetched;
                if (fetched == null || fetched.getAmount() < requested.getAmount() * blueprintAmount) {
                    returnItems(root, fetcheds, blockMenu);
                    return false;
                }
            }
        }

        // Push item
        final Location location = blockMenu.getLocation().clone().add(0.5, 1.1, 0.5);
        if (root.isDisplayParticles()) {
            location.getWorld().spawnParticle(Particle.WAX_OFF, location, 0, 0, 4, 0);
        }

        ItemStack crafted = instance.getItemStack().clone();

        crafted.setAmount(crafted.getAmount() * blueprintAmount);

        if (crafted.getAmount() > crafted.getMaxStackSize()) {
            returnItems(root, fetcheds, blockMenu);
            sendFeedback(blockMenu.getLocation(), FeedbackType.RESULT_IS_TOO_LARGE);
            return false;
        }

        if (!withholding && existing != null && existing.getType() != Material.AIR) {
            root.addItemStack(blockMenu.getLocation(), crafted);
        }
        if (crafted != null && crafted.getType() != Material.AIR) {
            BlockMenuUtil.pushItem(blockMenu, crafted, outputSlot());
        }
        sendFeedback(blockMenu.getLocation(), FeedbackType.WORKING);
        return true;
    }

    /**
     * Whether the network holds every ingredient of the blueprint, sending feedback if not.
     */
    protected boolean hasIngredients(
        @NotNull BlockMenu blockMenu,
        @NotNull BlueprintInstance instance,
        @NotNull NetworkRoot root,
        int blueprintAmount) {
        HashMap<ItemStack, Integer> requiredItems = new HashMap<>();
        for (int i = 0; i < instance.getRecipeItems().length; i++) {
            final ItemStack requested = instance.getRecipeItems()[i];
            if (requested != null) {
                requiredItems.merge(requested, requested.getAmount() * blueprintAmount, Integer::sum);
            }
        }

        for (Map.Entry<ItemStack, Integer> entry : requiredItems.entrySet()) {
            if (!root.contains(new ItemRequest(entry.getKey(), entry.getValue()))) {
                sendFeedback(blockMenu.getLocation(), FeedbackType.NOT_ENOUGH_ITEMS_IN_NETWORK);
                return false;
            }
        }
        return true;
    }

    protected void returnItems(
        @NotNull NetworkRoot root, @Nullable ItemStack @NotNull [] inputs, @NotNull BlockMenu blockMenu) {
        for (ItemStack input : inputs) {
            if (input != null) {
                root.addItemStack(blockMenu.getLocation(), input);
            }
        }
    }

    public void releaseCache(@NotNull BlockMenu blockMenu) {
        INSTANCE_MAP.remove(blockMenu.getLocation());
    }

    public void setCache(@NotNull BlockMenu blockMenu, @NotNull BlueprintInstance blueprintInstance) {
        if (!blockMenu.hasViewer()) {
            INSTANCE_MAP.putIfAbsent(blockMenu.getLocation().clone(), blueprintInstance);
        }
    }

    @Override
    public void postRegister() {
        new BlockMenuPreset(this.getId(), this.getItemName()) {

            @Override
            public void init() {
                drawBackground(BACKGROUND_SLOTS);
                drawBackground(Icon.BLUEPRINT_BACKGROUND_STACK, BLUEPRINT_BACKGROUND);
                drawBackground(Icon.OUTPUT_BACKGROUND_STACK, OUTPUT_BACKGROUND);
                initMenu(this);
            }

            @Override
            public void newInstance(@NotNull BlockMenu menu, @NotNull Block b) {
                newMenuInstance(menu, b);
                menu.addMenuOpeningHandler(p -> releaseCache(menu));
                menu.addMenuCloseHandler(p -> releaseCache(menu));
                if (usesBlueprintSlot()) {
                    menu.addMenuClickHandler(BLUEPRINT_SLOT, (player, slot, clickedItem, clickAction) -> {
                        releaseCache(menu);
                        return true;
                    });
                }
            }

            @Override
            public boolean canOpen(@NotNull Block block, @NotNull Player player) {
                return player.hasPermission("slimefun.inventory.bypass")
                    || (this.getSlimefunItem().canUse(player, false)
                    && Slimefun.getProtectionManager()
                    .hasPermission(player, block.getLocation(), Interaction.INTERACT_BLOCK));
            }

            @Override
            public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
                if (AutoCrafter.this.withholding && flow == ItemTransportFlow.WITHDRAW) {
                    return new int[]{outputSlot()};
                }
                return new int[0];
            }
        };
    }

    /** Whether the left slot holds a blueprint (a crafter with another use for it returns false). */
    protected boolean usesBlueprintSlot() {
        return true;
    }

    /**
     * The network of a crafter that does not read a blueprint: checks the network and the soft cell ban, and
     * moves what is stored in the output slot into the network.
     *
     * @return the root, or {@code null} after sending the feedback of what is missing
     */
    protected @Nullable NetworkRoot connect(@NotNull BlockMenu blockMenu) {
        final NodeDefinition definition = NetworkStorage.getNode(blockMenu.getLocation());
        if (definition == null || definition.getNode() == null) {
            sendFeedback(blockMenu.getLocation(), FeedbackType.NO_NETWORK_FOUND);
            return null;
        }
        final NetworkRoot root = definition.getNode().getRoot();
        if (checkSoftCellBan(blockMenu.getLocation(), root)) {
            return null;
        }
        if (outputSlot() >= 0) {
            final ItemStack stored = blockMenu.getItemInSlot(outputSlot());
            if (stored != null && stored.getType() != Material.AIR) {
                root.addItemStack(blockMenu.getLocation(), stored);
            }
        }
        return root;
    }

    /**
     * Drops an item above the block. The crafters tick off the main thread, where spawning an item throws, so it
     * is scheduled; an error from a tick would also make Slimefun disable the block after a few of them.
     */
    protected static void dropSoon(@NotNull Location location, @NotNull ItemStack item) {
        if (location.getWorld() == null) {
            return;
        }
        final Location at = location.clone().add(0.5, 1.1, 0.5);
        org.bukkit.Bukkit.getScheduler().runTask(
            io.github.sefiraat.networks.Networks.getInstance(), () -> at.getWorld().dropItemNaturally(at, item));
    }

    /** The slot that holds the result when the network is full, a crafter with its own layout can move it ({@code -1}: none). */
    protected int outputSlot() {
        return OUTPUT_SLOT;
    }

    /**
     * Lets a crafter add its own slots to the menu, called once when the menu is created.
     */
    protected void initMenu(@NotNull BlockMenuPreset preset) {
    }

    /**
     * Lets a crafter set up its own slots every time a menu is opened for a placed block.
     */
    protected void newMenuInstance(@NotNull BlockMenu menu, @NotNull Block block) {
    }

    /**
     * Lets a crafter refuse the recipe of a blueprint, for example one that makes an item the crafter must not make.
     */
    protected boolean acceptsInstance(@NotNull BlueprintInstance instance) {
        return true;
    }

    public boolean isValidBlueprint(SlimefunItem item) {
        if (!(item instanceof Blueprint blueprint)) {
            return false;
        }
        // Type-specific crafters only accept blueprints of their own type
        return this.craftType == null || blueprint.craftType() == this.craftType;
    }

    @Override
    public @NotNull CraftType craftType() {
        return this.craftType == null ? CraftType.CRAFTING : this.craftType;
    }

    public boolean canBlueprintStack() {
        return false;
    }
}
