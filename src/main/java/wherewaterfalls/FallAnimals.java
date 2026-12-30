package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import wherewaterfalls.WaterFish.Body;
import wherewaterfalls.WaterFish.Climate;
import wherewaterfalls.settings.Setting;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Animals in the water this mod makes: fish in all of it that is deep enough, axolotls in the halls of underground rivers,
 * and frogs on some of the shores. The game itself has river fish only at sea level, axolotls only in lush caves and
 * frogs only in swamps. {@link WaterFish} knows which fish live where.
 *
 * <p>They come while a player is near, never with the land: the game takes away fish more than 64 blocks from every
 * player, so any made with the land would be gone before someone sees them. All are the game's own and leave as its own
 * do. A place is filled in the first seconds of a visit, and then gets another group only now and then. Frogs never leave
 * by themselves, so a place gets them once and for all.
 */
final class FallAnimals {
    /** Marks the animals brought here, to tell them from the game's own when they are counted. */
    static final String TAG = "where_water_falls";

    private static final long AXOLOTL_SALT = 0x41786F6C6F746CL;

    /** Ticks between two looks at the same fall or hall. */
    private static final int LOOK_INTERVAL = 40;
    /** Someone not seen at a place for this long, in ticks, arrives there anew. */
    private static final int AWAY = 200;
    /** Groups a place gets on arrival, one with every look. */
    private static final int FIRST_GROUPS = 3;
    /** Looks without finding room for a group until a place rests. */
    private static final int MOST_MISSES = 10;
    /** Looks at a hall on each round in which its axolotls may come. */
    private static final int MOST_LOOKS = 20;
    /** Ticks until a place gets another group. */
    private static final int REST = 4800;

    /** Animals appear at most this far from a player: the game draws no cod or tropical fish further off than 28 or 30 blocks. */
    private static final int FURTHEST = 30;
    /** Nothing appears nearer to a player than this, or than {@link #BEHIND} behind their back. */
    private static final int NEAREST = 12;
    private static final int BEHIND = 7;
    /** How far from where a fall lands its pools and lakes are looked for. */
    private static final int AROUND_FALL = 28;

    /** Ticks between two looks around a player for water without fish, and the places looked at each time. */
    private static final int SEARCH_INTERVAL = 20;
    private static final int SEARCHED = 40;
    /** Of those, the most that turn out to be water, which take longer to look at. */
    private static final int MOST_WATER = 3;
    /** The most schools that come around a player at one look. */
    private static final int SCHOOLS = 2;
    /** Share of the places looked at that lie ahead of a player, and how far to either side of where they look, in radians. */
    private static final double AHEAD = 0.65;
    private static final double SIDEWAYS = 0.8;
    /** How deep under the surface fish come at most, where they can be seen from above. */
    private static final int UPPER = 2;
    /** Where water turns out too shallow or narrow, so many places are tried this near to it: small waters have few that will do. */
    private static final int NUDGES = 8;
    private static final int NUDGED = 7;
    /** The stretch of water that is filled at once and then rests is as long as a square of this many blocks, as a power of two. */
    private static final int STRETCH = 5;
    /** A stretch further than this from everyone has lost its fish, and gets new ones when someone comes back. */
    private static final int LEFT = 72;
    /** Ticks until a stretch with enough fish is looked at again, and until one that got its schools gets another. */
    private static final int FULL = 200;
    private static final int PAUSE = 1200;
    /** Nothing comes this near to hot water, nor this near to a hall whose water nothing lives in, as it would swim there. */
    private static final int HOT_REACH = 24;
    private static final int DEAD_REACH = 40;
    /** How far beyond the lake of a hall its walls are looked for, and how many halls are remembered. */
    private static final int HALL_WALLS = 24;
    private static final int MOST_HALLS = 256;
    /** How hard falling and running water takes a fish with it, each time it is looked at. */
    private static final double CARRIED = 0.12;
    private static final double SUNK = 0.3;
    /** How hard a fish swims out of water that magma pulls down, sideways and up, and how far it sees calm water. */
    private static final double ESCAPES = 0.5;
    private static final double RISES = 0.25;
    private static final int ESCAPE = 5;
    /** How far above and below a player underground the water of a cave is looked for. */
    private static final int CAVE_UP = 20;
    private static final int CAVE_DOWN = 28;
    /** Someone this far below the ground is in a cave. */
    private static final int ROOF = 6;
    /** Stands for the height of a stretch under the open sky. */
    private static final int OPEN = 1000;
    /** How far magma keeps fish away. */
    private static final int HEAT = 6;
    /** How far around a place its water is looked at for how much room there is. */
    private static final int LOOKED_AT = 9;
    /** How far around a place its fish are counted. */
    private static final int BESIDE = 14;

