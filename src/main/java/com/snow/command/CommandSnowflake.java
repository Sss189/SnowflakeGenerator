package com.snow.command;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.*;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

public class CommandSnowflake extends CommandBase {
    private static final double[] AXIS_ANGLES = new double[]{
            0, Math.PI/3, 2*Math.PI/3, Math.PI, 4*Math.PI/3, 5*Math.PI/3
    };

    @Override
    public String getName() {
        return "snowflake";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/snowflake <x> <y> <z> <block> [maxRadius] [numParticles] [persistent] [replaceAirOnly] - Generates a 2D snowflake. Use 'true' or 'false' for boolean parameters.";
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length < 4) throw new WrongUsageException("commands.snowflake.usage");

        BlockPos center = parseBlockPos(sender, args, 0, false);
        Block block = CommandBase.getBlockByText(sender, args[3]);
        IBlockState blockState = block.getDefaultState();
        World world = sender.getEntityWorld();

        int maxRadius = args.length > 4 ? parseInt(args[4]) : 30;
        int numParticles = args.length > 5 ? parseInt(args[5]) : 300;
        boolean persistent = args.length > 6 ? parseBoolean(args[6]) : true;
        boolean replaceAirOnly = args.length > 7 ? parseBoolean(args[7]) : false;

        new Thread(() -> {
            try {
                generate2DSnowflake(world, center, blockState, maxRadius, numParticles, persistent, replaceAirOnly);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }).start();

      //  notifyCommandListener(sender, this, "commands.snowflake.started", center.getX(), center.getY(), center.getZ());
    }

    public static class SnowflakeHandler {
        private static final Queue<SnowflakeTask> TASK_QUEUE = new ConcurrentLinkedQueue<>();
        private static final List<RemovalTask> REMOVAL_TASKS = Collections.synchronizedList(new ArrayList<>());
        private static final List<ParticleTask> PARTICLE_TASKS = Collections.synchronizedList(new ArrayList<>());

        @SubscribeEvent
        public void onServerTick(TickEvent.ServerTickEvent event) {
            if (event.phase == TickEvent.Phase.END) {
                processBlockTasks();
                processRemovalTasks();
                processParticleTasks();
            }
        }

        private void processBlockTasks() {
            int processed = 0;
            int maxPerTick = 20;

            while (!TASK_QUEUE.isEmpty() && processed < maxPerTick) {
                SnowflakeTask task = TASK_QUEUE.poll();
                if (task instanceof CompletionMarkerTask) {
                    handleCompletionMarker((CompletionMarkerTask) task);
                    continue;
                }

                if (task.isValid()) {
                    if (task.replaceAirOnly) {
                        if (task.world.getBlockState(task.pos).getBlock() == Blocks.AIR) {
                            task.world.setBlockState(task.pos, task.blockState);
                            processed++;
                        }
                    } else {
                        task.world.setBlockState(task.pos, task.blockState);
                        processed++;
                    }
                }
            }
        }

        private void handleCompletionMarker(CompletionMarkerTask cmTask) {
            if (!cmTask.persistent) {
                REMOVAL_TASKS.add(new RemovalTask(cmTask.world, cmTask.occupied, 200));
            }
        }

        private void processRemovalTasks() {
            synchronized (REMOVAL_TASKS) {
                Iterator<RemovalTask> it = REMOVAL_TASKS.iterator();
                while (it.hasNext()) {
                    RemovalTask rt = it.next();
                    rt.ticksRemaining--;

                    if (rt.ticksRemaining <= 0) {
                        for (BlockPos pos : rt.positions) {
                            // 获取原方块状态
                            IBlockState oldState = rt.world.getBlockState(pos);

                            // 仅在服务端操作
                            if (!rt.world.isRemote) {
                                // 触发方块破坏特效（粒子 + 音效）
                                rt.world.playEvent(2001, pos, Block.getStateId(oldState));

                                // 生成雪花粒子
                                spawnParticles(rt.world, pos);
                            }

                            // 删除方块
                            rt.world.setBlockState(pos, Blocks.AIR.getDefaultState());
                        }
                        it.remove();
                    }
                }
            }
        }

