package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Probe;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Punchbowl falls: a brook, squeezed between rocks, shoots out of a notch in the cliff and drops into a wide, round, deep
 * bowl. The walls of the bowl curve around its pool and are often hollowed out at their foot, behind the fall too, and
 * the water leaves through a gap on the far side.
 *
 * <p>This is a form a tall fall of a brook takes where the land is high enough around it. The fall moves back into the high
 * ground it comes down from, which only ever lowers water. Everything is drawn from the plan, the land and the seed, so
 * every chunk makes its own share of the same bowl.
 */
final class PunchbowlFalls {
    private static final long SALT = 0x50756E6368626F77L;
    /** Path points that stay between a bowl and a slide. */
    private static final int APART_SLIDE = 26;
    /** Marks a bank as part of a bowl's walls, in {@link Column#sheer}. */
    private static final double WALL = 3;

    /** How many of the brooks that have the land for a bowl get one. */
    private static final double CHANCE = 0.95;
    /** The least and the most a fall drops into a bowl. */
    private static final int LEAST_DROP = 8;
    private static final int MOST_DROP = 26;
    /** Path points a brook has behind it before its bowl, and after the bowl before its end. */
    private static final int BEFORE = 44;
    private static final int AFTER = 16;
    /** Path points of level water before the notch, how much is lowered for that, and over how many the brook narrows. */
    private static final int LEAD = 12;
    private static final int EVEN = 3;
    private static final int SQUEEZE = 9;
    /** Path points between two places tried, and how many of the best of them the land is read for. */
    private static final int APART = 3;
    private static final int TRIED = 4;
    /** Directions the land around a bowl is read in. */
    private static final int SIDES = 10;
    /** The most ground a bowl takes out of a hill, in blocks. */
    private static final double MOST_CUT = 5200;
    /** How far from a bowl's edge its walls and the ground behind them are shaped. */
    private static final double REACH = WatercourseShape.BANK + WatercourseShape.BEYOND;
    /** The rock left at least over the hollow at the foot of a wall. */
    private static final int ROOF = 3;

    private PunchbowlFalls() {}

    /**
     * A fallen rock in the pool.
     *
     * @param size half its width
     */
    record Rock(double x, double z, double size, long seed) {
        /** How far a column lies inside its edge, or below zero outside. */
        double inside(int px, int pz) {
            double away = Math.hypot(px + 0.5 - x, pz + 0.5 - z);
            if (away > 1.5 * size + 1) return -1;
            return size * (1 + 0.4 * WatercourseBanks.noise(seed, px / 1.9, pz / 1.9)) - away;
        }
    }