    /** The game counts all fish this far around a player. */
    private static final int COUNTED = 64;
    /** Only fish this near, which can be seen, count towards how many a player has around; as many again may be further off. */
    private static final int SEEN = 32;
    /** How many fish of ours come around a player however many of the game's own there are. */
    private static final int SURE_FISH = 6;
    /** Most axolotls of ours around a player; the game stops its own at 5. */
    private static final int MOST_AXOLOTLS = 4;
    /** Share of the halls with axolotls; those with moss always have some. */
    private static final double AXOLOTL_HALLS = 0.7;
    /** Axolotls leave the fish of a hall alone, for this many ticks at a time, while there are only so few of them. */
    private static final int SPARED_FISH = 3;
    private static final long FED = 2400;

    /** Share of the places with frogs: where it is hot and wet or mossy, and in mild country. */
    private static final double WET_FROGS = 0.8;
    private static final double MILD_FROGS = 0.4;
    /** No frogs come where there are some this near already. */
    private static final int FROGS_APART = 48;
    /** How far frogs wander from where the first of them sat. */
    private static final int FROG_HOME = 8;
    private static final long FROG_SALT = 0x46726F6773L;

    /** The chunks whose falls or halls have had their frogs. */
    private static final WaterfallPlatform.Attachment<Boolean> FROGS = WaterfallPlatform.attachment("fall_frogs", Codec.BOOL);

    /** Who was where, by the place a fall lands or the middle of a hall. Only the server's own thread uses it. */
    private static final Map<ServerLevel, Map<BlockPos, Visit>> VISITS = new WeakHashMap<>();
    /** The stretches of water near players that have been given fish, by their square. Only the server's own thread uses it. */
    private static final Map<ServerLevel, Map<Long, Stretch>> STRETCHES = new WeakHashMap<>();
    /** What the halls near players are like, by their middle. */
    private static final Map<ServerLevel, Map<BlockPos, Hall>> HALLS = new WeakHashMap<>();

    private FallAnimals() {}

    /** Registers what the chunks remember; must run while the game starts. */
    static void register() {}

    /** A place with someone near it. */
    private static final class Visit {
        long seen;
        long next;
        int groups;
        int misses;
        Climate climate;
        /** Looks left to find places for the axolotls of a hall. */
        int looks = MOST_LOOKS;
        /** Whether there is nothing more to do about frogs. */
        boolean frogs;

        private void brought(long time) {
            misses = 0;
            next = ++groups < FIRST_GROUPS ? time : time + REST;
        }

        private void missed(long time) {
            if (++misses < MOST_MISSES) return;
            misses = 0;
            next = time + REST / 4;
        }
    }

    /** A stretch of water near a player. */
    private static final class Stretch {
        long next;
        int groups;
    }

    /** What a hall is like, whether all of it was loaded when it was looked at, and when that was. */
    private record Hall(Climate climate, boolean whole, long seen) {}

    /** A place for a fish under the surface of water that is so many blocks deep. */
    private record Spot(BlockPos surface, BlockPos pos, int deep) {}

    /** Brings fish to the pools and lakes around the falls of a chunk that lie in the open. */
    static void outside(ServerLevel level, List<WaterfallEffects.Impact> impacts, long time) {
        for (WaterfallEffects.Impact impact : impacts) {
            BlockPos base = impact.base();
            if (impact.cavern() > 0) continue;
            Visit visit = visit(level, base, time, AROUND_FALL + FURTHEST);
            if (visit == null) continue;
            RandomSource random = level.getRandom();
            if (!visit.frogs) {
                visit.frogs = frogs(level, base, frogShare(level, base), () -> shore(level, impact, random), random);
            }
            if (!due(level, visit, time)) continue;
            boolean brought = false;
            for (int i = 0; i < 12 && !brought; i++) {
                // The pool someone at the fall looks into comes first, then whatever lies around and above it.
                Spot spot = outside(level, impact, visit.groups % 2 == 0 && i < 9, random);
                if (spot == null) continue;
                WaterFish.Water water = WaterFish.water(level, spot.surface(), false);
                brought = fish(level, spot, water.body(), water.climate(), room(level, spot.pos(), water.body()), random);
            }
            if (brought) visit.brought(time);
            else visit.missed(time);
        }
    }

