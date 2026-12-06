package at.esoren.vystormlocks;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.InventoryHolder;

final class Containers {
    private Containers() {}

    static void denyOpen(org.bukkit.event.player.PlayerInteractEvent event) {
        if (event.getPlayer().isSneaking() && event.getItem() != null && event.getItem().getType().isBlock())
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        else event.setCancelled(true);
    }

    static List<Block> parts(Block block, Function<Block, BlockState> stateOf) {
        Material type = block.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST && !type.name().endsWith("COPPER_CHEST")) return List.of(block);
        return chestParts(block, stateOf);
    }

    static List<Block> chestParts(Block block, Function<Block, BlockState> stateOf) {
        List<Block> out = new ArrayList<>(2);
        out.add(block);
        BlockState state = stateOf.apply(block);
        if (state instanceof InventoryHolder holder && holder.getInventory().getHolder() instanceof DoubleChest dc) {
            for (InventoryHolder side : new InventoryHolder[]{dc.getLeftSide(), dc.getRightSide()}) {
                if (side instanceof BlockState s && !s.getLocation().equals(block.getLocation())) out.add(s.getBlock());
            }
        }
        return out;
    }

}
