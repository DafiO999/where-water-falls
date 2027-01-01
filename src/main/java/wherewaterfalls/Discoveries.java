package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * What players find out about the falls: once a second it is looked at where each of them stands, and they get the advancement
 * for it. What lies around a player is planned aside, so nobody waits for it.
 */
final class Discoveries {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int INTERVAL = 20;
    /** How far around a player the falls are looked up, and how far they may go until that is done again. */
    private static final int AROUND = 208;
    private static final int STRAY = 32;
    /** How close to where the water lands, or to its lip, a player stands at a fall. */
    private static final int NEAR = 14;
    private static final int ABOVE = 10;
    /** How close to the source or the end of a river. */
    private static final int AT_END = 20;
    /** How long a river has to be from end to end, and how long a stream beside another mod's rivers. */
    private static final int LONG = 80;
    private static final int LONG_STREAM = 48;
    /** The least a frozen fall drops to count as one. */
    private static final int FROZEN_DROP = 4;
    /** How far one has to fall into the water. */
    private static final double LEAP = 15;
    /** How many sources a player has been to are remembered. */
    private static final int SOURCES = 6;
    private static final String SOURCE = "where_water_falls.source.";

    /** What has to be found for the last advancement besides every {@link Landmark.Kind}. */
    private static final List<String> OTHERS = List.of("frozen", "cherry", "hot_spring", "underground");

    /** Where a stream that isn't planned from the land alone begins and ends, kept in the chunks of both. */
    private static final WaterfallPlatform.Attachment<String> STREAM = WaterfallPlatform.attachment("stream_ends", Codec.STRING);

    private Discoveries() {}

    /** The two ends of a river. */
    private record River(BlockPos source, int endX, int endZ) {}

    /** What was looked up around a player. */
    private record Around(int x, int z, List<Landmark> landmarks, List<BlockPos> frozen, List<River> rivers) implements Surroundings {
        @Override
        public boolean holds(int x, int z) {
            return Math.max(Math.abs(x - this.x), Math.abs(z - this.z)) <= AROUND;
        }
    }

    /** What others may know of it. */
    interface Surroundings {
        List<Landmark> landmarks();

        /** Whether a place lies in what was looked up. */
        boolean holds(int x, int z);
    }

    private static final class Watch {
        CompletableFuture<Around> asked;
        Around around;
        double fell;
    }

    private static final Map<ServerPlayer, Watch> WATCHES = new WeakHashMap<>();

    static void register() {
        WaterfallPlatform.afterLevelTick(level -> {
            if (!level.dimension().equals(Level.OVERWORLD)) return;
            for (ServerPlayer player : level.players()) {
                if (player.isSpectator() || !player.isAlive()) continue;
                Watch watch = WATCHES.computeIfAbsent(player, key -> new Watch());
                double falls = player.isInWater() ? 0 : player.fallDistance;
                // The fall is over a moment before the game notices the water.
                if (watch.fell >= LEAP && falls < watch.fell && level.getFluidState(player.blockPosition()).is(FluidTags.WATER)
                        && at(level, player, 0) != null) award(player, "leap");
                watch.fell = falls;
                if ((level.getGameTime() + player.getId()) % INTERVAL == 0) look(level, player, watch);
            }
        });
    }

    /** What lies around a player, or null while that is still worked out. */
    static Surroundings around(ServerPlayer player) {
        Watch watch = WATCHES.get(player);
        return watch == null ? null : watch.around;
    }

    /** Whether a player stands at one of the special falls, which has to be there. */
    static boolean at(ServerLevel level, ServerPlayer player, Landmark one) {
        return near(level, player, one, at(level, player, NEAR));
    }

    // --- looking ---

