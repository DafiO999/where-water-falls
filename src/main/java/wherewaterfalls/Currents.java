package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Gives the water of this mod a current in land whose rivers Streams Reflowing draws, so that a brook flows as the river
 * it runs into does. The current is that mod's own, asked for with its command. The water itself stays as it is, so
 * nothing runs dry when that mod is taken out of the world again. Lakes and wide pools are left still.
 */
final class Currents {
    private Currents() {}

    /** Blocks beyond the middle of the outermost chunks that are looked at too, for the water it runs into. */
    private static final int BEYOND = 16;
    /** Ticks a current gets to be worked out before that of the lakes is taken away again. */
    private static final int SETTLING = 60;
    /** Ticks before asking again while another current is being worked out, and how often that is done. */
    private static final int AGAIN = 40;
    private static final int TRIES = 30;
    /** How far from its shores the middle of a lake lies at the least. */
    private static final int SHORE = 8;
    /** Columns of a lake from which on the water of a chunk is left still. */
    private static final int LEAST_LAKE = 80;

    /** What is still to be done around a chunk: the reach in blocks, then the chunks whose water stays still. */
    private static final WaterfallPlatform.Attachment<String> WAITING = WaterfallPlatform.attachment("current", Codec.STRING);

    private static final Map<ServerLevel, Deque<Job>> JOBS = new WeakHashMap<>();

    private static final class Job {
        final long chunk;
        final int reach;
        final List<Long> still;
        boolean flowing;
        int wait;
        int tries;

        Job(long chunk, int reach, List<Long> still) {
            this.chunk = chunk;
            this.reach = reach;
            this.still = still;
        }
    }

    static void register() {
        WaterfallPlatform.onChunkLoad((level, chunk) -> {
            String kept = WAITING.get(chunk);
            if (kept != null && StreamsCompat.here()) add(level, read(chunk.getPos().x(), chunk.getPos().z(), kept));
        }, WAITING);
        WaterfallPlatform.afterLevelTick(Currents::tick);
    }

    /** What is to be asked for once some water is made. */
    record Wish(int x, int z, String kept) {}

    /** Works out what to ask for the water made in some chunks, or returns null for nothing. Takes a while for a lake. */
    static Wish plan(Map<Long, WatercourseFeature.Plan> plans) {
        if (plans.isEmpty() || !StreamsCompat.here()) return null;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : plans.keySet()) {
            int cx = ChunkPos.getX(key);
            int cz = ChunkPos.getZ(key);
            minX = Math.min(minX, cx);
            minZ = Math.min(minZ, cz);
            maxX = Math.max(maxX, cx);
            maxZ = Math.max(maxZ, cz);
        }
        Map<Long, Integer> wide = new java.util.TreeMap<>();
        for (long key : lakes(plans)) wide.merge(ChunkPos.pack(ChunkPos.getX(key) >> 4, ChunkPos.getZ(key) >> 4), 1, Integer::sum);
        List<Long> still = new ArrayList<>();
        wide.forEach((key, columns) -> {
            if (columns >= LEAST_LAKE) still.add(key);
        });
        int x = minX + maxX >> 1;
        int z = minZ + maxZ >> 1;
        int reach = (int) Math.ceil(Math.hypot(maxX - x, maxZ - z) * 16) + BEYOND;
        StringBuilder kept = new StringBuilder().append(reach);
        for (long key : still) kept.append(' ').append(ChunkPos.getX(key)).append(' ').append(ChunkPos.getZ(key));
        return new Wish(x, z, kept.toString());
    }

    /** Notes that the water is there now, and is to flow. */
    static void ask(ServerLevel level, Wish wish) {
        if (wish == null) return;
        WAITING.set(level.getChunk(wish.x, wish.z), wish.kept);
        add(level, read(wish.x, wish.z, wish.kept));
    }

    /** The columns of water far from any shore and those right around them: a lake, but not a stream or a pool on its way. */
    private static java.util.Set<Long> lakes(Map<Long, WatercourseFeature.Plan> plans) {
        java.util.Set<Long> water = new java.util.HashSet<>();
        for (var one : plans.entrySet()) {
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    if (one.getValue().field()[dx + 1][dz + 1].kind() != WatercourseFeature.Kind.WATER) continue;
                    water.add(ChunkPos.pack((ChunkPos.getX(one.getKey()) << 4) + dx, (ChunkPos.getZ(one.getKey()) << 4) + dz));
                }
            }
        }
        java.util.Set<Long> left = water;
        for (int i = 0; i < SHORE && !left.isEmpty(); i++) left = grown(left, water, false);
        for (int i = 0; i < SHORE + 1 && !left.isEmpty(); i++) left = grown(left, water, true);
        return left;
    }

    /** Some columns with those beside them that hold water, or without those at their edge. */
    private static java.util.Set<Long> grown(java.util.Set<Long> columns, java.util.Set<Long> water, boolean more) {
        java.util.Set<Long> found = more ? new java.util.HashSet<>(columns) : new java.util.HashSet<>();
        for (long key : columns) {
            boolean whole = true;
            for (int[] side : CoralFalls.SIDES) {
                long beside = ChunkPos.pack(ChunkPos.getX(key) + side[0], ChunkPos.getZ(key) + side[1]);
                if (more && water.contains(beside)) found.add(beside);
                whole &= columns.contains(beside);
            }
            if (!more && whole) found.add(key);
        }
        return found;
    }

    private static Job read(int x, int z, String kept) {
        String[] parts = kept.split(" ");
        List<Long> still = new ArrayList<>();
        for (int i = 1; i + 1 < parts.length; i += 2) still.add(ChunkPos.pack(Integer.parseInt(parts[i]), Integer.parseInt(parts[i + 1])));
        return new Job(ChunkPos.pack(x, z), Integer.parseInt(parts[0]), still);
    }

    private static void add(ServerLevel level, Job job) {
        Collection<Job> jobs = JOBS.computeIfAbsent(level, key -> new ArrayDeque<>());
        if (jobs.stream().noneMatch(other -> other.chunk == job.chunk)) jobs.add(job);
    }

    private static void tick(ServerLevel level) {
        Deque<Job> jobs = JOBS.get(level);
        if (jobs == null || jobs.isEmpty()) return;
        Job job = jobs.peek();
        if (job.wait-- > 0) return;
        if (!job.flowing) {
            job.flowing = run(level, job.chunk, "streams reflow radius " + job.reach);
            job.wait = job.flowing ? SETTLING : AGAIN;
            if (job.flowing || ++job.tries < TRIES) return;
        } else {
            for (long key : job.still) run(level, key, "streams reflow clear radius 1");
        }
        jobs.poll();
        LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(job.chunk), ChunkPos.getZ(job.chunk));
        if (chunk != null) WAITING.remove(chunk);
    }

    /** Runs a command in the middle of a chunk without a word in the chat, and returns whether it did anything. */
    private static boolean run(ServerLevel level, long chunk, String command) {
        boolean[] done = new boolean[1];
        var source = level.getServer().createCommandSourceStack().withLevel(level)
                .withPosition(new Vec3(ChunkPos.getX(chunk) * 16 + 8, level.getSeaLevel(), ChunkPos.getZ(chunk) * 16 + 8))
                .withSuppressedOutput().withCallback((success, result) -> done[0] |= success);
        level.getServer().getCommands().performPrefixedCommand(source, command);
        return done[0];
    }
}
