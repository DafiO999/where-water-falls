package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Camps somebody had at a fall and left: a fire, a seat, a bed under a simple roof and a barrel, and by chance a dock, a rack, a
 * bed of crops or a boat. Each is put together anew from the wood and the ground of its place, so none is like another.
 *
 * <p>They are set up once the fall is there and the land around it is loaded, long before a player comes near, and only where
 * nobody has spent any time yet. So they fit the land as it really is, and never appear beside what a player built.
 */
final class HermitCamps {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    private static final long SALT = 0x4865726D697443L;
    /** The share of special falls with a camp. */
    private static final double CHANCE = 0.125;
    private static final int INTERVAL = 40;
    /** How long somebody may have been around already, in ticks. */
    private static final long UNTOUCHED = 20 * 60 * 4;
    /** How far players have to be when one is set up. */
    private static final int AWAY = 28;
    /** How far from the middle of a fall a place is looked for, and how many places are looked at. */
    private static final int LEAST_FROM = 9;
    private static final int MOST_FROM = 58;
    private static final int TRIES = 420;
    /** Half the side of the ground a camp takes. */
    private static final int HALF = 5;
    private static final int CLOSE = 9;

    /** On the chunk of a fall: that it was decided about. On the chunk of a camp: where it is. */
    private static final WaterfallPlatform.Attachment<Boolean> DECIDED = WaterfallPlatform.attachment("camp_decided", Codec.BOOL);
    private static final WaterfallPlatform.Attachment<String> CAMP = WaterfallPlatform.attachment("camp", Codec.STRING);

    private HermitCamps() {}

    static void register() {
        WaterfallPlatform.afterLevelTick(level -> {
            if (!level.dimension().equals(Level.OVERWORLD)) return;
            for (ServerPlayer player : level.players()) {
                if ((level.getGameTime() + player.getId()) % INTERVAL != 0) continue;
                Discoveries.Surroundings around = Discoveries.around(player);
                if (around == null) continue;
                for (Landmark one : around.landmarks()) if (wanted(level, one) && decide(level, one)) break;
            }
        });
    }

    /** Whether a fall is one of those with a camp, if there is room for it. */
    static boolean wanted(ServerLevel level, Landmark one) {
        double common = WorldSettings.of(level.getServer()).now().common(Setting.CAMPS, Setting.CAMPS_COMMON);
        return new SplittableRandom(one.key(SALT)).nextDouble() < CHANCE * common;
    }