        private static void spawnParticles(World world, BlockPos pos) {
            if (world.isRemote) return;
            ((WorldServer) world).spawnParticle(EnumParticleTypes.SNOW_SHOVEL,
                    true, // 明确指定 longDistance 为 true
                    pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                    5,    // 粒子数量
                    0, 0, 0, // 偏移量
                    0.05);   // 速度
        }

        private void processParticleTasks() {
            synchronized (PARTICLE_TASKS) {
                Iterator<ParticleTask> it = PARTICLE_TASKS.iterator();
                while (it.hasNext()) {
                    ParticleTask pt = it.next();
                    pt.ticksRemaining--;

                    if (pt.ticksRemaining > 0) {
                        pt.positions.forEach(pos ->
                                spawnParticles(pt.world, pos));
                    } else {
                        it.remove();
                    }
                }
            }
        }
    }

    private static class SnowflakeTask {
        final World world;
        final BlockPos pos;
        final IBlockState blockState;
        final boolean replaceAirOnly;

        SnowflakeTask(World world, BlockPos pos, IBlockState blockState, boolean replaceAirOnly) {
            this.world = world;
            this.pos = pos;
            this.blockState = blockState;
            this.replaceAirOnly = replaceAirOnly;
        }

        boolean isValid() {
            return world != null && world.isBlockLoaded(pos);
        }
    }

    private static class CompletionMarkerTask extends SnowflakeTask {
        final Set<BlockPos> occupied;
        final boolean persistent;

        CompletionMarkerTask(World world, Set<BlockPos> occupied, boolean persistent, boolean replaceAirOnly) {
            super(world, BlockPos.ORIGIN, null, replaceAirOnly);
            this.occupied = occupied;
            this.persistent = persistent;
        }
    }

    private static class RemovalTask {
        final World world;
        final Set<BlockPos> positions;
        int ticksRemaining;

        RemovalTask(World world, Set<BlockPos> positions, int ticks) {
            this.world = world;
            this.positions = Collections.unmodifiableSet(new HashSet<>(positions));
            this.ticksRemaining = ticks;
        }
    }

    private static class ParticleTask {
        final World world;
        final Set<BlockPos> positions;
        int ticksRemaining;

        ParticleTask(World world, Set<BlockPos> positions, int ticks) {
            this.world = world;
            this.positions = positions;
            this.ticksRemaining = ticks;
        }
    }

    private void generate2DSnowflake(World world, BlockPos center, IBlockState blockState,
                                     int maxRadius, int numParticles, boolean persistent, boolean replaceAirOnly) {
        Set<BlockPos> occupied = Collections.synchronizedSet(new HashSet<>());
        int[] maxRadiusAxis = new int[6];
        occupied.add(center);
        SnowflakeHandler.TASK_QUEUE.add(new SnowflakeTask(world, center, blockState, replaceAirOnly));

        for (int i = 0; i < numParticles; i++) {
            BlockPos particlePos = spawnParticleAtEdge(center, maxRadius);
            boolean attached = false;

            while (!attached) {
                particlePos = performRandomWalk(world.rand, particlePos);

                if (isOutOfBounds(center, particlePos, maxRadius)) {
                    particlePos = spawnParticleAtEdge(center, maxRadius);
                }

                if (checkAttachmentConditions(world, particlePos, occupied)) {
                    processAttachment(world, center, particlePos, blockState, occupied, maxRadiusAxis, replaceAirOnly);
                    attached = true;
                }
            }
        }

        // 添加完成标记
        SnowflakeHandler.TASK_QUEUE.add(new CompletionMarkerTask(world, occupied, persistent, replaceAirOnly));
    }
    private BlockPos spawnParticleAtEdge(BlockPos center, int radius) {
        double angle = Math.random() * 2 * Math.PI;
        return new BlockPos(
                center.getX() + (int) (radius * Math.cos(angle)),
                center.getY(),
                center.getZ() + (int) (radius * Math.sin(angle))
        );

    }

    private BlockPos performRandomWalk(Random rand, BlockPos currentPos) {
        switch (rand.nextInt(4)) {
            case 0: return currentPos.east();
            case 1: return currentPos.west();
            case 2: return currentPos.north();
            default: return currentPos.south();
        }
    }