    private static void look(ServerLevel level, ServerPlayer player, Watch watch) {
        int x = player.getBlockX();
        int z = player.getBlockZ();
        if (watch.asked != null && watch.asked.isDone()) {
            Around found = watch.asked.exceptionally(failure -> {
                LOGGER.error("Could not look up the falls around a player", failure);
                return null;
            }).join();
            watch.asked = null;
            watch.around = found != null ? found : new Around(x, z, List.of(), List.of(), List.of());
        }
        if (watch.asked == null && (watch.around == null || Math.hypot(watch.around.x - x, watch.around.z - z) > STRAY)) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk != null) watch.asked = ask(level, Era.of(level, chunk), x, z);
        }

        WaterfallEffects.Impact fall = at(level, player, NEAR);
        if (fall != null) {
            award(player, "root");
            if (fall.cavern() > 0 && !level.canSeeSky(player.blockPosition())) found(player, "underground");
            if (level.getBiome(fall.base()).is(Biomes.CHERRY_GROVE)) found(player, "cherry");
        }
        if (behind(level, player)) award(player, "behind");
        if (HermitCamps.at(level, player) != null) award(player, "camp");
        if (player.isInWater() && HotSpringEffects.hot(level, player.blockPosition())) found(player, "hot_spring");
        for (River river : streams(level, x, z)) along(level, player, river, LONG_STREAM);
        if (watch.around == null) return;
        for (River river : watch.around.rivers) along(level, player, river, LONG);
        for (BlockPos pos : watch.around.frozen) {
            if (player.blockPosition().closerThan(pos, NEAR + 6) && icy(level, pos)) found(player, "frozen");
        }
        for (Landmark one : watch.around.landmarks) {
            if (near(level, player, one, fall) && one.state(level) == Landmark.State.THERE) found(player, one.kind.id());
        }
    }

    /** Whether a player stands at one of the special falls: at its water, or in the middle of a place with little of it. */
    private static boolean near(ServerLevel level, ServerPlayer player, Landmark one, WaterfallEffects.Impact fall) {
        BlockPos at = one.at(level);
        if (Math.hypot(at.getX() - player.getX(), at.getZ() - player.getZ()) > one.kind.reach + NEAR) return false;
        if (one.kind.falls()) return fall != null && fall.cavern() == 0 && Math.hypot(at.getX() - fall.base().getX(), at.getZ() - fall.base().getZ()) <= one.kind.reach;
        // Nobody finds them from a cave far below.
        return player.getY() >= level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, player.getBlockX(), player.getBlockZ()) - 12;
    }

    private static CompletableFuture<Around> ask(ServerLevel level, Era era, int x, int z) {
        var asked = new CompletableFuture<Around>();
        WatercoursePlanner.aside(() -> {
            try {
                List<Landmark> landmarks = Landmark.in(era, x - AROUND, z - AROUND, x + AROUND, z + AROUND);
                landmarks.forEach(Landmark::prepare);
                List<BlockPos> frozen = new ArrayList<>();
                List<River> rivers = new ArrayList<>();
                if (!era.shared) courses(era, x, z, frozen, rivers);
                halls(era, x, z, frozen);
                asked.complete(new Around(x, z, landmarks, frozen, rivers));
            } catch (Throwable failure) {
                asked.completeExceptionally(failure);
            }
        });
        return asked;
    }

    private static void courses(Era era, int x, int z, List<BlockPos> frozen, List<River> rivers) {
        WatercoursePlanner planner = era.rivers();
        for (WatercourseShape shape : planner.shapesTouching(x - AROUND, z - AROUND, x + AROUND, z + AROUND)) {
            var source = shape.course.source();
            var end = shape.course.outlet();
            if (end.type() != Watercourse.OutletType.UNDERGROUND) {
                rivers.add(new River(new BlockPos(source.x(), source.y(), source.z()), (int) Math.floor(end.x()), (int) Math.floor(end.z())));
            }
            if (!FrozenRivers.froze(planner, shape)) continue;
            for (WatercourseShape.Step step : shape.steps) {
                if (step.drop() >= FROZEN_DROP) frozen.add(BlockPos.containing(shape.xs[step.index()], step.below(), shape.zs[step.index()]));
            }
        }
    }

    private static void halls(Era era, int x, int z, List<BlockPos> frozen) {
        for (int cx = Math.floorDiv(x - AROUND, UndergroundPlanner.CELL); cx <= Math.floorDiv(x + AROUND, UndergroundPlanner.CELL); cx++) {
            for (int cz = Math.floorDiv(z - AROUND, UndergroundPlanner.CELL); cz <= Math.floorDiv(z + AROUND, UndergroundPlanner.CELL); cz++) {
                era.caves().cell(cx, cz).ifPresent(river -> {
                    for (FrozenHalls.Frozen one : river.frozen) {
                        UndergroundRiver.Hall hall = river.halls.get(one.hall());
                        frozen.add(BlockPos.containing(hall.x(), hall.pool(), hall.z()));
                    }
                });
            }
        }
    }

    /** The fall a player stands at, in its pool, beside it or at its lip, the nearest if there are several. */
    private static WaterfallEffects.Impact at(ServerLevel level, ServerPlayer player, int more) {
        WaterfallEffects.Impact nearest = null;
        double least = Double.MAX_VALUE;
        ChunkPos middle = player.chunkPosition();
        for (int cx = middle.x() - 1; cx <= middle.x() + 1; cx++) {
            for (int cz = middle.z() - 1; cz <= middle.z() + 1; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (WaterfallEffects.Impact impact : WaterfallEffects.impacts(chunk)) {
                    BlockPos base = impact.base();
                    double away = Math.hypot(base.getX() + 0.5 - player.getX(), base.getZ() + 0.5 - player.getZ()) - impact.width() / 2.0;
                    // What leaps into the pool lands further out.
                    if (away > Math.max(more, NEAR) || away >= least || player.getY() < base.getY() - ABOVE
                            || player.getY() > base.getY() + impact.height() + ABOVE || !flows(level, base)) continue;
                    least = away;
                    nearest = impact;
                }
            }
        }
        return nearest;
    }

    /** Where the water of a special fall lands nearest to its middle, for the debug commands. */
    static BlockPos foot(ServerLevel level, Landmark one) {
        BlockPos at = one.at(level);
        BlockPos nearest = null;
        for (int cx = at.getX() - one.kind.reach >> 4; cx <= at.getX() + one.kind.reach >> 4; cx++) {
            for (int cz = at.getZ() - one.kind.reach >> 4; cz <= at.getZ() + one.kind.reach >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (WaterfallEffects.Impact impact : WaterfallEffects.impacts(chunk)) {
                    if (impact.cavern() > 0 || !flows(level, impact.base())) continue;
                    BlockPos base = impact.base();
                    if (nearest == null || away(at, base) < away(at, nearest)) nearest = base;
                }
            }
        }
        return nearest;
    }

    private static double away(BlockPos from, BlockPos to) {
        return Math.hypot(from.getX() - to.getX(), from.getZ() - to.getZ());
    }

    private static boolean flows(ServerLevel level, BlockPos base) {
        return WaterfallEffects.isFallingWater(level, base) || WaterfallEffects.isFallingWater(level, base.above());
    }

    /** Whether a player stands in the dry behind falling water: rock at their back, and a curtain between them and the open. */
    private static boolean behind(ServerLevel level, ServerPlayer player) {
        BlockPos eyes = BlockPos.containing(player.getX(), player.getEyeY(), player.getZ());
        if (!player.onGround() || player.isInWater() || level.canSeeSky(eyes)) return false;
        for (Direction way : Direction.Plane.HORIZONTAL) {
            if (curtain(level, eyes, way) && curtain(level, eyes.below(), way) && walled(level, eyes, way.getOpposite())) return true;
        }
        return false;
    }

    private static boolean curtain(ServerLevel level, BlockPos from, Direction way) {
        for (int i = 1; i <= 6; i++) {
            BlockPos pos = from.relative(way, i);
            if (!LoadedChunks.holds(level, pos)) return false;
            if (WaterfallEffects.isFallingWater(level, pos)) {
                // A drip from the roof is no curtain.
                Direction side = way.getClockWise();
                return WaterfallEffects.isFallingWater(level, pos.relative(side)) || WaterfallEffects.isFallingWater(level, pos.relative(side, -1));
            }
            if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) return false;
        }
        return false;
    }

    private static boolean walled(ServerLevel level, BlockPos from, Direction way) {
        for (int i = 1; i <= 12; i++) {
            BlockPos pos = from.relative(way, i);
            if (!LoadedChunks.holds(level, pos)) return false;
            if (level.getBlockState(pos).isSolidRender()) return true;
        }
        return false;
    }

    private static boolean icy(ServerLevel level, BlockPos pos) {
        for (BlockPos one : BlockPos.betweenClosed(pos.offset(-4, -2, -4), pos.offset(4, 4, 4))) {
            if (LoadedChunks.holds(level, one) && level.getBlockState(one).is(BlockTags.ICE)) return true;
        }
        return false;
    }

    // --- rivers from end to end ---

    /** Notes where a stream begins and ends whose way was only found once the land was there. */
    static void noteStream(ServerLevel level, Watercourse course) {
        var source = course.source();
        int endX = (int) Math.floor(course.outlet().x());
        int endZ = (int) Math.floor(course.outlet().z());
        String ends = source.x() + " " + source.y() + " " + source.z() + " " + endX + " " + endZ;
        for (int[] at : new int[][]{{source.x(), source.z()}, {endX, endZ}}) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(at[0] >> 4, at[1] >> 4);
            if (chunk != null) STREAM.set(chunk, ends);
        }
    }

    private static List<River> streams(ServerLevel level, int x, int z) {
        List<River> found = new ArrayList<>();
        for (int cx = (x >> 4) - 1; cx <= (x >> 4) + 1; cx++) {
            for (int cz = (z >> 4) - 1; cz <= (z >> 4) + 1; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                String ends = chunk == null ? null : STREAM.get(chunk);
                if (ends == null) continue;
                String[] at = ends.split(" ");
                found.add(new River(new BlockPos(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2])),
                        Integer.parseInt(at[3]), Integer.parseInt(at[4])));
            }
        }
        return found;
    }

    /** Remembers the sources a player has been to, with the player, so that the way down may take them days. */
    private static void along(ServerLevel level, ServerPlayer player, River river, int least) {
        if (Math.hypot(river.source.getX() - river.endX, river.source.getZ() - river.endZ) < least) return;
        String tag = SOURCE + river.source.getX() + "." + river.source.getZ();
        boolean been = player.entityTags().contains(tag);
        if (!been && Math.hypot(player.getX() - river.source.getX(), player.getZ() - river.source.getZ()) <= AT_END
                && Math.abs(player.getY() - river.source.getY()) <= AT_END && wet(level, river.source)) {
            List<String> old = player.entityTags().stream().filter(one -> one.startsWith(SOURCE)).toList();
            if (old.size() >= SOURCES) player.removeTag(old.get(0));
            player.addTag(tag);
        } else if (been && Math.hypot(player.getX() - river.endX, player.getZ() - river.endZ) <= AT_END
                && player.getY() >= level.getHeight(Heightmap.Types.OCEAN_FLOOR, river.endX, river.endZ) - 4) {
            award(player, "river");
            player.removeTag(tag);
        }
    }

    private static boolean wet(ServerLevel level, BlockPos source) {
        for (BlockPos one : BlockPos.betweenClosed(source.offset(-3, -3, -3), source.offset(3, 1, 3))) {
            if (LoadedChunks.holds(level, one) && level.getFluidState(one).is(FluidTags.WATER)) return true;
        }
        return false;
    }

    // --- the advancements ---

    /** Notes a kind of fall, which has a part in the last advancement and most often one of its own. */
    private static void found(ServerPlayer player, String kind) {
        if (kind.equals("ring")) award(player, "circle");
        else award(player, kind);
        award(player, "every", kind);
        every(player);
    }

    static void award(ServerPlayer player, String name) {
        award(player, name, "found");
    }

    private static void award(ServerPlayer player, String name, String criterion) {
        // Some kinds have no advancement of their own, and a data pack may have taken out others.
        var advancement = player.level().getServer().getAdvancements().get(id(name));
        if (advancement == null) return;
        var progress = player.getAdvancements().getOrStartProgress(advancement);
        var part = progress.getCriterion(criterion);
        if (part != null && !part.isDone()) player.getAdvancements().award(advancement, criterion);
    }

    /** Gives the last of it to who has found all that this world can have: some kinds may be turned off, or need a newer game. */
    private static void every(ServerPlayer player) {
        var advancement = player.level().getServer().getAdvancements().get(id("every"));
        if (advancement == null) return;
        var progress = player.getAdvancements().getOrStartProgress(advancement);
        if (progress.isDone()) return;
        var settings = WorldSettings.of(player.level().getServer()).now();
        List<String> left = new ArrayList<>();
        for (String criterion : progress.getRemainingCriteria()) {
            Landmark.Kind kind = Landmark.Kind.of(criterion);
            if (kind != null ? kind.known() && kind.on(settings) : OTHERS.contains(criterion)) return;
            left.add(criterion);
        }
        for (String criterion : left) player.getAdvancements().award(advancement, criterion);
    }

    private static Identifier id(String name) {
        return Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, name);
    }
}
