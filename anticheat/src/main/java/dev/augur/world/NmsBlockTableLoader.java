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
 * cannot reproduce (block entities, moving pistons) are flagged {@link BlockTable#DYNAMIC}
 * so the prediction engine treats them as uncertain rather than guessing. Since 0.11.0 states with
 * a random render offset (plants, bamboo, pointed dripstone) store their unmoved shapes and are
 * flagged {@link BlockTable#OFFSET}: the offset is a pure function of the position, and the loader
 * checks Augur's copy of it against the server's offsets and shapes at a spread of positions.</p>
 *
 * <p>Runs once on the main thread during {@code onEnable}; the cost (~27k states) is paid once.</p>
 */
public final class NmsBlockTableLoader {
    private NmsBlockTableLoader() {
    }

    /** State names ({@code BlockState.toString()}) of the last table loaded, for {@link BlockTableDump}. */
    public static volatile String[] lastStateNames = new String[0];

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
        Class<?> vec3Cls = Class.forName("net.minecraft.world.phys.Vec3");
        // Offsets are optional: without these methods offset states stay DYNAMIC (as before 0.11.0).
        Method getOffset = findMethod(stateBase, "getOffset", getterCls, posCls);
        Method maxHorizontal = findMethod(blockCls, "getMaxHorizontalOffset");
        Method maxVertical = findMethod(blockCls, "getMaxVerticalOffset");
        boolean offsetsAvailable = getOffset != null && maxHorizontal != null && maxVertical != null;
        if (!offsetsAvailable) {
            logger.warning("Block offsets: vanilla methods not found; plants with a render offset stay context-dependent");
        }
        Field vecX = vec3Cls.getField("x");
        Field vecY = vec3Cls.getField("y");
        Field vecZ = vec3Cls.getField("z");
        java.lang.reflect.Constructor<?> newPos = posCls.getConstructor(int.class, int.class, int.class);
        Object[] probePos = new Object[OFFSET_PROBES.length / 2];
        for (int i = 0; i < probePos.length; i++) {
            probePos[i] = newPos.newInstance(OFFSET_PROBES[2 * i], 64, OFFSET_PROBES[2 * i + 1]);
        }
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
        // 0.11.0: entity-dependent collision (scaffolding, powder snow) and bubble column drag.
        Class<?> scaffoldingCls = Class.forName("net.minecraft.world.level.block.ScaffoldingBlock");
        Class<?> powderCls = Class.forName("net.minecraft.world.level.block.PowderSnowBlock");
        Class<?> bubbleCls = Class.forName("net.minecraft.world.level.block.BubbleColumnBlock");
        Object scaffoldDistance = scaffoldingCls.getField("DISTANCE").get(null);
        Object scaffoldBottom = scaffoldingCls.getField("BOTTOM").get(null);
        Object dragDown = bubbleCls.getField("DRAG_DOWN").get(null);
        // 0.12.0: trapdoor ladders (an open trapdoor above a ladder with the same facing) and shulker
        // boxes (a full cube while closed) are simulated instead of exempted.
        Object ladder = blocks.getField("LADDER").get(null);
        Object ladderFacingProp = Class.forName("net.minecraft.world.level.block.LadderBlock").getField("FACING").get(null);
        Class<?> trapdoorCls = Class.forName("net.minecraft.world.level.block.TrapDoorBlock");
        Object trapdoorOpen = trapdoorCls.getField("OPEN").get(null);
        Object trapdoorFacingProp = trapdoorCls.getField("FACING").get(null);
        Class<?> shulkerBoxCls = Class.forName("net.minecraft.world.level.block.ShulkerBoxBlock");
        // 0.13.0: respawn anchors (charge) and beds (the connected half), for anchor/bed optimizers.
        Class<?> anchorCls = Class.forName("net.minecraft.world.level.block.RespawnAnchorBlock");
        Object anchorChargeProp = anchorCls.getField("CHARGE").get(null);
        Class<?> bedCls = Class.forName("net.minecraft.world.level.block.BedBlock");
        Class<?> blockStateCls = Class.forName("net.minecraft.world.level.block.state.BlockState");
        java.lang.reflect.Method bedConnected = bedCls.getMethod("getConnectedDirection", blockStateCls);
        Object shulkerFacingProp = shulkerBoxCls.getField("FACING").get(null);
        BlockTable.installContextShapes(
                staticShape(scaffoldingCls, "STABLE_SHAPE", toAabbs, minX, minY, minZ, maxX, maxY, maxZ),
                staticShape(scaffoldingCls, "UNSTABLE_SHAPE_BOTTOM", toAabbs, minX, minY, minZ, maxX, maxY, maxZ),
                staticShape(powderCls, "FALLING_COLLISION_SHAPE", toAabbs, minX, minY, minZ, maxX, maxY, maxZ));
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
        String[] stateNames = new String[n];
        int offsetStates = 0;
        int offsetRejected = 0;
        java.util.List<String> rejectedNames = new java.util.ArrayList<>();
        for (int id = 0; id < n; id++) {
            Object state = byId.invoke(registry, id);
            if (state == null) {
                continue;
            }
            Object block = getBlock.invoke(state);
            stateNames[id] = String.valueOf(state);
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
            // Simulated since 0.11.0 (exempt before): see BlockTable#CTX_SCAFFOLDING.
            byte contextKind = BlockTable.CTX_NONE;
            if ((Boolean) isBlock.invoke(state, powderSnow)) {
                flags |= BlockTable.POWDER_SNOW;
                contextKind = BlockTable.CTX_POWDER_SNOW;
            }
            if ((Boolean) isBlock.invoke(state, scaffolding)) {
                flags |= BlockTable.SCAFFOLDING;
                boolean unstableBottom = (Integer) getValue.invoke(state, scaffoldDistance) != 0
                        && (Boolean) getValue.invoke(state, scaffoldBottom);
                contextKind = unstableBottom ? BlockTable.CTX_SCAFFOLDING_BOTTOM : BlockTable.CTX_SCAFFOLDING;
            }
            if ((Boolean) isBlock.invoke(state, bubble)) {
                flags |= BlockTable.BUBBLE_COLUMN;
                if ((Boolean) getValue.invoke(state, dragDown)) {
                    flags |= BlockTable.BUBBLE_DOWN;
                }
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
            boolean offsetState = (Boolean) hasOffset.invoke(state);
            boolean isDynamic = (Boolean) isBlock.invoke(state, movingPiston);
            int ladderOrdinal = -1;
            int trapdoorOrdinal = -1;
            int shulkerOrdinal = -1;
            if ((Boolean) isBlock.invoke(state, ladder)) {
                ladderOrdinal = ((Enum<?>) getValue.invoke(state, ladderFacingProp)).ordinal();
            }
            if (trapdoorCls.isInstance(block) && (Boolean) getValue.invoke(state, trapdoorOpen)) {
                trapdoorOrdinal = ((Enum<?>) getValue.invoke(state, trapdoorFacingProp)).ordinal();
            }
            if (shulkerBoxCls.isInstance(block)) {
                // Without a block entity (the empty getter) the shape is the closed full cube.
                shulkerOrdinal = ((Enum<?>) getValue.invoke(state, shulkerFacingProp)).ordinal();
            }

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
            byte offsetType = BlockTable.OFFSET_NONE;
            float offH = 0.0F;
            float offV = 0.0F;
            byte offsetShapes = 0;
            if (offsetState && !offsetsAvailable) {
                isDynamic = true;
            } else if (offsetState && !isDynamic) {
                // Vanilla applies the offset to some shapes and not others (short grass keeps its outline
                // where it is, flowers move theirs). For each shape, take the variant (moved with the
                // offset or not) that gives the server's own shape at every probe position, and require
                // Augur's offset function to give the server's offset there.
                try {
                    offH = (Float) maxHorizontal.invoke(block);
                    offV = (Float) maxVertical.invoke(block);
                    Object o0 = getOffset.invoke(state, emptyGetter, zero);
                    double x0 = vecX.getDouble(o0);
                    double y0 = vecY.getDouble(o0);
                    double z0 = vecZ.getDouble(o0);
                    double[][] nmsOff = new double[probePos.length][];
                    double[][] nmsCol = new double[probePos.length][];
                    double[][] nmsOut = new double[probePos.length][];
                    for (int pi = 0; pi < probePos.length; pi++) {
                        Object o = getOffset.invoke(state, emptyGetter, probePos[pi]);
                        nmsOff[pi] = new double[] {vecX.getDouble(o), vecY.getDouble(o), vecZ.getDouble(o)};
                        nmsCol[pi] = boxes(toAabbs.invoke(getCollisionShape.invoke(state, emptyGetter, probePos[pi])),
                                minX, minY, minZ, maxX, maxY, maxZ);
                        nmsOut[pi] = boxes(toAabbs.invoke(getShape.invoke(state, emptyGetter, probePos[pi])),
                                minX, minY, minZ, maxX, maxY, maxZ);
                    }
                    for (byte type = BlockTable.OFFSET_XZ; type <= BlockTable.OFFSET_XYZ && offsetType == BlockTable.OFFSET_NONE; type++) {
                        boolean offOk = true;
                        for (int pi = 0; pi < probePos.length && offOk; pi++) {
                            int px = OFFSET_PROBES[2 * pi];
                            int pz = OFFSET_PROBES[2 * pi + 1];
                            offOk = nmsOff[pi][0] == BlockTable.offsetX(type, offH, px, pz)
                                    && nmsOff[pi][1] == BlockTable.offsetY(type, offV, px, pz)
                                    && nmsOff[pi][2] == BlockTable.offsetZ(type, offH, px, pz);
                        }
                        if (!offOk) {
                            continue;
                        }
                        // 0 = unmoved, 1 = moved, -1 = neither reproduces the server's shapes.
                        int colMode = shapeMode(collision, x0, y0, z0, nmsCol, nmsOff);
                        int outMode = shapeMode(outline, x0, y0, z0, nmsOut, nmsOff);
                        if (colMode < 0 || outMode < 0) {
                            continue;
                        }
                        offsetType = type;
                        offsetShapes = (byte) ((colMode == 1 ? BlockTable.OFFSET_MOVES_COLLISION : 0)
                                | (outMode == 1 ? BlockTable.OFFSET_MOVES_OUTLINE : 0));
                        if (colMode == 1) {
                            collision = move(collision, -x0, -y0, -z0);
                        }
                        if (outMode == 1) {
                            outline = move(outline, -x0, -y0, -z0);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    offsetType = BlockTable.OFFSET_NONE;
                }
                if (offsetType == BlockTable.OFFSET_NONE) {
                    isDynamic = true;
                    if (offsetRejected++ < 64) {
                        rejectedNames.add(String.valueOf(state));
                    }
                } else {
                    offsetStates++;
                }
            }
            if (contextKind != BlockTable.CTX_NONE) {
                // The shape recorded above came from CollisionContext.empty(), whose isAbove answers
                // its canAscend argument: scaffolding gave its stable shape. The engine adds the
                // right shape per entity instead (CollisionSpace#context).
                collision = null;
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
            if (offsetType != BlockTable.OFFSET_NONE) {
                builder.offset(id, offsetType, offsetShapes, offH, offV);
            }
            if (contextKind != BlockTable.CTX_NONE) {
                // The shape recorded with an empty context is none; the engine adds it per entity.
                builder.context(id, contextKind);
            }
            if (ladderOrdinal >= 0) {
                builder.ladder(id, ladderOrdinal);
            }
            if (trapdoorOrdinal >= 0) {
                builder.openTrapdoor(id, trapdoorOrdinal);
            }
            if (shulkerOrdinal >= 0) {
                builder.shulkerBox(id, shulkerOrdinal);
            }
            if (anchorCls.isInstance(block)) {
                builder.anchor(id, (Integer) getValue.invoke(state, anchorChargeProp));
            }
            if (bedCls.isInstance(block)) {
                builder.bed(id, ((Enum<?>) bedConnected.invoke(null, state)).ordinal());
            }
            if (fluidHeight > 0.0F) {
                builder.fluidHeight(id, fluidHeight);
            }
        }
        builder.decoys((Integer) getId.invoke(null, defaultState.invoke(blocks.getField("DIAMOND_ORE").get(null))),
                (Integer) getId.invoke(null, defaultState.invoke(blocks.getField("DEEPSLATE_DIAMOND_ORE").get(null))),
                (Integer) getId.invoke(null, defaultState.invoke(blocks.getField("ANCIENT_DEBRIS").get(null))));
        BlockTable table = builder.build();
        lastStateNames = stateNames;
        logger.info("Block table: " + n + " states from the server registry (" + dynamic + " context-dependent, "
                + offsetStates + " with exact render offsets" + (offsetRejected > 0 ? ", " + offsetRejected
                + " offset states not reproduced" : "") + ")");
        if (!rejectedNames.isEmpty()) {
            logger.info("Offset states kept context-dependent: " + String.join(", ", rejectedNames));
        }
        return table;
    }

    /** Boxes of a private static VoxelShape field (null if it cannot be read: the defaults stay). */
    private static double[] staticShape(Class<?> cls, String field, Method toAabbs, Field minX, Field minY, Field minZ,
                                        Field maxX, Field maxY, Field maxZ) {
        try {
            Field f = cls.getDeclaredField(field);
            f.setAccessible(true);
            return boxes(toAabbs.invoke(f.get(null)), minX, minY, minZ, maxX, maxY, maxZ);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** A method declared on the class or a superclass (any access), made accessible; null if absent. */
    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException | RuntimeException e) {
                // keep looking up the hierarchy
            }
        }
        return null;
    }

    /** Probe positions (x, z pairs) for the offset check: both signs, large and small coordinates. */
    private static final int[] OFFSET_PROBES = {
            1, 0, 0, 1, -1, -1, 7, -13, -29, 31, 123, 456, -789, 1011, 29_999_999, -29_999_999,
            4096, -4097, 65_535, 65_536, -1_000_003, 999_983, 17, 17, -12_345, -54_321};

    /**
     * Whether a shape recorded at 0,0,0 (moved by the offset there, x0/y0/z0, or not) reproduces the
     * server's shape at every probe: 0 when it does unmoved, 1 when moved with the offset, -1 if
     * neither. An empty shape is "unmoved".
     */
    private static int shapeMode(double[] atZero, double x0, double y0, double z0, double[][] nms, double[][] off) {
        boolean unmoved = true;
        boolean moved = true;
        double[] base = move(atZero, -x0, -y0, -z0);
        for (int pi = 0; pi < nms.length; pi++) {
            unmoved &= sameBoxes(nms[pi], atZero);
            moved &= sameBoxes(nms[pi], move(base, off[pi][0], off[pi][1], off[pi][2]));
        }
        return unmoved ? 0 : (moved ? 1 : -1);
    }

    private static double[] move(double[] boxes, double dx, double dy, double dz) {
        if (boxes == null) {
            return null;
        }
        double[] out = boxes.clone();
        for (int i = 0; i < out.length; i += 6) {
            out[i] += dx;
            out[i + 1] += dy;
            out[i + 2] += dz;
            out[i + 3] += dx;
            out[i + 4] += dy;
            out[i + 5] += dz;
        }
        return out;
    }

    private static boolean sameBoxes(double[] a, double[] b) {
        int la = a == null ? 0 : a.length;
        int lb = b == null ? 0 : b.length;
        if (la != lb) {
            return false;
        }
        for (int i = 0; i < la; i++) {
            if (Math.abs(a[i] - b[i]) > 1.0E-9) {
                return false;
            }
        }
        return true;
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