    /** Brings fish and axolotls to the lake of an underground hall. */
    static void hall(ServerLevel level, UndergroundLife.Place place, long time) {
        Visit visit = visit(level, place.pos(), time, place.reach() + FURTHEST);
        if (visit == null) return;
        if (visit.climate == null) visit.climate = hallClimate(level, place);
        if (visit.climate == Climate.SULFUR) return;
        feed(level, place);
        RandomSource random = level.getRandom();
        if (visit.looks > 0 && level.getGameRules().get(GameRules.SPAWN_MOBS)) {
            visit.looks = axolotls(level, place, visit.climate, random) ? visit.looks - 1 : 0;
        }
        if (!visit.frogs) {
            visit.frogs = frogs(level, place.pos(), visit.climate == Climate.MOSS ? WET_FROGS : 0, () -> shore(level, place, random),
                    random);
        }
        if (!due(level, visit, time)) return;
        if (visit.groups >= FIRST_GROUPS) visit.looks = MOST_LOOKS;
        boolean brought = false;
        for (int i = 0; i < 8 && !brought; i++) {
            BlockPos surface = UndergroundLife.overLake(level, place, random);
            if (surface == null) continue;
            Spot spot = settle(level, surface.below(), 8, random);
            if (spot != null) {
                brought = fish(level, spot, Body.HALL, visit.climate, Math.min(Body.HALL.room, 2 + place.reach() / 2), random);
            }
        }
        if (brought) visit.brought(time);
        else visit.missed(time);
    }

    /**
     * Brings fish to whatever water of ours lies around each player: along rivers and brooks, in lakes, ponds, old arms,
     * marshes and mouths, and in the streams of caves. Places are drawn at random and most are given up at the first look,
     * so it costs the same however much water there is.
     */
    static void along(ServerLevel level, long time) {
        if (!level.getGameRules().get(GameRules.SPAWN_MOBS)) return;
        Map<Long, Stretch> stretches = STRETCHES.computeIfAbsent(level, key -> new HashMap<>());
        if (time % FULL == 0) stretches.keySet().removeIf(square -> left(level, square));
        for (ServerPlayer player : level.players()) {
            if (Math.floorMod(time / 4 + player.getId(), SEARCH_INTERVAL / 4) != 0) continue;
            carry(level, player);
            for (int i = 0; i < SCHOOLS; i++) along(level, player, stretches, time);
        }
    }