    /**
     * The bowl of a fall.
     *
     * @param x       where the brook comes over the lip, and the way it runs there
     * @param radius  how wide the bowl is from its middle to its walls
     * @param along   by how much it is longer than that along the way of the brook, and wider across it
     * @param lobes   how unevenly its walls run around it
     * @param notch   half the width of the notch in the lip
     * @param shoreAt in which direction from the middle a shore lies between the pool and the walls, how wide it is, and
     *                how far around the bowl it goes
     * @param lean    how far the walls lean back for each block of their height
     * @param hollow  how deep the foot of the walls is hollowed out, and which part of their height that takes
     * @param gap     in which direction from the middle the water leaves
     * @param exit    path points from the lip to the gap
     */
    record Bowl(double x, double z, double dx, double dz, double radius, double along, double across, double lobes,
                double notch, double shoreAt, double shore, double spread, double lean, double hollow, double high,
                double gap, int exit, int drop, long seed, List<Rock> rocks) {
        /** A place seen from the middle: how far away as if the bowl were a circle, in which direction, and how far really. */
        private record Seen(double round, double angle, double scale) {}

        private double t(double px, double pz) {
            return (px - x) * dx + (pz - z) * dz;
        }

        private double w(double px, double pz) {
            return (pz - z) * dx - (px - x) * dz;
        }

        double middleX() {
            return x + dx * radius * along;
        }

        double middleZ() {
            return z + dz * radius * along;
        }

        private Seen seen(double px, double pz) {
            double t = t(px, pz) - radius * along;
            double w = w(px, pz);
            double a = t / along;
            double b = w / across;
            double round = Math.hypot(a, b);
            return new Seen(round, Math.atan2(b, -a), round < 1.0E-3 ? 1 : Math.hypot(t, w) / round);
        }

        /** How far the walls stand from the middle in a direction; right at the lip always the radius. */
        private double edge(double angle) {
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double uneven = WatercourseBanks.noise(seed, 1.7 * cos + 9.3, 1.7 * sin + 4.1)
                    + 0.35 * WatercourseBanks.noise(seed + 1, 4.6 * cos, 4.6 * sin);
            return radius * (1 + lobes * uneven * WatercourseBanks.fade(Math.min(1, Math.abs(angle) / 0.7)));
        }

        /** How wide the shore between the pool and the walls is in a direction. */
        private double shore(double angle) {
            double off = turn(angle, shoreAt) / spread;
            if (shore <= 0 || off >= 1) return 0;
            double clear = WatercourseBanks.fade(Math.clamp((Math.abs(angle) - 0.35) / 0.5, 0.0, 1.0));
            return shore * WatercourseBanks.fade(1 - off) * clear;
        }

        /** How far a place lies behind the walls of the bowl, or inside them where negative. */
        double wall(double px, double pz) {
            Seen seen = seen(px, pz);
            return (seen.round - edge(seen.angle)) * seen.scale;
        }

        double wall(int px, int pz) {
            return wall(px + 0.5, pz + 0.5);
        }

        /** How far a column lies from the water of the pool, or into it where negative. */
        double pool(double px, double pz) {
            Seen seen = seen(px, pz);
            double shore = shore(seen.angle);
            double off = (seen.round - edge(seen.angle)) * seen.scale + shore;
            if (shore > 0.5) off += 0.7 * WatercourseBanks.noise(seed + 2, px / 3.1, pz / 3.1) * Math.min(1, shore / 2);
            return off;
        }

        /** Whether a column lies on the lower side of the lip, going by the bowl alone. */
        boolean lower(int px, int pz) {
            return wall(px, pz) < 0;
        }

        /** How far a column lies from the lip, below zero where it lies on the ground above. */
        double past(int px, int pz) {
            double t = t(px + 0.5, pz + 0.5);
            double away = Math.hypot(t, w(px + 0.5, pz + 0.5));
            double wall = wall(px, pz);
            return wall < 0 || t > radius * along ? away : -Math.min(wall, away);
        }

        /** How many ledges run around the walls. */
        int ledges() {
            return drop < 11 ? (int) Math.floorMod(seed, 2L) : 1 + (int) Math.floorMod(seed, drop < 17 ? 2L : 4L);
        }

        /** How green the walls are where the land is lush: many bowls are bare rock, and some drip with moss and vines. */
        double green() {
            return Math.clamp(1.6 * (Math.floorMod(seed >> 8, 1000L) / 1000.0) - 0.35, 0.0, 1.0);
        }

        /** How deep the foot of the walls is hollowed out in a direction. */
        private double hollowed(double angle) {
            double bays = WatercourseBanks.noise(seed + 3, 2.1 * Math.cos(angle), 2.1 * Math.sin(angle));
            double ribs = WatercourseBanks.noise(seed + 4, 6.3 * Math.cos(angle), 6.3 * Math.sin(angle));
            // It is deepest behind the fall, where the spray gnaws at the rock, and runs out towards the gap.
            double around = 1 - WatercourseBanks.fade(Math.clamp((Math.abs(angle) - 1.1) / 1.3, 0.0, 1.0));
            return hollow * around * (0.75 + 0.45 * bays + 0.2 * ribs);
        }

        /** The highest open block over the pool in the hollow at the foot of the walls, or 0 where there is none. */
        int open(int px, int pz) {
            if (hollow <= 0) return 0;
            Seen seen = seen(px + 0.5, pz + 0.5);
            double wall = (seen.round - edge(seen.angle)) * seen.scale;
            double deep = hollowed(seen.angle);
            if (wall < 0 || wall >= deep) return 0;
            double back = wall / deep;
            double arch = drop * high * (1 + 0.3 * WatercourseBanks.noise(seed + 5, px / 6.0, pz / 6.0))
                    * Math.sqrt(1 - back * back) + 0.7 * WatercourseBanks.noise(seed + 6, px / 2.2, pz / 2.2);
            int open = (int) Math.floor(arch + 0.5);
            return open < 3 ? 0 : open;
        }

        /** What is open behind the fall, under the bed of the brook, or null. */
        WatercourseHollows.Open behind(int px, int pz, int bed, int below) {
            int open = open(px, pz);
            int roof = Math.min(below + open, bed - ROOF);
            return open == 0 || roof < below + 3 ? null : new WatercourseHollows.Open(below + 1, below + 1, roof);
        }

        private Rock rock(int px, int pz) {
            for (Rock rock : rocks) if (rock.inside(px, pz) > 0) return rock;
            return null;
        }

        /**
         * The path point a column by the bowl belongs to and how far it lies from the water, or null where the course
         * itself has the last word.
         *
         * @param step   the path point of the lip
         * @param index  the path point nearest to the column
         * @param inside how far it lies from the water by the course alone
         */
        Probe probe(int step, int index, double inside, int px, int pz) {
            double around = Math.hypot(px + 0.5 - middleX(), pz + 0.5 - middleZ());
            if (around > 1.6 * radius + REACH + 2) return null;
            double pool = pool(px + 0.5, pz + 0.5);
            double wall = wall(px, pz);
            if (wall >= 0 ? pool >= inside : pool >= inside && index >= step) return null;
            int at = Math.clamp(index, step, step + exit);
            if (pool < 0 && rock(px, pz) != null) return new Probe(at, 0.5, false);
            return new Probe(at, pool, false);
        }

        /** Whether a column lies near enough to the bowl for its rock to show. */
        double near(int px, int pz) {
            double wall = wall(px, pz);
            if (wall < 0) return 1;
            Seen seen = seen(px + 0.5, pz + 0.5);
            double gap = Math.clamp(turn(seen.angle, gap()) / 0.9 - 0.2, 0.0, 1.0);
            return Math.max(0, 1 - wall / 7) * gap;
        }

        /** The land a bowl and its walls take up, from the least x and z to the greatest. */
        int[] bounds() {
            double most = radius * Math.max(along, across) * (1 + 1.4 * lobes) + 6;
            return new int[]{(int) Math.floor(middleX() - most), (int) Math.floor(middleZ() - most),
                    (int) Math.ceil(middleX() + most), (int) Math.ceil(middleZ() + most)};
        }

        /** Where the water lands. */
        void impacts(Step step, List<WaterfallEffects.Impact> impacts) {
            Direction direction = Math.abs(dx) >= Math.abs(dz) ? dx > 0 ? Direction.EAST : Direction.WEST
                    : dz > 0 ? Direction.SOUTH : Direction.NORTH;
            double t = 0;
            while (t < 3 && !lower((int) Math.floor(x + t * dx), (int) Math.floor(z + t * dz))) t += 0.25;
            impacts.add(new WaterfallEffects.Impact(BlockPos.containing(x + t * dx, step.below() + 1, z + t * dz),
                    Math.clamp(Math.round(2 * (float) notch + 1), 1, 13), Math.clamp(step.drop(), 3, 192), direction));
        }

        /** Where to stand to look into the bowl from above its gap, as arguments for a teleport command. */
        String view(int below) {
            return view(below, 2 * radius * along + 3 + 0.35 * drop, below + 0.8 * drop + 5, below + 0.4 * drop);
        }

        /** The same down in the bowl, close over its water. */
        String inside(int below) {
            return view(below, 1.55 * radius * along, below + 2, below + 2 + 0.38 * drop);
        }

        private String view(int below, double back, double y, double at) {
            double side = (gap > 0 ? -1 : 1) * 0.2 * radius;
            double px = x + back * dx - side * dz;
            double pz = z + back * dz + side * dx;
            double yaw = Math.toDegrees(Math.atan2(px - x, z - pz));
            double pitch = Math.toDegrees(Math.atan2(y + 1.6 - at, Math.hypot(px - x, pz - z)));
            return String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f %.0f %.0f", px, y, pz, yaw, pitch);
        }
    }

