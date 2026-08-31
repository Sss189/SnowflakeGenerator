package com.snow.command;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.*;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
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
        return "/snowflake <x> <y> <z> <block_or_particle> [isParticle] [maxRadius] [numParticles] [pitch] [yaw] [particleSpacing] [persistent] [replaceAirOnly]";
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length < 4) throw new WrongUsageException("commands.snowflake.usage");

        BlockPos center = parseBlockPos(sender, args, 0, false);
        World world = sender.getEntityWorld();
        String materialName = args[3];

        int argOffset = 4;
        boolean isParticle = false;
        if (args.length > argOffset && (args[argOffset].equalsIgnoreCase("true") || args[argOffset].equalsIgnoreCase("false"))) {
            isParticle = parseBoolean(args[argOffset]);
            argOffset++;
        }

        IBlockState blockState = null;
        EnumParticleTypes particleType = null;

        if (isParticle) {
            particleType = EnumParticleTypes.getByName(materialName);
            if (particleType == null) {
                try {
                    particleType = EnumParticleTypes.valueOf(materialName.toUpperCase());
                } catch (IllegalArgumentException e) {
                    throw new CommandException("Invalid particle type: " + materialName);
                }
            }
        } else {
            Block block = CommandBase.getBlockByText(sender, materialName);
            blockState = block.getDefaultState();
        }

        int maxRadius = 30;
        int numParticles = 300;
        double pitch = 0.0;
        double yaw = 0.0;
        double particleSpacing = isParticle ? 0.25 : 1.0;
        boolean persistent = true;
        boolean replaceAirOnly = false;

        List<Double> numberArgs = new ArrayList<>();
        List<Boolean> booleanArgs = new ArrayList<>();

        for (int i = argOffset; i < args.length; i++) {
            String s = args[i].toLowerCase();
            if (s.equals("true") || s.equals("false")) {
                booleanArgs.add(Boolean.parseBoolean(s));
            } else {
                try {
                    numberArgs.add(Double.parseDouble(s));
                } catch (NumberFormatException e) {
                    throw new CommandException("Invalid parameter: " + args[i]);
                }
            }
        }

        int numIdx = 0;
        if (numIdx < numberArgs.size()) maxRadius = numberArgs.get(numIdx++).intValue();
        if (numIdx < numberArgs.size()) numParticles = numberArgs.get(numIdx++).intValue();
        if (numIdx < numberArgs.size()) pitch = numberArgs.get(numIdx++);
        if (numIdx < numberArgs.size()) yaw = numberArgs.get(numIdx++);
        if (numIdx < numberArgs.size()) particleSpacing = numberArgs.get(numIdx++);

        int boolIdx = 0;
        if (boolIdx < booleanArgs.size()) persistent = booleanArgs.get(boolIdx++);
        if (boolIdx < booleanArgs.size()) replaceAirOnly = booleanArgs.get(boolIdx++);

        final IBlockState finalBlockState = blockState;
        final EnumParticleTypes finalParticleType = particleType;
        final boolean finalIsParticle = isParticle;
        final int finalMaxRadius = maxRadius;
        final int finalNumParticles = numParticles;
        final double finalPitch = pitch;
        final double finalYaw = yaw;
        final double finalSpacing = particleSpacing;
        final boolean finalPersistent = persistent;
        final boolean finalReplaceAir = replaceAirOnly;

        new Thread(() -> {
            try {
                generate2DSnowflake(world, center, finalBlockState, finalParticleType, finalIsParticle,
                        finalMaxRadius, finalNumParticles, finalPitch, finalYaw, finalSpacing, finalPersistent, finalReplaceAir);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }).start();
    }

    private static class Point2D {
        final int x, y;
        Point2D(int x, int y) { this.x = x; this.y = y; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            Point2D point2D = (Point2D) o;
            return x == point2D.x && y == point2D.y;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y);
        }
    }

    public static class SnowflakeHandler {
        private static final Queue<SnowflakeTask> TASK_QUEUE = new ConcurrentLinkedQueue<>();
        private static final List<RemovalTask> REMOVAL_TASKS = Collections.synchronizedList(new ArrayList<>());
        private static final List<ParticleTask> PARTICLE_TASKS = Collections.synchronizedList(new ArrayList<>());

        // 新增：维护正在生成的粒子会话，确保生成期间不消失
        public static final Map<UUID, GenerationSession> ACTIVE_SESSIONS = new ConcurrentHashMap<>();

        public static class GenerationSession {
            final World world;
            final EnumParticleTypes particleType;
            final List<Vec3d> builtParticles = new ArrayList<>();

            GenerationSession(World world, EnumParticleTypes particleType) {
                this.world = world;
                this.particleType = particleType;
            }
        }

        @SubscribeEvent
        public void onServerTick(TickEvent.ServerTickEvent event) {
            if (event.phase == TickEvent.Phase.END) {
                processBlockTasks();
                processActiveSessions();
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
                    continue; // 完成标记不计入处理数量
                }

                if (task.isValid()) {
                    if (task.isParticle) {
                        GenerationSession session = ACTIVE_SESSIONS.get(task.sessionId);
                        if (session != null) {
                            session.builtParticles.add(task.vecPos);
                        }
                        processed++;
                    } else {
                        if (task.replaceAirOnly) {
                            if (task.world.getBlockState(task.blockPos).getBlock() == Blocks.AIR) {
                                task.world.setBlockState(task.blockPos, task.blockState);
                                processed++;
                            }
                        } else {
                            task.world.setBlockState(task.blockPos, task.blockState);
                            processed++;
                        }
                    }
                }
            }
        }

        // 新增：维持正在生成的粒子
        private void processActiveSessions() {
            for (GenerationSession session : ACTIVE_SESSIONS.values()) {
                for (Vec3d pos : session.builtParticles) {
                    spawnTaskParticle(session.world, pos, session.particleType);
                }
            }
        }

        private void handleCompletionMarker(CompletionMarkerTask cmTask) {
            if (cmTask.isParticle) {
                // 生成完毕，移除活跃会话池
                ACTIVE_SESSIONS.remove(cmTask.sessionId);

                if (cmTask.persistent) {
                    PARTICLE_TASKS.add(new ParticleTask(cmTask.world, cmTask.vecPositions, cmTask.particleType, 1200));
                } else {
                    // 如果不持久化，给予 20 tick (1秒) 的余辉时间，让所有粒子同时展示最终完整形态后再消失
                    PARTICLE_TASKS.add(new ParticleTask(cmTask.world, cmTask.vecPositions, cmTask.particleType, 20));
                }
            } else {
                if (!cmTask.persistent) {
                    REMOVAL_TASKS.add(new RemovalTask(cmTask.world, cmTask.blockPositions, 200));
                }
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
                            IBlockState oldState = rt.world.getBlockState(pos);
                            if (!rt.world.isRemote) {
                                rt.world.playEvent(2001, pos, Block.getStateId(oldState));
                                spawnBlockBreakParticles(rt.world, pos);
                            }
                            rt.world.setBlockState(pos, Blocks.AIR.getDefaultState());
                        }
                        it.remove();
                    }
                }
            }
        }

        private static void spawnBlockBreakParticles(World world, BlockPos pos) {
            if (world.isRemote) return;
            ((WorldServer) world).spawnParticle(EnumParticleTypes.SNOW_SHOVEL,
                    true,
                    pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                    5, 0.0D, 0.0D, 0.0D, 0.05D);
        }

        private static void spawnTaskParticle(World world, Vec3d pos, EnumParticleTypes type) {
            if (world.isRemote) return;
            ((WorldServer) world).spawnParticle(type,
                    true,
                    pos.x, pos.y, pos.z,
                    1, 0.0D, 0.0D, 0.0D, 0.0D);
        }

        private void processParticleTasks() {
            synchronized (PARTICLE_TASKS) {
                Iterator<ParticleTask> it = PARTICLE_TASKS.iterator();
                while (it.hasNext()) {
                    ParticleTask pt = it.next();
                    pt.ticksRemaining--;

                    if (pt.ticksRemaining > 0) {
                        pt.positions.forEach(pos -> spawnTaskParticle(pt.world, pos, pt.particleType));
                    } else {
                        it.remove();
                    }
                }
            }
        }
    }

    private static class SnowflakeTask {
        final World world;
        final BlockPos blockPos;
        final Vec3d vecPos;
        final IBlockState blockState;
        final EnumParticleTypes particleType;
        final boolean isParticle;
        final boolean replaceAirOnly;
        final UUID sessionId;

        SnowflakeTask(World world, BlockPos blockPos, Vec3d vecPos, IBlockState blockState,
                      EnumParticleTypes particleType, boolean isParticle, boolean replaceAirOnly, UUID sessionId) {
            this.world = world;
            this.blockPos = blockPos;
            this.vecPos = vecPos;
            this.blockState = blockState;
            this.particleType = particleType;
            this.isParticle = isParticle;
            this.replaceAirOnly = replaceAirOnly;
            this.sessionId = sessionId;
        }

        boolean isValid() {
            if (world == null) return false;
            BlockPos targetPos = isParticle ? new BlockPos(vecPos.x, vecPos.y, vecPos.z) : blockPos;
            return world.isBlockLoaded(targetPos);
        }
    }

    private static class CompletionMarkerTask extends SnowflakeTask {
        final Set<BlockPos> blockPositions;
        final List<Vec3d> vecPositions;
        final boolean persistent;

        CompletionMarkerTask(World world, Set<BlockPos> blockPositions, List<Vec3d> vecPositions,
                             boolean persistent, boolean replaceAirOnly, boolean isParticle, EnumParticleTypes particleType, UUID sessionId) {
            super(world, null, null, null, particleType, isParticle, replaceAirOnly, sessionId);
            this.blockPositions = blockPositions;
            this.vecPositions = vecPositions;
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
        final List<Vec3d> positions;
        final EnumParticleTypes particleType;
        int ticksRemaining;

        ParticleTask(World world, List<Vec3d> positions, EnumParticleTypes particleType, int ticks) {
            this.world = world;
            this.positions = positions;
            this.particleType = particleType;
            this.ticksRemaining = ticks;
        }
    }

    private void generate2DSnowflake(World world, BlockPos center, IBlockState blockState, EnumParticleTypes particleType, boolean isParticle,
                                     int maxRadius, int numParticles, double pitch, double yaw, double spacing, boolean persistent, boolean replaceAirOnly) {

        Set<Point2D> logicalOccupied = new HashSet<>();
        Set<BlockPos> visualBlockOccupied = new HashSet<>();
        List<Vec3d> visualVecOccupied = new ArrayList<>();
        int[] maxRadiusAxis = new int[6];

        double pitchRad = Math.toRadians(pitch);
        double yawRad = Math.toRadians(yaw);

        UUID sessionId = UUID.randomUUID();
        if (isParticle) {
            SnowflakeHandler.ACTIVE_SESSIONS.put(sessionId, new SnowflakeHandler.GenerationSession(world, particleType));
        }

        logicalOccupied.add(new Point2D(0, 0));
        queueVisualTask(world, center, new Point2D(0, 0), blockState, particleType, isParticle, replaceAirOnly,
                pitchRad, yawRad, spacing, visualBlockOccupied, visualVecOccupied, sessionId);

        for (int i = 0; i < numParticles; i++) {
            Point2D particlePos = spawnParticleAtEdge(maxRadius);
            boolean attached = false;

            while (!attached) {
                particlePos = performRandomWalk(world.rand, particlePos);

                if (isOutOfBounds(particlePos, maxRadius)) {
                    particlePos = spawnParticleAtEdge(maxRadius);
                }

                if (checkAttachmentConditions(particlePos, logicalOccupied)) {
                    processAttachment(world, center, particlePos, blockState, particleType, isParticle,
                            logicalOccupied, maxRadiusAxis, replaceAirOnly, pitchRad, yawRad, spacing,
                            visualBlockOccupied, visualVecOccupied, sessionId);
                    attached = true;
                }
            }
        }

        SnowflakeHandler.TASK_QUEUE.add(new CompletionMarkerTask(world, visualBlockOccupied, visualVecOccupied, persistent, replaceAirOnly, isParticle, particleType, sessionId));
    }

    private void queueVisualTask(World world, BlockPos center, Point2D p, IBlockState blockState, EnumParticleTypes particleType,
                                 boolean isParticle, boolean replaceAirOnly, double pitchRad, double yawRad, double spacing,
                                 Set<BlockPos> visualBlockOccupied, List<Vec3d> visualVecOccupied, UUID sessionId) {

        double u = p.x * (isParticle ? spacing : 1.0);
        double v = p.y * (isParticle ? spacing : 1.0);

        double cosP = Math.cos(pitchRad);
        double sinP = Math.sin(pitchRad);
        double cosY = Math.cos(yawRad);
        double sinY = Math.sin(yawRad);

        double dx = u * cosY + v * cosP * sinY;
        double dy = -v * sinP;
        double dz = -u * sinY + v * cosP * cosY;

        if (isParticle) {
            Vec3d vecPos = new Vec3d(center.getX() + 0.5 + dx, center.getY() + 0.5 + dy, center.getZ() + 0.5 + dz);
            visualVecOccupied.add(vecPos);
            SnowflakeHandler.TASK_QUEUE.add(new SnowflakeTask(world, null, vecPos, null, particleType, true, replaceAirOnly, sessionId));
        } else {
            BlockPos blockPos = new BlockPos(center.getX() + (int) Math.round(dx), center.getY() + (int) Math.round(dy), center.getZ() + (int) Math.round(dz));
            if (visualBlockOccupied.add(blockPos)) {
                SnowflakeHandler.TASK_QUEUE.add(new SnowflakeTask(world, blockPos, null, blockState, null, false, replaceAirOnly, sessionId));
            }
        }
    }

    private Point2D spawnParticleAtEdge(int radius) {
        double angle = Math.random() * 2 * Math.PI;
        return new Point2D((int) (radius * Math.cos(angle)), (int) (radius * Math.sin(angle)));
    }

    private Point2D performRandomWalk(Random rand, Point2D p) {
        switch (rand.nextInt(4)) {
            case 0: return new Point2D(p.x + 1, p.y);
            case 1: return new Point2D(p.x - 1, p.y);
            case 2: return new Point2D(p.x, p.y + 1);
            default: return new Point2D(p.x, p.y - 1);
        }
    }

    private boolean checkAttachmentConditions(Point2D p, Set<Point2D> logicalOccupied) {
        return logicalOccupied.contains(new Point2D(p.x + 1, p.y)) ||
                logicalOccupied.contains(new Point2D(p.x - 1, p.y)) ||
                logicalOccupied.contains(new Point2D(p.x, p.y + 1)) ||
                logicalOccupied.contains(new Point2D(p.x, p.y - 1));
    }

    private boolean isOutOfBounds(Point2D p, int maxRadius) {
        return (p.x * p.x + p.y * p.y) > (maxRadius + 5) * (maxRadius + 5);
    }

    private void processAttachment(World world, BlockPos center, Point2D pos, IBlockState blockState, EnumParticleTypes particleType,
                                   boolean isParticle, Set<Point2D> logicalOccupied, int[] maxRadiusAxis, boolean replaceAirOnly,
                                   double pitchRad, double yawRad, double spacing, Set<BlockPos> visualBlockOccupied, List<Vec3d> visualVecOccupied, UUID sessionId) {
        double theta = Math.atan2(pos.y, pos.x);
        if (theta < 0) theta += 2 * Math.PI;

        int axisIndex = findClosestAxis(theta);
        double angleDiff = Math.abs(theta - AXIS_ANGLES[axisIndex]);

        if (shouldAttach(world.rand, angleDiff)) {
            Set<Point2D> symmetricSet = generateSymmetricalPositions(pos);
            for (Point2D p : symmetricSet) {
                if (!logicalOccupied.contains(p)) {
                    logicalOccupied.add(p);
                    queueVisualTask(world, center, p, blockState, particleType, isParticle, replaceAirOnly,
                            pitchRad, yawRad, spacing, visualBlockOccupied, visualVecOccupied, sessionId);
                }
            }
            updateAxisRadius(pos, axisIndex, maxRadiusAxis);
            enforceAxisContinuity(world, center, blockState, particleType, isParticle, axisIndex, maxRadiusAxis[axisIndex],
                    logicalOccupied, replaceAirOnly, pitchRad, yawRad, spacing, visualBlockOccupied, visualVecOccupied, sessionId);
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
        double baseProb = Math.max(0.13, 1 - angleDiff / (Math.PI / 8));
        if (angleDiff < Math.PI / 50) baseProb *= 3;
        return rand.nextDouble() < baseProb;
    }

    private Set<Point2D> generateSymmetricalPositions(Point2D p) {
        Set<Point2D> positions = new HashSet<>(12);
        for (int k = 0; k < 6; k++) {
            double radian = Math.toRadians(60 * k);
            double cos = Math.cos(radian);
            double sin = Math.sin(radian);

            int x1 = (int) Math.round(p.x * cos - p.y * sin);
            int y1 = (int) Math.round(p.x * sin + p.y * cos);
            positions.add(new Point2D(x1, y1));

            int x2 = (int) Math.round(p.x * cos + p.y * sin);
            int y2 = (int) Math.round(p.x * sin - p.y * cos);
            positions.add(new Point2D(x2, y2));
        }
        return positions;
    }

    private void updateAxisRadius(Point2D p, int axis, int[] maxRadiusAxis) {
        int dist = (int) Math.sqrt(p.x * p.x + p.y * p.y);
        if (dist > maxRadiusAxis[axis]) {
            maxRadiusAxis[axis] = dist;
        }
    }

    private void enforceAxisContinuity(World world, BlockPos center, IBlockState blockState, EnumParticleTypes particleType, boolean isParticle,
                                       int axis, int currentRadius, Set<Point2D> logicalOccupied, boolean replaceAirOnly,
                                       double pitchRad, double yawRad, double spacing, Set<BlockPos> visualBlockOccupied, List<Vec3d> visualVecOccupied, UUID sessionId) {
        double angle = AXIS_ANGLES[axis];
        for (int r = 0; r <= currentRadius; r++) {
            Point2D p = new Point2D((int) Math.round(r * Math.cos(angle)), (int) Math.round(r * Math.sin(angle)));
            if (!logicalOccupied.contains(p)) {
                logicalOccupied.add(p);
                queueVisualTask(world, center, p, blockState, particleType, isParticle, replaceAirOnly,
                        pitchRad, yawRad, spacing, visualBlockOccupied, visualVecOccupied, sessionId);
            }
        }
    }
}