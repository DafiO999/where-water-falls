package wherewaterfalls;

import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.function.Function;

/** Slide falls: water that runs down a long, smooth slope of bare rock in a wide, thin sheet instead of dropping. */
final class SlideFalls {
    private static final int[] DX = {1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 1, -1};
    private static final long SALT = 0x536C69646546616CL;
    /** What {@link Column#sheer} is for the water and rock of a slide. */
    private static final int MARK = 3;
    /** How many of the courses with a slope that suits a slide have one, out of a hundred. */
    private static final int CHANCE = 85;
    /** How high a slide is at the least and at the most. */
    private static final int LEAST_DROP = 8;
    private static final int MOST_DROP = 34;
    /** How far a slide falls for each block it runs, at the most and at the least: steeper water falls, gentler water runs dry. */
    private static final double STEEPEST = 0.72;
    private static final double GENTLEST = 0.34;
    /** What a slide that isn't as steep as its rock would have it is worth less. */
    private static final double UNLIKE = 5;
    /** Path points between the start of a course and a slide, a fall and a slide, and a slide and the next fall. */
    private static final int START = 24;
    private static final int BEFORE = 14;
    private static final int AFTER = 14;
    /** The same where the next fall is so high that it may be cut back in tiers. */
    private static final int AFTER_HIGH = 26;
    private static final int HIGH = 6;
    /** Path points between a slide and the end of its course. */
    private static final int END = 2 * WatercourseShape.END_WINDOW + 4;
    /** How deep a slide may be cut into the land, and how far it may be built up over it. */
    private static final int CUT = 7;
    private static final int FILL = 1;
    /** How far the land may lie from a slide on average. */
    private static final double SUITS = 4.2;
    /** The drops one slide may take in lie at most this far apart. */
    private static final int GATHER = 60;
    /** How many of the best places are looked at more closely. */
    private static final int LOOKS = 14;
    /** How far the land beside a slide may lie below or above it. */
    private static final int LOW_SIDE = 4;
    private static final int HIGH_SIDE = 14;
    /** How far out the land beside a slide is read before it is known how wide it gets, and the least and most it is on one side. */
    private static final double BESIDE = 6.4;
    private static final double NARROWEST = 2.2;
    private static final double WIDEST = 12.5;
    /** Path points between the places where the room beside a slide is read, and how far apart the readings lie. */
    private static final int STATION = 5;
    private static final double STEP = 2.5;

    /** How long the search for slopes took on every course, and the drawing of the slides. */
    static final WatercoursePlanner.Stats SEARCHES = new WatercoursePlanner.Stats();
    static final WatercoursePlanner.Stats SHEETS = new WatercoursePlanner.Stats();

    private SlideFalls() {}

    private record Place(int from, int to, int above, int below, double off) {
        /** How high the water would stand at a path point of an even slope. */
        double water(int i) {
            return above - (double) (above - below) * (i - from) / (to - from);
        }
    }

    /**
     * What a slide would be like if the land had no say, every number drawn on a smooth scale. The rock leans the draws:
     * hard rock breaks into steep, narrow, uneven slopes, and soft rock is worn wide, smooth and gentle.
     *
     * @param pitch  how steep it would be
     * @param broad  how much of the room beside it the water takes, from 0 to 1
     * @param temper how much steeper and gentler its stretches are than the whole
     * @param beat   how long those stretches are
     * @param follow how closely its slope keeps to that of the land
     * @param flare  how much wider it is at its foot than at its top, or narrower where that is negative
     * @param swell  how much it widens and narrows in between, and {@code waves} over how many blocks
     * @param swing  how far the water swings from side to side, and {@code turns} over how many blocks
     * @param pool   how long the pool at its foot is
     */
    record Nature(double pitch, double broad, double temper, double beat, double follow, double flare, double swell,
                          double waves, double swing, double turns, int pool) {
        /** @param rock how hard the rock is, from 0 to 1 */
        static Nature of(SplittableRandom random, double rock, boolean river) {
            double hard = Math.clamp(rock + 0.7 * (random.nextDouble() - 0.5), 0.0, 1.0);
            return new Nature(0.34 + 0.27 * (0.65 * hard + 0.35 * random.nextDouble()),
                    Math.clamp(random.nextDouble() + 0.25 * (0.5 - hard) + (river ? 0.15 : 0), 0.0, 1.0),
                    0.12 + 0.75 * random.nextDouble() * (0.6 + 0.6 * hard), 4 + 9 * random.nextDouble(),
                    0.2 + 0.5 * random.nextDouble(), 1.1 * random.nextDouble() - 0.4, 0.08 + 0.4 * random.nextDouble(),
                    6 + 13 * random.nextDouble(), random.nextDouble(), 11 + 17 * random.nextDouble(), 5 + random.nextInt(6));
        }

        /** How hard the rock of a theme is, from 0 to 1. */
        private static double hardness(WatercourseTheme theme) {
            return switch (theme) {
                case BASALT, ALPINE -> 0.8;
                case COASTAL -> 0.65;
                case SAVANNA, TRAVERTINE -> 0.35;
                case SANDSTONE, OASIS -> 0.3;
                case GLACIER -> 0.2;
                default -> 0.5;
            };
        }
    }

    /**
     * Finds a long, even slope along a course for a slide to take the place of the falls there, or returns null.
     *
     * @param ground how high the land lets the water stand at each path point
     * @param level  how high it stands with the falls the course has
     * @param open   the first path point past water the land already has
     * @param theme  the theme of the land at each path point
     * @param seed   the course's own
     * @param bowl   the punchbowl the course falls into elsewhere on its way, or null
     */
    static Slide find(float[] xs, float[] zs, int[] ground, int[] level, WatercourseTheme[] theme, boolean river, int open, long seed,
                      WatercourseTerrain terrain, PunchbowlFalls.Place bowl) {
        long start = System.nanoTime();
        Slide found = search(xs, zs, ground, level, theme, river, open, seed, terrain, bowl);
        SEARCHES.add(System.nanoTime() - start);
        return found;
    }