    private boolean checkAttachmentConditions(World world, BlockPos pos, Set<BlockPos> occupied) {
        return Arrays.asList(pos.north(), pos.south(), pos.east(), pos.west())
                .stream().anyMatch(occupied::contains);
    }
    private boolean isOutOfBounds(BlockPos center, BlockPos pos, int maxRadius) {
        return center.distanceSq(pos) > (maxRadius + 5) * (maxRadius + 5);
    }
    private void processAttachment(World world, BlockPos center, BlockPos pos,
                                   IBlockState blockState, Set<BlockPos> occupied, int[] maxRadiusAxis, boolean replaceAirOnly) {
        double dx = pos.getX() - center.getX();
        double dz = pos.getZ() - center.getZ();
        double theta = Math.atan2(dz, dx);
        if (theta < 0) theta += 2 * Math.PI;

        int axisIndex = findClosestAxis(theta);
        double angleDiff = Math.abs(theta - AXIS_ANGLES[axisIndex]);

        if (shouldAttach(world.rand, angleDiff)) {
            Set<BlockPos> symmetricSet = generateSymmetricalPositions(pos, center);
            symmetricSet.forEach(p -> {
                if (!occupied.contains(p)) {
                    SnowflakeHandler.TASK_QUEUE.add(new SnowflakeTask(world, p, blockState, replaceAirOnly));
                    occupied.add(p);
                }
            });
            updateAxisRadius(center, pos, axisIndex, maxRadiusAxis);
            enforceAxisContinuity(world, center, blockState, axisIndex, maxRadiusAxis[axisIndex], occupied, replaceAirOnly);
        }
    }


    private int findClosestAxis(double theta) {
        int closest = 0;
        double minDiff = Double.MAX_VALUE;
        for (int i = 0; i < AXIS_ANGLES.length; i++) {
            double diff = Math.abs(theta - AXIS_ANGLES[i]);
            if (diff < minDiff) {
                minDiff = diff;
                closest = i;
            }
        }
        return closest;
    }

    private boolean shouldAttach(Random rand, double angleDiff) {
        double baseProb = Math.max(0.13, 1 - angleDiff/(Math.PI/8));
        if (angleDiff < Math.PI/50) baseProb *= 3;
        return rand.nextDouble() < baseProb;
    }

    private Set<BlockPos> generateSymmetricalPositions(BlockPos pos, BlockPos center) {
        Set<BlockPos> positions = new HashSet<>(12);
        int dx = pos.getX() - center.getX();
        int dz = pos.getZ() - center.getZ();

        for (int k = 0; k < 6; k++) {
            double radian = Math.toRadians(60 * k);
            double cos = Math.cos(radian);
            double sin = Math.sin(radian);

            // 原始旋转
            int x1 = (int) Math.round(dx * cos - dz * sin);
            int z1 = (int) Math.round(dx * sin + dz * cos);
            positions.add(center.add(x1, 0, z1));

            // 镜像反射
            int x2 = (int) Math.round(dx * cos + dz * sin);
            int z2 = (int) Math.round(dx * sin - dz * cos);
            positions.add(center.add(x2, 0, z2));
        }
        return positions;
    }

    private void updateAxisRadius(BlockPos center, BlockPos pos, int axis, int[] maxRadiusAxis) {
        int dist = (int) Math.sqrt(
                (pos.getX()-center.getX())*(pos.getX()-center.getX()) +
                        (pos.getZ()-center.getZ())*(pos.getZ()-center.getZ())
        );
        if (dist > maxRadiusAxis[axis]) {
            maxRadiusAxis[axis] = dist;
        }
    }

    private void enforceAxisContinuity(World world, BlockPos center, IBlockState block,
                                       int axis, int currentRadius, Set<BlockPos> occupied, boolean replaceAirOnly) {
        double angle = AXIS_ANGLES[axis];
        for (int r = 0; r <= currentRadius; r++) {
            BlockPos p = new BlockPos(
                    center.getX() + (int)(r * Math.cos(angle)),
                    center.getY(),
                    center.getZ() + (int)(r * Math.sin(angle))
            );
            if (!occupied.contains(p)) {
                SnowflakeHandler.TASK_QUEUE.add(new SnowflakeTask(world, p, block, replaceAirOnly));
                occupied.add(p);
            }
        }
    }
}