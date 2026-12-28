package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Karst country: water that lays down rock wherever it runs. Its courses gather in lakes one above the other, held by
 * low dams the water has grown itself and spills over in many thin falls. Higher falls run down rounded domes, or come
 * down pale cliffs in two leaps with a wooded ledge between them.
 *
 * <p>Nothing of this has a set form. A course draws a {@link Look} that says how much of each it shows and in which
 * rock, and the rest follows from the falls the planner gave it, the land and smooth noise. The dams are the rock that
 * {@link WatercourseRims} holds every pool with, so they are as tight as any other lip.
 */
final class TravertineFalls {
    private static final long COUNTRY_SALT = 0x4B61727374303636L;
    private static final long LOOK_SALT = 0x5472617665727469L;
    private static final long LAYER_SALT = 0x4C61796572303636L;
    private static final long DAM_SALT = 0x44616D7330363636L;
    private static final long LAKE_SALT = 0x4C616B6573303636L;
    private static final long GREEN_SALT = 0x477265656E303636L;

    private TravertineFalls() {}

    // --- where it is ---

    /** How far apart the stretches of karst country lie, in blocks, and how much of the land they take. */
    private static final double COUNTRY = 760;
    private static final double RARE = 0.36;
    /** The coldest biome with travertine: water has to be warm enough to lay down rock. */
    private static final float COOL = 0.4F;
    /** How far a brook comes down at the least: rock grows where water keeps falling, not in flat meadows. */
    private static final int STEEP = 14;
    /** Of so many brooks that would suit, one is left as it is. */
    private static final int SPARED = 3;

    /**
     * The theme of a stretch of a course in temperate country, where now and then a steep brook in karst country has
     * grown travertine. A brook has it for its whole length or not at all, and rivers never do.
     */
    static WatercourseTheme country(WatercourseTheme theme, Holder<Biome> biome, Watercourse course,
                                    WatercourseTerrain terrain, int x, int z) {
        if (theme != WatercourseTheme.TEMPERATE) return theme;
        if (!biome.value().hasPrecipitation() || biome.value().getBaseTemperature() < COOL) return theme;
        if (course.cell().region() || course.drop() < STEEP) return theme;
        double px = course.source().x();
        double pz = course.source().z();
        long seed = terrain.seed() ^ COUNTRY_SALT;
        double karst = 0.8 * WatercourseBanks.noise(seed, px / COUNTRY, pz / COUNTRY)
                + 0.2 * WatercourseBanks.noise(seed + 1, px / 210, pz / 210);
        boolean chosen = (WatercoursePlanner.mix(seed + 2, course.source().x(), course.source().z()) >>> 1) % SPARED != 0;
        Settings settings = terrain.settings();
        if (!Wanted.at(settings, Setting.TRAVERTINE, Setting.TRAVERTINE_COMMON, seed, course.source().x(), course.source().z())) return theme;
        return chosen && karst > RARE / Math.max(1, settings.share(Setting.TRAVERTINE_COMMON)) ? WatercourseTheme.TRAVERTINE : theme;
    }

    /** Whether a theme's rock is chosen here, course by course. */
    static boolean dresses(WatercourseTheme theme) {
        return theme == WatercourseTheme.TRAVERTINE || theme == WatercourseTheme.CAVERN;
    }

    // --- how a course looks ---

    /** Rock that goes together: one main material, a second in wide layers or patches, and seldom a third. */
    private record Mix(Block main, Block second, Block third) {}

    private static final Mix CHALK = new Mix(Blocks.CALCITE, Blocks.DIORITE, Blocks.DRIPSTONE_BLOCK);
    private static final Mix CREAM = new Mix(Blocks.CALCITE, Blocks.SMOOTH_SANDSTONE, Blocks.DRIPSTONE_BLOCK);
    private static final Mix SAND = new Mix(Blocks.SMOOTH_SANDSTONE, Blocks.SANDSTONE, Blocks.CALCITE);
    private static final Mix TUFA = new Mix(Blocks.DRIPSTONE_BLOCK, Blocks.CALCITE, Blocks.PACKED_MUD);
    private static final Mix OCHRE = new Mix(Blocks.SMOOTH_SANDSTONE, Blocks.DRIPSTONE_BLOCK,
            Blocks.DYED_TERRACOTTA.yellow());
    private static final Mix HONEY = new Mix(Blocks.SMOOTH_SANDSTONE, Blocks.PACKED_MUD, Blocks.DYED_TERRACOTTA.yellow());
    private static final Mix[] PALE = {CHALK, CREAM, SAND, CREAM};
    private static final Mix[] WARM = {TUFA, OCHRE, HONEY, TUFA};