    /** Sets up the camp of a fall once everything around it is there, and tells whether it did. */
    private static boolean decide(ServerLevel level, Landmark one) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(one.x >> 4, one.z >> 4);
        if (chunk == null || DECIDED.get(chunk) != null || one.state(level) != Landmark.State.THERE) return false;
        BlockPos middle = one.at(level);
        int reach = MOST_FROM + HALF + 4;
        for (int cx = middle.getX() - reach >> 4; cx <= middle.getX() + reach >> 4; cx++) {
            for (int cz = middle.getZ() - reach >> 4; cz <= middle.getZ() + reach >> 4; cz++) {
                LevelChunk near = level.getChunkSource().getChunkNow(cx, cz);
                if (near == null) return false;
                if (near.getInhabitedTime() > UNTOUCHED) {
                    DECIDED.set(chunk, true);
                    return false;
                }
            }
        }
        DECIDED.set(chunk, true);
        BlockPos camp = make(level, middle, one.key(SALT + 1), false, null);
        if (LOG_PLACEMENTS) LOGGER.info("Camp at {} {} {}: {}", one.kind.id(), middle.getX(), middle.getZ(), camp == null ? "no room" : camp.toShortString());
        return true;
    }

    /** The camp a player stands in, or null. */
    static BlockPos at(ServerLevel level, ServerPlayer player) {
        int px = player.getBlockX();
        int pz = player.getBlockZ();
        for (int cx = px - CLOSE >> 4; cx <= px + CLOSE >> 4; cx++) {
            for (int cz = pz - CLOSE >> 4; cz <= pz + CLOSE >> 4; cz++) {
                BlockPos camp = in(level, cx, cz);
                if (camp != null && camp.closerThan(player.blockPosition(), CLOSE)) return camp;
            }
        }
        return null;
    }

    private static BlockPos in(ServerLevel level, int cx, int cz) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        String noted = chunk == null ? null : CAMP.get(chunk);
        if (noted == null) return null;
        String[] at = noted.split(" ");
        return new BlockPos(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2]));
    }

    // --- finding a place ---

    /**
     * Sets up a camp near a place, and tells where, or null if there is no room.
     *
     * @param anyway even where players have been or something stands
     * @param form   the name of its shelter, or null for one that suits the land
     */
    static BlockPos make(ServerLevel level, BlockPos middle, long seed, boolean anyway, String form) {
        var random = new SplittableRandom(seed);
        List<Site> sites = new ArrayList<>();
        for (int i = 0; i < TRIES; i++) {
            double turn = random.nextDouble() * 2 * Math.PI;
            double away = LEAST_FROM + (MOST_FROM - LEAST_FROM) * Math.sqrt(random.nextDouble());
            Site site = Site.at(level, middle, middle.getX() + (int) Math.round(Math.cos(turn) * away), middle.getZ() + (int) Math.round(Math.sin(turn) * away), random);
            if (site != null && (anyway || clear(level, site))) sites.add(site);
        }
        sites.sort(java.util.Comparator.comparingDouble(site -> -site.worth));
        var troubles = new java.util.TreeMap<String, Integer>();
        for (Site site : sites.subList(0, Math.min(12, sites.size()))) {
            for (int turn = 0; turn < 6; turn++) {
                HermitCamp camp = new HermitCamp(level, site, random.split(), form);
                if (!camp.plan()) {
                    troubles.merge(camp.trouble, 1, Integer::sum);
                    continue;
                }
                camp.build();
                if (LOG_PLACEMENTS) LOGGER.info("Made a {} camp at {} {} {} facing {} {}", camp.form(), site.x, site.y + 1, site.z, site.front.getStepX(), site.front.getStepZ());
                BlockPos at = new BlockPos(site.x, site.y + 1, site.z);
                CAMP.set(level.getChunkAt(at), at.getX() + " " + at.getY() + " " + at.getZ());
                return at;
            }
        }
        if (LOG_PLACEMENTS) LOGGER.info("No camp at {} {}: {} places, {}", middle.getX(), middle.getZ(), sites.size(), troubles);
        return null;
    }

    /** Whether no player is near enough to see it come into being, and no building stands there. */
    private static boolean clear(ServerLevel level, Site site) {
        for (ServerPlayer player : level.players()) if (Math.hypot(player.getX() - site.x, player.getZ() - site.z) < AWAY) return false;
        for (int[] off : new int[][]{{0, 0}, {-HALF, -HALF}, {HALF, -HALF}, {-HALF, HALF}, {HALF, HALF}}) {
            BlockPos pos = new BlockPos(site.x + off[0], site.y + 1, site.z + off[1]);
            for (var structure : level.structureManager().getAllStructuresAt(pos).keySet()) {
                if (level.structureManager().getStructureAt(pos, structure) != StructureStart.INVALID_START) return false;
            }
        }
        return true;
    }

    /** The highest solid block of a column. */
    static int ground(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
    }

    /** Ground that carries something, whatever is over it. */
    static boolean firm(ServerLevel level, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.isCollisionShapeFullBlock(level, pos) && !state.is(BlockTags.LOGS) && !state.is(BlockTags.ICE)
                && !state.is(Blocks.MAGMA_BLOCK);
    }

    /** Ground something can be put on: soil, sand or rock with nothing but plants on it, under no water. */
    static boolean bare(ServerLevel level, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        if (!firm(level, x, y, z)) return false;
        for (int up = 1; up <= 4; up++) {
            BlockState above = level.getBlockState(pos.above(up));
            if (!above.getFluidState().isEmpty() || !above.isAir() && !above.canBeReplaced() && !above.is(BlockTags.FLOWERS) && !above.is(BlockTags.SAPLINGS)
                    && !above.is(Blocks.SWEET_BERRY_BUSH)) return false;
        }
        return true;
    }

    /**
     * A piece of level ground.
     *
     * @param front the side that looks at the fall
     */
    record Site(int x, int y, int z, Direction front, double worth) {
        static Site at(ServerLevel level, BlockPos middle, int x, int z, SplittableRandom random) {
            int y = ground(level, x, z);
            int uneven = 0;
            if (!bare(level, x, y, z)) return null;
            for (int dx = -HALF; dx <= HALF; dx++) {
                for (int dz = -HALF; dz <= HALF; dz++) {
                    int there = ground(level, x + dx, z + dz);
                    int off = Math.abs(there - y);
                    boolean inner = Math.max(Math.abs(dx), Math.abs(dz)) <= 3;
                    if (off > 3) {
                        if (inner) return null;
                        uneven += 2;
                    }
                    uneven += off;
                    // A tree or two may stand there, as long as there is room beside them.
                    if (inner && !bare(level, x + dx, there, z + dz)) uneven += 6;
                }
            }
            if (uneven > 130) return null;
            // Water close by, but not so close that it splashes.
            int water = 24;
            for (int i = 0; i < 16; i++) {
                double turn = i * Math.PI / 8;
                for (int away = HALF; away < water; away++) {
                    int wx = x + (int) Math.round(Math.cos(turn) * away);
                    int wz = z + (int) Math.round(Math.sin(turn) * away);
                    int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz) - 1;
                    if (Math.abs(top - y) <= 4 && level.getFluidState(new BlockPos(wx, top, wz)).is(FluidTags.WATER)) water = away;
                }
            }
            double from = Math.hypot(middle.getX() - x, middle.getZ() - z);
            double worth = -0.06 * uneven - 0.11 * Math.abs(water - 7) - 0.03 * Math.abs(from - 24) + 0.8 * random.nextDouble();
            Direction front = Math.abs(middle.getX() - x) > Math.abs(middle.getZ() - z) ? middle.getX() > x ? Direction.EAST : Direction.WEST
                    : middle.getZ() > z ? Direction.SOUTH : Direction.NORTH;
            return new Site(x, y, z, front, worth);
        }
    }
}