    private static Slide search(float[] xs, float[] zs, int[] ground, int[] level, WatercourseTheme[] theme, boolean river, int open, long seed,
                                WatercourseTerrain terrain, PunchbowlFalls.Place bowl) {
        var random = new SplittableRandom(seed ^ SALT);
        if (random.nextInt(100) >= CHANCE * terrain.settings().common(Setting.SLIDE, Setting.SLIDE_COMMON)) return null;
        long own = random.nextLong();
        int count = level.length;
        IntArrayList drops = new IntArrayList();
        for (int i = 1; i < count; i++) if (level[i] < level[i - 1]) drops.add(i);
        List<Place> places = new ArrayList<>();
        for (int i = 0; i < drops.size(); i++) {
            int first = drops.getInt(i);
            int above = level[first - 1];
            int start = Math.max(open + START, i == 0 ? 0 : drops.getInt(i - 1) + BEFORE);
            for (int j = i; j < drops.size() && drops.getInt(j) - first <= GATHER; j++) {
                int last = drops.getInt(j);
                int below = level[last];
                int drop = above - below;
                if (drop < LEAST_DROP) continue;
                if (drop > MOST_DROP) break;
                int end = count - END;
                if (j + 1 < drops.size()) {
                    int next = drops.getInt(j + 1);
                    end = Math.min(end, next - (level[next - 1] - level[next] < HIGH ? AFTER : AFTER_HIGH));
                }
                // The rock sets how steep a slide would like to be, and the land how steep it can be.
                double liked = Nature.of(new SplittableRandom(own), Nature.hardness(theme[(first + last) / 2]), river).pitch;
                int longest = (int) (drop / GENTLEST);
                for (int run = (int) Math.ceil(drop / STEEPEST); run <= longest; run += 1 + run / 16) {
                    double unlike = UNLIKE * Math.abs((double) drop / run - liked);
                    for (int from = Math.max(start, first - run); from + run <= end; from += 2) {
                        double off = off(ground, first, last, from, from + run, above, below);
                        // High slides are rarer than low ones, so they are worth more.
                        if (off <= SUITS) places.add(new Place(from, from + run, above, below, off + unlike - 0.16 * drop));
                    }
                }
            }
        }
        places.sort(Comparator.comparingDouble(Place::off).thenComparingInt(Place::from).thenComparingInt(Place::to));
        List<Place> looked = new ArrayList<>();
        for (Place place : places) {
            if (bowl != null && PunchbowlFalls.meets(bowl, place.from, place.to, xs, zs)) continue;
            if (looked.stream().anyMatch(other -> Math.abs(place.from - other.from) < 5 && Math.abs(place.to - other.to) < 5)) continue;
            if (looked.size() == LOOKS) return null;
            looked.add(place);
            if (!even(xs, zs, place, terrain)) continue;
            Nature nature = Nature.of(new SplittableRandom(own), Nature.hardness(theme[(place.from + place.to) / 2]), river);
            return new Slide(place, nature, ground, room(xs, zs, place, terrain), random.nextLong());
        }
        return null;
    }

    /** How far the land lies from a slide on average, or a lot where it would have to be cut or built up too much. */
    private static double off(int[] ground, int first, int last, int from, int to, int above, int below) {
        double sum = 0;
        for (int i = Math.min(first, from); i < Math.max(last, to); i++) {
            double water = i < from ? above : i >= to ? below : above - (above - below) * (i + 0.5 - from) / (to - from);
            double over = ground[i] - water;
            if (over > (i < to ? CUT : CUT + 3) || over < (i < from ? 0 : -FILL - 0.5)) return Double.MAX_VALUE;
            if (i >= from && i < to) sum += Math.abs(over);
        }
        return sum / (to - from);
    }

    /** Whether the land lies much the same on both sides of a slide. */
    private static boolean even(float[] xs, float[] zs, Place place, WatercourseTerrain terrain) {
        int off = 0;
        for (int i = place.from; i <= place.to; i += STATION) {
            double water = place.water(i);
            for (int side = -1; side <= 1; side += 2) {
                int land = beside(xs, zs, i, side * BESIDE, terrain);
                if (land < water - LOW_SIDE - 2 || land > water + HIGH_SIDE) return false;
                if (land < water - LOW_SIDE + 1) off++;
            }
        }
        return off <= 1;
    }

    /** How high the land lies so far beside a path point: to the left of the way down where that is negative. */
    private static int beside(float[] xs, float[] zs, int i, double off, WatercourseTerrain terrain) {
        double dx = xs[i + 3] - xs[i - 3];
        double dz = zs[i + 3] - zs[i - 3];
        double length = Math.max(1.0E-3, Math.hypot(dx, dz));
        return terrain.floor((int) Math.floor(xs[i] - dz / length * off), (int) Math.floor(zs[i] + dx / length * off));
    }

    /** How far the land would let a slide reach to either side, every few path points down it. */
    private static double[][] room(float[] xs, float[] zs, Place place, WatercourseTerrain terrain) {
        double[][] room = new double[2][(place.to - place.from) / STATION + 2];
        for (int s = 0; s < room[0].length; s++) {
            int i = Math.min(place.to, place.from + s * STATION);
            double water = place.water(i);
            for (int side = 0; side < 2; side++) {
                // One reading further out than the water may go, as its bank needs ground too.
                double free = BESIDE - 1;
                while (free < WIDEST) {
                    int land = beside(xs, zs, i, (side == 0 ? 1 : -1) * (free + 1 + STEP), terrain);
                    if (land < water - LOW_SIDE + 1 || land > water + CUT + 0.4 * free) break;
                    free = Math.min(WIDEST, free + STEP);
                }
                room[side][s] = free;
            }
        }
        return room;
    }

    /** Whether a column is part of a slide, or of the water right above or below it. */
    static boolean owns(Column column) {
        return column.kind() == Kind.WATER && column.sheer() == MARK;
    }

    /** Puts slides back as they were made where rock was put around falls. */
    static void keep(Column[][] raw, Column[][] field, int off) {
        for (int fx = 0; fx < field.length; fx++) {
            for (int fz = 0; fz < field[fx].length; fz++) {
                if (owns(raw[fx + off][fz + off])) field[fx][fz] = raw[fx + off][fz + off];
            }
        }
    }