    /** How far apart two directions are. */
    private static double turn(double a, double b) {
        double off = Math.abs(a - b) % (2 * Math.PI);
        return off > Math.PI ? 2 * Math.PI - off : off;
    }

    // --- where a bowl fits ---

    /**
     * Looks for a place on a brook that can be the notch of a bowl, and brings the water down for it there.
     *
     * @param ground the height of the land at each path point
     * @param course a number of the course's own
     * @return the bowl, whose lip is then the only drop near it, or null where the land has no room for one
     */
    static Place find(float[] xs, float[] zs, int[] level, int[] ground, WatercourseTerrain terrain, long course) {
        var random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SALT, (int) (course >> 32), (int) course));
        if (random.nextDouble() >= CHANCE * terrain.settings().common(Setting.PUNCHBOWL, Setting.PUNCHBOWL_COMMON)) return null;
        int count = level.length;
        double size = 7.5 + 5 * random.nextDouble();
        long shape = random.nextLong();
        List<double[]> places = new ArrayList<>();
        for (int i = BEFORE; i < count - AFTER - 12; i += APART) {
            if (level[i - LEAD] - level[i - 1] > EVEN) continue;
            int foot = foot(level, i, size);
            int drop = level[i - 1] - level[foot];
            if (drop < LEAST_DROP || foot + AFTER >= count) continue;
            // Better the more of the drop the land itself has, and the less has to be cut for it.
            double cut = 0;
            int to = Math.min(count - 1, i + (int) (2 * size));
            for (int j = i; j <= to; j++) cut += ground[j] - level[foot];
            cut /= to - i + 1;
            places.add(new double[]{i, Math.min(drop, 18) - 0.6 * cut});
        }
        places.sort((a, b) -> a[1] != b[1] ? Double.compare(b[1], a[1]) : Double.compare(a[0], b[0]));
        Place best = null;
        int tried = 0;
        for (double[] place : places) {
            if (tried >= TRIED) break;
            Place found = fit(xs, zs, level, (int) place[0], size, terrain, shape);
            if (found == null) continue;
            tried++;
            double good = judge(found, terrain);
            if (good > (best == null ? 0 : best.good)) best = new Place(found.index, found.foot, found.above, found.below, good, found.bowl);
        }
        if (best == null) return null;
        java.util.Arrays.fill(level, best.index - LEAD, best.index, best.above);
        java.util.Arrays.fill(level, best.index, best.foot, best.below);
        return best;
    }

    /** Whether a slide between two path points would come too near to a bowl. */
    static boolean meets(Place place, int from, int to, float[] xs, float[] zs) {
        if (from - APART_SLIDE < place.foot + AFTER && place.index - LEAD - APART_SLIDE < to) return true;
        double reach = 1.5 * place.bowl.radius + 14;
        for (int i = from; i <= to; i += 2) {
            if (Math.hypot(xs[i] - place.bowl.middleX(), zs[i] - place.bowl.middleZ()) < reach) return true;
        }
        return false;
    }

    /**
     * Where a bowl lies on its course.
     *
     * @param index the first path point below the lip
     * @param foot  the first path point that was as low as the pool before
     */
    record Place(int index, int foot, int above, int below, double good, Bowl bowl) {}

    /** The path point behind the bowl at which the water has come down to where its pool can lie. */
    private static int foot(int[] level, int i, double size) {
        int count = level.length;
        int foot = Math.min(count - 1, i + (int) (2 * size) + 8);
        while (foot > i && level[i - 1] - level[foot] > MOST_DROP) foot--;
        while (foot > i && level[foot - 1] == level[foot]) foot--;
        return foot;
    }

    /** Lays a bowl at a path point, or returns null where the course doesn't lead through it as it should. */
    private static Place fit(float[] xs, float[] zs, int[] level, int i, double size, WatercourseTerrain terrain, long shape) {
        int count = level.length;
        var random = new SplittableRandom(shape);
        int foot = foot(level, i, size);
        int above = level[i - 1];
        int below = level[foot];
        int drop = above - below;
        // The deeper the bowl the wider it is, but never so wide that a whole hill goes for it.
        double radius = Math.min(size + 0.13 * drop, Math.sqrt(MOST_CUT / (Math.PI * drop)));
        double along = 0.88 + 0.3 * random.nextDouble();
        double across = 0.92 + 0.3 * random.nextDouble();
        int from = i - 7;
        double dx = xs[i] - xs[from];
        double dz = zs[i] - zs[from];
        double length = Math.hypot(dx, dz);
        if (length < 5) return null;
        dx /= length;
        dz /= length;
        double lobes = 0.07 + 0.13 * random.nextDouble();
        double notch = 1.5 + random.nextDouble();
        double kind = random.nextDouble();
        double shoreAt = (random.nextBoolean() ? 1 : -1) * (1.0 + 1.6 * random.nextDouble());
        // The pool fills the bowl, or leaves a shore along one side, or lies in the middle of a wide floor.
        double shore = kind < 0.3 ? 0 : radius * (0.25 + 0.25 * random.nextDouble());
        double spread = kind < 0.75 ? 0.9 + 0.8 * random.nextDouble() : 2.2 + 0.9 * random.nextDouble();
        double lean = 0.03 + 0.2 * random.nextDouble() * random.nextDouble();
        double hollow = random.nextDouble() < 0.2 ? 0 : 2 + 3.2 * random.nextDouble();
        double high = 0.3 + 0.35 * random.nextDouble();
        long seed = random.nextLong();
        Bowl plain = new Bowl(xs[i], zs[i], dx, dz, radius, along, across, lobes, notch, shoreAt, shore, spread, lean, hollow,
                high, Math.PI, 0, drop, seed, List.of());
        // The brook comes straight at the lip from the land behind it, and never comes back to the bowl.
        for (int j = i - 1; j >= 0; j--) {
            int back = i - j;
            if (plain.wall(xs[j], zs[j]) < Math.min(0.55 * back - 1, 9)) return null;
        }
        int exit = i + 3;
        while (exit < count && plain.wall(xs[exit], zs[exit]) < 0) exit++;
        if (exit >= count - AFTER || exit - i > 4 * radius) return null;
        for (int j = exit; j < count; j++) if (plain.wall(xs[j], zs[j]) < Math.min(0.5 * (j - exit) - 1.5, 7)) return null;
        double gap = plain.seen(xs[exit], zs[exit]).angle();
        if (Math.abs(gap) < 1.75) return null;
        // Nothing drops again right behind the gap, as the walls beside it end there.
        foot = Math.max(foot, Math.min(count - AFTER, exit + 5));
        if (level[foot] < below) {
            below = level[foot];
            drop = above - below;
            if (drop > MOST_DROP) return null;
        }
        Bowl bowl = new Bowl(xs[i], zs[i], dx, dz, radius, along, across, lobes, notch, shoreAt, shore, spread, lean, hollow,
                high, gap, exit - i, drop, seed, rocks(plain, random, xs, zs, i, exit));
        return new Place(i, foot, above, below, 0, bowl);
    }

    /** Rocks that fell from the walls into the pool, clear of the way of the water. */
    private static List<Rock> rocks(Bowl bowl, SplittableRandom random, float[] xs, float[] zs, int from, int to) {
        List<Rock> rocks = new ArrayList<>();
        int many = random.nextInt(5);
        for (int n = 0; n < many; n++) {
            double angle = 2 * Math.PI * random.nextDouble();
            double out = bowl.radius * (0.35 + 0.6 * random.nextDouble());
            double size = 0.9 + 1.5 * random.nextDouble() * random.nextDouble();
            long seed = random.nextLong();
            double x = bowl.middleX() + Math.cos(angle) * out;
            double z = bowl.middleZ() + Math.sin(angle) * out;
            boolean clear = Math.hypot(x - bowl.x, z - bowl.z) > size + bowl.notch + 3 && bowl.wall(x, z) < 0;
            for (int i = from; i <= to + 4 && clear; i++) clear = Math.hypot(xs[i] - x, zs[i] - z) > size + 2;
            if (clear) rocks.add(new Rock(x, z, size, seed));
        }
        return List.copyOf(rocks);
    }

    /** How well the land suits a bowl; nothing at or below zero does. */
    private static double judge(Place place, WatercourseTerrain terrain) {
        Bowl bowl = place.bowl;
        double sum = 0;
        double most = 0;
        double least = 1;
        int behind = 0;
        for (int side = 0; side < SIDES; side++) {
            double angle = -Math.PI + 2 * Math.PI * (side + 0.5) / SIDES;
            double out = bowl.edge(angle) + 3;
            double t = bowl.radius * bowl.along - Math.cos(angle) * out * bowl.along;
            double w = Math.sin(angle) * out * bowl.across;
            int land = terrain.floor((int) Math.floor(bowl.x + t * bowl.dx - w * bowl.dz),
                    (int) Math.floor(bowl.z + t * bowl.dz + w * bowl.dx)) - place.below;
            double open = turn(angle, bowl.gap);
            // Beside the gap low walls do, but the pool must not lie on a slope that falls away below it.
            if (open < 0.5) continue;
            if (land < 1) return 0;
            most = Math.max(most, land);
            double share = Math.min(1.1, land / (double) bowl.drop);
            if (open > 1.3) {
                least = Math.min(least, share);
                sum += share;
                behind++;
            }
        }
        if (least < 0.45 || sum / behind < 0.72 || most > bowl.drop + 16) return 0;
        return sum / behind + 0.5 * least + 0.012 * bowl.drop - 0.02 * Math.max(0, most - bowl.drop - 6);
    }

    /** Gives the fall at a place its bowl. */
    static List<Step> give(List<Step> steps, Place place) {
        if (place == null) return steps;
        List<Step> given = new ArrayList<>(steps);
        for (int k = 0; k < steps.size(); k++) {
            Step step = steps.get(k);
            if (step.index() != place.index || step.above() != place.above || step.below() != place.below) continue;
            int deep = 3 + Math.min(3, step.drop() / 5);
            given.set(k, new Step(step.index(), step.alongX(), step.sign(), step.line(), step.center(), step.above(), step.below(),
                    Style.BOWL, (float) place.bowl.notch, 0, place.bowl.hollow > 0 ? (int) Math.ceil(place.bowl.hollow) : 0,
                    deep, 0, null, place.bowl));
        }
        return given;
    }

    /** Brings the brook to the width of the notch before the lip and widens its water to the pool of the bowl. */
    static void spread(Step step, float[] xs, float[] zs, float[] half, int[] depth) {
        Bowl bowl = step.bowl();
        int i = step.index();
        for (int j = Math.max(0, i - SQUEEZE); j < i; j++) {
            double ease = 0.16 * Math.max(0, i - j - 3);
            half[j] = (float) Math.clamp(half[j], bowl.notch - ease, bowl.notch + ease);
            depth[j] = Math.min(depth[j], 2);
        }
        for (int j = i; j < Math.min(half.length, i + bowl.exit + 1); j++) {
            // Right below the lip the water falls as wide as it comes out of the notch.
            double least = j < i + 3 ? bowl.notch : 0;
            half[j] = (float) Math.max(Math.max(Math.min(half[j], 2.4), least), -bowl.pool(xs[j], zs[j]) - 0.3);
            depth[j] = Math.max(depth[j], step.plunge());
        }
        // The gap is hardly wider than the brook.
        for (int j = i + bowl.exit + 1; j < Math.min(half.length, i + bowl.exit + 6); j++) half[j] = Math.min(half[j], 2.4F);
    }

    /** Lets both shores keep to the squeezed brook, the bowl and the gap. */
    static void shores(List<Step> steps, float[][] shore) {
        for (Step step : steps) {
            if (step.bowl() == null) continue;
            for (int j = Math.max(0, step.index() - SQUEEZE); j < Math.min(shore[0].length, step.index() + step.bowl().exit + 5); j++) {
                shore[0][j] = 0;
                shore[1][j] = 0;
            }
        }
    }

    // --- the ground around it ---

    /** Whether a bank is a wall of a bowl, a rock in its pool, or the rock beside its notch. */
    static boolean wall(Column column) {
        return column.kind() == Kind.BANK && column.sheer() == WALL;
    }

    /** Whether soil and grass stay on such a bank. */
    static boolean keepsSoil(Column column) {
        return column.floor() == 1;
    }

    /**
     * The ground beside a bowl, its pool and the notch above it, or null where the course's own banks are left.
     *
     * @param index  the path point the column belongs to, and how far it lies from the water there
     * @param bank   what the ground would be without the bowl
     */
    static Column bank(WatercourseShape shape, int index, int x, int z, double inside, WatercourseShape.Bank bank,
                       WatercourseTheme theme, long course) {
        Step step = shape.bowled;
        if (step == null || index > step.index() + step.bowl().exit) return null;
        Bowl bowl = step.bowl();
        double wall = bowl.wall(x, z);
        if (wall > REACH) return null;
        int pool = step.below();
        if (wall < 0) {
            Rock rock = bowl.rock(x, z);
            if (rock != null && inside == 0.5) {
                double high = pool + 1 + Math.min(1, Math.floor(rock.inside(x, z) / 0.9));
                return column(pool, 1, pool, high, high, 0, false, theme, course);
            }
            // The shore starts at the water and comes up a little towards the wall, where fallen rock lies.
            double heap = WatercourseBanks.noise(bowl.seed + 7, x / 3.3, z / 3.3);
            double top = pool + Math.min(2.4, 0.28 * inside + 0.6 * heap) + Math.max(0, 1.6 + 1.5 * heap + wall);
            top = Math.max(pool, top);
            return Column.bank(pool, Math.max(0.6, inside), 1, pool, pool, 0, theme, course).between(pool, top);
        }
        // Further up the brook runs higher, between banks of its own.
        if (index < step.index() && shape.level[index] != step.above()) return null;
        return behind(step, bowl, index, x, z, inside, wall, bank, theme, course);
    }

    private static Column column(int level, double excess, double foot, double stand, double top, int open, boolean soft,
                                 WatercourseTheme theme, long course) {
        return new Column(Kind.BANK, level, 0, excess, 1, foot, stand, top, WALL, Integer.MIN_VALUE, open, soft ? 1 : 0, theme,
                false, course, null);
    }

    private static Column behind(Step step, Bowl bowl, int index, int x, int z, double inside, double wall,
                                 WatercourseShape.Bank bank, WatercourseTheme theme, long course) {
        int pool = step.below();
        boolean upper = index < step.index();
        Bowl.Seen seen = bowl.seen(x + 0.5, z + 0.5);
        double t = bowl.t(x + 0.5, z + 0.5);
        double w = Math.abs(bowl.w(x + 0.5, z + 0.5));
        // The walls end beside the gap, where the common banks of the brook take over.
        double from = turn(seen.angle, bowl.gap) * bowl.radius - 2.5 - wall;
        double much = WatercourseBanks.fade(Math.clamp(from / (0.45 * bowl.radius), 0.0, 1.0));
        double crest = bowl.drop + 1.5 + 1.5 * WatercourseBanks.noise(bowl.seed + 8, x / 7.0, z / 7.0);
        double cap = pool + height(bowl, wall, crest, x, z);
        // Grass holds on the brink, and in patches on the ledges.
        boolean soft = wall >= brink(bowl, crest, x, z) || WatercourseBanks.noise(bowl.seed + 13, x / 4.0, z / 4.0) > 0.1;
        // How far beside the squeezed brook a column lies, and how far behind the lip.
        double beside = upper ? inside : t < 2 ? w - bowl.notch : 99;
        double back = Math.max(0, -t);
        double low = pool - WatercourseBanks.dyke(wall);
        if (beside < 99) {
            double rough = 0.6 * WatercourseBanks.noise(bowl.seed + 9, x / 3.4, z / 3.4);
            // Right beside the notch rock stands up steeply, and further back the brook has common banks.
            double sheer = 3.2 * Math.max(0, beside + rough);
            double steep = step.above() + (sheer < 5 ? 1 + sheer : 6 + 1.6 * (sheer - 5) / 3.2);
            double plain = step.above() + WatercourseBanks.rise(beside, REACH, 0);
            double open = WatercourseBanks.fade(Math.clamp((back - 5) / 9, 0.0, 1.0));
            cap = Math.min(cap, steep + (plain - steep) * open);
            low = Math.max(low, step.above() - WatercourseBanks.dyke(Math.max(0, beside)));
            // Two shoulders of rock squeeze the water, unlike each other.
            double side = bowl.w(x + 0.5, z + 0.5) > 0 ? 1 : -1;
            double shoulder = 2.4 + 1.3 * WatercourseBanks.noise(bowl.seed + 10, side * 3.3, 0.5) + rough;
            double off = Math.hypot(Math.max(0, beside - 1.6), Math.max(0, back - 4.5));
            shoulder -= 1.5 * off;
            if (shoulder > 0.5) low = Math.max(low, step.above() + shoulder);
            soft &= beside > 2.5 || back > 6;
        }
        cap = Math.max(cap, low);
        // Towards the gap the walls go over into the banks there.
        if (!upper && much < 1) {
            cap = bank.high() + (cap - bank.high()) * much;
            low = Math.min(cap, bank.low() + (low - bank.low()) * much);
        }
        return column(upper ? step.above() : pool, wall + 0.5, pool, low, cap, pool + bowl.open(x, z), soft || much < 0.5, theme,
                course);
    }

    /**
     * How high the ground may stand behind the edge of a bowl, over the pool. The walls are sheer, but for a few ledges
     * that run around the bowl like the rows of an amphitheatre, each in some stretches and at its own height.
     */
    private static double height(Bowl bowl, double wall, double crest, int x, int z) {
        double from = foot(bowl, x, z);
        if (wall < from) return 1;
        int ledges = bowl.ledges();
        double last = 0;
        for (int k = 1; k <= ledges; k++) {
            double up = crest * (k + 0.35 * WatercourseBanks.noise(bowl.seed + 30, 5.3 * k, 0.5)) / (ledges + 1)
                    + 1.2 * WatercourseBanks.noise(bowl.seed + 20 + k, x / 8.0, z / 8.0);
            from += setback(bowl, k, crest, x, z);
            if (wall < from) return Math.max(1, up);
            last = up;
        }
        // The brink is worn round, and above it the hill goes on in a common slope.
        if (wall < from + 0.8) return Math.max(last, crest - 1);
        return crest + 1.7 * (wall - from - 0.8);
    }

    /** How far behind the edge of a bowl its walls begin. */
    private static double foot(Bowl bowl, int x, int z) {
        return Math.max(0, 0.9 * WatercourseBanks.noise(bowl.seed + 11, x / 8.0, z / 8.0));
    }

    /** How far a wall goes back at a ledge, or 0 where that has broken off. */
    private static double setback(Bowl bowl, int ledge, double crest, int x, int z) {
        double wide = 0.55 + 1.5 * WatercourseBanks.noise(bowl.seed + 40 + ledge, x / 9.0, z / 9.0);
        return Math.max(0, wide) + bowl.lean * crest / (bowl.ledges() + 1);
    }

    /** How far behind the edge of the bowl the brink of its walls lies. */
    private static double brink(Bowl bowl, double crest, int x, int z) {
        double from = foot(bowl, x, z);
        for (int k = 1; k <= bowl.ledges(); k++) from += setback(bowl, k, crest, x, z);
        return from;
    }

    /** Whether a bank is so near to a bowl that its walls show rock right below the grass, not a band of earth. */
    static boolean rocky(Column column) {
        return wall(column) && column.excess() < 8;
    }

    /** Hollows out the foot of a wall, up to a roof of rock that stays up, wherever no water has to be held. */
    static void hollow(WorldGenLevel level, BlockPos.MutableBlockPos pos, Column column, int x, int z, int top, List<int[]> held) {
        int pool = (int) column.foot();
        double wall = column.excess() - 0.5;
        int to = Math.min(column.under(), top - ROOF);
        if (to < pool + 3) to = pool;
        // Higher up slabs of rock have broken out of the wall here and there.
        for (int y = wall < 1.3 ? top - ROOF : to; y >= pool + 2; y--) {
            if (y > to && WatercourseBanks.noise(level.getSeed() ^ SALT, x / 5.5, y / 2.6, z / 5.5) < 0.42 + 0.1 * wall) continue;
            boolean holding = false;
            for (int[] range : held) holding |= y >= range[0] && y <= range[1] + 1;
            if (holding) continue;
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (state.isAir()) continue;
            if (WatercourseFeature.bordersFluid(level, pos, state)) continue;
            BlockState roof = level.getBlockState(pos.setY(y + 1));
            // Loose ground over the hollow is made firm, or it would come down.
            if (roof.getBlock() instanceof FallingBlock) level.setBlock(pos, WatercourseDecoration.natural(roof), Block.UPDATE_CLIENTS);
            level.setBlock(pos.setY(y), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Turns the veins of dirt that ores bring into the land after the cut to the rock below them, so they don't show as
     * brown patches in a wall. Returns how many blocks that took.
     */
    static int scour(LevelChunk chunk, BlockPos.MutableBlockPos pos, Column column) {
        if (!rocky(column)) return 0;
        int scoured = 0;
        int foot = (int) column.foot() - 2;
        int top = Math.min(foot + 2 * MOST_DROP, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX() & 15, pos.getZ() & 15));
        BlockState rock = Blocks.STONE.defaultBlockState();
        for (int y = foot; y < top; y++) {
            BlockState state = chunk.getBlockState(pos.setY(y));
            if (Waterscape.isTerrain(state) && !Waterscape.isSoft(state)) rock = state;
            if (!state.is(Blocks.DIRT)) continue;
            BlockState above = chunk.getBlockState(pos.setY(y + 1));
            // What bears plants or grass stays earth.
            if (!above.is(Blocks.DIRT) && (Waterscape.isSoil(above) || !WatercourseFeature.holds(above))) continue;
            chunk.setBlockState(pos.setY(y), rock, Block.UPDATE_SKIP_ON_PLACE);
            scoured++;
        }
        return scoured;
    }

    /** Lets moss, ferns, grass and vines grow on the walls and ledges of a chunk's bowls, as far as the land is lush. */
    static void grow(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        for (WatercourseShape shape : shapes) {
            if (!covers(shape, x0, z0, x0 + 15, z0 + 15)) continue;
            Step step = shape.bowled;
            for (int i = 0; i < 256; i++) {
                Column column = field[(i >> 4) + 1][(i & 15) + 1];
                if (column.course() != shape.course.cell().key() || column.theme() == WatercourseTheme.CLOUD_FOREST) continue;
                grow(level, step, field, column, x0, z0, i >> 4, i & 15);
            }
        }
    }

    private static void grow(WorldGenLevel level, Step step, Column[][] field, Column column, int x0, int z0, int dx, int dz) {
        Bowl bowl = step.bowl();
        int x = x0 + dx;
        int z = z0 + dz;
        int pool = step.below();
        double green = bowl.green();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, pool + 1, z);
        if (!WatercourseDecoration.lush(level, column.theme(), pos)) return;
        long roll = WatercoursePlanner.mix(bowl.seed + 50, x, z) >>> 1;
        int highest = step.above() + 8;
        if (wall(column)) {
            if (column.excess() > 8) return;
            // Moss where the spray keeps the rock wet: low down, and higher the greener the bowl is.
            for (int y = pool + 1; y <= pool + (0.3 + 0.6 * green) * bowl.drop; y++) {
                double wet = WatercourseBanks.noise(bowl.seed + 51, x / 3.6, y / 2.6, z / 3.6) + 0.45 * green
                        - 0.3 * (y - pool) / bowl.drop;
                if (wet < 0.5) continue;
                BlockState rock = level.getBlockState(pos.setY(y));
                if (!WatercourseTheme.bandable(rock) && !rock.is(Blocks.COBBLESTONE)) continue;
                level.setBlock(pos, (wet > 0.64 ? Blocks.MOSS_BLOCK : Blocks.MOSSY_COBBLESTONE).defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            int y = highest;
            while (y > pool && level.getBlockState(pos.setY(y)).isAir()) y--;
            BlockState top = level.getBlockState(pos.setY(y));
            if (y == highest || !WatercourseFeature.holds(top)) return;
            boolean soil = Waterscape.isSoil(top) || top.is(Blocks.MOSS_BLOCK);
            if (roll % 100 >= (soil ? 22 + 25 * green : 18 * green)) return;
            Block plant = !soil ? Blocks.MOSS_CARPET : roll / 100 % 100 < 30 + 40 * green ? Blocks.FERN : Blocks.SHORT_GRASS;
            if (level.getBlockState(pos.setY(y + 1)).isAir() && plant.defaultBlockState().canSurvive(level, pos)) {
                level.setBlock(pos, plant.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            return;
        }
        // Vines hang down the walls of the greenest ones, clear of the fall.
        double w = Math.abs(bowl.w(x + 0.5, z + 0.5));
        if (green < 0.5 || bowl.wall(x, z) < -2 || w < bowl.notch + 2) return;
        if (WatercourseBanks.noise(bowl.seed + 52, x / 3.4, z / 3.4) < 0.45 - 0.4 * (green - 0.5)) return;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            int sx = dx + side.getStepX();
            int sz = dz + side.getStepZ();
            // Only rock of this chunk is sure to be there already.
            if (sx < 0 || sz < 0 || sx > 15 || sz > 15 || !wall(field[sx + 1][sz + 1])) continue;
            int y = highest;
            while (y > pool + 3 && !WatercourseFeature.holds(level.getBlockState(pos.set(x0 + sx, y, z0 + sz)))) y--;
            if (y < pool + 5) continue;
            y -= (int) (roll % 3);
            BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(side), true);
            for (int k = 0; k < 2 + roll / 7 % 6 && y - k > pool + 1; k++) {
                if (!level.getBlockState(pos.set(x, y - k, z)).isAir()
                        || !WatercourseFeature.holds(level.getBlockState(pos.set(x0 + sx, y - k, z0 + sz)))) break;
                level.setBlock(pos.set(x, y - k, z), vine, Block.UPDATE_CLIENTS);
            }
            return;
        }
    }

    /** How near a column is to a bowl of a course, as {@link FallGround#near} counts it. */
    static double near(WatercourseShape shape, int x, int z) {
        return shape.bowled == null ? 0 : shape.bowled.bowl().near(x, z);
    }

    /** The one of a course's falls that comes down into a bowl, or null. */
    static Step of(List<Step> steps) {
        for (Step step : steps) if (step.bowl() != null) return step;
        return null;
    }

    /** Whether a course has a bowl that takes up land in a rectangle. */
    static boolean covers(WatercourseShape shape, int minX, int minZ, int maxX, int maxZ) {
        Step step = shape.bowled;
        if (step == null) return false;
        int[] land = step.bowl().bounds();
        return land[0] <= maxX && land[2] >= minX && land[1] <= maxZ && land[3] >= minZ;
    }
}