    private static void along(ServerLevel level, ServerPlayer player, Map<Long, Stretch> stretches, long time) {
        RandomSource random = level.getRandom();
        // Water doesn't count as a roof, so someone who dives is still in the open.
        boolean under = player.getY() < level.getHeight(Heightmap.Types.OCEAN_FLOOR, player.getBlockX(), player.getBlockZ()) - ROOF;
        double ahead = Math.toRadians(player.getYRot() + 90);
        int found = 0;
        for (int i = 0; i < SEARCHED && found < MOST_WATER; i++) {
            double angle = random.nextDouble() < AHEAD ? ahead + (2 * random.nextDouble() - 1) * SIDEWAYS
                    : random.nextDouble() * Math.PI * 2;
            // Every distance is as likely as any other, so there are more fish near than far.
            double away = Mth.lerp(random.nextDouble(), BEHIND, FURTHEST);
            int x = Mth.floor(player.getX() + Math.cos(angle) * away);
            int z = Mth.floor(player.getZ() + Math.sin(angle) * away);
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) continue;
            int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            boolean cave = under && player.getY() < top - ROOF;
            if (cave ? !UndergroundFeature.carved(chunk) : !WatercourseFeature.carved(chunk)) continue;
            BlockPos surface = cave ? caveWater(level, x, Math.min(player.getBlockY() + CAVE_UP, top - ROOF), player.getBlockY() - CAVE_DOWN, z)
                    : openWater(level, x, top, z);
            if (surface == null || !unseen(level, surface)) continue;
            found++;
            long square = BlockPos.asLong(x >> STRETCH, cave ? surface.getY() >> STRETCH : OPEN, z >> STRETCH);
            Stretch stretch = stretches.get(square);
            if (stretch != null && time < stretch.next) continue;
            Spot spot = settle(level, surface, 4, random);
            for (int k = 0; k < NUDGES && spot == null; k++) {
                BlockPos beside = surface.offset(random.nextInt(2 * NUDGED + 1) - NUDGED, 0, random.nextInt(2 * NUDGED + 1) - NUDGED);
                if (level.getChunkSource().getChunkNow(beside.getX() >> 4, beside.getZ() >> 4) == null) continue;
                if (still(level, beside) && !still(level, beside.above())) spot = settle(level, beside, 4, random);
            }
            if (spot == null) continue;
            WaterFish.Water water = WaterFish.water(level, spot.surface(), cave);
            if (stretch == null) stretches.put(square, stretch = new Stretch());
            if (!fish(level, spot, water.body(), water.climate(), room(level, spot.pos(), water.body()), random)) {
                stretch.next = time + FULL;
            } else {
                if (++stretch.groups >= water.body().kinds) stretch.next = time + PAUSE;
                return;
            }
        }
    }

    /**
     * Lets running water take fish along: the game doesn't, so they would hang in a fall they swam into and never leave it.
     * And lets them swim away from magma, which would pull them down and burn them.
     */
    private static void carry(ServerLevel level, ServerPlayer player) {
        for (Entity fish : level.getEntities((Entity) null, box(player.blockPosition(), FURTHEST), one -> isFish(one) && ours(one))) {
            FluidState water = level.getFluidState(fish.blockPosition());
            if (!water.is(FluidTags.WATER)) continue;
            if (pulled(level, fish.blockPosition())) escape(level, fish);
            if (water.isSource()) continue;
            boolean falls = !level.getFluidState(fish.blockPosition().below()).isEmpty();
            fish.setDeltaMovement(fish.getDeltaMovement().add(water.getFlow(level, fish.blockPosition()).multiply(CARRIED, 0, CARRIED))
                    .add(0, falls ? -SUNK : 0, 0));
        }
    }

    /** Whether magma pulls the water here down, or lies right below. */
    private static boolean pulled(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).is(Blocks.BUBBLE_COLUMN) || level.getBlockState(pos.below()).is(Blocks.MAGMA_BLOCK);
    }

    /** Sends a fish to the nearest calm water beside it. */
    private static void escape(ServerLevel level, Entity fish) {
        Direction best = null;
        int nearest = ESCAPE + 1;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            for (int away = 1; away < nearest; away++) {
                BlockPos pos = fish.blockPosition().relative(side, away);
                if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null || !still(level, pos)) break;
                if (pulled(level, pos)) continue;
                best = side;
                nearest = away;
            }
        }
        if (best != null) fish.setDeltaMovement(best.getStepX() * ESCAPES, RISES, best.getStepZ() * ESCAPES);
    }

    /** Whether nobody is near a stretch of water any more. */
    private static boolean left(ServerLevel level, long square) {
        double x = (BlockPos.getX(square) + 0.5) * (1 << STRETCH);
        double z = (BlockPos.getZ(square) + 0.5) * (1 << STRETCH);
        for (ServerPlayer player : level.players()) {
            if (Mth.square(player.getX() - x) + Mth.square(player.getZ() - z) < LEFT * LEFT) return false;
        }
        return true;
    }

    /** The visit to a place that is to be looked at now, or null. */
    private static Visit visit(ServerLevel level, BlockPos place, long time, int reach) {
        if (Math.floorMod(time + place.hashCode() * 4L, LOOK_INTERVAL) != 0) return null;
        boolean near = false;
        for (ServerPlayer player : level.players()) near |= player.distanceToSqr(Vec3.atCenterOf(place)) < reach * reach;
        if (!near) return null;
        Map<BlockPos, Visit> visits = VISITS.computeIfAbsent(level, key -> new HashMap<>());
        Visit visit = visits.get(place);
        if (visit == null || time - visit.seen > AWAY || time < visit.seen) {
            visits.values().removeIf(old -> time - old.seen > AWAY || time < old.seen);
            visits.put(place, visit = new Visit());
        }
        visit.seen = time;
        return visit;
    }

    private static boolean due(ServerLevel level, Visit visit, long time) {
        return time >= visit.next && level.getGameRules().get(GameRules.SPAWN_MOBS);
    }

    // --- where

    /** A place in deep, still water under the open sky near a fall, in the pool it lands in or anywhere, or null. */
    private static Spot outside(ServerLevel level, WaterfallEffects.Impact impact, boolean pool, RandomSource random) {
        double angle = random.nextDouble() * Math.PI * 2;
        double away = random.nextDouble() * (pool ? 6 + impact.width() : AROUND_FALL);
        int x = impact.base().getX() + (int) Math.round(Math.cos(angle) * away);
        int z = impact.base().getZ() + (int) Math.round(Math.sin(angle) * away);
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return null;
        BlockPos surface = openWater(level, x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
        if (surface == null) return null;
        int above = surface.getY() - impact.base().getY();
        return above > -8 && above < (pool ? 2 : impact.height() + 8) ? settle(level, surface, 8, random) : null;
    }

    /** The surface of still water under the open sky, below the height of the land there, or null. */
    private static BlockPos openWater(ServerLevel level, int x, int top, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // Under the ice of a frozen lake there are fish too.
        for (int y = top - 1; y > top - 4; y--) {
            if (still(level, pos.set(x, y, z))) return pos.immutable();
            if (!level.getBlockState(pos).is(BlockTags.ICE) && y < top - 1) return null;
        }
        return null;
    }

    /** The highest surface of still water in a cave between two heights, or null. */
    private static BlockPos caveWater(ServerLevel level, int x, int from, int to, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        boolean open = false;
        for (int y = from; y > to; y--) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (open && still(level, pos)) return pos.immutable();
            open = state.isAir();
        }
        return null;
    }

    /**
     * A depth to swim at below a surface, or null where the water is shallow or, if it must be calm, narrow or flows.
     *
     * @param sides how many of the blocks beside it must be water that is still as well: none, the 4 next to it, or all 8
     */
    private static Spot settle(ServerLevel level, BlockPos surface, int sides, RandomSource random) {
        if (!unseen(level, surface) || !loaded(level, surface, LOOKED_AT)) return null;
        int deep = 1;
        while (deep < 12 && still(level, surface.below(deep))) deep++;
        if (deep < 2) return null;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -2; sides > 0 && dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                boolean beside = sides == 8 ? Math.abs(dx) < 2 && Math.abs(dz) < 2 : Math.abs(dx) + Math.abs(dz) < 2;
                pos.set(surface.getX() + dx, surface.getY() - 1, surface.getZ() + dz);
                if (!LoadedChunks.holds(level, pos) || beside && !still(level, pos)) return null;
                // Nor right beside a lip, a fall or a rapid.
                FluidState water = level.getFluidState(pos.move(0, 1, 0));
                if (!water.isEmpty() && !water.isSource()) return null;
            }
        }
        if (hot(level, surface) || lifeless(level, surface)) return null;
        return new Spot(surface, surface.below(1 + random.nextInt(Math.min(deep - 1, UPPER))), deep);
    }

    /** Whether the water of a hot spring or of a sulfur hall lies so near that what comes here would swim into it. */
    private static boolean lifeless(ServerLevel level, BlockPos pos) {
        for (int x = pos.getX() - DEAD_REACH >> 4; x <= pos.getX() + DEAD_REACH >> 4; x++) {
            for (int z = pos.getZ() - DEAD_REACH >> 4; z <= pos.getZ() + DEAD_REACH >> 4; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                for (long hot : HotSpringEffects.water(chunk)) {
                    if (pos.distSqr(BlockPos.of(hot)) < HOT_REACH * HOT_REACH) return true;
                }
                for (UndergroundLife.Place place : UndergroundLife.places(chunk)) {
                    if (place.height() == 0 || place.lava() || Math.abs(place.pos().getY() - pos.getY()) > DEAD_REACH
                            || place.pos().distSqr(pos) > Mth.square(DEAD_REACH + place.reach())) continue;
                    if (hall(level, place) == Climate.SULFUR) return true;
                }
            }
        }
        return false;
    }

    /** What a hall is like. It is looked at once, or again after a while as long as part of it isn't loaded. */
    private static Climate hall(ServerLevel level, UndergroundLife.Place place) {
        Map<BlockPos, Hall> halls = HALLS.computeIfAbsent(level, key -> new HashMap<>());
        Hall hall = halls.get(place.pos());
        long time = level.getGameTime();
        if (hall != null && (hall.whole() || time - hall.seen() < FULL)) return hall.climate();
        if (halls.size() >= MOST_HALLS) halls.clear();
        hall = new Hall(hallClimate(level, place), loaded(level, place.pos(), place.reach() + HALL_WALLS), time);
        halls.put(place.pos(), hall);
        return hall.climate();
    }

    /** Whether the land around a place is there, so that looking at it never loads any. */
    private static boolean loaded(ServerLevel level, BlockPos pos, int reach) {
        for (int x = pos.getX() - reach >> 4; x <= pos.getX() + reach >> 4; x++) {
            for (int z = pos.getZ() - reach >> 4; z <= pos.getZ() + reach >> 4; z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    /** Whether the bed around here glows with magma, which heats the water and burns what swims down to it. */
    private static boolean hot(ServerLevel level, BlockPos surface) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -HEAT; dx <= HEAT; dx++) {
            for (int dz = -HEAT; dz <= HEAT; dz++) {
                pos.set(surface.getX() + dx, surface.getY(), surface.getZ() + dz);
                if (!LoadedChunks.holds(level, pos)) continue;
                for (int i = 0; i < 12 && level.getFluidState(pos).is(FluidTags.WATER); i++) pos.move(0, -1, 0);
                if (level.getBlockState(pos).is(Blocks.MAGMA_BLOCK)) return true;
            }
        }
        return false;
    }

    static boolean still(ServerLevel level, BlockPos pos) {
        if (!LoadedChunks.holds(level, pos)) return false;
        FluidState fluid = level.getFluidState(pos);
        return fluid.is(FluidTags.WATER) && fluid.isSource() && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }

    /** How many fish suit the open water around a place: two or three in a small pool, more in a lake. */
    private static int room(ServerLevel level, BlockPos pos, Body body) {
        int open = 0;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int dx = -LOOKED_AT; dx <= LOOKED_AT; dx += 3) {
            for (int dz = -LOOKED_AT; dz <= LOOKED_AT; dz += 3) {
                if (still(level, at.set(pos.getX() + dx, pos.getY(), pos.getZ() + dz))) open++;
            }
        }
        return Math.min(body.room, 2 + open / 3);
    }

    /** Whether nobody sees an animal appear here, and someone is near enough for it to stay. */
    private static boolean unseen(ServerLevel level, BlockPos pos) {
        boolean near = false;
        Vec3 at = Vec3.atCenterOf(pos);
        for (ServerPlayer player : level.players()) {
            double distance = Math.sqrt(player.distanceToSqr(at));
            near |= distance < FURTHEST;
            if (distance >= NEAREST) continue;
            boolean behind = player.getViewVector(1).dot(at.subtract(player.getEyePosition())) < 0;
            if (distance < BEHIND || !behind) return false;
        }
        return near;
    }

    // --- what

    /** Tells the look of a hall from the rock around its lake, so halls of older worlds are known as well. */
    private static Climate hallClimate(ServerLevel level, UndergroundLife.Place place) {
        int sulfur = 0;
        int ice = 0;
        int moss = level.getBiome(place.pos()).is(Biomes.LUSH_CAVES) ? 9 : 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 48; i++) {
            double angle = i * Math.PI / 8;
            double rise = i / 16 * 0.5;
            for (int away = 2; away < place.reach() + HALL_WALLS; away++) {
                pos.set(place.pos().getX() + (int) Math.round(Math.cos(angle) * away), place.pos().getY() + 1 + (int) (away * rise),
                        place.pos().getZ() + (int) Math.round(Math.sin(angle) * away));
                if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) break;
                BlockState rock = level.getBlockState(pos);
                if (rock.getCollisionShape(level, pos).isEmpty()) continue;
                if (!rock.is(Blocks.TUFF) && (rock.is(SulfurFalls.SULFUR) || rock.is(SulfurFalls.CINNABAR))) sulfur++;
                if (rock.is(BlockTags.ICE) || rock.is(Blocks.SNOW_BLOCK)) ice++;
                if (rock.is(Blocks.MOSS_BLOCK) || rock.is(Blocks.MOSSY_COBBLESTONE) || rock.is(Blocks.ROOTED_DIRT)) moss++;
                break;
            }
        }
        return sulfur > 7 ? Climate.SULFUR : ice > 11 ? Climate.COLD : moss > 7 ? Climate.MOSS : Climate.CAVE;
    }

    /** Brings a school of fish of a kind that lives in this stretch of water, unless there are enough. */
    private static boolean fish(ServerLevel level, Spot spot, Body body, Climate climate, int room, RandomSource random) {
        if (climate == Climate.SULFUR || !WorldSettings.of(level.getServer()).now().on(Setting.FISH)) return false;
        BlockPos pos = spot.pos();
        if (PaleFalls.silent(level, pos)) return false;
        double amount = WorldSettings.of(level.getServer()).now().share(Setting.FISH_AMOUNT);
        room = (int) Math.ceil(room * amount);
        int least = (int) Math.ceil(body.least * Math.min(1, amount));
        int around = (int) Math.ceil(body.around * amount);
        int here = count(level, pos, BESIDE, FallAnimals::isFish);
        if (room - here < least) return false;
        int near = 0;
        int ours = 0;
        int oursNear = 0;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(Vec3.atCenterOf(pos)) > COUNTED * COUNTED) continue;
            near = Math.max(near, count(level, player.blockPosition(), SEEN, FallAnimals::isFish));
            oursNear = Math.max(oursNear, count(level, player.blockPosition(), SEEN, fish -> isFish(fish) && ours(fish)));
            ours = Math.max(ours, count(level, player.blockPosition(), COUNTED, fish -> isFish(fish) && ours(fish)));
        }
        int most = Math.min(room - here, Math.min(2 * around - ours,
                Math.max(Math.min(SURE_FISH, around) - oursNear, around - near)));
        if (most < least) return false;
        WaterFish.Sort sort = WaterFish.sort(level.getSeed(), pos, body, climate, random);
        return bring(level, sort.kind(), pos, sort.school(body, most, random), fish -> sort.dress(fish, body, spot.deep(), random), random);
    }

    /** Brings an axolotl to a hall if one finds a place now; returns whether the hall is still short of any. */
    private static boolean axolotls(ServerLevel level, UndergroundLife.Place place, Climate climate, RandomSource random) {
        double common = WorldSettings.of(level.getServer()).now().common(Setting.AXOLOTLS, Setting.AXOLOTLS_COMMON);
        // Too cold for them among ice.
        if (common == 0) return false;
        if (climate == Climate.COLD || climate != Climate.MOSS && new SplittableRandom(WatercoursePlanner.mix(level.getSeed()
                ^ AXOLOTL_SALT, place.pos().getX(), place.pos().getZ())).nextDouble() >= AXOLOTL_HALLS * common) return false;
        int most = place.reach() < 6 ? 1 : place.reach() < 11 ? 2 : 3;
        if (count(level, place.pos(), place.reach() + 16, FallAnimals::isAxolotl) >= most) return false;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(Vec3.atCenterOf(place.pos())) < Mth.square(COUNTED + place.reach())
                    && count(level, player.blockPosition(), COUNTED, FallAnimals::isAxolotl) >= MOST_AXOLOTLS) return false;
        }
        for (int i = 0; i < 6; i++) {
            BlockPos surface = UndergroundLife.overLake(level, place, random);
            // Where a hall opens to the sky it is no place for them.
            if (surface == null || level.canSeeSky(surface)) continue;
            Spot spot = settle(level, surface.below(), 0, random);
            if (spot != null && bring(level, EntityTypes.AXOLOTL, spot.pos(), 1, FallAnimals::sate, random)) return true;
        }
        return true;
    }

    /** Keeps the axolotls of a hall from eating its last fish; with more fish about, they hunt as they always do. */
    private static void feed(ServerLevel level, UndergroundLife.Place place) {
        if (count(level, place.pos(), place.reach() + 16, FallAnimals::isFish) > SPARED_FISH) return;
        for (Entity animal : level.getEntities((Entity) null, box(place.pos(), place.reach() + 16), FallAnimals::isAxolotl)) {
            if (ours(animal)) sate((Mob) animal);
        }
    }

    private static void sate(Mob axolotl) {
        ((Axolotl) axolotl).getBrain().setMemoryWithExpiry(MemoryModuleType.HAS_HUNTING_COOLDOWN, true, FED);
    }

    // --- frogs

    private static double frogShare(ServerLevel level, BlockPos pos) {
        // The low falls between the pools of a sulfur spring are far too hot for them.
        if (SulfurSprings.of(level).covers(pos.getX(), pos.getZ(), pos.getX(), pos.getZ()) || OwnFalls.stands(level, pos, "sulfur")) return 0;
        Holder<Biome> biome = level.getBiome(pos);
        if (biome.is(Biomes.SWAMP)) return WET_FROGS;
        return switch (WaterFish.climate(level, pos)) {
            case HOT -> WET_FROGS;
            case MILD -> MILD_FROGS;
            default -> 0;
        };
    }

    /** Brings the frogs of a place, two or three and only once; returns whether there is nothing more to do. */
    private static boolean frogs(ServerLevel level, BlockPos place, double share, Supplier<BlockPos> shore, RandomSource random) {
        if (new SplittableRandom(WatercoursePlanner.mix(level.getSeed() ^ FROG_SALT, place.getX(), place.getZ())).nextDouble()
                >= share * WorldSettings.of(level.getServer()).now().common(Setting.FROGS, Setting.FROGS_COMMON)) return true;
        LevelChunk chunk = level.getChunkSource().getChunkNow(place.getX() >> 4, place.getZ() >> 4);
        if (chunk == null || !level.getGameRules().get(GameRules.SPAWN_MOBS)) return false;
        if (FROGS.getOrElse(chunk, false)) return true;
        if (count(level, place, FROGS_APART, animal -> animal.isAlive() && animal.getType() == EntityTypes.FROG) == 0) {
            int brought = 0;
            int most = 2 + random.nextInt(2);
            BlockPos first = null;
            for (int i = 0; i < 60 && brought < most && (first != null || i < 24); i++) {
                // The others sit near the first one.
                BlockPos pos = first == null ? shore.get() : first.offset(random.nextInt(9) - 4, random.nextInt(3) - 1,
                        random.nextInt(9) - 4);
                if (pos == null || first != null && !ashore(level, pos) || !unseen(level, pos)) continue;
                Mob frog = place(level, EntityTypes.FROG, pos, 0, null, random);
                if (frog == null) continue;
                // It would stay anyway; so it doesn't count towards the animals the game allows around a player.
                frog.setPersistenceRequired();
                if (first == null) first = pos;
                frog.setHomeTo(first, FROG_HOME);
                brought++;
            }
            if (brought == 0) return false;
        }
        FROGS.set(chunk, true);
        chunk.markUnsaved();
        return true;
    }

    /** Dry ground right beside the pool of a fall in the open, or null. */
    private static BlockPos shore(ServerLevel level, WaterfallEffects.Impact impact, RandomSource random) {
        double angle = random.nextDouble() * Math.PI * 2;
        double away = 3 + random.nextDouble() * (9 + impact.width());
        int x = impact.base().getX() + (int) Math.round(Math.cos(angle) * away);
        int z = impact.base().getZ() + (int) Math.round(Math.sin(angle) * away);
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return null;
        BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
        return Math.abs(pos.getY() - impact.base().getY()) < 4 && ashore(level, pos) ? pos : null;
    }

    /** Dry ground right beside the lake of a hall, or null. */
    private static BlockPos shore(ServerLevel level, UndergroundLife.Place place, RandomSource random) {
        double angle = random.nextDouble() * Math.PI * 2;
        for (int away = 2; away < place.reach() + 14; away++) {
            BlockPos pos = place.pos().offset((int) Math.round(Math.cos(angle) * away), 0, (int) Math.round(Math.sin(angle) * away));
            if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return null;
            for (int up = 0; up < 2; up++) if (ashore(level, pos.above(up))) return pos.above(up);
        }
        return null;
    }

    /** Whether a frog can sit here, on natural ground with water at most two blocks away. */
    private static boolean ashore(ServerLevel level, BlockPos pos) {
        if (!LoadedChunks.holds(level, pos)) return false;
        BlockState ground = level.getBlockState(pos.below());
        if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.above()).isAir()
                || !ground.isFaceSturdy(level, pos.below(), Direction.UP) || ground.is(Blocks.MAGMA_BLOCK)
                || ground.is(BlockTags.LOGS)) return false;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int down = 1; down < 3; down++) if (still(level, pos.offset(dx, -down, dz))) return true;
            }
        }
        return false;
    }

    /** Puts one animal into the world, with what it shares with its group, or returns null where it has no room. */
    private static Mob place(ServerLevel level, EntityType<? extends Mob> type, BlockPos pos, double up, SpawnGroupData[] group,
                             RandomSource random) {
        Mob animal = type.create(level, EntitySpawnReason.NATURAL);
        if (animal == null) return null;
        animal.snapTo(pos.getX() + 0.5, pos.getY() + up, pos.getZ() + 0.5, random.nextFloat() * 360, 0);
        if (!level.noCollision(animal)) return null;
        SpawnGroupData shared = animal.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), EntitySpawnReason.NATURAL,
                group == null ? null : group[0]);
        if (group != null) group[0] = shared;
        animal.addTag(TAG);
        return level.addFreshEntity(animal) ? animal : null;
    }

    /** Brings a group of one kind around a place, each given its look or mood once it is there. */
    private static boolean bring(ServerLevel level, EntityType<? extends Mob> type, BlockPos middle, int count, Consumer<Mob> each,
                                 RandomSource random) {
        // One group is one school.
        SpawnGroupData[] group = new SpawnGroupData[1];
        int brought = 0;
        for (int i = 0; i < count * 4 && brought < count; i++) {
            BlockPos pos = brought == 0 ? middle : middle.offset(random.nextInt(5) - 2, random.nextInt(3) - 1,
                    random.nextInt(5) - 2);
            Mob animal = still(level, pos) ? place(level, type, pos, 0.2, group, random) : null;
            if (animal == null) continue;
            each.accept(animal);
            brought++;
        }
        return brought > 0;
    }

    // --- how many

    private static int count(ServerLevel level, BlockPos middle, int reach, Predicate<Entity> which) {
        return level.getEntities((Entity) null, box(middle, reach), which).size();
    }

    private static AABB box(BlockPos middle, int reach) {
        return new AABB(middle).inflate(reach);
    }

    private static boolean isFish(Entity animal) {
        return animal.isAlive() && animal.getType().getCategory() == MobCategory.WATER_AMBIENT;
    }

    private static boolean isAxolotl(Entity animal) {
        return animal.isAlive() && animal instanceof Axolotl;
    }

    private static boolean ours(Entity animal) {
        return animal.entityTags().contains(TAG);
    }
}