    /** A slide on a course. */
    static final class Slide {
        /** Path points of still water above and below that belong to the slide. */
        private static final int STILL = 6;
        /** How far around it the theme shows. */
        private static final double DRESSED = 7;
        /** A sheet that covers less of its rock than this is drawn again, up to this many times and the last time plain. */
        private static final double COVERED = 0.8;
        private static final int DRAWN = 5;

        /** The first path point on the slide and the first past it. */
        final int from;
        final int to;
        final int above;
        final int below;
        /** How high its rock lies at each path point. */
        private final double[] rock;
        /** How far the water reaches to either side of the path at each point on the slide, and path points of its pool. */
        private final double[][] reach;
        private final int pool;
        private final long seed;
        private WatercourseShape shape;
        private Track track;
        private volatile Site site;

        private Slide(Place place, Nature nature, int[] ground, double[][] room, long seed) {
            from = place.from;
            to = place.to;
            above = place.above;
            below = place.below;
            this.seed = seed;
            pool = nature.pool;
            rock = profile(nature, ground);
            reach = reach(nature, room);
        }

        /**
         * A slide in a cave, where the rock gives way to it as it is.
         *
         * @param room how far it may reach to either side
         */
        static Slide cave(int from, int to, int above, int below, Nature nature, double room, long seed) {
            Place place = new Place(from, to, above, below, 0);
            int[] ground = new int[to + 1];
            for (int i = from; i <= to; i++) ground[i] = (int) Math.round(place.water(i));
            double[][] rooms = new double[2][(to - from) / STATION + 2];
            for (double[] side : rooms) Arrays.fill(side, room);
            return new Slide(place, nature, ground, rooms, seed);
        }

        int drop() {
            return above - below;
        }

        /** How long the pool at its foot is. */
        int pool() {
            return pool;
        }

        /** How high its water stands at a path point. */
        int level(int i) {
            return i < from ? above : i >= to ? below : (int) Math.round(rock[i - from]) + 1;
        }

        /**
         * The slope: stretches of any length, each steeper or gentler than the whole, over a line that leans towards the
         * land. So one slide runs out evenly, another starts with a plunge or goes down in broad shelves.
         */
        private double[] profile(Nature nature, int[] ground) {
            int run = to - from;
            double[] down = new double[run];
            double sum = 0;
            double pitch = (double) drop() / run;
            for (int i = 0; i < run; i++) {
                int a = Math.max(0, i - 5);
                int b = Math.min(run - 1, i + 5);
                double land = Math.clamp((double) (ground[from + a] - ground[from + b]) / (b - a), 0.15, 1.1);
                double at = i / nature.beat;
                double stretch = WatercourseBanks.noise(seed, at + 1.3 * WatercourseBanks.noise(seed + 4, at / 2, 0), 0);
                double even = (1 - nature.follow) * pitch + nature.follow * land;
                down[i] = Math.clamp(even * Math.exp(1.5 * nature.temper * stretch), 0.2, 1.05);
                sum += down[i];
            }
            double[] rock = new double[run + 1];
            rock[0] = above - 1;
            for (int i = 0; i < run; i++) rock[i + 1] = rock[i] - down[i] * (drop() - 1) / sum;
            for (int i = 1; i < run; i++) {
                // It doesn't stand out over the land where an even slope wouldn't, nor cut much deeper.
                double even = above - 1 - (drop() - 1.0) * i / run;
                double high = Math.max(even + 0.6, ground[from + i] - 0.4);
                double low = Math.min(even, ground[from + i] - CUT) - 0.8;
                rock[i] = Math.clamp(rock[i], Math.min(low, high), high);
            }
            return rock;
        }

        /**
         * How far the water reaches to either side: as much of the room beside it as this slide takes, wider or narrower
         * towards its foot, swelling in between, and swinging from side to side where there is room to.
         */
        private double[][] reach(Nature nature, double[][] room) {
            int run = to - from;
            double[][] reach = new double[2][run + 1];
            for (int i = 0; i <= run; i++) {
                double at = (double) i / STATION;
                int s = Math.min(room[0].length - 2, (int) at);
                double t = WatercourseBanks.fade(Math.min(1, at - s));
                double left = room[0][s] + (room[0][s + 1] - room[0][s]) * t;
                double right = room[1][s] + (room[1][s + 1] - room[1][s]) * t;
                double half = NARROWEST + 0.6 + ((left + right) / 2 - NARROWEST - 0.6) * Math.pow(nature.broad, 1.2);
                // No slide is much wider than it is long.
                half = Math.min(half, 2.2 + 0.27 * run);
                half *= 1 + nature.flare * ((double) i / run - 0.5)
                        + nature.swell * (WatercourseBanks.noise(seed + 1, i / nature.waves, 0) + 0.35 * WatercourseBanks.noise(seed + 2, i / 4.0, 0));
                half = Math.max(NARROWEST, half);
                double aside = nature.swing * Math.min(6, 0.35 * run) * 0.8 * WatercourseBanks.noise(seed + 3, i / nature.turns, 0)
                        // The top and the foot lie in the course's own bed.
                        * Math.clamp(Math.min(i, run - i) / 7.0, 0.0, 1.0);
                reach[0][i] = Math.clamp(half + aside, NARROWEST - 0.6, left);
                reach[1][i] = Math.clamp(half - aside, NARROWEST - 0.6, right);
            }
            return reach;
        }

        double half(int i) {
            int at = Math.clamp(i - from, 0, to - from);
            return (reach[0][at] + reach[1][at]) / 2;
        }

        /** How far the middle of the water lies beside the path at a point. */
        double middle(int i) {
            int at = Math.clamp(i - from, 0, to - from);
            return (reach[0][at] - reach[1][at]) / 2;
        }

        /** Lays the slide into the water along the course and gives the falls that are left. */
        List<Step> falls(int[] level, Function<int[], List<Step>> merge) {
            // For what makes falls out of drops, the water runs on level where the slide is.
            int[] lifted = new int[level.length];
            for (int i = 0; i < level.length; i++) {
                lifted[i] = i < from ? Math.max(level[i], above) : i < to ? above : Math.min(level[i], below) + drop();
            }
            List<Step> steps = new ArrayList<>();
            for (Step step : merge.apply(lifted)) {
                steps.add(step.index() < from ? step : new Step(step.index(), step.alongX(), step.sign(), step.line(), step.center(),
                        step.above() - drop(), step.below() - drop(), step.style(), step.lip(), step.radius(), step.recess(),
                        step.plunge()));
            }
            for (int i = 0; i < level.length; i++) {
                level[i] = i < from ? lifted[i] : i < to ? level(i) : lifted[i] - drop();
            }
            return steps;
        }

