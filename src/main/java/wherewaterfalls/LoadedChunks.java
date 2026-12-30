package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;

/** Work on chunks that has to wait until the land around them is complete. */
final class LoadedChunks {
    private LoadedChunks() {}

    /**
     * Whether the chunk of a place is there to be read. The game's own isLoaded and hasChunk say so of chunks still being
     * made as well, and to read a block of one of those stops the whole server until it is done.
     */
    static boolean holds(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /** Work to be done once on each marked chunk. */
    private record Task(WaterfallPlatform.Attachment<Boolean> mark, BiConsumer<ServerLevel, LevelChunk> action) {
        void run(ServerLevel level, LevelChunk chunk) {
            if (mark.get(chunk) == null || !surrounded(level, chunk)) return;
            mark.remove(chunk);
            try (Era.Work ignored = Era.finish(level, chunk)) {
                action.accept(level, chunk);
            }
        }
    }

    /** What is known of the plans for the chunks of a level. */
    private static final class Plans {
        /** Chunks whose plans were needed since the game started, so that they are still at hand. */
        private final Map<Long, Boolean> known = Collections.synchronizedMap(new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                return size() > KNOWN;
            }
        });
        private final Set<Long> asked = ConcurrentHashMap.newKeySet();
        private final Queue<Long> ready = new ConcurrentLinkedQueue<>();
    }

    private static final int KNOWN = 20_000;
    /** How long a tick may go on with chunks whose plans had to be made first. */
    private static final long SHARE = 20_000_000;
    private static final Map<ServerLevel, Plans> LEVELS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final List<Task> TASKS = new ArrayList<>();

    static void register() {
        WaterfallPlatform.afterLevelTick(level -> {
            Plans plans = LEVELS.get(level);
            if (plans == null) return;
            long began = System.nanoTime();
            Long key;
            while (System.nanoTime() - began < SHARE && (key = plans.ready.poll()) != null) {
                plans.asked.remove(key);
                plans.known.put(key, true);
                LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
                // One that has gone meanwhile keeps its marks, and is looked at when it is back.
                if (chunk != null) for (Task task : TASKS) task.run(level, chunk);
            }
        });
    }

    private static Plans plans(ServerLevel level) {
        return LEVELS.computeIfAbsent(level, key -> new Plans());
    }

    /** Notes that the plans for a chunk are being used, so that it can be finished without a wait. */
    static void planned(ServerLevel level, ChunkPos chunk) {
        plans(level).known.put(ChunkPos.pack(chunk.x(), chunk.z()), true);
    }

    /** Finishes a chunk something was just made in, in the era the thread works in. All chunks around it are complete. */
    static void finishNow(ServerLevel level, LevelChunk chunk) {
        for (Task task : TASKS) {
            if (task.mark.get(chunk) == null) continue;
            task.mark.remove(chunk);
            task.action.accept(level, chunk);
        }
    }

    /**
     * Runs an action once for each marked chunk, as soon as it and all eight chunks around it are complete: features of a
     * neighbour still generating can write into it until then. For a chunk from an earlier session the water around it
     * has to be planned again first. That can take most of a minute, so it is done aside and the server goes on.
     */
    static void whenSurrounded(WaterfallPlatform.Attachment<Boolean> mark, BiConsumer<ServerLevel, LevelChunk> action) {
        Task task = new Task(mark, action);
        TASKS.add(task);
        WaterfallPlatform.onChunkLoad((level, loaded) -> {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    LevelChunk chunk = level.getChunkSource().getChunkNow(loaded.getPos().x() + dx, loaded.getPos().z() + dz);
                    if (chunk == null || mark.get(chunk) == null || !surrounded(level, chunk)) continue;
                    Plans plans = plans(level);
                    long key = ChunkPos.pack(chunk.getPos().x(), chunk.getPos().z());
                    if (plans.known.containsKey(key)) task.run(level, chunk);
                    else if (plans.asked.add(key)) prepare(level, chunk, plans, key);
                }
            }
        }, null);
    }

    private static void prepare(ServerLevel level, LevelChunk chunk, Plans plans, long key) {
        Era era = Era.of(level, chunk);
        ChunkPos pos = chunk.getPos();
        WatercoursePlanner.aside(() -> {
            // Nobody waits for the plans of a world that is being closed.
            if (!level.getServer().isRunning()) return;
            try (Era.Work ignored = Era.in(era)) {
                WatercourseFeature.plan(level, pos);
                UndergroundFeature.plan(level, pos);
                WeepingWallCarver.plan(level, pos);
                CoralCarver.plan(level, pos);
                VolcanoCarver.plan(level, pos);
                SulfurSpringCarver.plan(level, pos);
                WetlandCarver.plan(level, pos);
                PaleCarver.plan(level, pos);
                DryCarver.plan(level, pos);
                MushroomCarver.plan(level, pos);
            } finally {
                plans.ready.add(key);
            }
        });
    }

    private static boolean surrounded(ServerLevel level, LevelChunk chunk) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (level.getChunkSource().getChunkNow(chunk.getPos().x() + dx, chunk.getPos().z() + dz) == null) return false;
            }
        }
        return true;
    }
}
