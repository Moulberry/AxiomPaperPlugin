package com.moulberry.axiom.integration;

import com.moulberry.axiom.AxiomPaper;
import com.moulberry.axiom.integration.plotsquared.PlotSquaredIntegration;
import com.moulberry.axiom.integration.worldguard.WorldGuardIntegration;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

public class Integration {

    public interface CustomIntegration {
        boolean canBreakBlock(Player player, Block block);
        boolean canPlaceBlock(Player player, org.bukkit.Location loc);
        SectionPermissionChecker checkSection(Player player, World world, int cx, int cy, int cz);
    }

    /**
     * Receives every block change Axiom applies, so third-party plugins can audit or log edits.
     *
     * <p>States are raw NMS block states: convert with {@code CraftBlockData.fromData(...)} if you
     * need a Bukkit {@code BlockData}. Callbacks run on the server thread, inside Axiom's write loop,
     * so implementations should be cheap and should batch anything that hits a database.</p>
     */
    public interface BlockChangeListener {
        void blockChanged(Player player, World world, int x, int y, int z, BlockState oldState, BlockState newState);
    }

    private static final Map<String, BlockChangeListener> blockChangeListenersByPlugin = new LinkedHashMap<>();

    private static volatile BlockChangeListener[] blockChangeListeners = new BlockChangeListener[0];

    private static final CustomIntegration NO_OP_CUSTOM_INTEGRATION = new CustomIntegration() {
        @Override
        public boolean canBreakBlock(Player player, Block block) {
            return true;
        }

        @Override
        public boolean canPlaceBlock(Player player, Location loc) {
            return true;
        }

        @Override
        public SectionPermissionChecker checkSection(Player player, World world, int cx, int cy, int cz) {
            return SectionPermissionChecker.ALL_ALLOWED;
        }
    };

    private static CustomIntegration customIntegration = NO_OP_CUSTOM_INTEGRATION;
    private static final Map<String, CustomIntegration> customIntegrationsByPlugin = new LinkedHashMap<>();

    public static void registerCustomIntegration(Plugin plugin, CustomIntegration custom) {
        customIntegrationsByPlugin.put(plugin.getName(), custom);

        customIntegration = NO_OP_CUSTOM_INTEGRATION;

        for (CustomIntegration integration : customIntegrationsByPlugin.values()) {
            if (customIntegration == NO_OP_CUSTOM_INTEGRATION) {
                customIntegration = integration;
            } else {
                CustomIntegration nextIntegrationInChain = customIntegration;
                customIntegration = new CustomIntegration() {
                    @Override
                    public boolean canBreakBlock(Player player, Block block) {
                        return integration.canBreakBlock(player, block) && nextIntegrationInChain.canBreakBlock(player, block);
                    }

                    @Override
                    public boolean canPlaceBlock(Player player, Location loc) {
                        return integration.canPlaceBlock(player, loc) && nextIntegrationInChain.canPlaceBlock(player, loc);
                    }

                    @Override
                    public SectionPermissionChecker checkSection(Player player, World world, int cx, int cy, int cz) {
                        SectionPermissionChecker one = integration.checkSection(player, world, cx, cy, cz);
                        SectionPermissionChecker two = nextIntegrationInChain.checkSection(player, world, cx, cy, cz);

                        return SectionPermissionChecker.combine(one, two);
                    }
                };
            }
        }
    }

    /**
     * Register a listener that receives every block change Axiom applies.
     *
     * @param plugin The plugin registering the listener
     * @param listener The listener
     */
    public static void registerBlockChangeListener(Plugin plugin, BlockChangeListener listener) {
        synchronized (blockChangeListenersByPlugin) {
            blockChangeListenersByPlugin.put(plugin.getName(), listener);
            blockChangeListeners = blockChangeListenersByPlugin.values().toArray(new BlockChangeListener[0]);
        }
    }

    /**
     * Unregister the listener registered by the given plugin.
     *
     * @param plugin The plugin that registered the listener
     */
    public static void unregisterBlockChangeListener(Plugin plugin) {
        synchronized (blockChangeListenersByPlugin) {
            if (blockChangeListenersByPlugin.remove(plugin.getName()) == null) {
                return;
            }

            blockChangeListeners = blockChangeListenersByPlugin.values().toArray(new BlockChangeListener[0]);
        }
    }

    /**
     * Whether any plugin is currently listening for block changes.
     *
     * @return True if at least one listener is registered
     */
    public static boolean hasBlockChangeListeners() {
        return blockChangeListeners.length > 0;
    }

    /**
     * Notify all registered listeners of a block change.
     *
     * @param player The player performing the edit
     * @param world The world being edited
     * @param x The block x coordinate
     * @param y The block y coordinate
     * @param z The block z coordinate
     * @param oldState The previous block state
     * @param newState The new block state
     */
    public static void blockChanged(Player player, World world, int x, int y, int z, BlockState oldState, BlockState newState) {
        BlockChangeListener[] listeners = blockChangeListeners;
        if (listeners.length == 0) {
            return;
        }

        for (BlockChangeListener listener : listeners) {
            try {
                listener.blockChanged(player, world, x, y, z, oldState, newState);
            } catch (Throwable t) {
                AxiomPaper.PLUGIN.getLogger().log(Level.SEVERE, "Block change listener threw an exception", t);
            }
        }
    }

    public static boolean canBreakBlock(Player player, Block block) {
        if (player.hasPermission("axiomadmin.bypass_region_checks")) {
            return true;
        }

        return PlotSquaredIntegration.canBreakBlock(player, block) && WorldGuardIntegration.canBreakBlock(player, block.getLocation()) && customIntegration.canBreakBlock(player, block);
    }

    public static boolean canPlaceBlock(Player player, org.bukkit.Location loc) {
        if (player.hasPermission("axiomadmin.bypass_region_checks")) {
            return true;
        }

        return PlotSquaredIntegration.canPlaceBlock(player, loc) && WorldGuardIntegration.canPlaceBlock(player, loc) && customIntegration.canPlaceBlock(player, loc);
    }

    public static SectionPermissionChecker checkSection(Player player, World world, int cx, int cy, int cz) {
        if (player.hasPermission("axiomadmin.bypass_region_checks")) {
            return SectionPermissionChecker.ALL_ALLOWED;
        }

        SectionPermissionChecker plotSquared = PlotSquaredIntegration.checkSection(player, world, cx, cy, cz);
        if (plotSquared.noneAllowed()) {
            return SectionPermissionChecker.NONE_ALLOWED;
        }

        SectionPermissionChecker worldGuard = WorldGuardIntegration.checkSection(player, world, cx, cy, cz);
        if (worldGuard.noneAllowed()) {
            return SectionPermissionChecker.NONE_ALLOWED;
        }

        SectionPermissionChecker custom = customIntegration.checkSection(player, world, cx, cy, cz);
        if (custom.noneAllowed()) {
            return SectionPermissionChecker.NONE_ALLOWED;
        }

        return SectionPermissionChecker.combine(SectionPermissionChecker.combine(plotSquared, worldGuard), custom);
    }

}