        /** Path points over which the water widens above the slide, and narrows again below its pool. */
        private int ease(double half) {
            return 5 + (int) Math.round(0.6 * half);
        }

        /** Makes the water wider on the slide and in the pools above and below it. */
        void widen(float[] half, int[] depth, boolean[] slot) {
            int widen = ease(half(from));
            int narrow = ease(half(to));
            for (int i = Math.max(0, from - widen); i < Math.min(half.length, to + pool + narrow); i++) {
                double share = i < from ? (i - from + widen + 1.0) / (widen + 1) : i < to + pool ? 1 : 1 - (i - to - pool + 1.0) / narrow;
                share = WatercourseBanks.fade(share);
                double own = Math.min(half[i], half(i) + 1.5);
                // A pool is a little wider than the water that runs into it.
                double broad = half(i) + (i < to ? 0 : 0.9 * Math.sin(Math.PI * Math.min(1, (i - to + 1.0) / pool)));
                half[i] = (float) (own + (broad - own) * share);
                if (i >= from && i < to) depth[i] = 1;
                else if (i >= to && i < to + pool) depth[i] = 3;
                slot[i] = false;
            }
        }

        /** Lets the water reach further to one side than to the other where the slide swings. */
        void shores(float[][] shore) {
            for (int i = from - STILL; i < to + STILL; i++) {
                float aside = (float) (i < from || i >= to ? 0 : middle(i));
                shore[0][i] = aside;
                shore[1][i] = -aside;
            }
        }

        void on(Track track) {
            this.track = track;
        }

        /** Takes the finished course the slide is on. */
        void on(WatercourseShape shape) {
            this.shape = shape;
            on(new Course(shape));
            int at = Math.min(shape.count - 1, to + 1);
            float dx = shape.xs[at] - shape.xs[to - 4];
            float dz = shape.zs[at] - shape.zs[to - 4];
            var direction = Math.abs(dx) >= Math.abs(dz) ? dx > 0 ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.WEST
                    : dz > 0 ? net.minecraft.core.Direction.SOUTH : net.minecraft.core.Direction.NORTH;
            List<WaterfallEffects.Impact> impacts = new ArrayList<>(shape.impacts);
            impacts.add(new WaterfallEffects.Impact(new net.minecraft.core.BlockPos((int) Math.floor(shape.xs[to]), below + 1,
                    (int) Math.floor(shape.zs[to])), Math.clamp(Math.round(2 * shape.half[to]), 1, 13), 3, direction));
            shape.impacts = List.copyOf(impacts);
        }

        /** Whether the slide lies between two path points, so that a fall at one says nothing about the other. */
        boolean parts(int index, int step) {
            return index >= from && index < to || index < from != step < from;
        }

        /** Whether the slide, its pools or its banks may lie in a rectangle. */
        boolean covers(int minX, int minZ, int maxX, int maxZ) {
            for (int i = Math.max(0, from - STILL); i < Math.min(shape.count, to + STILL); i++) {
                double reach = shape.half[i] + Math.abs(middle(i)) + WatercourseShape.BANK;
                if (shape.xs[i] + reach >= minX && shape.xs[i] - reach <= maxX && shape.zs[i] + reach >= minZ
                        && shape.zs[i] - reach <= maxZ) return true;
            }
            return false;
        }

        /** How close a column is to the slide, from 1 on it to 0 where nothing of its rock is left. */
        double near(int x, int z) {
            WatercourseShape.Probe probe = shape.nearest(x, z);
            if (probe == null || probe.source()) return 0;
            int along = probe.index() < from ? from - probe.index() : Math.max(0, probe.index() - to + 1);
            return Math.max(0, 1 - Math.hypot(along, Math.max(0, probe.inside())) / DRESSED);
        }

        /** What the slide makes of a column of the course's water nearest a path point, or null where that stays as it is. */
        Column column(int index, int x, int z, int depth, WatercourseTheme theme, long course) {
            if (index < from - STILL || index >= to + STILL) return null;
            return site().column(x, z, depth, theme, course);
        }

        /** What the slide makes of a column on or right beside its slope, or null. */
        Column column(int x, int z, int depth) {
            return site().column(x, z, depth, null, 0);
        }

        /** The share of it that is under water. */
        double covered() {
            return site().sheet.covered();
        }

        private Site site() {
            Site found = site;
            if (found != null) return found;
            synchronized (this) {
                if (site == null) {
                    long start = System.nanoTime();
                    site = new Site(this, track);
                    SHEETS.add(System.nanoTime() - start);
                }
                return site;
            }
        }

        String describe() {
            int middle = (from + to) / 2;
            float widest = 0;
            for (int i = from; i < to; i++) widest = Math.max(widest, shape.half[i]);
            Sheet sheet = site().sheet;
            return String.format(Locale.ROOT, "slide at %d %d %d, %d down over %d blocks, up to %.0f wide, %.0f %% under water, %s, %s",
                    (int) Math.floor(shape.xs[middle]), shape.level[middle], (int) Math.floor(shape.zs[middle]), drop(), to - from,
                    2 * widest, 100 * sheet.covered(), shape.theme[middle].name().toLowerCase(Locale.ROOT),
                    shape.river ? "river" : "brook");
        }

        int x() {
            return (int) Math.floor(shape.xs[(from + to) / 2]);
        }

        int z() {
            return (int) Math.floor(shape.zs[(from + to) / 2]);
        }

