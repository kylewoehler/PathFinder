package speedrunner;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.SnowBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.fluid.FluidState;
import net.minecraft.tag.BlockTags;
import net.minecraft.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.chunk.ChunkStatus;

/** Client-thread collision cache, shared by all the simulation branches of one tick. */
final class Terrain {
    static final class Cell {
        final Box[] boxes;
        final float friction;
        final double height;

        Cell(Box[] boxes, float friction, double height) {
            this.boxes = boxes;
            this.friction = friction;
            this.height = height;
        }
    }

    static final Cell CLEAR = new Cell(new Box[0], 0.6f, 0);
    static final Cell WATER = new Cell(new Box[0], 0.6f, 0);
    static final Cell AVOID = new Cell(new Box[0], 0.6f, 0);
    private final ClientWorld world;
    private final Long2ObjectOpenHashMap<Cell> cache = new Long2ObjectOpenHashMap<>();
    private final BlockPos.Mutable cursor = new BlockPos.Mutable();

    Terrain(ClientWorld world) {
        this.world = world;
    }

    boolean loaded(int x, int z) {
        // ClientWorld.isChunkLoaded always returns true in 1.16.1.
        return world.getChunkManager().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) != null;
    }

    Cell cell(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        Cell value = cache.get(key);
        if (value == null) {
            value = classify(cursor.set(x, y, z));
            cache.put(key, value);
        }
        return value;
    }

    private Cell classify(BlockPos pos) {
        if (pos.getY() < 0 || !world.getWorldBorder().contains(pos)
                || !loaded(pos.getX(), pos.getZ())) return AVOID;
        BlockState state = world.getBlockState(pos);
        if (state.isAir()) return CLEAR;
        Block block = state.getBlock();
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            // Include kelp and seagrass, but never treat currents or waterlogged solids as open water.
            return fluid.isIn(FluidTags.WATER) && fluid.isStill() && block != Blocks.BUBBLE_COLUMN
                    && state.getCollisionShape(world, pos).isEmpty() && fluid.getVelocity(world, pos).lengthSquared() == 0
                    ? WATER : AVOID;
        }
        if (state.isIn(BlockTags.FIRE) || state.isIn(BlockTags.CLIMBABLE)
                || block == Blocks.MAGMA_BLOCK || block == Blocks.COBWEB || block == Blocks.WITHER_ROSE
                || block == Blocks.SWEET_BERRY_BUSH || block == Blocks.NETHER_PORTAL
                || block == Blocks.END_PORTAL || block == Blocks.CACTUS || block == Blocks.SLIME_BLOCK
                || block.getVelocityMultiplier() != 1 || block.getJumpVelocityMultiplier() != 1) return AVOID;
        if (state.getCollisionShape(world, pos).isEmpty()) return CLEAR;
        if (state.isFullCube(world, pos)) return new Cell(new Box[]{new Box(pos)}, block.getSlipperiness(), 1);
        if (!(block instanceof SlabBlock || block instanceof StairsBlock || block instanceof SnowBlock)) return AVOID;
        Box[] boxes = state.getCollisionShape(world, pos).getBoundingBoxes().toArray(new Box[0]);
        double height = 0;
        for (int i = 0; i < boxes.length; i++) {
            height = Math.max(height, boxes[i].maxY);
            boxes[i] = boxes[i].offset(pos);
        }
        return new Cell(boxes, block.getSlipperiness(), height);
    }

    boolean body(int x, int y, int z) {
        return cell(x, y, z) == CLEAR && cell(x, y + 1, z) == CLEAR;
    }

    boolean surface(int x, int y, int z) {
        return cell(x, y, z) == WATER && body(x, y + 1, z);
    }

    int surfaceY(int x, int y, int z) {
        while (cell(x, y, z) == WATER) y++;
        return surface(x, y - 1, z) ? y - 1 : -1;
    }

    boolean waypoint(BlockPos pos) {
        return stand(pos) || surface(pos.getX(), pos.getY(), pos.getZ());
    }

    // Coarse candidates use the integer feet cell. The simulator resolves the actual contact face.
    boolean stand(int x, int y, int z) {
        Cell feet = cell(x, y, z);
        if (feet == CLEAR) return cell(x, y - 1, z).height == 1 && cell(x, y + 1, z) == CLEAR;
        return feet.height > 0 && feet.height < 1 && body(x, y + 1, z);
    }

    boolean stand(BlockPos pos) {
        return stand(pos.getX(), pos.getY(), pos.getZ());
    }
}
