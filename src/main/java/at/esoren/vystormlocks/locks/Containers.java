package at.esoren.vystormlocks.locks;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Chest;
import org.bukkit.inventory.InventoryHolder;

/**
 * Finds connected containers and denies disallowed opens. Server thread only.
 * Internal, not API.
 */
public final class Containers {
    private Containers() {}

    static Block outputOf(Block block) {
        return block.getType() == Material.HOPPER && block.getBlockData() instanceof org.bukkit.block.data.Directional facing
                ? block.getRelative(facing.getFacing()) : null;
    }

    static void denyOpen(org.bukkit.event.player.PlayerInteractEvent event) {
        if (event.getPlayer().isSneaking() && event.getItem() != null && event.getItem().getType().isBlock())
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        else event.setCancelled(true);
    }

    public static List<Block> parts(Block block, Function<Block, BlockState> stateOf) {
        Material type = block.getType();
        if (type.name().endsWith("_DOOR")) return doorParts(block);
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST && !type.name().endsWith("COPPER_CHEST")) return List.of(block);
        List<Block> fromData = chestPartsFromData(block);
        return fromData != null ? fromData : chestParts(block, stateOf);
    }

    /** Both halves of a door (1.9.0): the lock sits on the half that was placed, a click may hit either. */
    static List<Block> doorParts(Block block) {
        if (!(block.getBlockData() instanceof Bisected door)) return List.of(block);
        Block other = block.getRelative(door.getHalf() == Bisected.Half.TOP ? BlockFace.DOWN : BlockFace.UP);
        return other.getType() == block.getType() ? List.of(block, other) : List.of(block);
    }

    /**
     * The partner of a double chest from the block data alone (1.9.0): no block state is made, which matters for hoppers
     * that ask for every moved item. Null when the data does not tell it clearly; then the block state decides.
     */
    static List<Block> chestPartsFromData(Block block) {
        if (!(block.getBlockData() instanceof Chest chest)) return null;
        if (chest.getType() == Chest.Type.SINGLE) return List.of(block);
        BlockFace facing = chest.getFacing();
        BlockFace side = chest.getType() == Chest.Type.LEFT ? clockwise(facing) : clockwise(clockwise(clockwise(facing)));
        Block other = block.getRelative(side);
        if (other.getType() != block.getType() || !(other.getBlockData() instanceof Chest partner)
                || partner.getType() == Chest.Type.SINGLE || partner.getType() == chest.getType() || partner.getFacing() != facing) return null;
        return List.of(block, other);
    }

    static BlockFace clockwise(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            default -> BlockFace.NORTH;
        };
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