        /** A place below the slide that looks up at it, as coordinates and the two angles of the view. */
        String view(double away) {
            double dx = shape.xs[to] - shape.xs[from];
            double dz = shape.zs[to] - shape.zs[from];
            double length = Math.max(1, Math.hypot(dx, dz));
            double x = shape.xs[to] + dx / length * away;
            double z = shape.zs[to] + dz / length * away;
            double y = below + 6 + 0.45 * away;
            double ox = x() - x;
            double oz = z() - z;
            return String.format(Locale.ROOT, "%.1f %.1f %.1f %.1f %.1f", x, y, z, Math.toDegrees(Math.atan2(-ox, oz)),
                    Math.toDegrees(Math.atan2(y + 1.6 - (above + below) / 2.0, Math.hypot(ox, oz))));
        }

        static boolean same(Slide a, Slide b) {
            if (a == null || b == null) return a == b;
            return a.from == b.from && a.to == b.to && a.above == b.above && a.below == b.below && Arrays.equals(a.rock, b.rock)
                    && a.seed == b.seed && Arrays.equals(a.site().sheet.rock, b.site().sheet.rock)
                    && Arrays.equals(a.site().sheet.flow, b.site().sheet.flow);
        }
    }

    /** The path a slide lies on, above ground or in a cave. */
    interface Track {
        double x(int i);

        double z(int i);

        /** How far the water reaches to either side of its middle at a path point. */
        double half(int i);

        /** The path point whose water a column belongs to, or -1 where it lies outside all of it. */
        int point(int x, int z);

        /** How far inside the edge of the water at that point the column lies. */
        double edge(int x, int z);
    }

    private record Course(WatercourseShape shape) implements Track {
        @Override
        public double x(int i) {
            return shape.xs[i];
        }

        @Override
        public double z(int i) {
            return shape.zs[i];
        }

        @Override
        public double half(int i) {
            return shape.half[i];
        }

        @Override
        public int point(int x, int z) {
            WatercourseShape.Probe probe = shape.nearest(x, z);
            return probe == null || probe.source() || probe.inside() > 0 ? -1 : probe.index();
        }

        @Override
        public double edge(int x, int z) {
            return -shape.nearest(x, z).inside();
        }
    }

    /** The sheet of a slide where it lies in the world. */
    private static final class Site {
        private static final int ROCK = 2;

        final Sheet sheet;
        private final Slide slide;
        private final int x0;
        private final int z0;

        Site(Slide slide, Track track) {
            this.slide = slide;
            int first = slide.from - Slide.STILL;
            int last = slide.to + Slide.STILL;
            double minX = Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
            for (int i = first; i < last; i++) {
                double reach = track.half(i) + Math.abs(slide.middle(i)) + 6;
                minX = Math.min(minX, track.x(i) - reach);
                minZ = Math.min(minZ, track.z(i) - reach);
                maxX = Math.max(maxX, track.x(i) + reach);
                maxZ = Math.max(maxZ, track.z(i) + reach);
            }
            x0 = (int) Math.floor(minX);
            z0 = (int) Math.floor(minZ);
            int width = (int) Math.ceil(maxX) - x0 + 1;
            int length = (int) Math.ceil(maxZ) - z0 + 1;
            byte[] kind = new byte[width * length];
            double[] base = new double[kind.length];
            double[] along = new double[kind.length];
            double[] edge = new double[kind.length];
            double[] side = new double[kind.length];
            int run = slide.to - slide.from;
            for (int c = 0; c < kind.length; c++) {
                int x = x0 + c / length;
                int z = z0 + c % length;
                int i = track.point(x, z);
                if (i < first || i >= last) continue;
                kind[c] = i < slide.from ? Sheet.UPPER : i < slide.to ? Sheet.SLOPE : Sheet.LOWER;
                double dx = track.x(i + 2) - track.x(i - 2);
                double dz = track.z(i + 2) - track.z(i - 2);
                double long2 = Math.max(1.0E-3, Math.hypot(dx, dz));
                double ox = x + 0.5 - track.x(i);
                double oz = z + 0.5 - track.z(i);
                double across = (oz * dx - ox * dz) / long2;
                along[c] = i - slide.from + Math.clamp((ox * dx + oz * dz) / long2, -0.5, 0.5);
                edge[c] = track.edge(x, z);
                double off = across - slide.middle(i);
                side[c] = off / Math.max(1, track.half(i));
                // Where the slide widens the rock falls off to the sides, so the water spreads out, and the other way round.
                double spread = (track.half(i + 2) - track.half(i - 2)) / 4;
                // Where it swings aside, the rock falls off to that side.
                double aside = (slide.middle(i + 2) - slide.middle(i - 2)) / 4;
                double at = Math.clamp(along[c] + Math.clamp(off * off * spread / (2 * Math.max(1, track.half(i))) + off * aside, -5, 5), 0, run);
                int k = Math.min(run - 1, (int) at);
                base[c] = slide.rock[k] + (slide.rock[k + 1] - slide.rock[k]) * (at - k);
            }
            Sheet best = null;
            for (int draw = 0; draw < Slide.DRAWN; draw++) {
                Sheet next = new Sheet(width, length, kind.clone(), base, along, edge, side, run, slide.above, slide.below, x0, z0,
                        WatercoursePlanner.mix(slide.seed, draw, 1), draw == Slide.DRAWN - 1);
                if (best == null || next.covered() > best.covered()) best = next;
                if (best.covered() >= Slide.COVERED) break;
            }
            sheet = best;
        }

        private byte kind(int x, int z) {
            int cx = x - x0;
            int cz = z - z0;
            return cx < 0 || cz < 0 || cx >= sheet.width || cz >= sheet.length ? Sheet.BANK : sheet.kind[cx * sheet.length + cz];
        }

        /** How high rock or still water stands in a column. */
        private int height(int x, int z) {
            return switch (kind(x, z)) {
                case Sheet.UPPER -> slide.above;
                case Sheet.LOWER -> slide.below;
                case Sheet.SLOPE -> sheet.rock[(x - x0) * sheet.length + z - z0];
                default -> Integer.MIN_VALUE;
            };
        }

