package dev.augur.world;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.logging.Logger;

/**
 * Builds the {@link BlockTable} from the running server's block registry by reflection.
 *
 * <p>Paper 1.20.5+ runs with Mojang mappings, so the vanilla names below are stable for 1.21.x.
 * For every block state we record the context-free collision and outline shapes
 * ({@code BlockGetter = EmptyBlockGetter}, {@code pos = 0,0,0}), the block's friction,
 * speed and jump factors, and movement-relevant tags. States whose shapes depend on context we
 * cannot reproduce (random position offsets, block entities) are flagged {@link BlockTable#DYNAMIC}
 * so the prediction engine treats them as uncertain rather than guessing.</p>
 *
 * <p>Runs once on the main thread during {@code onEnable}; the cost (~27k states) is paid once.</p>
 */
public final class NmsBlockTableLoader {
    private NmsBlockTableLoader() {
    }

    public static BlockTable load(Logger logger) throws ReflectiveOperationException {
        Class<?> blockCls = Class.forName("net.minecraft.world.level.block.Block");
        Class<?> stateBase = Class.forName("net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase");
        Class<?> getterCls = Class.forName("net.minecraft.world.level.BlockGetter");
        Class<?> posCls = Class.forName("net.minecraft.core.BlockPos");
        Class<?> voxelCls = Class.forName("net.minecraft.world.phys.shapes.VoxelShape");
        Class<?> aabbCls = Class.forName("net.minecraft.world.phys.AABB");
        Class<?> tagKeyCls = Class.forName("net.minecraft.tags.TagKey");
        Class<?> blockTags = Class.forName("net.minecraft.tags.BlockTags");
        Class<?> blocks = Class.forName("net.minecraft.world.level.block.Blocks");
        Class<?> fluidStateCls = Class.forName("net.minecraft.world.level.material.FluidState");
        Class<?> fluidTags = Class.forName("net.minecraft.tags.FluidTags");
        Class<?> bedBlockCls = Class.forName("net.minecraft.world.level.block.BedBlock");
        Class<?> iceBlockCls = Class.forName("net.minecraft.world.level.block.IceBlock");
        Class<?> directionCls = Class.forName("net.minecraft.core.Direction");
        Class<?> propertyCls = Class.forName("net.minecraft.world.level.block.state.properties.Property");
        Class<?> stateHolderCls = Class.forName("net.minecraft.world.level.block.state.StateHolder");
        Class<?> flowingFluidCls = Class.forName("net.minecraft.world.level.material.FlowingFluid");

        Object registry = blockCls.getField("BLOCK_STATE_REGISTRY").get(null);
        Method size = registry.getClass().getMethod("size");
        Method byId = registry.getClass().getMethod("byId", int.class);
        Object emptyGetter = Class.forName("net.minecraft.world.level.EmptyBlockGetter").getField("INSTANCE").get(null);
        Object zero = posCls.getField("ZERO").get(null);

        Method getCollisionShape = stateBase.getMethod("getCollisionShape", getterCls, posCls);
        Method getShape = stateBase.getMethod("getShape", getterCls, posCls);
        Method getBlock = stateBase.getMethod("getBlock");
        Method isTag = stateBase.getMethod("is", tagKeyCls);
        Method isBlock = stateBase.getMethod("is", blockCls);
        Method isAir = stateBase.getMethod("isAir");
        Method hasOffset = stateBase.getMethod("hasOffsetFunction");
        Method canBeReplaced = stateBase.getMethod("canBeReplaced");
        Method getFluidState = stateBase.getMethod("getFluidState");
        Method fluidEmpty = fluidStateCls.getMethod("isEmpty");
        Method fluidIs = fluidStateCls.getMethod("is", tagKeyCls);
        Method fluidOwnHeight = fluidStateCls.getMethod("getOwnHeight");
        Method blocksMotion = stateBase.getMethod("blocksMotion");
        Method canOcclude = stateBase.getMethod("canOcclude");
        Method getId = blockCls.getMethod("getId", Class.forName("net.minecraft.world.level.block.state.BlockState"));
        Method defaultState = blockCls.getMethod("defaultBlockState");
        Method isFaceSturdy = stateBase.getMethod("isFaceSturdy", getterCls, posCls, directionCls);
        Method hasProperty = stateHolderCls.getMethod("hasProperty", propertyCls);
        Method getValue = stateHolderCls.getMethod("getValue", propertyCls);
        Object falling = flowingFluidCls.getField("FALLING").get(null);
        // Fluid flow checks the four horizontal faces in Direction.Plane.HORIZONTAL order.
        Object[] sides = {
                directionCls.getField("NORTH").get(null), directionCls.getField("EAST").get(null),
                directionCls.getField("SOUTH").get(null), directionCls.getField("WEST").get(null)};
        int[] sideFlags = {BlockTable.SOLID_NORTH, BlockTable.SOLID_EAST, BlockTable.SOLID_SOUTH, BlockTable.SOLID_WEST};
        Method toAabbs = voxelCls.getMethod("toAabbs");
        Method friction = blockCls.getMethod("getFriction");
        Method speed = blockCls.getMethod("getSpeedFactor");
        Method jump = blockCls.getMethod("getJumpFactor");
        Field minX = aabbCls.getField("minX");
        Field minY = aabbCls.getField("minY");
        Field minZ = aabbCls.getField("minZ");
        Field maxX = aabbCls.getField("maxX");
        Field maxY = aabbCls.getField("maxY");
        Field maxZ = aabbCls.getField("maxZ");

        Object climbable = blockTags.getField("CLIMBABLE").get(null);
        Object fences = blockTags.getField("FENCES").get(null);
        Object walls = blockTags.getField("WALLS").get(null);
        Object fenceGates = blockTags.getField("FENCE_GATES").get(null);
        Object trapdoors = blockTags.getField("TRAPDOORS").get(null);
        Object water = fluidTags.getField("WATER").get(null);
        Object lava = fluidTags.getField("LAVA").get(null);
        Object slime = blocks.getField("SLIME_BLOCK").get(null);
        Object honey = blocks.getField("HONEY_BLOCK").get(null);
        Object cobweb = blocks.getField("COBWEB").get(null);
        Object berry = blocks.getField("SWEET_BERRY_BUSH").get(null);
        Object powderSnow = blocks.getField("POWDER_SNOW").get(null);
        Object scaffolding = blocks.getField("SCAFFOLDING").get(null);
        Object bubble = blocks.getField("BUBBLE_COLUMN").get(null);
        Object movingPiston = blocks.getField("MOVING_PISTON").get(null);
        Object[][] hosts = {
                {blocks.getField("STONE").get(null), BlockTable.HOST_STONE},
                {blocks.getField("GRANITE").get(null), BlockTable.HOST_STONE},
                {blocks.getField("DIORITE").get(null), BlockTable.HOST_STONE},
                {blocks.getField("ANDESITE").get(null), BlockTable.HOST_STONE},
                {blocks.getField("DEEPSLATE").get(null), BlockTable.HOST_DEEPSLATE},
                {blocks.getField("TUFF").get(null), BlockTable.HOST_DEEPSLATE},
                {blocks.getField("NETHERRACK").get(null), BlockTable.HOST_NETHER},
                {blocks.getField("BASALT").get(null), BlockTable.HOST_NETHER},
                {blocks.getField("BLACKSTONE").get(null), BlockTable.HOST_NETHER}};

        int n = (Integer) size.invoke(registry);
        BlockTable.Builder builder = BlockTable.builder(n, "nms");
        int dynamic = 0;
        for (int id = 0; id < n; id++) {
            Object state = byId.invoke(registry, id);
            if (state == null) {
                continue;
            }
            Object block = getBlock.invoke(state);
            int flags = 0;
            if ((Boolean) isAir.invoke(state)) {
                flags |= BlockTable.AIR;
            }
            if ((Boolean) canBeReplaced.invoke(state)) {
                flags |= BlockTable.REPLACEABLE;
            }
            if ((Boolean) isTag.invoke(state, climbable)) {
                flags |= BlockTable.CLIMBABLE;
            }
            if ((Boolean) isTag.invoke(state, fences)) {
                flags |= BlockTable.FENCE;
            }
            if ((Boolean) isTag.invoke(state, walls) || (Boolean) isTag.invoke(state, fenceGates)) {
                flags |= BlockTable.WALL_GATE;
            }
            if ((Boolean) isTag.invoke(state, trapdoors)) {
                flags |= BlockTable.TRAPDOOR;
            }
            Object fluid = getFluidState.invoke(state);
            float fluidHeight = 0.0F;
            if (!(Boolean) fluidEmpty.invoke(fluid)) {
                fluidHeight = (Float) fluidOwnHeight.invoke(fluid);
                flags |= BlockTable.FLUID;
                if ((Boolean) fluidIs.invoke(fluid, water)) {
                    flags |= BlockTable.WATER;
                }
                if ((Boolean) fluidIs.invoke(fluid, lava)) {
                    flags |= BlockTable.LAVA;
                }
                if ((Boolean) hasProperty.invoke(fluid, falling) && (Boolean) getValue.invoke(fluid, falling)) {
                    flags |= BlockTable.FLUID_FALLING;
                }
            }
            if ((Boolean) blocksMotion.invoke(state)) {
                flags |= BlockTable.BLOCKS_MOTION;
            }
            if (iceBlockCls.isInstance(block)) {
                flags |= BlockTable.ICE;
            }
            for (int si = 0; si < sides.length; si++) {
                try {
                    if ((Boolean) isFaceSturdy.invoke(state, emptyGetter, zero, sides[si])) {
                        flags |= sideFlags[si];
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // context-dependent face: treat as not sturdy
                }
            }
            if ((Boolean) isBlock.invoke(state, slime)) {
                flags |= BlockTable.SLIME;
            }
            if ((Boolean) isBlock.invoke(state, honey)) {
                // Simulated: speed/jump factors from the block, wall sliding in the engine.
                flags |= BlockTable.HONEY;
            }
            if ((Boolean) isBlock.invoke(state, cobweb)) {
                flags |= BlockTable.STUCK;
            }
            if ((Boolean) isBlock.invoke(state, berry)) {
                flags |= BlockTable.STUCK | BlockTable.BERRY;
            }
            if ((Boolean) isBlock.invoke(state, powderSnow)) {
                flags |= BlockTable.POWDER_SNOW | BlockTable.SPECIAL_MOVEMENT;
            }
            if ((Boolean) isBlock.invoke(state, scaffolding)) {
                flags |= BlockTable.SCAFFOLDING | BlockTable.SPECIAL_MOVEMENT;
            }
            if ((Boolean) isBlock.invoke(state, bubble)) {
                flags |= BlockTable.BUBBLE_COLUMN | BlockTable.SPECIAL_MOVEMENT;
            }
            if (bedBlockCls.isInstance(block)) {
                flags |= BlockTable.BED;
            }
            boolean occludes = false;
            try {
                occludes = (Boolean) canOcclude.invoke(state);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // unknown: not opaque
            }
            byte hostKind = BlockTable.HOST_NONE;
            for (Object[] h : hosts) {
                if ((Boolean) isBlock.invoke(state, h[0])) {
                    hostKind = (Byte) h[1];
                }
            }
            boolean isDynamic = (Boolean) hasOffset.invoke(state) || (Boolean) isBlock.invoke(state, movingPiston)
                    || block.getClass().getSimpleName().contains("ShulkerBox");

            double[] collision = null;
            double[] outline = null;
            try {
                collision = boxes(toAabbs.invoke(getCollisionShape.invoke(state, emptyGetter, zero)),
                        minX, minY, minZ, maxX, maxY, maxZ);
                outline = boxes(toAabbs.invoke(getShape.invoke(state, emptyGetter, zero)),
                        minX, minY, minZ, maxX, maxY, maxZ);
            } catch (ReflectiveOperationException | RuntimeException e) {
                isDynamic = true;
            }
            if (isDynamic) {
                flags |= BlockTable.DYNAMIC;
                dynamic++;
            }
            builder.set(id, flags, (Float) friction.invoke(block), (Float) speed.invoke(block),
                    (Float) jump.invoke(block), collision, outline);
            if (occludes && !isDynamic) {
                builder.opaque(id);
            }
            if (hostKind != BlockTable.HOST_NONE) {
                builder.host(id, hostKind);
            }
            if (fluidHeight > 0.0F) {
                builder.fluidHeight(id, fluidHeight);
            }
        }
        builder.decoys((Integer) getId.invoke(null, defaultState.invoke(blocks.getField("DIAMOND_ORE").get(null))),
                (Integer) getId.invoke(null, defaultState.invoke(blocks.getField("DEEPSLATE_DIAMOND_ORE").get(null))),
                (Integer) getId.invoke(null, defaultState.invoke(blocks.getField("ANCIENT_DEBRIS").get(null))));
        BlockTable table = builder.build();
        logger.info("Block table: " + n + " states from the server registry (" + dynamic + " context-dependent)");
        return table;
    }

    private static double[] boxes(Object list, Field minX, Field minY, Field minZ, Field maxX, Field maxY, Field maxZ)
            throws IllegalAccessException {
        List<?> aabbs = (List<?>) list;
        double[] out = new double[aabbs.size() * 6];
        int i = 0;
        for (Object b : aabbs) {
            out[i++] = minX.getDouble(b);
            out[i++] = minY.getDouble(b);
            out[i++] = minZ.getDouble(b);
            out[i++] = maxX.getDouble(b);
            out[i++] = maxY.getDouble(b);
            out[i++] = maxZ.getDouble(b);
        }
        return out;
    }
}