    /**
     * What a course shows, each from 0 for none of it to 1.
     *
     * @param lakes   how wide its pools spread, and how much it keeps to low dams
     * @param threads how finely the dams part the water
     * @param domes   how much rounded rock its falls run down
     * @param cliffs  how readily its falls come down in two leaps
     * @param moss    how green the wet rock is
     * @param ledge   the height of one ledge of its rock, and {@code spacing} the blocks from one to the next
     * @param layered whether the rock lies in layers rather than in patches
     */
    record Look(Mix mix, double lakes, double threads, double domes, double cliffs, double moss, int ledge, int spacing,
                boolean layered, double thick) {
        /** The highest ledge at or below a height. */
        int ledgeBelow(int y) {
            return y - Math.floorMod(y - ledge, spacing);
        }
    }

    static Look look(long seed, long course) {
        var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ LOOK_SALT, (int) (course >> 32), (int) course));
        // One of the three leads, and the others join in more or less.
        int lead = random.nextInt(3);
        double lakes = lead == 0 ? 1 : 0.85 * random.nextDouble();
        double domes = lead == 1 ? 1 : 0.8 * random.nextDouble();
        double cliffs = lead == 2 ? 1 : 0.75 * random.nextDouble();
        double threads = lead == 0 ? 0.6 + 0.4 * random.nextDouble() : random.nextDouble();
        boolean warm = random.nextDouble() < (lead == 1 ? 0.8 : lead == 2 ? 0.15 : 0.45);
        Mix[] mixes = warm ? WARM : PALE;
        Mix mix = mixes[random.nextInt(mixes.length)];
        return new Look(mix, lakes, threads, domes, cliffs, 0.3 + 0.7 * random.nextDouble(), random.nextInt(64),
                9 + random.nextInt(6), random.nextDouble() < (lead == 2 ? 0.95 : 0.45), 2.4 + 3 * random.nextDouble());
    }

    /** The rock of a cut, a cliff or a dam. */
    static BlockState rock(Look look, long seed, int x, int y, int z) {
        long own = seed ^ LAYER_SALT;
        double at;
        if (look.layered) {
            // Level beds that rise and dip a little over long distances, each of one rock right through.
            double fold = 2.2 * WatercourseBanks.noise(own, x / 34.0, z / 34.0)
                    + 0.5 * WatercourseBanks.noise(own + 1, x / 6.0, z / 6.0);
            int bed = (int) Math.floor((y + fold) / look.thick);
            at = (WatercoursePlanner.mix(own, bed, look.ledge) >>> 40) / (double) (1 << 23) - 1;
            at = 0.62 * at + 0.25 * WatercourseBanks.noise(own + 2, x / 13.0, z / 13.0);
        } else {
            at = 0.75 * WatercourseBanks.noise(own + 3, x / 9.0, y / 6.0, z / 9.0)
                    + 0.25 * WatercourseBanks.noise(own + 4, x / 4.0, y / 3.0, z / 4.0);
        }
        Block block = at > 0.17 ? look.mix.second : at < -0.47 ? look.mix.third : look.mix.main;
        return block.defaultBlockState();
    }

    /** The rock water runs down: hung with moss in long streaks, where the land is wet. */
    static BlockState face(Look look, long seed, int x, int y, int z, boolean moss) {
        return moss && drips(look, seed, x, y, z) ? Blocks.MOSS_BLOCK.defaultBlockState() : rock(look, seed, x, y, z);
    }

    /** Whether moss hangs down wet rock here. */
    static boolean drips(Look look, long seed, int x, int y, int z) {
        return WatercourseBanks.noise(seed ^ GREEN_SALT, x / 2.1, y / 6.5, z / 2.1) > 0.7 - 0.33 * look.moss;
    }

    /** Rock that has come down from the cliffs. */
    static BlockState boulder(int roll) {
        return roll < 65 ? Blocks.CALCITE.defaultBlockState() : Blocks.DRIPSTONE_BLOCK.defaultBlockState();
    }

    // --- its falls ---

    /** How deep a gorge a course may cut to gather its drops: hardly any for a chain of lakes, deep between cliffs. */
    static int gorge(Look look, double roll) {
        if (look.lakes == 1) return roll < 0.6 ? 0 : 6;
        if (look.domes == 1) return roll < 0.5 ? 6 : 10;
        return roll < 0.35 ? 10 : 14;
    }

    /** The highest drop that is always held by a dam. */
    private static final int DAM = 6;
    /** Path points between the two leaps of a fall with a ledge halfway, and the least each of the leaps has. */
    private static final int LEDGE_RUN = 8;
    private static final int LEAP = 4;
    /** The least fall whose pool ends at a rim of its own, and the height of that rim. */
    private static final int BASIN = 8;
    private static final int RIM = 2;

    /**
     * Shapes a drop the way this country does, or returns null to leave it to the usual shapes.
     *
     * @param before path points from the step before this one, and {@code after} to the next
     * @param level  the water along the path, which a ledge or a rim changes
     */
    static List<Step> style(Step step, Look look, double roll, double extra, int before, int after, float width,
                            boolean river, float[] xs, float[] zs, int[] level, WatercourseTerrain terrain) {
        int drop = step.drop();
        if (drop == 1) return List.of(step.with(Style.TERRACE, width + 1.5F + 2 * (float) extra, 0, 0));
        int run = LEDGE_RUN + (int) (4 * extra);
        if (drop >= 2 * LEAP + 2 && roll < look.cliffs && before >= run + 7) {
            return leaps(step, look, run, width + 0.8F + 1.4F * (float) extra, xs, zs, level);
        }
        float cap = Step.curtainCap(river);
        if (drop <= DAM || roll < 0.6 * look.lakes) {
            // As wide as the lake behind it, as far as there is room for one.
            double wide = width + 1.5 + (1 + 4.5 * look.lakes) * (0.5 + 0.5 * extra);
            float lip = (float) Math.min(cap, Math.max(width + 1, Math.min(wide, 0.42 * Math.min(before, after + 6))));
            return List.of(step.with(Style.CURTAIN, lip, 0, 0));
        }
        int rim = step.index() + 9 + (int) (4 * extra);
        if (drop >= BASIN && roll < 0.35 + 0.6 * look.domes && after >= rim - step.index() + 10
                && stands(terrain, xs, zs, step.index(), rim, step.below() + RIM - 1)) {
            Arrays.fill(level, step.index(), rim, step.below() + RIM);
            float lip = (float) Math.min(cap, width + 2 + 2.5 * extra);
            Step fall = new Step(step.index(), step.alongX(), step.sign(), step.line(), step.center(), step.above(),
                    step.below() + RIM, Style.CURTAIN, lip, 0, 0, step.plunge());
            return List.of(fall, at(xs, zs, rim, step.below() + RIM, step.below(), Style.CURTAIN,
                    Math.min(cap, lip + 1), 2));
        }
        return null;
    }

    /** Whether the land along a stretch is high enough to hold water at a level. */
    private static boolean stands(WatercourseTerrain terrain, float[] xs, float[] zs, int from, int to, int water) {
        for (int i = from; i <= to; i += 3) {
            if (terrain.floor((int) Math.floor(xs[i]), (int) Math.floor(zs[i])) < water) return false;
        }
        return true;
    }

    /** Two leaps with a pool between them, level with a ledge of the cliffs where one is near the middle. */
    private static List<Step> leaps(Step step, Look look, int run, float lip, float[] xs, float[] zs, int[] level) {
        int middle = (step.above() + step.below()) / 2;
        int ledge = look.ledgeBelow(middle + look.spacing / 2);
        if (ledge > step.above() - LEAP || ledge < step.below() + LEAP) ledge = middle;
        int first = step.index() - run;
        Arrays.fill(level, first, step.index(), ledge);
        return List.of(at(xs, zs, first, step.above(), ledge, Style.CURTAIN, lip, 3),
                new Step(step.index(), step.alongX(), step.sign(), step.line(), step.center(), ledge, step.below(),
                        Style.CURTAIN, lip + 0.7F, 0, 0, step.plunge()));
    }

    /** A step across the path at one of its points. */
    private static Step at(float[] xs, float[] zs, int index, int above, int below, Style style, float lip, int plunge) {
        int from = Math.max(0, index - 3);
        int to = Math.min(xs.length - 1, index + 3);
        double dx = xs[to] - xs[from];
        double dz = zs[to] - zs[from];
        boolean alongX = Math.abs(dx) >= Math.abs(dz);
        int sign = (alongX ? dx : dz) < 0 ? -1 : 1;
        return new Step(index, alongX, sign, (int) Math.floor(alongX ? xs[index] : zs[index]),
                alongX ? zs[index] : xs[index], above, below, style, lip, 0, 0, plunge);
    }

    /** Path points a lake keeps clear of water the terrain already has, or of the pool a course ends in. */
    private static final int LAST = 20;
    /** The shortest stretch between two steps that is a lake. */
    private static final int SHORTEST = 11;
    /** How far below a lake's surface the ground beside it may lie, and how far above. */
    private static final int LOW = 2;
    private static final int HIGH = 5;
    /** How much a lake's half width changes from one path point to the next at the most. */
    private static final float SPREAD = 0.75F;

    /** Path points from which on another stretch of a course counts as another bend, and the land left between them. */
    private static final int BEND = 24;
    private static final float APART = 6;

    /** Spreads the water between two dams into a lake, as wide as the land beside it lets it be. */
    static void lakes(List<Step> steps, WatercourseTheme[] theme, float[] xs, float[] zs, int[] level, float[] half,
                      int[] depth, WatercourseTerrain terrain, Look look, boolean river) {
        int count = half.length;
        for (int k = 0; k < steps.size(); k++) {
            Step upper = steps.get(k);
            Step dam = k + 1 < steps.size() ? steps.get(k + 1) : null;
            int from = upper.index();
            int to = dam == null ? count - LAST : Math.min(dam.index(), count - LAST);
            int length = to - from;
            if (length < SHORTEST || upper.bowl() != null || dam != null && dam.bowl() != null
                    || theme[from] != WatercourseTheme.TRAVERTINE
                    || theme[to - 1] != WatercourseTheme.TRAVERTINE) {
                continue;
            }
            double vary = 0.8 + 0.35 * WatercourseBanks.noise(terrain.seed() ^ LAKE_SALT, from * 0.37, upper.line() * 0.37);
            float wanted = (float) (Math.min(river ? 12 : 9, 0.42 * length) * (0.45 + 0.55 * look.lakes) * vary);
            float[] wide = new float[length];
            for (int j = 0; j < length; j += 3) {
                float room = room(xs, zs, level, half, from + j, wanted, terrain);
                for (int m = j; m < Math.min(length, j + 3); m++) wide[m] = room;
            }
            float foot = dam == null ? half[to] : dam.lip() + 0.5F;
            // The lake opens out from under the fall above it and draws in to the width of its own dam.
            for (int j = 0; j < length; j++) {
                wide[j] = Math.min(wide[j], Math.min(upper.lip() + 0.5F + SPREAD * j,
                        Math.max(foot, half[to - 1]) + SPREAD * (length - 1 - j)));
            }
            for (int j = 1; j < length; j++) wide[j] = Math.min(wide[j], wide[j - 1] + SPREAD);
            for (int j = length - 2; j >= 0; j--) wide[j] = Math.min(wide[j], wide[j + 1] + SPREAD);
            for (int j = 0; j < length; j++) {
                int i = from + j;
                if (wide[j] <= half[i]) continue;
                half[i] = wide[j];
                if (wide[j] > 4 && length - j > 8) depth[i] = Math.max(depth[i], wide[j] > 6 ? 4 : 3);
            }
        }
    }

    /** How far the water can reach to both sides of a path point before the land falls away or stands too high. */
    private static float room(float[] xs, float[] zs, int[] level, float[] half, int i, float wanted,
                              WatercourseTerrain terrain) {
        int water = level[i];
        float least = half[i];
        // Another bend of the same course at another height keeps its own banks.
        for (int j = 0; j < xs.length; j += 2) {
            if (Math.abs(j - i) < BEND || level[j] == water) continue;
            wanted = Math.min(wanted, (float) Math.hypot(xs[j] - xs[i], zs[j] - zs[i]) - half[j] - APART);
        }
        int a = Math.max(0, i - 4);
        int b = Math.min(xs.length - 1, i + 4);
        double dx = xs[b] - xs[a];
        double dz = zs[b] - zs[a];
        double way = Math.max(1.0E-3, Math.hypot(dx, dz));
        for (float wide = wanted; wide > least; wide *= 0.74F) {
            boolean fits = true;
            for (int side = -1; side <= 1 && fits; side += 2) {
                int floor = terrain.floor((int) Math.floor(xs[i] - dz / way * side * (wide + 1)),
                        (int) Math.floor(zs[i] + dx / way * side * (wide + 1)));
                fits = floor >= water - LOW && floor <= water + HIGH;
            }
            if (fits) return wide;
        }
        return least;
    }

    // --- its dams ---

    /** The narrowest opening of a lip that is parted into threads. */
    private static final int PARTED = 5;
    /** How thick a dam is at the most. */
    static final double THICK = 4.2;

    /** Path points a dam needs clear of other falls on both sides, besides half its width. */
    private static final int ROOM = 5;

    /** Whether the lip of a step is a dam. */
    static boolean dams(WatercourseShape shape, Step step) {
        if (shape.reworked() || shape.theme[step.index()] != WatercourseTheme.TRAVERTINE
                || step.style() != Style.CURTAIN) {
            return false;
        }
        // Where one fall follows close on another, rock between the threads would stand as thin fins.
        for (Step other : shape.steps) {
            if (other != step && Math.abs(other.index() - step.index()) < step.lip() + ROOM) return false;
        }
        return true;
    }

    /**
     * How far a place on a dam lies from the nearest gap the water runs through, in blocks along the dam; 0 in a gap.
     *
     * @param from the first place water stands behind, and {@code to} the last
     */
    static double beyond(WatercourseShape shape, Step step, double at, double from, double to, long seed) {
        if (Double.isInfinite(from) || to - from + 1 < PARTED || at < from || at > to) return 0;
        double threads = look(seed, shape.course.cell().key()).threads;
        long own = WatercoursePlanner.mix(seed ^ DAM_SALT, step.line(), (int) Math.floor(step.center()));
        double gap = from;
        for (int n = 0; gap <= to; n++) {
            long roll = WatercoursePlanner.mix(own, n, step.above()) >>> 1;
            int open = 1 + (int) (roll % 3 * (1.6 - threads) + 0.4);
            int shut = 1 + (int) ((roll >>> 8) % 4 * (0.4 + 0.6 * threads) + 0.6 + 0.4 * threads);
            if (at < gap + open) return 0;
            double next = gap + open + shut;
            // What is left at the end of the dam belongs to its last stretch of rock.
            if (at < next || next > to) return next > to ? at - gap - open + 1 : Math.min(at - gap - open + 1, next - at);
            gap = next;
        }
        return 0;
    }

    /**
     * Whether a column behind a dam's edge is part of the dam. It is thick between two gaps and thins out towards them,
     * and each gap goes on through it as a channel.
     *
     * @param back   how far the column lies behind the edge
     * @param beyond how far it lies from the nearest gap
     */
    static boolean body(double back, double beyond, int x, int z, long seed) {
        if (beyond < 1) return false;
        double uneven = WatercourseBanks.noise(seed ^ DAM_SALT, x / 4.3, z / 4.3);
        return back < 1 + (THICK - 1) * Math.min(1, 0.35 + 0.3 * beyond) * (0.75 + 0.6 * uneven);
    }

    // --- its cliffs ---

    /** The least height of a face the rock shows in: lower ones are steps of a grassy slope. */
    private static final int SHEER = 4;
    /** How far down a face is looked for. */
    private static final int FACE = 24;

    /**
     * Bares the rock of the steep places right beside a fall, cut or not: earth stays only on top of it. Runs once a chunk and
     * all beside it are carved, since how steep a place is depends on the ground around it.
     */
    static void bare(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        long seed = level.getSeed();
        var pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() != WatercourseFeature.Kind.BANK || column.theme() != WatercourseTheme.TRAVERTINE) continue;
                int x = x0 + dx;
                int z = z0 + dz;
                double near = FallGround.near(shapes, column, x, z);
                if (near <= 0) continue;
                int top = ground(level, pos, x, z, level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 4, FACE);
                int low = top;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    low = Math.min(low, ground(level, pos, x + side.getStepX(), z + side.getStepZ(), top, FACE));
                }
                if (top - low < SHEER) continue;
                Look look = look(seed, column.course());
                for (int y = top - 1; y > low; y--) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (FallGround.shows(near, seed, x, y, z)
                            && (UndergroundTheme.replaceable(state) || Waterscape.isSoil(state))) {
                        level.setBlock(pos, rock(look, seed, x, y, z), Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
    }

    /** The highest ground at or below a height, at most {@code reach} blocks down. */
    private static int ground(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int z, int from, int reach) {
        int y = from;
        while (y > from - reach && !Waterscape.isGround(level.getBlockState(pos.set(x, y, z)))) y--;
        return y;
    }

    // --- its relief and what grows on it ---

    /** What the rock of a fall is like: domes in place of ledges, more of them the more a course is made of them. */
    static FallRelief.Taste taste(Look look, Step step) {
        boolean thin = step.lip() < 3.5;
        return new FallRelief.Taste(0.9 - 0.4 * look.domes, 0.35, 0.15, 0.4, 0,
                thin ? 0.5 * look.domes : 0.25 + 0.75 * look.domes);
    }

    /** Grass and a few ferns, reeds and bushes on a dam and beside the water, with a bare pale rim here and there at a fall. */
    static void green(WorldGenLevel level, Column column, int x, int z, long seed, BlockPos.MutableBlockPos pos, double near) {
        boolean dam = column.excess() == 0;
        if (!dam && (column.excess() > 3 || column.sheer() >= 0.5)) return;
        int y = column.level() + (dam ? 2 : 8);
        while (y >= column.level() && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        if (y < column.level()) return;
        BlockState top = level.getBlockState(pos.set(x, y, z));
        if (!WatercourseFeature.holds(top)) return;
        BlockPos ground = new BlockPos(x, y, z);
        Look look = look(seed, column.course());
        double patch = WatercourseBanks.noise(seed ^ GREEN_SALT + 1, x / 4.7, z / 4.7)
                + 0.3 * WatercourseBanks.noise(seed ^ GREEN_SALT + 2, x / 1.9, z / 1.9);
        if (dam) {
            // The rims of hot springs stay bare; the dams between lakes are overgrown.
            if (patch < 0.55 - 0.5 * look.moss - 0.75 * look.lakes) return;
            set(level, ground, (patch > 0.9 ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK).defaultBlockState());
        } else if (near > 0 && column.excess() <= 1.4 && patch < -0.2 && y <= column.level() + 1) {
            set(level, ground, rock(look, seed, x, y, z));
            return;
        } else if (!Waterscape.isSoil(top)) {
            return;
        }
        BlockPos above = ground.above();
        if (!level.getBlockState(above).isAir()) return;
        int roll = (int) ((WatercoursePlanner.mix(seed ^ GREEN_SALT, x, z) >>> 1) % 100);
        if (roll < (dam ? 5 : WatercourseDecoration.CANE) && reeds(level, ground, 1 + roll % 3)) return;
        if (roll < 20) set(level, above, Blocks.SHORT_GRASS.defaultBlockState());
        else if (roll < 24) set(level, above, Blocks.FERN.defaultBlockState());
        else if (roll < (dam ? 27 : 24)) {
            set(level, above, (roll % 4 == 0 ? Blocks.FLOWERING_AZALEA : Blocks.AZALEA).defaultBlockState());
        }
    }

    /** Sugar cane where water stands right beside its ground. */
    private static boolean reeds(WorldGenLevel level, BlockPos ground, int height) {
        boolean watered = false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            watered |= level.getBlockState(ground.relative(side)).getFluidState().is(FluidTags.WATER);
        }
        BlockState soil = level.getBlockState(ground);
        if (!watered || !Waterscape.isSoil(soil) && !soil.is(BlockTags.SAND)) return false;
        for (int k = 1; k <= height && level.getBlockState(ground.above(k)).isAir(); k++) {
            set(level, ground.above(k), Blocks.SUGAR_CANE.defaultBlockState());
        }
        return true;
    }

    // --- skylights ---

    private static final long LIGHT_SALT = 0x4C69676874303636L;
    /** How far a skylight and what hangs around it reach from the shaft beside it. */
    private static final int LIGHT_REACH = 14;
    /** Rock left between a skylight and the water beside it. */
    private static final int KEPT = 2;
    /** The thickest roof daylight comes through, and the least open height below it. */
    private static final int ROOF = 38;
    private static final int OPEN = 5;

    /** An oval hole in the roof of a cave that a course falls into. */
    private record Light(double x, double z, double along, double across, double cos, double sin, long course) {
        /** How far a column lies from the middle, 1 at the edge. */
        double at(int bx, int bz, long seed) {
            double dx = bx + 0.5 - x;
            double dz = bz + 0.5 - z;
            return Math.hypot((dx * cos + dz * sin) / along, (dz * cos - dx * sin) / across)
                    + 0.16 * WatercourseBanks.noise(seed ^ LIGHT_SALT, bx / 2.7, bz / 2.7);
        }
    }

    private static Light light(WatercourseShape shape, UndergroundRiver river, long seed) {
        long key = shape.course.cell().key();
        var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ LIGHT_SALT, (int) (key >> 32), (int) key));
        double along = 2.6 + 2.2 * random.nextDouble();
        double across = 1.9 + 1.4 * random.nextDouble();
        // Beside the pool or beyond it, never over the course that runs into it.
        int back = Math.max(0, shape.count - 9);
        double heading = Math.atan2(shape.sink.z() - shape.zs[back], shape.sink.x() - shape.xs[back])
                + (random.nextDouble() - 0.5) * 3;
        if (river != null && river.inflow != null && river.inflow.away(shape.sink.x(), shape.sink.z()) < 1) {
            // Over a hall it opens towards the middle, where there is room below it.
            UndergroundRiver.Hall hall = river.halls.getFirst();
            heading = Math.atan2(hall.z() - shape.sink.z(), hall.x() - shape.sink.x()) + (random.nextDouble() - 0.5);
        }
        double away = 4 + KEPT + across + 0.8 * random.nextDouble();
        return new Light(shape.sink.x() + Math.cos(heading) * away, shape.sink.z() + Math.sin(heading) * away, along,
                across, -Math.sin(heading), Math.cos(heading), key);
    }

    /**
     * Opens the roof of the cave under a sinkhole to the sky beside the shaft its water falls down, and dresses the rock
     * around the hole. Only where there is a cave: a column with none below it, or with water beside it, stays as it is.
     */
    static boolean skylight(WorldGenLevel level, UndergroundRiver river, ChunkPos chunk) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        long seed = level.getSeed();
        boolean opened = false;
        var pos = new BlockPos.MutableBlockPos();
        List<WatercourseShape> shapes = WatercoursePlanner.of(level.getLevel()).shapesTouching(x0 - LIGHT_REACH,
                z0 - LIGHT_REACH, x0 + 15 + LIGHT_REACH, z0 + 15 + LIGHT_REACH);
        for (WatercourseShape shape : shapes) {
            if (shape.sink == null || shape.reworked()) continue;
            Light light = light(shape, river, seed);
            Look look = look(seed, light.course);
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    int x = x0 + dx;
                    int z = z0 + dz;
                    if (light.at(x, z, seed) >= 1 || beside(shapes, x, z)) continue;
                    opened |= open(level, light, look, seed, x, z, pos);
                }
            }
        }
        return opened;
    }

    /** Whether a course's water lies within {@link #KEPT} blocks of a column. */
    private static boolean beside(List<WatercourseShape> shapes, int x, int z) {
        for (WatercourseShape shape : shapes) {
            WatercourseShape.Probe probe = shape.nearest(x, z);
            if (probe != null && probe.inside() <= KEPT + 0.5) return true;
        }
        return false;
    }

    private static boolean open(WorldGenLevel level, Light light, Look look, long seed, int x, int z,
                                BlockPos.MutableBlockPos pos) {
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 12;
        while (top > level.getMinY() && !Waterscape.isGround(level.getBlockState(pos.set(x, top, z)))) {
            if (!level.getFluidState(pos).isEmpty()) return false;
            top--;
        }
        int y = top;
        for (; y > top - ROOF; y--) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!level.getFluidState(pos).isEmpty()) return false;
            // What hangs from the roof goes with it.
            if (!state.isSolidRender()) break;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                if (!level.getFluidState(pos.set(x + side.getStepX(), y, z + side.getStepZ())).isEmpty()) return false;
            }
        }
        if (y == top - ROOF) return false;
        for (int k = 0; k < OPEN; k++) {
            if (level.getBlockState(pos.set(x, y - k, z)).isSolidRender()) return false;
            if (!level.getFluidState(pos).isEmpty()) return false;
        }
        for (int at = y; at > y - ROOF && !level.getBlockState(pos.set(x, at, z)).isAir()
                && !level.getBlockState(pos).isSolidRender() && level.getFluidState(pos).isEmpty(); at--) {
            set(level, pos.immutable(), Blocks.AIR.defaultBlockState());
        }
        for (int at = top; at > y; at--) {
            set(level, new BlockPos(x, at, z), Blocks.AIR.defaultBlockState());
            for (Direction side : Direction.Plane.HORIZONTAL) {
                int sx = x + side.getStepX();
                int sz = z + side.getStepZ();
                if (light.at(sx, sz, seed) < 1) continue;
                BlockState wall = level.getBlockState(pos.set(sx, at, sz));
                if (at < top && UndergroundTheme.replaceable(wall)) {
                    set(level, pos.immutable(), face(look, seed, sx, at, sz, true));
                }
            }
        }
        if (level.getBlockState(pos.set(x, top + 1, z)).canBeReplaced() && level.getFluidState(pos).isEmpty()) {
            set(level, pos.immutable(), Blocks.AIR.defaultBlockState());
        }
        int floor = y;
        while (floor > y - 40 && level.getBlockState(pos.set(x, floor, z)).isAir()) floor--;
        // Where daylight falls, moss covers the ground of the cave.
        if (UndergroundTheme.replaceable(level.getBlockState(pos.set(x, floor, z)))) {
            set(level, pos.immutable(), Blocks.MOSS_BLOCK.defaultBlockState());
            int roll = (int) ((WatercoursePlanner.mix(seed ^ LIGHT_SALT, x, z) >>> 1) % 100);
            if (roll < 45) {
                set(level, new BlockPos(x, floor + 1, z), (roll < 8 ? Blocks.AZALEA : roll < 20 ? Blocks.FERN
                        : Blocks.MOSS_CARPET).defaultBlockState());
            }
        }
        return true;
    }

    // --- limestone halls ---

    private static final long CURTAIN_SALT = 0x4375727461303636L;
    /** How far from a fall no sheet hangs. */
    private static final double CLEAR = 15;

    /** How far a sheet of flowstone hangs from the roof of a hall here, or 0 where none does. */
    static int curtain(UndergroundRiver river, int x, int z, int longest, double hanging) {
        long key = river.key;
        // Sheets hang along the lines where one noise crosses zero, in the parts of the roof another one picks.
        if (WatercourseBanks.noise(key ^ CURTAIN_SALT, x / 15.0, z / 15.0) < 0.45 - 0.3 * hanging) return 0;
        double fold = WatercourseBanks.noise(key ^ CURTAIN_SALT + 1, x / 7.0, z / 7.0);
        if (Math.abs(fold) > 0.09) return 0;
        // None hangs in front of a fall.
        for (UndergroundRiver.Drop drop : river.drops) {
            double dx = river.points.x[drop.lip()] - x;
            double dz = river.points.z[drop.lip()] - z;
            if (dx * dx + dz * dz < CLEAR * CLEAR) return 0;
        }
        double hem = 0.65 + 0.5 * WatercourseBanks.noise(key ^ CURTAIN_SALT + 2, x / 4.0, z / 4.0);
        return Math.clamp(Math.round(Math.min(7, longest) * hem), 1, longest);
    }

    /** How much flowstone has piled up at the foot of a hall's wall, in rounded ribs. */
    static double flowstone(long key, double wall, double shore, double x, double z) {
        double much = WatercourseBanks.noise(key ^ CURTAIN_SALT + 3, x / 11, z / 11) + 0.15;
        if (much <= 0 || shore < 1.5) return 0;
        double rib = 0.6 + 0.4 * WatercourseBanks.noise(key ^ CURTAIN_SALT + 4, x / 2.6, z / 2.6);
        double reach = 5.5 * Math.min(1, much * 2.5);
        double part = Math.clamp(1 - wall / Math.max(0.1, reach), 0, 1);
        return Math.min(shore, 6 * Math.sqrt(part) * part * rib);
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }
}