        Column column(int x, int z, int depth, WatercourseTheme theme, long course) {
            byte kind = kind(x, z);
            if (kind == Sheet.BANK) return null;
            boolean bank = false;
            boolean slope = kind == Sheet.SLOPE;
            int high = Integer.MIN_VALUE;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    slope |= kind(x + dx, z + dz) == Sheet.SLOPE;
                    if (dx != 0 && dz != 0) continue;
                    bank |= kind(x + dx, z + dz) == Sheet.BANK;
                    high = Math.max(high, height(x + dx, z + dz));
                }
            }
            if (!slope) return null;
            int c = (x - x0) * sheet.length + z - z0;
            int level = height(x, z);
            int bed = kind == Sheet.SLOPE ? level : kind == Sheet.UPPER && sheet.rock[c] == slide.above - 1 && sheet.settled[c]
                    ? level - 1 : level - Math.max(1, depth);
            Column column = new Column(Kind.WATER, level, bed, 0, 0, level, level, MARK, Integer.MIN_VALUE, 0, 0, theme, true, course);
            if (kind == Sheet.UPPER) return column;
            int top = Math.max(high, level + 1);
            for (int y = level + 1; y <= slide.above + 1; y++) if (sheet.flow(c, y) > 0) top = Math.max(top, y);
            int from = kind == Sheet.SLOPE ? level - ROCK : level + 1;
            byte[] cells = new byte[top - from + 1];
            for (int y = from; y <= top; y++) cells[y - from] = y <= level ? -1 : (byte) sheet.flow(c, y);
            int hold = bank ? sheet.need[c] : high;
            return column.with(new FallRelief.Face(from, cells, level, hold > level ? hold : FallRelief.DRY, !sheet.wet(c)));
        }
    }

    /**
     * The rock of a slide and the water that runs over it. The water is worked out with the game's own rules, so it is at
     * rest from the start.
     */
    static final class Sheet {
        static final byte BANK = 0;
        /** Still water above the slide, the slide itself, and still water at its foot. */
        static final byte UPPER = 1;
        static final byte SLOPE = 2;
        static final byte LOWER = 3;
        /** Falling water; flowing water has its strength, from 1 to 7. */
        private static final byte FALLING = 8;
        /** How far the game looks for a way down for flowing water. */
        private static final int LOOK = 4;
        /** The most a rock stands over the slope around it. */
        private static final int TALLEST = 3;
        /** The most of the way from the edge to the middle of a slide that may be bare rock. */
        private static final double SHOULDERS = 0.45;
        /** How far behind a rock the slope lies lower, for each block it is wide, and how much. */
        private static final double TRAIL = 4;
        private static final double DIP = 1.6;
        /** How often water is let into a dry place in the slope at the least, and columns of a slope for each time more. */
        private static final int MENDS = 48;
        private static final int MENDED = 5;

        final int width;
        final int length;
        final byte[] kind;
        /** The highest block of rock of each column of the slide. */
        final int[] rock;
        /** The columns of rocks the water runs around, and of the bare shoulders at the edges. */
        final boolean[] bare;
        /** Columns whose rock holds the water above the slide, and columns that belong to that water after all. */
        private final boolean[] lip;
        final boolean[] settled;
        private final int below;
        private final int tall;
        private final byte[] flow;
        /** The height up to which the ground beside each column has to hold water. */
        final int[] need;
        private final IntArrayList wet = new IntArrayList();

        /**
         * @param base   how high the slope would lie at each column if it were even
         * @param along  how far each column lies down the slide, in blocks
         * @param edge   how far it lies from the edge of the slide
         * @param side   where it lies between the two edges, from -1 to 1
         * @param run    how long the slide is
         * @param plain  whether to leave out rocks in the water and keep the slope nearly even
         */
        Sheet(int width, int length, byte[] kind, double[] base, double[] along, double[] edge, double[] side, double run, int above, int below,
              int x0, int z0, long seed, boolean plain) {
            this.width = width;
            this.length = length;
            this.kind = kind;
            this.below = below;
            tall = above - below + TALLEST + 2;
            int size = width * length;
            rock = new int[size];
            bare = new boolean[size];
            lip = new boolean[size];
            settled = new boolean[size];
            need = new int[size];
            flow = new byte[size * tall];
            draw(base, along, edge, side, run, above, x0, z0, seed, plain);
            drain();
            settle(above);
            run(above);
            mend(along, above);
            // Flowing water only takes the shortest way down, so beside the still water some of the lip can stay dry.
            while (close(above)) run(above);
        }

        /** Raises dry columns beside the still water above the slide to hold it, and tells whether there were any. */
        private boolean close(int above) {
            boolean closed = false;
            for (int c = 0; c < kind.length; c++) {
                if (!dry(c, above)) continue;
                rock[c] = above;
                bare[c] = true;
                closed = true;
            }
            return closed;
        }

        /**
         * Lets water into dry places of the slope by lowering a way for it, one after the other from the top. What
         * doesn't bring more of the slope under water is taken back.
         */
        private void mend(double[] along, int above) {
            boolean[] tried = new boolean[kind.length];
            double best = covered();
            int slope = 0;
            for (byte of : kind) if (of == SLOPE) slope++;
            int most = MENDS + slope / MENDED;
            for (int go = 0; go < most; go++) {
                int first = -1;
                int to = 0;
                for (int c = 0; c < kind.length; c++) {
                    if (kind[c] != SLOPE || bare[c] || lip[c] || tried[c] || wet(c) || first >= 0 && along[c] >= along[first]) continue;
                    for (int d = 0; d < 4; d++) {
                        int n = next(c, d);
                        // Only from the side or from above, where the water stands on rock no lower than this.
                        if (n < 0 || kind[n] != SLOPE || along[n] > along[c] + 0.8 || !wet(n) || rock[n] > rock[c] || rock[n] <= below) continue;
                        first = c;
                        to = rock[n] - 1;
                    }
                }
                if (first < 0) return;
                tried[first] = true;
                int[] before = rock.clone();
                // The way down from there has to lie as low.
                for (int at = first; at >= 0 && rock[at] > to; ) {
                    rock[at] = to;
                    int next = -1;
                    for (int d = 0; d < 4; d++) {
                        int n = next(at, d);
                        if (n < 0 || kind[n] != SLOPE || bare[n] || lip[n] || along[n] <= along[at]) continue;
                        if (next < 0 || rock[n] < rock[next]) next = n;
                    }
                    at = next;
                }
                drain();
                run(above);
                double now = covered();
                if (now > best) {
                    best = now;
                    continue;
                }
                System.arraycopy(before, 0, rock, 0, rock.length);
                run(above);
            }
        }

        private void draw(double[] base, double[] along, double[] edge, double[] side, double run, int above, int x0, int z0, long seed,
                          boolean plain) {
            var random = new SplittableRandom(seed);
            double rough = plain ? 0.3 : 0.35 + 0.8 * random.nextDouble();
            double broad = 4.5 + 6 * random.nextDouble();
            // How much bare rock shows at the edges, how much more of it on one side, and over how many blocks that changes.
            double shoulder = 0.5 + 2 * random.nextDouble();
            double lopsided = 1.4 * random.nextDouble() - 0.7;
            double ragged = 4 + 6 * random.nextDouble();
            IntArrayList slope = new IntArrayList();
            for (int c = 0; c < kind.length; c++) if (kind[c] == SLOPE) slope.add(c);
            double[] height = new double[kind.length];
            // How far the water reaches to the sides at each block down the slide.
            double[] reach = new double[(int) run + 2];
            for (int i = 0; i < slope.size(); i++) {
                int c = slope.getInt(i);
                int at = Math.clamp((int) along[c], 0, reach.length - 1);
                reach[at] = Math.max(reach[at], edge[c]);
            }
            for (int i = 0; i < slope.size(); i++) {
                int c = slope.getInt(i);
                int x = x0 + c / length;
                int z = z0 + c % length;
                double loose = Math.clamp(Math.min(along[c], run - along[c]) / 4, 0.0, 1.0);
                double lie = rough * WatercourseBanks.noise(seed + 1, x / broad, z / broad)
                        + 0.35 * WatercourseBanks.noise(seed + 2, x / 2.9, z / 2.9);
                double dry = shoulder * (1 + lopsided * Math.clamp(2 * side[c], -1.0, 1.0)) * (1 + 1.4 * WatercourseBanks.noise(seed + 3, x / ragged, z / ragged));
                dry = Math.min(dry, SHOULDERS * reach[Math.clamp((int) along[c], 0, reach.length - 1)]);
                double up = Math.clamp((dry - edge[c]) * 0.7 + 0.5, 0.0, 1.8);
                height[c] = base[c] + loose * lie;
                if (up > 0.5) {
                    height[c] += loose * up;
                    bare[c] = true;
                }
            }
            // Some slides are all but bare of rocks, others full of small ones, and a few part around one or two great ones.
            double bulk = 1.3 + 1.9 * random.nextDouble();
            double drawn = 0.8 + 1.4 * random.nextDouble();
            int rocks = plain ? 0 : (int) (slope.size() / (22 * bulk * bulk * Math.exp(1.7 * random.nextDouble())) + random.nextDouble());
            for (int k = 0; k < rocks && !slope.isEmpty(); k++) {
                int at = slope.getInt(random.nextInt(slope.size()));
                double radius = Math.max(1.3, bulk * (0.7 + 0.6 * random.nextDouble()));
                double up = 0.6 + 0.6 * radius * (0.4 + random.nextDouble());
                double stretch = drawn * (0.85 + 0.3 * random.nextDouble());
                if (along[at] < 5 + radius || run - along[at] < 4 + radius) continue;
                double[] lie = height.clone();
                boolean[] open = bare.clone();
                int ax = at / length;
                int az = at % length;
                for (int i = 0; i < slope.size(); i++) {
                    int c = slope.getInt(i);
                    double down = (along[c] - along[at]) / stretch;
                    double away = Math.hypot(c / length - ax, c % length - az);
                    double aside = Math.sqrt(Math.max(0, away * away - (along[c] - along[at]) * (along[c] - along[at])));
                    // The slope lies lower behind a rock, so the water that parts around it runs together again.
                    if (down > 0 && down < TRAIL * radius && aside < radius + 1) {
                        height[c] -= DIP * Math.min(1, down / radius) * (1 - down / (TRAIL * radius)) * (1 - 0.6 * aside / (radius + 1));
                    }
                    double off = Math.hypot(down, aside) / radius
                            * (1 + 0.25 * WatercourseBanks.noise(seed + 5 + k, (x0 + c / length) / 2.3, (z0 + c % length) / 2.3));
                    if (off >= 1) continue;
                    height[c] = Math.max(height[c], base[at] + 0.4 * (base[c] - base[at]) + 0.6 + up * Math.sqrt(1 - off * off));
                    bare[c] = true;
                }
                if (passes()) continue;
                System.arraycopy(lie, 0, height, 0, height.length);
                System.arraycopy(open, 0, bare, 0, bare.length);
            }
            for (int c = 0; c < kind.length; c++) {
                rock[c] = switch (kind[c]) {
                    case SLOPE -> Math.clamp((int) Math.floor(height[c] + 0.5), below, Math.min(above + 1, (int) (base[c] + TALLEST)));
                    case UPPER -> above - 1;
                    default -> below - 1;
                };
                if (kind[c] != SLOPE) continue;
                if (!bare[c]) rock[c] = Math.min(rock[c], above - 1);
                for (int d = 0; d < 4; d++) {
                    int n = next(c, d);
                    lip[c] |= n >= 0 && kind[n] == UPPER;
                }
                if (lip[c]) rock[c] = Math.max(rock[c], above - 1);
            }
        }

        /** Whether there is a way down the slide between the rocks. */
        private boolean passes() {
            boolean[] seen = new boolean[kind.length];
            IntArrayList way = new IntArrayList();
            for (int c = 0; c < kind.length; c++) if (kind[c] == UPPER) way.add(c);
            for (int i = 0; i < way.size(); i++) {
                for (int d = 0; d < 4; d++) {
                    int n = next(way.getInt(i), d);
                    if (n < 0 || seen[n] || bare[n]) continue;
                    if (kind[n] == LOWER) return true;
                    if (kind[n] != SLOPE) continue;
                    seen[n] = true;
                    way.add(n);
                }
            }
            return false;
        }

        /** Whether a column beside the still water above the slide neither takes it in nor holds it. */
        private boolean dry(int c, int above) {
            if (kind[c] != SLOPE || rock[c] >= above || flow(c, above) > 0) return false;
            for (int d = 0; d < 4; d++) {
                int n = next(c, d);
                if (n >= 0 && kind[n] == UPPER) return true;
            }
            return false;
        }

        /** Whether the water comes down to the foot of the slide. */
        boolean arrives() {
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != LOWER) continue;
                for (int d = 0; d < 4; d++) {
                    int n = next(c, d);
                    if (n >= 0 && kind[n] == SLOPE && wet(n)) return true;
                }
            }
            return false;
        }

        /** Fills hollows in the slope that water would run into and not come out of. */
        private void drain() {
            boolean[] seen = new boolean[kind.length];
            var queue = new java.util.PriorityQueue<long[]>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != LOWER) continue;
                seen[c] = true;
                queue.add(new long[]{rock[c], c});
            }
            while (!queue.isEmpty()) {
                int c = (int) queue.poll()[1];
                for (int d = 0; d < 4; d++) {
                    int n = next(c, d);
                    if (n < 0 || seen[n] || kind[n] != SLOPE) continue;
                    seen[n] = true;
                    rock[n] = Math.max(rock[n], rock[c]);
                    queue.add(new long[]{rock[n], n});
                }
            }
        }

        private int next(int c, int d) {
            int x = c / length + DX[d];
            int z = c % length + DZ[d];
            return x < 0 || z < 0 || x >= width || z >= length ? -1 : x * length + z;
        }

        /** Water beside two still blocks would become still itself, so such columns belong to the upper water. */
        private void settle(int above) {
            boolean moved = true;
            while (moved) {
                moved = false;
                for (int c = 0; c < kind.length; c++) {
                    if (kind[c] != SLOPE || rock[c] != above - 1) continue;
                    int still = 0;
                    for (int d = 0; d < 4; d++) {
                        int n = next(c, d);
                        if (n >= 0 && kind[n] == UPPER) still++;
                    }
                    if (still < 2) continue;
                    kind[c] = UPPER;
                    settled[c] = true;
                    moved = true;
                }
            }
        }

        private void run(int above) {
            Arrays.fill(flow, (byte) 0);
            wet.clear();
            Arrays.fill(need, Integer.MIN_VALUE);
            for (int c = 0; c < kind.length; c++) if (kind[c] == UPPER) wet.add(c * tall + above - below);
            boolean moving = true;
            while (moving) {
                moving = false;
                for (int i = 0; i < wet.size(); i++) {
                    int at = wet.getInt(i);
                    if (!source(at)) {
                        byte now = strength(at);
                        if (now > flow[at]) {
                            flow[at] = now;
                            moving = true;
                        }
                    }
                    moving |= spread(at);
                }
            }
        }

        private boolean source(int at) {
            int c = at / tall;
            int y = at % tall;
            return kind[c] == UPPER && y + below == rock[c] + 1 || kind[c] == LOWER && y == 0;
        }

        private boolean solid(int c, int j) {
            return kind[c] == BANK || below + j <= rock[c];
        }

        private byte strength(int at) {
            int c = at / tall;
            int j = at % tall;
            if (j + 1 < tall && flow[at + 1] > 0) return FALLING;
            int most = 0;
            for (int d = 0; d < 4; d++) {
                int n = next(c, d);
                if (n < 0 || solid(n, j)) continue;
                most = Math.max(most, source(n * tall + j) ? FALLING : flow[n * tall + j]);
            }
            return (byte) Math.max(0, most - 1);
        }

        private boolean spread(int at) {
            int c = at / tall;
            int j = at % tall;
            if (j == 0) return false;
            boolean source = source(at);
            boolean moved = false;
            if (!solid(c, j - 1) && !source(at - 1) && flow[at - 1] == 0) {
                flow[at - 1] = FALLING;
                wet.add(at - 1);
                moved = true;
            }
            if (!source && hole(c, j)) return moved;
            int strength = source || flow[at] == FALLING ? 7 : flow[at] - 1;
            if (strength <= 0) return moved;
            int nearest = Integer.MAX_VALUE;
            int[] slopes = new int[4];
            for (int d = 0; d < 4; d++) {
                slopes[d] = -1;
                int n = pass(c, j, d);
                if (n < 0) continue;
                slopes[d] = hole(n, j) ? 0 : slope(n, j, 1, d ^ 1);
                nearest = Math.min(nearest, slopes[d]);
            }
            for (int d = 0; d < 4; d++) {
                if (slopes[d] < 0 || slopes[d] != nearest) continue;
                int side = next(c, d) * tall + j;
                if (flow[side] > 0 || source(side)) continue;
                flow[side] = (byte) Math.max(1, strength(side));
                wet.add(side);
                moved = true;
            }
            return moved;
        }

        /** Whether water here can go down, into air or other water. */
        private boolean hole(int c, int j) {
            return j == 0 || !solid(c, j - 1);
        }

        /** The column on one side if water can run into it at a height, or -1. Notes the ground that has to stop it. */
        private int pass(int c, int j, int d) {
            int n = next(c, d);
            if (n < 0) return -1;
            if (kind[n] == BANK) need[c] = Math.max(need[c], below + j);
            return solid(n, j) || source(n * tall + j) ? -1 : n;
        }

        private int slope(int c, int j, int depth, int back) {
            int nearest = 1000;
            for (int d = 0; d < 4; d++) {
                if (d == back) continue;
                int n = pass(c, j, d);
                if (n < 0) continue;
                if (hole(n, j)) return depth;
                if (depth < LOOK) nearest = Math.min(nearest, slope(n, j, depth + 1, d ^ 1));
            }
            return nearest;
        }

        /** The water at a height of a column: its strength, 8 where it falls, or 0. */
        int flow(int c, int y) {
            int j = y - below;
            return j < 0 || j >= tall ? 0 : flow[c * tall + j];
        }

        boolean wet(int c) {
            for (int j = 0; j < tall; j++) if (flow[c * tall + j] > 0) return true;
            return false;
        }

        /** The share of the slope that is to be under water and is. */
        double covered() {
            int all = 0;
            int under = 0;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != SLOPE || bare[c]) continue;
                all++;
                if (wet(c)) under++;
            }
            return all == 0 || !arrives() ? 0 : (double) under / all;
        }
    }
}
