package wherewaterfalls;

import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.OutletType;
import wherewaterfalls.Watercourse.SourceType;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;

/**
 * The block-scale shape of a planned course: a smoothed path sampled every block, the water level along it, its width
 * and depth, and the steps where the level drops. It is computed from the plan and the terrain noise alone, so every
 * chunk the course crosses derives the same shape and carves a matching share of it.
 *
 * <p>Each step drops along a straight line on one block axis, and a horseshoe also bites back into the ground above
 * it in a half circle. Every step has a {@link Style}: how wide its lip is, how its plunge pool is shaped, whether a
 * recess opens behind the falling water, and whether its banks rise as sheer walls.
 */
final class WatercourseShape {
    /** How far beyond the water's edge the banks are shaped. */
    static final int BANK = 14;
    /** How much further out a deep cut may still come up to the ground around it. Planning keeps to {@link #BANK}. */
    static final int BEYOND = 8;
    /** The same for a fall on a river that is already there, which keeps closer to its water. */
    private static final int NEAR_BANK = 10;
    /** Drops within this many blocks of each other join into one step. */
    private static final int MERGE_GAP = 3;
    /** The longest stretch of the path whose drops join into one step. */
    private static final int MERGE_SPAN = 4;
    /** The course reaches its outlet's level this many blocks before the outlet. */
    private static final int OUTLET_RUN = 3;
    /** Path points at each end that may lie over water the terrain already has. */
    static final int END_WINDOW = 12;
    private static final long WIDTH_SALT = 0x5769647468536861L;
    private static final long STYLE_SALT = 0x5374796C65536861L;
    /** Small drops at most this far apart can form terraces. */
    private static final int TERRACE_GAP = 8;
    /** How far a slot's sheer walls run up and down the course from its fall. */
    private static final int SLOT_RUN = 8;
    /** The longest gorge a fall may cut below it while gathering the drops downstream into one. */
    private static final int GORGE_SPAN = 48;
    private static final long GORGE_SALT = 0x476F72676553616CL;
    /** How much deeper a river's gorges may cut than a brook's. */
    private static final int RIVER_GORGE = 14;
    /** How much a river's half width grows from source to mouth. */
    private static final float RIVER_GROWTH = 3.0F;
    /** Path points at the end of a course that drains underground which widen into the pool around the shaft. */
    private static final int SINK_POOL = 8;
    /** Half the width of that pool, and the radius of the shaft in its middle. */
    private static final float SINK_POOL_HALF = 3.5F;
    private static final float SINK_RADIUS = 1.5F;
    /** Path points between the biome samples that choose each stretch's theme. */
    private static final int THEME_SPACING = 8;
    /** Samples either side of each one that vote on its theme, so a stretch doesn't flicker between two. */
    private static final int THEME_VOTE = 2;
    /** Path points before the sea that take the coastal theme. */
    private static final int COAST_RUN = 40;
    /** Path points before a sinkhole that take the cavern theme. */
    private static final int CAVERN_RUN = 32;
    /** Size of the squares the path points are filed in, so a column only looks at the points near it. */
    private static final int BUCKET = 16;

    /** The shape a drop takes. */
    enum Style {
        /** A narrow step the width of the stream. */
        CASCADE,
        /** A wide straight sheet over a wide pool. */
        CURTAIN,
        /** A pool that bites back into the ground above in a half circle, so the falls wrap around it. */
        HORSESHOE,
        /** One tall drop split into tiers, each wider than the one above. */
        FAN,
        /** A thin wide sheet that falls clear of the rock, with a recess behind it. */
        VEIL,
        /** A narrow fall between sheer walls. */
        SLOT,
        /** One of a run of small drops between wide, shallow pools. */
        TERRACE,
        /** A river's whole width falling into a chasm across its way; see {@link SavannaFalls}. */
        CHASM,
        /** A squeezed brook dropping out of a notch into a wide, round bowl; see {@link PunchbowlFalls}. */
        BOWL
    }

    final Watercourse course;
    final int count;
    final float[] xs;
    final float[] zs;
    final int[] level;
    final float[] half;
    final int[] depth;
    final List<Step> steps;
    /** Those of them that {@link SavannaFalls} gave a form. */
    final List<Step> savanna;
    /** The one of them that drops into a bowl, or null; see {@link PunchbowlFalls}. */
    final Step bowled;
    /** Path points whose banks rise as sheer walls. */
    final boolean[] slot;
    /** How sheer the banks of each path point stand: walls that ease into slopes at either end of a slot. */
    private final float[] sheer;
    /**
     * How much further than {@link #half} the water reaches on the right and left of each path point, or null where
     * it keeps to that width on both sides.
     */
    private final float[][] shore;
    private final long seed;
    /** More than any shore reaches beyond the usual width. */
    private final int widestShore;
    /** The theme of each path point. */
    final WatercourseTheme[] theme;
    /** Where each fall's water lands, for its spray and sound. */
    List<WaterfallEffects.Impact> impacts;
    int minX;
    int maxX;
    int minZ;
    int maxZ;
    /** How far beyond the water's edge this course's banks are shaped. */
    final int bank;
    private final int window;
    /** Whether this is a river, planned on the region grid: wider, deeper, with taller falls. */
    final boolean river;
    /** The path points within reach of each square of {@link #BUCKET} blocks. */
    private it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<int[]> buckets;
    /** The surface of the water the course flows into, which can lie below the course's last planned level. */
    private final int outletSurface;
    /** The shaft a course that drains underground falls down, or null. */
    final Sink sink;
    /** The land a fall on a river that is already there was read from, or null for a planned course. */
    private final RiverReader.Land land;
    /** For such a fall, the path points where the river stays as it is. */
    private final boolean[] kept;
    /** The relief of each fall, by the first path point below it; see {@link WatercourseRelief}. */
    final java.util.Map<Integer, java.util.Optional<FallRelief>> reliefs = new java.util.concurrent.ConcurrentHashMap<>();
    /** Whether this course was built on request, so nothing planned around it matters to it. */
    volatile boolean alone;
    /** For such a fall, the river's level at each path point before it. */
    private final int[] oldLevel;
    /** The body of water the course starts from, or null where it leaves water that was already there. */
    final SourceWater source;
    /** The hot spring beside this course, if any; null until {@link HotSprings#of} is asked for it. */
    volatile java.util.Optional<HotSprings> hot;
    /** Whether its water froze; null until {@link FrozenRivers} is asked for it. */
    volatile Boolean frozen;
    /** The great horseshoe fall whose basin this course runs out of, or null. */
    HorseshoeLakes.Lake great;
    /** The river between cliffs this course is, or null. */
    CliffRivers.Cut cliff;
    /** What this course is of a pair of twin falls, or null. */
    TwinFalls.Arm twin;
    /** The slope of rock this course slides down somewhere on its way, or null. */
    SlideFalls.Slide slide;
    /** The arcs of rock beside its water, once {@link RockArcs} has planned them. */
    volatile RockArcs.Group rockArcs;
    /** The lakes, ponds and marshes along it, once {@link RiverPonds} has planned them. */
    RiverPonds.Kept ponds = new RiverPonds.Kept();
    /** The fallen trees across and beside its water, once {@link FallenTrees} has planned them. */
    volatile FallenTrees.Group wood;
    /** What can be found at its falls, once {@link FallTreasures} has planned it. */
    volatile FallTreasures.Group treasures;
    /** The tiered falls whose basin this course runs out of, or null. */
    TieredFalls.Falls tiered;
    /** The spiral this course runs out of or into, or null. */
    SpiralFalls.Spiral spiral;
    /** The colossal fall whose basin this course runs out of, or null. */
    ColossalFalls.Fall colossal;
    /** The great lake that is all there is to this course, or null. */
    GreatSources.Lake sea;
    /** The full circle fall this course is, or null. */
    CircleFalls.Circle circle;
    /** The great hole a long river falls into, or null, and the lakes such a river runs through. */
    LongRivers.Swallow swallow;
    List<LongRivers.Lake> lakes = List.of();
    /** The keyhole falls whose pool this course runs out of, or null. */
    KeyholeFalls.Fall keyhole;
    /** The stretches in cherry groves this brook was laid anew with, or null; see {@link #laid}. */
    CherryFalls.Brook cherry;
    /** How much less far its banks reach beside pools wider than any it had, so they end where they did; or null. */
    private float[] tight;

    /**
     * A shaft in the middle of a course's last pool, down which its water falls into a cave.
     *
     * @param floor the surface of the pool the water lands in, on the cave floor or the cave's own water
     */
    record Sink(float x, float z, float radius, int floor, SpiralFalls.Throat throat) {
        Sink(float x, float z, float radius, int floor) {
            this(x, z, radius, floor, null);
        }

        /** Whether the water from above comes down in a column, and not only beside it. */
        boolean pours(int x, int z) {
            return throat == null ? contains(x, z) : throat.pours(x, z);
        }

        boolean contains(int x, int z) {
            if (throat != null) return throat.open(this.x, this.z, radius, x, z);
            double dx = x + 0.5 - this.x;
            double dz = z + 0.5 - this.z;
            return dx * dx + dz * dz <= radius * radius;
        }
    }

    /**
     * A drop in the water level.
     *
     * @param index  the first path point on the lower side
     * @param alongX whether the course runs along the x axis here, so the lip is a line of constant x
     * @param sign   the direction the water runs along that axis
     * @param line   the first coordinate on the lower side
     * @param center the course's position across the lip, on the other axis
     * @param above  the water level above the step
     * @param below  the water level below the step
     * @param lip    half the width of the falling water
     * @param radius for a horseshoe, how far its pool bites back into the ground above
     * @param recess how deep a recess opens behind the falling water, or 0 for none
     * @param plunge how deep the plunge pool is
     * @param bow    how far the middle of a straight lip swings out over the pool below, in blocks
     * @param form   what makes it a savanna fall, or null
     * @param bowl   the bowl it drops into, or null
     */
    record Step(int index, boolean alongX, int sign, int line, float center, int above, int below, Style style,
                float lip, int radius, int recess, int plunge, float bow, SavannaFalls.Form form, PunchbowlFalls.Bowl bowl) {
        Step(int index, boolean alongX, int sign, int line, float center, int above, int below, Style style,
             float lip, int radius, int recess, int plunge, float bow, SavannaFalls.Form form) {
            this(index, alongX, sign, line, center, above, below, style, lip, radius, recess, plunge, bow, form, null);
        }

        Step(int index, boolean alongX, int sign, int line, float center, int above, int below, Style style,
             float lip, int radius, int recess, int plunge, float bow) {
            this(index, alongX, sign, line, center, above, below, style, lip, radius, recess, plunge, bow, null);
        }

        Step(int index, boolean alongX, int sign, int line, float center, int above, int below, Style style,
             float lip, int radius, int recess, int plunge) {
            this(index, alongX, sign, line, center, above, below, style, lip, radius, recess, plunge, 0);
        }

        /** The widest lip a curtain may have, and the largest horseshoe, on a brook and on a river. */
        static float curtainCap(boolean river) {
            return river ? 12.0F : 8.0F;
        }

        /** How far a column lies past the lip, downstream; negative above it. */
        double along(int x, int z) {
            int t = alongX ? x : z;
            int edge = sign > 0 ? line : line + 1;
            return sign * (t + 0.5 - edge);
        }

        /** How far a column lies across the course from the middle of the lip. */
        double across(int x, int z) {
            return (alongX ? z : x) + 0.5 - center;
        }

        /** Whether a column takes the water level below the step. */
        boolean lower(int x, int z) {
            if (style == Style.CHASM) return form.past(x, z) > 0;
            if (style == Style.BOWL) return bowl.lower(x, z);
            double u = along(x, z);
            if (style != Style.HORSESHOE) return u > WatercourseRims.bow(this, across(x, z));
            if (u > 0) return true;
            double v = across(x, z);
            return u * u + v * v <= radius * radius;
        }

        /** How far a column lies past the edge the water falls from, straight or round; negative above it. */
        double past(int x, int z) {
            if (style == Style.CHASM) return form.past(x, z);
            if (style == Style.BOWL) return bowl.past(x, z);
            double u = along(x, z);
            if (style != Style.HORSESHOE) return u - WatercourseRims.bow(this, across(x, z));
            return Math.max(u, radius - Math.hypot(u, across(x, z)));
        }

        /** Whether a column above the step may be hollowed out behind its falling water; see {@link WatercourseHollows}. */
        boolean recessed(int x, int z) {
            if (recess <= 0 || lower(x, z)) return false;
            if (style == Style.BOWL) return bowl.open(x, z) > 0;
            double u = along(x, z);
            double v = across(x, z);
            double reach = recess + WatercourseHollows.DEEPER;
            if (style == Style.HORSESHOE) return Math.hypot(u, v) <= radius + reach;
            return u - WatercourseRims.bow(this, v) >= -reach && Math.abs(v) < lip - 1;
        }

        int drop() {
            return above - below;
        }

        Step with(Style style, float lip, int radius, int recess) {
            return new Step(index, alongX, sign, line, center, above, below, style, lip, radius, recess, plunge);
        }

        /** The same step as a savanna fall. */
        Step with(SavannaFalls.Form form, Style style, float lip) {
            return new Step(index, alongX, sign, line, center, above, below, style, lip, radius, recess, plunge, bow, form);
        }
    }

    /**
     * What the course makes of a column: its water level, how deep its water is, how sheer its banks stand, from 0
     * for slopes to 1 for walls, and the step whose recess hollows it out, if any.
     */
    record Spot(int level, int depth, float sheer, Step recess) {}

    /**
     * The path point nearest a column.
     *
     * @param inside how far the column lies beyond the water's edge, or into the water where negative
     * @param source whether that water is the course's {@link SourceWater}, not the stream itself
     */
    record Probe(int index, double inside, boolean source) {}

    private WatercourseShape(Watercourse course, float[] xs, float[] zs, int[] level, float[] half, int[] depth,
                             List<Step> steps, boolean[] slot, WatercourseTheme[] theme, int outletSurface, Sink sink,
                             float[][] shore, long seed, SourceWater source) {
        this(course, xs, zs, level, half, depth, steps, slot, theme, outletSurface, sink, shore, seed, null, null, null,
                source);
    }

    private WatercourseShape(Watercourse course, float[] xs, float[] zs, int[] level, float[] half, int[] depth,
                             List<Step> steps, boolean[] slot, WatercourseTheme[] theme, int outletSurface, Sink sink,
                             float[][] shore, long seed, RiverReader.Land land, boolean[] kept, int[] oldLevel,
                             SourceWater source) {
        this.source = source;
        this.shore = shore;
        this.seed = seed;
        this.land = land;
        this.kept = kept;
        this.oldLevel = oldLevel;
        this.course = course;
        this.theme = theme;
        this.sink = sink;
        this.slot = slot;
        this.sheer = sheer(slot);
        this.outletSurface = outletSurface;
        this.count = xs.length;
        this.xs = xs;
        this.zs = zs;
        this.level = level;
        this.half = half;
        this.depth = depth;
        this.steps = land == null ? WatercourseRims.bowed(steps, count, theme) : List.copyOf(steps);
        this.savanna = this.steps.stream().filter(step -> step.form() != null).toList();
        this.bowled = PunchbowlFalls.of(this.steps);
        this.impacts = impacts(this.steps);
        float widest = 0;
        float broadest = 0;
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            widest = Math.max(widest, half[i] + (shore == null ? 0 : Math.max(shore[0][i], shore[1][i]) + RAGGED_SHORE));
            if (shore != null) broadest = Math.max(broadest, Math.max(shore[0][i], shore[1][i]));
            minX = Math.min(minX, xs[i]);
            maxX = Math.max(maxX, xs[i]);
            minZ = Math.min(minZ, zs[i]);
            maxZ = Math.max(maxZ, zs[i]);
        }
        this.bank = land == null ? BANK : NEAR_BANK;
        int reach = (int) Math.ceil(widest) + bank + 1;
        this.window = reach + 2;
        if (land == null) reach += BEYOND;
        this.minX = Math.min((int) Math.floor(minX) - reach, source == null ? Integer.MAX_VALUE : source.minX);
        this.maxX = Math.max((int) Math.ceil(maxX) + reach, source == null ? Integer.MIN_VALUE : source.maxX);
        this.minZ = Math.min((int) Math.floor(minZ) - reach, source == null ? Integer.MAX_VALUE : source.minZ);
        this.maxZ = Math.max((int) Math.ceil(maxZ) + reach, source == null ? Integer.MIN_VALUE : source.maxZ);
        this.widestShore = shore == null ? 0 : (int) Math.ceil(Math.max(WIDEST_SHORE, broadest + RAGGED_SHORE));
        this.river = course.cell().region();
        this.buckets = buckets(xs, zs, count, reach);
        if (land != null || outletSurface == Integer.MIN_VALUE) return;
        for (int i = 0; i < count; i++) {
            if (level[i] != outletSurface) continue;
            int x = (int) Math.floor(xs[i]);
            int z = (int) Math.floor(zs[i]);
            low(x, z, x, z, Math.min(MOST_COVES, reach + COVES));
        }
    }

    /**
     * Files every path point under each square within {@code reach} of it. A column's nearest point within the banks
     * is always filed under the column's square, so looking only there finds the same point as looking everywhere.
     */
    private static it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<int[]> buckets(float[] xs, float[] zs, int count,
                                                                                    int reach) {
        var lists = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntArrayList>();
        for (int i = 0; i < count; i++) {
            int bx0 = Math.floorDiv((int) Math.floor(xs[i]) - reach, BUCKET);
            int bx1 = Math.floorDiv((int) Math.ceil(xs[i]) + reach, BUCKET);
            int bz0 = Math.floorDiv((int) Math.floor(zs[i]) - reach, BUCKET);
            int bz1 = Math.floorDiv((int) Math.ceil(zs[i]) + reach, BUCKET);
            for (int bx = bx0; bx <= bx1; bx++) {
                for (int bz = bz0; bz <= bz1; bz++) {
                    lists.computeIfAbsent(WatercourseTerrain.key(bx, bz),
                            key -> new it.unimi.dsi.fastutil.ints.IntArrayList()).add(i);
                }
            }
        }
        var buckets = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<int[]>(lists.size());
        lists.forEach((key, list) -> buckets.put((long) key, list.toIntArray()));
        return buckets;
    }

    /** Shapes a course, or returns null when too little of it is left once water at either end is trimmed. */
    static WatercourseShape build(Watercourse course, WatercourseTerrain terrain, int end, WatercourseShape joined) {
        return build(course, terrain, end, joined, null);
    }

    /**
     * What a course built on request asks for: a theme for its whole length instead of the land's, or null for the
     * land's, and a style its tall drops take where they have room for it, or null.
     *
     * @param big the shape of a kind of its own that the course is made for, such as tiered falls, or null
     * @param fork the part of a river that parts around an island, or null
     */
    record Sketch(WatercourseTheme theme, Style favoured, HorseshoeLakes.Lake great, CliffRivers.Cut cliff, Object big, RiverForks.Arm fork) {
        Sketch(WatercourseTheme theme, Style favoured, HorseshoeLakes.Lake great, CliffRivers.Cut cliff, Object big) {
            this(theme, favoured, great, cliff, big, null);
        }

        Sketch(WatercourseTheme theme, Style favoured, HorseshoeLakes.Lake great, CliffRivers.Cut cliff) {
            this(theme, favoured, great, cliff, null);
        }

        Sketch(WatercourseTheme theme, Style favoured, HorseshoeLakes.Lake great) {
            this(theme, favoured, great, null);
        }

        Sketch(WatercourseTheme theme, Style favoured) {
            this(theme, favoured, null);
        }

        /** Whether it asks for nothing but a river that is narrower beside an island. */
        boolean plain() {
            return fork != null && !fork.second() && great == null && big == null;
        }

        TwinFalls.Arm twin() {
            return big instanceof TwinFalls.Arm twin ? twin : null;
        }

        TieredFalls.Falls tiered() {
            return big instanceof TieredFalls.Falls tiered ? tiered : null;
        }

        SpiralFalls.Spiral spiral() {
            return big instanceof SpiralFalls.Spiral spiral ? spiral : null;
        }

        ColossalFalls.Fall colossal() {
            return big instanceof ColossalFalls.Fall colossal ? colossal : null;
        }

        CircleFalls.Circle circle() {
            return big instanceof CircleFalls.Circle circle ? circle : null;
        }

        LongRivers.Swallow swallow() {
            return big instanceof LongRivers.Swallow swallow ? swallow : null;
        }

        KeyholeFalls.Fall keyhole() {
            return big instanceof KeyholeFalls.Fall keyhole ? keyhole : null;
        }
    }





    /** How far beyond the banks low ground may go on that the water floods; see {@link WatercourseCoves}. */
    private static final int COVES = 24;
    /** The furthest from the course's path that chunks still ask for it. */
    private static final int MOST_COVES = BANK + 32;
    /** The land in which such ground may lie, which is none where the first corner lies past the second. */
    int lowX0 = Integer.MAX_VALUE;
    int lowZ0 = Integer.MAX_VALUE;
    int lowX1 = Integer.MIN_VALUE;
    int lowZ1 = Integer.MIN_VALUE;

    private void low(int x0, int z0, int x1, int z1, int margin) {
        lowX0 = Math.min(lowX0, x0 - margin);
        lowZ0 = Math.min(lowZ0, z0 - margin);
        lowX1 = Math.max(lowX1, x1 + margin);
        lowZ1 = Math.max(lowZ1, z1 + margin);
    }

    /** Adds the great fall this course runs out of, before anything else sees the shape. */
    private void add(HorseshoeLakes.Lake great) {
        this.great = great;
        impacts = great.impacts;
        minX = Math.min(minX, great.minX);
        minZ = Math.min(minZ, great.minZ);
        maxX = Math.max(maxX, great.maxX);
        maxZ = Math.max(maxZ, great.maxZ);
        if (great.below == outletSurface) low(great.minX, great.minZ, great.maxX, great.maxZ, COVES);
    }

    /** The same for tiered falls. */
    private void add(TieredFalls.Falls tiered) {
        this.tiered = tiered;
        impacts = tiered.impacts;
        minX = Math.min(minX, tiered.minX);
        minZ = Math.min(minZ, tiered.minZ);
        maxX = Math.max(maxX, tiered.maxX);
        maxZ = Math.max(maxZ, tiered.maxZ);
        if (tiered.site.below() == outletSurface) low(tiered.minX, tiered.minZ, tiered.maxX, tiered.maxZ, COVES);
    }

    /** Adds the spiral this course belongs to, before anything else sees the shape. */
    private void add(SpiralFalls.Spiral spiral) {
        this.spiral = spiral;
        List<WaterfallEffects.Impact> all = new ArrayList<>(impacts);
        all.addAll(spiral.impacts);
        impacts = List.copyOf(all);
        minX = Math.min(minX, spiral.minX);
        minZ = Math.min(minZ, spiral.minZ);
        maxX = Math.max(maxX, spiral.maxX);
        maxZ = Math.max(maxZ, spiral.maxZ);
    }

    /** Adds the hole a long river ends in and the lakes along it, before anything else sees the shape. */
    private void add(LongRivers.Swallow swallow, List<LongRivers.Lake> lakes) {
        this.swallow = swallow;
        this.lakes = lakes;
        int most = lakes.isEmpty() ? 0 : LongRivers.LAKE_REACH;
        minX = Math.min(minX - most, (int) swallow.x() - swallow.reach());
        minZ = Math.min(minZ - most, (int) swallow.z() - swallow.reach());
        maxX = Math.max(maxX + most, (int) swallow.x() + swallow.reach());
        maxZ = Math.max(maxZ + most, (int) swallow.z() + swallow.reach());
        // Columns far out in a lake still belong to the river beside it.
        for (LongRivers.Lake lake : lakes) {
            int from = Math.max(0, lake.from() - LongRivers.LAKE_REACH);
            int to = Math.min(count, lake.to() + LongRivers.LAKE_REACH);
            var wide = buckets(java.util.Arrays.copyOfRange(xs, from, to), java.util.Arrays.copyOfRange(zs, from, to), to - from,
                    LongRivers.LAKE_REACH + bank + BEYOND + 4);
            wide.forEach((key, near) -> {
                var all = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
                for (int i : near) all.add(i + from);
                int[] filed = buckets.get((long) key);
                if (filed != null) for (int i : filed) all.add(i);
                int[] merged = all.toIntArray();
                java.util.Arrays.sort(merged);
                buckets.put((long) key, merged);
            });
        }
    }

    /** The lake a path point lies in, or null. */
    private LongRivers.Lake lake(int index) {
        for (LongRivers.Lake lake : lakes) {
            if (index >= lake.from() - LongRivers.LAKE_REACH && index <= lake.to() + LongRivers.LAKE_REACH && level[index] == lake.level()) return lake;
        }
        return null;
    }

    /** Whether the stream itself covers a column. */
    boolean flows(int x, int z) {
        Probe stream = nearestStream(x, z);
        return stream != null && stream.inside() <= 0;
    }

    /** Adds the colossal fall this course runs out of, before anything else sees the shape. */
    private void add(ColossalFalls.Fall colossal) {
        this.colossal = colossal;
        impacts = colossal.impacts;
        minX = Math.min(minX, colossal.minX);
        minZ = Math.min(minZ, colossal.minZ);
        maxX = Math.max(maxX, colossal.maxX);
        maxZ = Math.max(maxZ, colossal.maxZ);
    }

    /** Makes this course a full circle fall, before anything else sees the shape. */
    private void add(CircleFalls.Circle circle) {
        this.circle = circle;
        impacts = circle.impacts;
        minX = Math.min(minX, circle.minX);
        minZ = Math.min(minZ, circle.minZ);
        maxX = Math.max(maxX, circle.maxX);
        maxZ = Math.max(maxZ, circle.maxZ);
    }

    /** A great lake as a course of its own, which brooks can flow into like into any other. */
    static WatercourseShape of(GreatSources.Lake sea, long seed) {
        int x = (sea.minX + sea.maxX) / 2;
        int z = (sea.minZ + sea.maxZ) / 2;
        Watercourse course = new Watercourse(sea.cell, new Watercourse.Source(SourceType.HIGHLAND_LAKE, x, sea.level, z),
                List.of(new Node(x, z, sea.level, sea.level)), List.of(), new Watercourse.Outlet(OutletType.POOL, x, sea.level, z, null));
        var shape = new WatercourseShape(course, new float[]{x}, new float[]{z}, new int[]{sea.level}, new float[]{1}, new int[]{3},
                List.of(), new boolean[1], new WatercourseTheme[]{sea.fall.theme() == null ? WatercourseTheme.TEMPERATE : sea.fall.theme()},
                Integer.MIN_VALUE, null, null, seed, null);
        shape.sea = sea;
        shape.minX = sea.minX;
        shape.minZ = sea.minZ;
        shape.maxX = sea.maxX;
        shape.maxZ = sea.maxZ;
        return shape;
    }

    /** Adds the keyhole falls this course runs out of, before anything else sees the shape. */
    private void add(KeyholeFalls.Fall keyhole) {
        this.keyhole = keyhole;
        impacts = java.util.stream.Stream.concat(impacts.stream(), keyhole.impacts.stream()).toList();
        minX = Math.min(minX, keyhole.minX);
        minZ = Math.min(minZ, keyhole.minZ);
        maxX = Math.max(maxX, keyhole.maxX);
        maxZ = Math.max(maxZ, keyhole.maxZ);
    }

    static WatercourseShape build(Watercourse course, WatercourseTerrain terrain, int end, WatercourseShape joined,
                                  Sketch sketch) {
        WatercourseShape shape = build(course, terrain, end, joined, sketch, (x, z) -> false);
        // A course asked for at a spot is made there even where the land has no room for more than a small pool.
        return shape != null || sketch == null ? shape : build(course, terrain, end, joined, sketch, null);
    }

    /**
     * Shapes a course with a body of water to start from, or returns null when the land has no room for it.
     *
     * @param taken tells where that water may not lie, or is null for a course that starts from a small pool
     */
    static WatercourseShape build(Watercourse course, WatercourseTerrain terrain, int end, WatercourseShape joined,
                                  Sketch sketch, SourceWater.Taken taken) {
        WatercourseShape found = build(course, terrain, end, joined, sketch, taken, 0);
        if (taken == null || course.source().type() == SourceType.OVERFLOW) return found;
        // The path was smoothed since the start was chosen, so its water may only fit a little lower or higher.
        for (int i = 0; found == null && i < SINKS.length; i++) {
            found = build(course, terrain, end, joined, sketch, taken, SINKS[i]);
        }
        return found;
    }

    /** How much lower the first water is tried where none fits; below zero, small steps right after it are kept. */
    private static final int[] SINKS = {-1, 1, 2, 3, 4};

    private static WatercourseShape build(Watercourse course, WatercourseTerrain terrain, int end,
                                          WatercourseShape joined, Sketch sketch, SourceWater.Taken taken, int sunk) {
        List<double[]> path = smooth(course.nodes());
        // A brook flows into the lake above a great fall where it reaches that, not into the stream below.
        if (joined != null && joined.circle == null && joined.sea == null
                && (joined.great == null || !joined.great.upper(course.outlet().x(), course.outlet().z()))) {
            // The course it joins wanders off its planned line, and the two still meet in the middle of its water.
            int at = joined.closest(course.outlet().x(), course.outlet().z());
            path.set(path.size() - 1, new double[]{joined.xs[at], joined.zs[at]});
        }
        return build(course, terrain, end, sketch, taken, sunk,
                sketch != null && (sketch.cliff() != null || RingFalls.straight(sketch.great())) ? resample(path) : wander(resample(path), course, terrain), STRAIGHTENED, null);
    }

    /** How many times stretches of a course are straightened before it is left as it is. */
    private static final int STRAIGHTENED = 4;

    /**
     * @param tries how many more stretches of the path may be straightened beside falls
     * @param lip   where a savanna fall was found room for a chasm on the path as it was, or null
     */
    private static WatercourseShape build(Watercourse course, WatercourseTerrain terrain, int end, Sketch sketch,
                                          SourceWater.Taken taken, int sunk, List<double[]> path, int tries,
                                          double[] lip) {
        int first = 0;
        int last = path.size();
        OutletType outletType = course.outlet().type();
        boolean ownEnd = outletType == OutletType.TRIBUTARY || outletType == OutletType.UNDERGROUND
                || outletType == OutletType.POOL;
        if (course.source().type() == SourceType.OVERFLOW) {
            // Start where the course leaves the lake it overflows from.
            while (first < last && first < path.size() / 2 && water(terrain, path.get(first))) first++;
        }
        if (!ownEnd) {
            for (int i = Math.max(first, path.size() / 2); i < last; i++) {
                if (water(terrain, path.get(i))) {
                    last = i;
                    break;
                }
            }
        }
        int count = last - first;
        if (count < 2 * END_WINDOW) return null;

        float[] xs = new float[count];
        float[] zs = new float[count];
        int[] level = new int[count];
        int outlet = end;
        HorseshoeLakes.Lake great = sketch == null ? null : sketch.great();
        TieredFalls.Falls tiered = sketch == null ? null : sketch.tiered();
        ColossalFalls.Fall colossal = sketch == null ? null : sketch.colossal();
        int water = great != null ? great.below : colossal != null ? colossal.below : course.source().y();
        SpiralFalls.Spiral spiral = sketch == null ? null : sketch.spiral();
        if (spiral != null && !spiral.site.shaft()) water = spiral.below;
        for (int i = 0; i < count; i++) {
            double[] point = path.get(first + i);
            xs[i] = (float) point[0];
            zs[i] = (float) point[1];
        }
        boolean river = course.cell().region();
        int[] ground = settle(xs, zs, terrain, course.source().type() == SourceType.OVERFLOW ? END_WINDOW : 0,
                river ? RIVER_SIDE : BROOK_SIDE);
        CliffRivers.Cut cliff = sketch == null ? null : sketch.cliff();
        KeyholeFalls.Fall keyhole = sketch == null ? null : sketch.keyhole();
        LongRivers.Swallow swallow = sketch == null ? null : sketch.swallow();
        if (cliff != null) cliff.level(xs, zs, ground);
        TwinFalls.Arm twin = sketch == null ? null : sketch.twin();
        if (twin != null) twin.level(xs, zs, ground);
        RiverForks.Arm fork = sketch == null ? null : sketch.fork();
        if (fork != null) fork.level(ground);
        CircleFalls.Circle circle = sketch == null ? null : sketch.circle();
        if (circle != null) java.util.Arrays.fill(ground, circle.above);
        for (int i = 0; i < count; i++) {
            // Water follows the ground down and never climbs, so the channel always lies in the ground.
            water = Math.max(outlet, Math.min(water, ground[i]));
            level[i] = water;
        }
        if (taken != null && course.source().type() != SourceType.OVERFLOW && sunk >= 0) calm(level);
        for (int i = 0, low = Math.max(outlet, level[0] - Math.max(0, sunk)); i < count; i++) {
            level[i] = Math.min(level[i], low);
        }
        // Meet the outlet at its own level, so the course never pours onto the water it joins.
        for (int i = Math.max(0, count - OUTLET_RUN); i < count; i++) level[i] = outlet;
        // A last block above it would stand as a pool of its own among the outlet's bays.
        for (int i = Math.max(1, count - END_WINDOW); i < count; i++) if (level[i] == outlet + 1) level[i] = outlet;

        WatercourseTheme[] theme;
        if (sketch != null && sketch.theme() != null) {
            theme = new WatercourseTheme[count];
            java.util.Arrays.fill(theme, sketch.theme());
        } else {
            theme = themes(course, xs, zs, terrain);
        }
        if (cliff != null) {
            for (int i = 0; i < count; i++) theme[i] = CliffRivers.theme(theme[i]);
        }
        if (great != null || spiral != null || circle != null) {
            // The rock and the lip of a great fall are made for the land as it is, not for karst country.
            for (int i = 0; i < count; i++) if (theme[i] == WatercourseTheme.TRAVERTINE) theme[i] = WatercourseTheme.TEMPERATE;
        }
        if (colossal != null) java.util.Arrays.fill(theme, colossal.theme);
        WatercourseTheme main = dominant(theme);
        // Some courses gather their drops into tall falls with gorges below them; others keep cascading gently.
        long salt = course.cell().salt();
        var gorges = new java.util.SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ GORGE_SALT ^ salt,
                course.cell().x(), course.cell().z()));
        // Rivers cut deeper gorges than brooks, gathering their drops into the tallest falls.
        double deep = gorges.nextDouble();
        TravertineFalls.Look karst = TravertineFalls.look(terrain.seed(), course.cell().key());
        int gorge = main == WatercourseTheme.TRAVERTINE ? TravertineFalls.gorge(karst, deep) : main.gorge(deep);
        if (river) gorge += RIVER_GORGE;
        gorge = gorge * terrain.settings().get(Setting.RIVER_FALLS_HEIGHT) / 100;
        if (cliff == null && twin == null) consolidate(level, gorge, river ? 2 * GORGE_SPAN : GORGE_SPAN);
        if (outletType == OutletType.SEA && theme[count - 1] == WatercourseTheme.COASTAL) {
            BasaltFalls.cove(level, count - COAST_RUN, course.cell().key() ^ terrain.seed());
        }
        if (twin == null) WatercourseDrops.gather(level, river,
                WatercoursePlanner.mix(terrain.seed() ^ salt, course.cell().x(), course.cell().z()));
        long own = course.cell().key() ^ salt;
        int open = course.source().type() == SourceType.OVERFLOW ? END_WINDOW : 0;
        long heads = WatercoursePlanner.mix(terrain.seed() ^ own, course.cell().x(), course.cell().z());
        if (twin != null) twin.gather(level, ground, WatercoursePlanner.mix(terrain.seed() ^ salt, course.cell().x(), course.cell().z()), heads);
        else if (cliff == null) WatercourseHeads.lead(level, ground, river, open, heads);
        if (outletType == OutletType.TRIBUTARY && (sketch == null || sketch.plain())) CourseLinks.hang(level, ground, course.outlet().joins(), heads);
        // A great fall stays the only one of its size on its course.
        if (keyhole != null) keyhole.level(xs, zs, level);
        int chasm = great != null || cliff != null || twin != null || tiered != null || spiral != null || colossal != null || keyhole != null ? -1 : SavannaFalls.retreat(xs, zs, level, theme, terrain, river, own, tries, lip);
        // Slides and punchbowls want much the same brooks. Few have the land for a bowl, so that is chosen first, and a slide
        // still gets its place where that lies well apart.
        boolean free = (sketch == null || sketch.plain()) && chasm < 0;
        PunchbowlFalls.Place bowl = free && !river ? PunchbowlFalls.find(xs, zs, level, ground, terrain, own) : null;
        SlideFalls.Slide slide = free ? SlideFalls.find(xs, zs, ground, level, theme, river, open, heads, terrain, bowl) : null;
        List<Step> steps = PunchbowlFalls.give(slide == null ? merge(xs, zs, level, river)
                : slide.falls(level, parts -> merge(xs, zs, parts, river)), bowl);

        var random = new java.util.SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ WIDTH_SALT ^ salt,
                course.cell().x(), course.cell().z()));
        float width = (river ? 2.5F : 1.0F) + (float) random.nextDouble() + main.widen() + (spiral == null ? 0 : spiral.widen());
        if (twin != null) width += twin.wider;
        if (keyhole != null && keyhole.stream() > 0) width = keyhole.stream();
        float grows = river ? RIVER_GROWTH : 0.5F;
        boolean fed = taken != null && course.source().type() != SourceType.OVERFLOW;
        float lake = fed ? 0 : switch (course.source().type()) {
            case HIGHLAND_LAKE -> (river ? 6.0F : 4.0F) + 3.0F * (float) random.nextDouble();
            case SPRING, GLACIER -> river ? 4.0F : 2.5F;
            case OVERFLOW -> 0.0F;
        };
        if (fork != null && fork.second()) {
            width = fork.half();
            grows = 0;
            lake = 0;
        }
        float[] half = new float[count];
        int[] depth = new int[count];
        for (int i = 0; i < count; i++) {
            // Brooks widen a little downstream and rivers a lot; the source pool tapers into the channel.
            half[i] = Math.max(width + grows * i / count, lake - i);
            depth[i] = i < lake ? 3 : river ? (half[i] >= 5 ? 4 : 3) : 2;
        }
        if (great != null) great.outflow(half, depth);
        if (colossal != null) colossal.outflow(half, depth);
        if (cliff != null) cliff.widths(half, depth);
        if (tiered != null) tiered.outflow(half, depth);
        long uneven = WatercoursePlanner.mix(terrain.seed() ^ REACH_SALT ^ salt, course.cell().x(), course.cell().z());
        // Nothing stands in a cliff river, so the view along it stays open.
        List<WatercourseReaches.Island> islands = cliff != null ? List.of() : WatercourseReaches.vary(xs, zs, level, half, depth,
                Math.max((int) Math.ceil(lake), course.source().type() == SourceType.OVERFLOW ? END_WINDOW : 0), river, uneven);
        if (fork != null) {
            fork.widths(half);
            islands = fork.islands(islands, xs, zs);
        }
        Sink sink = null;
        if (outletType == OutletType.UNDERGROUND || outletType == OutletType.POOL) {
            // The course ends in a pool of its own; under a sinkhole, with a shaft in its middle down which the
            // water falls into the cave.
            for (int i = Math.max(0, count - SINK_POOL); i < count; i++) {
                half[i] = Math.max(half[i], SINK_POOL_HALF - 0.4F * (count - 1 - i));
                depth[i] = 3;
            }
            if (outletType == OutletType.UNDERGROUND) {
                sink = spiral != null ? spiral.sink : swallow != null ? swallow.sink(java.util.Set.of()) : new Sink(xs[count - 1], zs[count - 1], SINK_RADIUS, course.outlet().y());
            }
        }
        var styles = new java.util.SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ STYLE_SALT ^ salt,
                course.cell().x(), course.cell().z()));
        if (cliff == null) steps = SavannaFalls.chasms(steps, chasm, xs, zs, terrain, river, own, tries);
        steps = cliff != null ? cliff.steps(steps, half) : style(steps, xs, zs, level, half, theme, terrain, styles, river,
                sketch == null ? null : sketch.favoured(), karst, swallow != null);
        steps = WatercourseHeads.fit(steps, half);
        if (cliff == null) steps = SavannaFalls.terraces(steps, xs, zs, level, half, theme, terrain.seed(), river, own);
        Step crossed = tries == 0 ? null : crossed(steps, xs, zs);
        if (crossed == null && tries > 0) crossed = SavannaFalls.bent(steps, xs, zs);
        if (crossed != null) {
            return build(course, terrain, end, sketch, taken, sunk,
                    straightened(path, first + crossed.index(), (int) Math.ceil(span(crossed)) + STRAIGHT_EASE), tries - 1,
                    chasm < 0 ? lip : new double[]{xs[chasm], zs[chasm]});
        }
        boolean[] slot = new boolean[count];
        int[] plain = depth.clone();
        shapeSteps(steps, half, depth, slot, theme, river);
        if (slide != null) slide.widen(half, depth, slot);
        if (outletType == OutletType.TRIBUTARY) CourseLinks.open(level, half, slot);
        if (bowl != null) steps.stream().filter(step -> step.bowl() != null).forEach(step -> PunchbowlFalls.spread(step, xs, zs, half, depth));
        float[] plainHalf = half.clone();
        TravertineFalls.lakes(steps, theme, xs, zs, level, half, depth, terrain, karst, river);
        if (twin != null) twin.basin(half, depth);
        SourceWater source = null;
        if (fed) {
            long began = System.nanoTime();
            source = SourceWater.find(terrain, new SourceWater.Start(xs, zs, level, plainHalf, width,
                    steps.isEmpty() || steps.getFirst().index() > SOURCE_LIP ? null : steps.getFirst(), river,
                    course.source().type(), WatercourseTerrain.key(course.cell().x(), course.cell().z()) ^ salt), BANK,
                    taken);
            WatercoursePlanner.Stats.SOURCES.add(System.nanoTime() - began);
            if (source == null) return null;
            // The lakes further down leave the first water its land.
            source.keepClear(xs, zs, plainHalf, half);
        }
        // A tributary carves its own water down to the course it joins, and a sinkhole ends in its own pool.
        int outletSurface = ownEnd ? Integer.MIN_VALUE : terrain.surface(course.outlet().x(), course.outlet().z());
        int calm = outletType == OutletType.UNDERGROUND || outletType == OutletType.POOL ? SINK_POOL : OUTLET_RUN;
        float[][] shore = shores(half, steps, course.source().type() == SourceType.OVERFLOW ? END_WINDOW : 0, calm,
                WatercoursePlanner.mix(terrain.seed() ^ SHORE_SALT ^ salt, course.cell().x(), course.cell().z()));
        float[] lean = WatercourseReaches.lean(xs, zs, level, depth, plain, river);
        WatercourseReaches.shores(shore, half, lean, river, WIDEST_SHORE - RAGGED_SHORE);
        SavannaFalls.shores(steps, half, shore);
        PunchbowlFalls.shores(steps, shore);
        if (slide != null) slide.shores(shore);
        if (cliff == null) WatercourseHeads.spread(steps, xs, zs, level, half, depth, shore, source, terrain, river, open, heads);
        var shape = new WatercourseShape(course, xs, zs, level, half, depth, steps, slot, theme, outletSurface, sink,
                shore, terrain.seed(), source);
        shape.floor = new WatercourseFloor(terrain.seed(), own, river, level, depth, lean);
        shape.islands = islands;
        if (great != null) shape.add(great);
        shape.cliff = cliff;
        shape.twin = twin;
        shape.slide = slide;
        if (slide != null) slide.on(shape);
        if (tiered != null) shape.add(tiered);
        if (spiral != null) shape.add(spiral);
        if (colossal != null) shape.add(colossal);
        if (circle != null) shape.add(circle);
        if (keyhole != null) shape.add(keyhole);
        if (swallow != null) shape.add(swallow, LongRivers.lakes(xs, zs, level, terrain, heads, 60));
        return shape;
    }

    private static final long REACH_SALT = 0x5265616368536861L;
    private static final float WIDEST_SHORE = 4;
    /** The lie of the bed; null for a reworked river, which keeps to its plain depths. */
    WatercourseFloor floor;
    private List<WatercourseReaches.Island> islands = List.of();

    /**
     * Water that stays between an island and the shore. In a bend the inner shore grows into the water, and would
     * close one arm around the island at its head and the other at its foot.
     */
    private static final double ISLAND_CHANNEL = 1.6;

    /** How far a column lies on an island in the water, or 0 when it isn't on one. */
    private double onIsland(int x, int z) {
        for (WatercourseReaches.Island island : islands) {
            double inside = island.inside(x, z);
            if (inside > 0) return inside;
        }
        return 0;
    }

    /** Water around the shaft of a sinkhole that is as deep as the shaft's own, so it holds the water in it. */
    private static final float SINK_RIM = 2.5F;

    /**
     * How deep the water of a column nearest path point {@code index} is.
     *
     * @param inside how far it lies from the shore, negative as in {@link Probe}
     * @param passed the last step above it, or null
     * @param ahead  the next one below it, or null
     */
    private int depthAt(int index, int x, int z, double inside, Step passed, Step ahead) {
        int plain = depth[index];
        if (floor == null) return plain;
        LongRivers.Lake lake = lakes.isEmpty() ? null : lake(index);
        if (lake != null && ahead == null) {
            double off = -lake.inside(x, z);
            if (off > 0) return lake.depth(off, x, z);
        }
        if (sink != null && Math.hypot(x + 0.5 - sink.x(), z + 0.5 - sink.z()) < sink.radius() + SINK_RIM) return plain;
        int a = Math.max(0, index - 2);
        int b = Math.min(count - 1, index + 2);
        double dx = xs[b] - xs[a];
        double dz = zs[b] - zs[a];
        double right = (dx * (z + 0.5 - zs[index]) - dz * (x + 0.5 - xs[index])) / Math.max(1.0E-3, Math.hypot(dx, dz));
        double island = Double.MAX_VALUE;
        for (WatercourseReaches.Island other : islands) island = Math.min(island, other.off(x, z));
        int water = floor.depth(index, x, z, right, half[index], offshore(index, x, z, inside), island, passed);
        // Water behind a recess stays shallow, so its roof can be thick enough to stand.
        return ahead != null && ahead.recess() > 0 && index >= ahead.index() - ahead.radius() - ahead.recess() - 2
                ? Math.min(water, plain) : water;
    }

    /** How far from the shore a column in the water lies, but for the ragged edge of it, which the bed doesn't follow. */
    private double offshore(int index, int x, int z, double inside) {
        if (shore == null || reach(index, x, z) == 0) return -inside;
        Step fall = savanna(index);
        if (fall != null && fall.style() == Style.CHASM) return -inside;
        return -inside - RAGGED_SHORE * WatercourseBanks.noise(seed ^ SHORE_SALT, x / 2.7, z / 2.7);
    }

    /** Path points from the source within which small steps are taken out, and how far that may lower the water. */
    private static final int CALM = 12;
    private static final int CALM_DROP = 2;

    /** Lowers the first water to the foot of any small step right after it, so its lake doesn't end in a low ledge. */
    private static void calm(int[] level) {
        int lowest = level[0] - CALM_DROP;
        for (int i = Math.min(CALM, level.length - 1); i > 0; i--) {
            if (level[i] < lowest) continue;
            java.util.Arrays.fill(level, 0, i, level[i]);
            return;
        }
    }

    /** Half the width a course's stream starts with, but for what its theme adds. */
    static float sourceHalf(long seed, Watercourse.Cell cell) {
        var random = new java.util.SplittableRandom(WatercoursePlanner.mix(seed ^ WIDTH_SALT ^ cell.salt(), cell.x(),
                cell.z()));
        return (cell.region() ? 2.5F : 1.0F) + (float) random.nextDouble();
    }

    /** Path points within which a course's first step can cut off the channel out of its source. */
    private static final int SOURCE_LIP = 40;

    /** How far to either side of the path the ground is read to find how low the water should lie. */
    private static final double BROOK_SIDE = 4.5;
    private static final double RIVER_SIDE = 7.5;
    /** Path points between those readings. */
    private static final int SIDE_SPACING = 3;
    /** How far below the ground under it the water may always lie. */
    private static final int SETTLE = 2;
    /** How far ahead the ground may already lie lower for the water to come down to it early. */
    private static final int SETTLE_AHEAD = 12;

    /**
     * How high the water may stand at each path point: the ground there, or lower where the land falls away to one
     * side, so a course along a hillside lies in the hill instead of behind a dyke. It only goes lower than a block or
     * two where the course is about to come down that far anyway, so no trench is cut through the flat land beyond.
     *
     * @param from the first point that may be lowered
     */
    static int[] settle(float[] xs, float[] zs, WatercourseTerrain terrain, int from, double reach) {
        int count = xs.length;
        int[] floor = new int[count];
        for (int i = 0; i < count; i++) floor[i] = terrain.floor((int) Math.floor(xs[i]), (int) Math.floor(zs[i]));
        int samples = Math.ceilDiv(count, SIDE_SPACING);
        int[] side = new int[samples];
        for (int s = 0; s < samples; s++) {
            int i = Math.min(count - 1, s * SIDE_SPACING);
            int a = Math.max(0, i - 3);
            int b = Math.min(count - 1, i + 3);
            double dx = xs[b] - xs[a];
            double dz = zs[b] - zs[a];
            double length = Math.max(1.0E-3, Math.hypot(dx, dz));
            double ox = -dz / length * reach;
            double oz = dx / length * reach;
            side[s] = Math.min(terrain.floor((int) Math.floor(xs[i] + ox), (int) Math.floor(zs[i] + oz)),
                    terrain.floor((int) Math.floor(xs[i] - ox), (int) Math.floor(zs[i] - oz)));
        }
        int[] height = floor.clone();
        for (int i = from; i < count; i++) {
            int s = i / SIDE_SPACING;
            // Averaged along the course, so a single hole beside it doesn't pull the water down.
            int low = Math.floorDiv(side[Math.max(0, s - 1)] + side[s] + side[Math.min(samples - 1, s + 1)], 3) + 1;
            if (low >= floor[i]) continue;
            int lowest = floor[i] - SETTLE;
            for (int j = i; j <= Math.min(count - 1, i + SETTLE_AHEAD); j++) lowest = Math.min(lowest, floor[j]);
            height[i] = Math.max(low, lowest);
        }
        return height;
    }

    /** The least a fall gathers into one before the rest of a drop goes to the next. */
    private static final int LEAST_GORGE = 8;
    /** Columns of other water beside a fall that don't matter. */
    private static final int RAGGED = 3;

    /**
     * Turns a drop on a river that is already there into falls of this mod's own: the river's scattered steps are
     * gathered into its lip, with pools and banks around them. The river keeps its way and its water levels, and
     * past the pools at either end it isn't touched at all.
     *
     * @param why takes a note of what is in the way, or null
     * @return null when there is no room for it, or other water would be cut into
     */
    static WatercourseShape rework(RiverSites.Site site, RiverReader.Land land, WatercourseTerrain terrain,
                                   StringBuilder why) {
        // Where one arrangement of lips doesn't fit, another may.
        for (int layout = 0; layout < LAYOUTS; layout++) {
            if (why != null) why.setLength(0);
            WatercourseShape shape = rework(site, land, terrain, why, layout);
            if (shape != null) return shape;
        }
        return null;
    }

    /** How many arrangements of a fall's lips are tried. */
    private static final int LAYOUTS = 4;

    private static WatercourseShape rework(RiverSites.Site site, RiverReader.Land land, WatercourseTerrain terrain,
                                           StringBuilder why, int layout) {
        RiverReader.Stem stem = site.stem();
        int from = site.from();
        int count = site.to() - from;
        float[] xs = java.util.Arrays.copyOfRange(stem.xs(), from, site.to());
        float[] zs = java.util.Arrays.copyOfRange(stem.zs(), from, site.to());
        int[] level = java.util.Arrays.copyOfRange(stem.level(), from, site.to());
        float[] half = widths(stem, site, land);
        int[] depth = new int[count];
        for (int i = 0; i < count; i++) {
            int x = (int) Math.floor(xs[i]);
            int z = (int) Math.floor(zs[i]);
            int water = land.water(x, z);
            depth[i] = water == RiverReader.DRY ? 2 : Math.clamp(water - land.ground(x, z), 2, 6);
        }
        int first = site.first() - from;
        int last = site.last() - from;
        int[] oldLevel = level.clone();
        float[] oldHalf = half.clone();
        int[] oldDepth = depth.clone();

        var cell = new Watercourse.Cell(site.x(), site.z());
        // Rivers far inland lie at the height of the sea as well.
        boolean sea = level[count - 1] <= land.sea() && ocean(terrain, xs[count - 1], zs[count - 1], land.sea());
        var course = new Watercourse(cell,
                new Watercourse.Source(SourceType.OVERFLOW, (int) Math.floor(xs[0]), level[0], (int) Math.floor(zs[0])),
                List.of(new Node((int) Math.floor(xs[0]), (int) Math.floor(zs[0]), level[0], level[0]),
                        new Node((int) Math.floor(xs[count - 1]), (int) Math.floor(zs[count - 1]), level[count - 1],
                                level[count - 1])), List.of(),
                new Watercourse.Outlet(sea ? OutletType.SEA : OutletType.RIVER, (int) Math.floor(xs[count - 1]),
                        level[count - 1], (int) Math.floor(zs[count - 1]), null));
        WatercourseTheme[] theme = themes(course, xs, zs, terrain);
        var random = new java.util.SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ STYLE_SALT,
                site.x(), site.z()) + layout);
        boolean river = stem.half()[site.first()] >= 4;

        // Only the drops of the site are gathered; the calm water on either side has none.
        int gorge = Math.max(LEAST_GORGE, theme[first].gorge(random.nextDouble()) + (river ? 6 : 2));
        int[] drops = java.util.Arrays.copyOfRange(level, first - 1, last + 1);
        consolidate(drops, gorge, RiverSites.MAX_SPAN);
        System.arraycopy(drops, 0, level, first - 1, drops.length);
        List<Step> steps = merge(xs, zs, level, river);
        steps = style(steps, xs, zs, level, half, theme, terrain, random, river, null, null);
        boolean[] slot = new boolean[count];
        shapeSteps(steps, half, depth, slot, theme, river);

        // The last points at each end stay the river's own, so the two always meet at the river's width.
        int fromChange = 2;
        int toChange = count - 3;
        // Level water led across to other water has no fall at all.
        int top = steps.isEmpty() ? first : steps.getFirst().index() - LEAST_LEAD;
        int foot = steps.isEmpty() ? first : steps.getLast().index() + LEAST_POOL;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            int low = Integer.MAX_VALUE;
            int high = -1;
            for (int i = 0; i < count; i++) {
                if (i < fromChange || i >= toChange) {
                    half[i] = oldHalf[i];
                    depth[i] = oldDepth[i];
                    slot[i] = false;
                    if (level[i] != oldLevel[i]) return null;
                    continue;
                }
                // A spillway's path crosses dry land between its two waters.
                boolean dry = land.water((int) Math.floor(xs[i]), (int) Math.floor(zs[i])) == RiverReader.DRY;
                boolean changed = dry || level[i] != oldLevel[i] || half[i] > oldHalf[i] || depth[i] > oldDepth[i]
                        || slot[i];
                for (Step step : steps) changed |= i >= step.index() - 3 && i <= step.index() + 3;
                if (!changed) continue;
                low = Math.min(low, i);
                high = i;
            }
            boolean[] kept = new boolean[count];
            for (int i = 0; i < count; i++) kept[i] = i < low || i > high;
            var shape = new WatercourseShape(course, xs, zs, level, half, depth, steps, slot, theme, Integer.MIN_VALUE,
                    null, null, terrain.seed(), land, kept, oldLevel, null);
            int blocked = shape.blocked();
            if (blocked == CLEAR) return shape;
            // Where other water joins the river past the fall, the fall ends before it.
            if (blocked > foot && blocked < toChange) toChange = blocked;
            else if (blocked >= fromChange && blocked < top) fromChange = blocked + 1;
            else {
                if (why != null) {
                    why.append(blocked == CROSSED ? "the lips don't fit the river: " : "other water beside it: ")
                            .append(shape.describe());
                }
                return null;
            }
        }
        return null;
    }

    /** Path points a fall needs above its first lip and in its last pool, at the least. */
    private static final int LEAST_LEAD = 5;
    private static final int LEAST_POOL = 5;
    /** How many times a fall is shortened to keep clear of other water. */
    private static final int ATTEMPTS = 8;

    /** How far from the end of a fall's water the sea may lie for it to count as a coast. */
    private static final int COAST = 40;

    private static boolean ocean(WatercourseTerrain terrain, float x, float z, int sea) {
        for (int dx = -COAST; dx <= COAST; dx += COAST / 2) {
            for (int dz = -COAST; dz <= COAST; dz += COAST / 2) {
                if (terrain.biome((int) x + dx, sea, (int) z + dz).is(net.minecraft.tags.BiomeTags.IS_OCEAN)) return true;
            }
        }
        return false;
    }

    /** Half widths that take in all of a river's own water, ragged edges and all. */
    private static float[] widths(RiverReader.Stem stem, RiverSites.Site site, RiverReader.Land land) {
        int from = site.from();
        int count = site.to() - from;
        float[] half = new float[count];
        for (int i = 0; i < count; i++) half[i] = Math.max(1.2F, stem.half()[from + i] - 0.4F);
        float[] wide = half.clone();
        int reach = 4;
        for (int i = 0; i < count; i++) {
            int cx = (int) Math.floor(stem.xs()[from + i]);
            int cz = (int) Math.floor(stem.zs()[from + i]);
            int r = (int) Math.ceil(half[i]) + reach;
            for (int x = cx - r; x <= cx + r; x++) {
                for (int z = cz - r; z <= cz + r; z++) {
                    if (land.water(x, z) == RiverReader.DRY) continue;
                    int nearest = -1;
                    double best = Double.MAX_VALUE;
                    for (int j = Math.max(0, i - r); j < Math.min(count, i + r + 1); j++) {
                        double dx = stem.xs()[from + j] - x - 0.5;
                        double dz = stem.zs()[from + j] - z - 0.5;
                        if (dx * dx + dz * dz < best) {
                            best = dx * dx + dz * dz;
                            nearest = j;
                        }
                    }
                    if (nearest == i) wide[i] = Math.max(wide[i], (float) Math.sqrt(best) + 0.05F);
                }
            }
            wide[i] = Math.min(wide[i], half[i] + 2.5F);
        }
        for (int i = 0; i < count; i++) {
            half[i] = Math.max(wide[i], Math.max(wide[Math.max(0, i - 1)], wide[Math.min(count - 1, i + 1)]) - 0.5F);
        }
        return half;
    }

    /** How far a river may lie on the wrong side of a lip's straight line, where it runs slanting through it. */
    private static final int SLANT = 4;

    /** What {@link #blocked} returns when nothing is in the way, and when a lip's line is. */
    private static final int CLEAR = -1;
    private static final int CROSSED = -2;
    /** The most a pool's bed may stand above the ground there was, and how many of its columns may stand higher. */
    private static final int PROP = 5;
    private static final int PROPPED = 10;
    /** How far from a fall's water other water may lie and stay as it is, with the banks holding between the two. */
    private static final int BESIDE = 2;
    /** How far beyond its shaped water, and how many levels off, a river's own ragged edge can lie. */
    private static final double EDGE = 4;
    private static final int EDGE_LEVELS = 5;
    private static final byte FILLED = 1;
    private static final byte LEFT = 2;
    /** Levels between a river and water beside it for that to be other water, not the river's own ragged edge. */
    private static final int OTHER = 2;

    /**
     * Looks for what is in the way of a fall: other water where the river changes, or a lip whose straight line meets
     * the river again in a bend, where it would dam the water below it or drain the water above, or would carry the
     * pool above it out over much lower ground.
     *
     * @return {@link #CLEAR}, {@link #CROSSED}, or the path point beside which other water lies
     */
    private int blocked() {
        int wide = maxX - minX + 1;
        // What becomes of the water of each column: nothing, or one of the two below.
        byte[] fate = new byte[wide * (maxZ - minZ + 1)];
        int[] points = new int[fate.length];
        int crossed = 0;
        int propped = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                Probe probe = nearest(x, z);
                if (probe == null || kept[probe.index()]) continue;
                int old = land.water(x, z);
                double inside = probe.inside();
                if (inside <= 0) {
                    Spot spot = spot(probe.index(), x, z);
                    if (spot.level() - spot.depth() - land.ground(x, z) > PROP && ++propped > PROPPED) return CROSSED;
                    if (old == RiverReader.DRY) continue;
                    for (Step step : steps) {
                        boolean below = probe.index() > step.index();
                        double along = step.along(x, z);
                        if ((below ? along < -SLANT && !step.lower(x, z) : along > SLANT) && ++crossed > RAGGED) {
                            return CROSSED;
                        }
                    }
                    continue;
                }
                int water = spot(probe.index(), x, z).level();
                if (old == RiverReader.DRY || old == water) continue;
                int at = (z - minZ) * wide + x - minX;
                points[at] = probe.index();
                boolean edge = inside <= EDGE && Math.abs(old - oldLevel[probe.index()]) <= EDGE_LEVELS;
                fate[at] = edge && !stays(probe.index(), inside, old, water) ? FILLED : LEFT;
            }
        }
        // The river's own edge becomes bank. Water that goes on past it is another stream, which the bank would dam.
        int[] other = new int[count];
        int others = 0;
        for (int at = 0; at < fate.length; at++) {
            if (fate[at] != LEFT) continue;
            int x = at % wide;
            boolean joins = x > 0 && fate[at - 1] == FILLED || x < wide - 1 && fate[at + 1] == FILLED
                    || at >= wide && fate[at - wide] == FILLED || at + wide < fate.length && fate[at + wide] == FILLED;
            int px = minX + x;
            int pz = minZ + at / wide;
            Probe probe = nearest(px, pz);
            boolean stays = stays(points[at], probe.inside(), land.water(px, pz),
                    spot(points[at], px, pz).level());
            if (stays && (!joins || land.water(px, pz) == level[count - 1])) continue;
            other[points[at]]++;
            others++;
        }
        if (others <= RAGGED) return CLEAR;
        // Whichever side of the falls most of it lies, the point nearest them there is the one to stop before.
        int first = steps.isEmpty() ? count / 2 : steps.getFirst().index();
        int last = steps.isEmpty() ? count / 2 : steps.getLast().index();
        for (int i = Math.max(0, first - LEAST_LEAD); i <= Math.min(count - 1, last + LEAST_POOL); i++) {
            if (other[i] > 0) return i;
        }
        for (int i = last; i < count; i++) if (other[i] > 0) return i;
        for (int i = first; i >= 0; i--) if (other[i] > 0) return i;
        return CROSSED;
    }

    /**
     * Whether water that was there before a fall stays as it is beside it: water level with the fall's own, and the
     * water it ends in or other water, far enough off for a bank to hold between them.
     */
    boolean stays(int index, double inside, int old, int water) {
        return inside > 0 && old == water
                || inside > BESIDE && (old == level[count - 1] || Math.abs(old - oldLevel[index]) > OTHER);
    }

    /** The falls in a line of text, for the log and the debug commands. */
    String describe() {
        StringBuilder text = new StringBuilder(dominant(theme).name().toLowerCase(java.util.Locale.ROOT));
        for (Step step : steps) {
            text.append(' ').append(step.style().name().toLowerCase(java.util.Locale.ROOT)).append(' ')
                    .append(step.above()).append("->").append(step.below());
        }
        return text.toString();
    }

    /** Where to stand to see the falls from downstream, as arguments for a teleport command. */
    String view() {
        if (steps.isEmpty()) {
            int i = count / 2;
            return String.format(java.util.Locale.ROOT, "%.0f %d %.0f 180 55", xs[i], level[i] + 24, zs[i] + 18);
        }
        Step last = steps.getLast();
        int drop = steps.getFirst().above() - last.below();
        double back = 15 + drop * 0.7;
        double x = last.alongX() ? last.line() + last.sign() * back : last.center() + 6;
        double z = last.alongX() ? last.center() + 6 : last.line() + last.sign() * back;
        double y = steps.getFirst().above() + 13;
        double dx = (last.alongX() ? last.line() : last.center()) - x;
        double dz = (last.alongX() ? last.center() : last.line()) - z;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = Math.toDegrees(Math.atan2(y + 1.6 - last.below() - drop / 2.0, Math.hypot(dx, dz)));
        return String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f %.0f %.0f", x, y, z, yaw, pitch);
    }

    /** Whether this is a fall on a river that was already there. */
    boolean reworked() {
        return land != null;
    }

    /** Whether the river stays as it is around a path point. */
    boolean kept(int index) {
        return kept != null && kept[index];
    }

    /** The water a column held before the fall was made, or {@link RiverReader#DRY}. */
    int oldWater(int x, int z) {
        return land.water(x, z);
    }

    int oldGround(int x, int z) {
        return land.ground(x, z);
    }

    /**
     * Chooses the theme of every path point from the biome under it. Biomes are sampled every few points and each
     * sample takes the theme most of its neighbours agree on. The last stretch before the sea takes the coastal
     * theme, and the stretch around a sinkhole the cavern theme.
     */
    private static WatercourseTheme[] themes(Watercourse course, float[] xs, float[] zs, WatercourseTerrain terrain) {
        int count = xs.length;
        int samples = Math.ceilDiv(count, THEME_SPACING);
        WatercourseTheme[] sampled = new WatercourseTheme[samples];
        for (int s = 0; s < samples; s++) {
            int i = Math.min(count - 1, s * THEME_SPACING + THEME_SPACING / 2);
            int x = (int) Math.floor(xs[i]);
            int z = (int) Math.floor(zs[i]);
            var biome = terrain.biome(x, terrain.floor(x, z), z);
            sampled[s] = TravertineFalls.country(WatercourseTheme.of(biome), biome, course, terrain, x, z);
        }
        // Pale karst cliffs look out of place right beside dark columns, so a course has only one of them.
        if (java.util.Arrays.asList(sampled).contains(WatercourseTheme.BASALT)) {
            java.util.Arrays.asList(sampled).replaceAll(one -> one == WatercourseTheme.TRAVERTINE ? WatercourseTheme.TEMPERATE : one);
        }
        WatercourseTheme[] theme = new WatercourseTheme[count];
        int[] votes = new int[WatercourseTheme.values().length];
        for (int s = 0; s < samples; s++) {
            java.util.Arrays.fill(votes, 0);
            for (int t = Math.max(0, s - THEME_VOTE); t <= Math.min(samples - 1, s + THEME_VOTE); t++) {
                votes[sampled[t].ordinal()]++;
            }
            WatercourseTheme chosen = sampled[s];
            for (WatercourseTheme candidate : WatercourseTheme.values()) {
                if (votes[candidate.ordinal()] > votes[chosen.ordinal()]) chosen = candidate;
            }
            for (int i = s * THEME_SPACING; i < Math.min(count, (s + 1) * THEME_SPACING); i++) theme[i] = chosen;
        }
        switch (course.outlet().type()) {
            case SEA -> {
                int end = Math.max(0, count - END_WINDOW);
                int x = (int) Math.floor(xs[end]);
                int z = (int) Math.floor(zs[end]);
                boolean wet = terrain.biome(x, terrain.floor(x, z), z).value().hasPrecipitation();
                for (int i = Math.max(0, count - COAST_RUN); i < count; i++) {
                    // A dry shore stays the desert or savanna it is.
                    if (theme[i] != WatercourseTheme.GLACIER && wet) theme[i] = WatercourseTheme.COASTAL;
                }
            }
            case UNDERGROUND -> {
                for (int i = Math.max(0, count - CAVERN_RUN); i < count; i++) theme[i] = WatercourseTheme.CAVERN;
            }
            default -> {
            }
        }
        return theme;
    }

    /** The theme most of a course's length has. */
    static WatercourseTheme dominant(WatercourseTheme[] theme) {
        int[] counts = new int[WatercourseTheme.values().length];
        for (WatercourseTheme t : theme) counts[t.ordinal()]++;
        WatercourseTheme best = theme[0];
        for (WatercourseTheme candidate : WatercourseTheme.values()) {
            if (counts[candidate.ordinal()] > counts[best.ordinal()]) best = candidate;
        }
        return best;
    }

    /**
     * Where the water of each step of three blocks or more lands: in the middle of the lip, or at the back of a
     * horseshoe's bite, on the first falling block above the pool.
     */
    private static List<WaterfallEffects.Impact> impacts(List<Step> steps) {
        List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        for (Step step : steps) {
            if (step.drop() < 3) continue;
            if (step.style() == Style.CHASM) {
                step.form().impacts(step, impacts);
                continue;
            }
            if (step.style() == Style.BOWL) {
                step.bowl().impacts(step, impacts);
                continue;
            }
            boolean horseshoe = step.style() == Style.HORSESHOE;
            int t = horseshoe ? step.line() - step.sign() * step.radius() : WatercourseRims.front(step, step.center());
            int c = (int) Math.floor(step.center());
            int x = step.alongX() ? t : c;
            int z = step.alongX() ? c : t;
            float half = horseshoe ? step.radius() : step.lip();
            int width = Math.clamp(Math.round(2 * half + 1), 1, 13);
            net.minecraft.core.Direction direction = step.alongX()
                    ? step.sign() > 0 ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.WEST
                    : step.sign() > 0 ? net.minecraft.core.Direction.SOUTH : net.minecraft.core.Direction.NORTH;
            impacts.add(new WaterfallEffects.Impact(new net.minecraft.core.BlockPos(x, step.below() + 1, z), width,
                    Math.clamp(step.drop(), 3, 192), direction));
        }
        return List.copyOf(impacts);
    }

    /**
     * Gathers the drops that follow a fall into it, as long as the gorge this cuts below the fall is at most
     * {@code gorge} blocks deeper than the ground. Water is only ever lowered, so it always stays in the ground.
     */
    private static void consolidate(int[] level, int gorge, int span) {
        if (gorge <= 0) return;
        int count = level.length;
        int i = 1;
        while (i < count) {
            if (level[i] >= level[i - 1]) {
                i++;
                continue;
            }
            int start = i;
            int end = i;
            for (int j = i + 1; j < count && j - start <= span; j++) {
                if (level[j] >= level[j - 1]) continue;
                if (level[start] - level[j] > gorge) break;
                end = j;
            }
            for (int k = start; k <= end; k++) level[k] = level[end];
            i = end + 1;
        }
    }

    /**
     * Joins drops that lie close together into single steps, lowering the water to the foot of each group from its
     * first drop on. Lowering never lifts water above the ground, so every step stays inside the cut.
     */
    private static List<Step> merge(float[] xs, float[] zs, int[] level, boolean river) {
        List<Step> steps = new ArrayList<>();
        int count = level.length;
        int i = 1;
        while (i < count) {
            if (level[i] >= level[i - 1]) {
                i++;
                continue;
            }
            int start = i;
            int lastDrop = i;
            for (int j = i + 1; j < count && j - lastDrop <= MERGE_GAP && j - start <= MERGE_SPAN; j++) {
                if (level[j] < level[j - 1]) lastDrop = j;
            }
            int above = level[start - 1];
            int below = level[lastDrop];
            for (int k = start; k <= lastDrop; k++) level[k] = below;
            int from = Math.max(0, start - 3);
            int to = Math.min(count - 1, start + 3);
            double dx = xs[to] - xs[from];
            double dz = zs[to] - zs[from];
            boolean alongX = Math.abs(dx) >= Math.abs(dz);
            int sign = (int) Math.signum(alongX ? dx : dz);
            if (sign == 0) sign = 1;
            int line = (int) Math.floor(alongX ? xs[start] : zs[start]);
            float center = alongX ? zs[start] : xs[start];
            int drop = above - below;
            steps.add(new Step(start, alongX, sign, line, center, above, below, Style.CASCADE, 0, 0, 0,
                    drop < 4 ? 2 : 2 + Math.min(river ? 8 : 6, drop / 3)));
            i = lastDrop + 1;
        }
        return steps;
    }

    /**
     * Chooses each step's style from its drop, the room around it and the ground beside it. A fan splits its step into
     * tiers by lowering the water above it, which only ever cuts deeper into the ground.
     */
    private static List<Step> style(List<Step> steps, float[] xs, float[] zs, int[] level, float[] half,
                                    WatercourseTheme[] themes, WatercourseTerrain terrain,
                                    java.util.SplittableRandom random, boolean river, Style favoured,
                                    TravertineFalls.Look karst) {
        return style(steps, xs, zs, level, half, themes, terrain, random, river, favoured, karst, false);
    }

    /** @param varied whether a style gets rarer with every fall that has it, as on a long river */
    private static List<Step> style(List<Step> steps, float[] xs, float[] zs, int[] level, float[] half,
                                    WatercourseTheme[] themes, WatercourseTerrain terrain,
                                    java.util.SplittableRandom random, boolean river, Style favoured,
                                    TravertineFalls.Look karst, boolean varied) {
        int[] used = new int[5];
        int count = level.length;
        boolean[] terrace = terraces(steps);
        List<Step> styled = new ArrayList<>();
        for (int k = 0; k < steps.size(); k++) {
            Step step = steps.get(k);
            int before = step.index() - (k > 0 ? steps.get(k - 1).index() : 0);
            int after = (k + 1 < steps.size() ? steps.get(k + 1).index() : count) - step.index();
            int drop = step.drop();
            float width = half[step.index()];
            double roll = random.nextDouble();
            double extra = random.nextDouble();
            WatercourseTheme theme = themes[step.index()];
            if (step.style() == Style.CHASM || step.style() == Style.BOWL) {
                styled.add(step);
                continue;
            }
            if (theme == WatercourseTheme.TRAVERTINE && karst != null) {
                List<Step> own = TravertineFalls.style(step, karst, roll, extra, before, after, width, river, xs, zs, level,
                        terrain);
                if (own != null) {
                    styled.addAll(own);
                    continue;
                }
            }
            if (drop <= theme.terraceDrop()) {
                styled.add(step.with(Style.TERRACE, width + 2.0F + 2.0F * (float) extra, 0, 0));
                continue;
            }
            if (drop <= 2) {
                styled.add(terrace[k] ? step.with(Style.TERRACE, width + 1.5F + 1.5F * (float) extra, 0, 0)
                        : step.with(Style.CASCADE, width, 0, 0));
                continue;
            }
            if (drop <= 5) {
                styled.add(roll < 0.5 && !theme.narrowSmallDrops()
                        ? step.with(Style.CURTAIN, width + 1.0F + (float) extra, 0, 0)
                        : step.with(Style.CASCADE, width, 0, 0));
                continue;
            }
            int radius = Math.clamp(2 + drop / 4, 3, river ? 10 : 7);
            // Taller falls pour over wider lips.
            float broad = Math.min(river ? 6.0F : 4.0F, drop / 8.0F);
            float cap = Step.curtainCap(river);
            int tiers = theme.tiers(drop);
            int tierPool = theme.tierPool();
            if (theme == WatercourseTheme.ALPINE) {
                // Where the way to the lip is short, smaller pools and then fewer tiers still fit.
                while (tierPool > 3 && before < (tiers - 1) * tierPool + 4) tierPool--;
                while (tiers > 2 && before < (tiers - 1) * tierPool + 4) tiers--;
            }
            boolean horseshoe = before >= radius + 6 && after >= radius + 4;
            boolean fan = drop >= 8 && before >= (tiers - 1) * tierPool + 4;
            boolean veil = drop >= theme.veilDrop() && before >= 5 + drop / 6;
            boolean sheer = walled(step, xs, zs, width, theme.slotWalls(), terrain);
            double[] weights = {2, horseshoe ? 1.5 + drop / 8.0 : 0, fan ? 2 : 0, veil ? 1.5 : 0, sheer ? 3 : 0};
            double[] factors = theme.styleFactors();
            for (int w = 0; w < weights.length; w++) weights[w] *= factors[w];
            for (int w = 1; w < weights.length && !terrain.settings().on(Setting.RIVER_FALLS_VARIED); w++) weights[w] = 0;
            for (int w = 0; varied && w < weights.length; w++) weights[w] *= Math.pow(0.25, used[w]);
            int wanted = favoured == null ? -1 : switch (favoured) {
                case CURTAIN -> 0;
                case HORSESHOE -> 1;
                case FAN -> 2;
                case VEIL -> 3;
                case SLOT -> 4;
                default -> -1;
            };
            if (wanted >= 0 && weights[wanted] > 0) weights[wanted] *= 50;
            double total = 0;
            for (double weight : weights) total += weight;
            double pick = roll * total;
            int choice = 0;
            while (pick >= weights[choice] && choice < weights.length - 1) {
                pick -= weights[choice];
                choice++;
            }
            if (choice == 2) {
                // Smaller pools and then fewer tiers, until the water above really comes to the first lip, or no fan.
                int start = step.index() - before;
                while (tierPool > 3 && !reached(step, tiers, tierPool, start, xs, zs, width)) tierPool--;
                while (tiers > 2 && !reached(step, tiers, tierPool, start, xs, zs, width)) tiers--;
                if (!reached(step, tiers, tierPool, start, xs, zs, width)) choice = 0;
            }
            used[choice]++;
            boolean recess = drop >= 10 && extra < (theme == WatercourseTheme.TEMPERATE ? 0.5 : 0.4);
            switch (choice) {
                case 1 -> styled.add(step.with(Style.HORSESHOE, radius + 1, radius,
                        recess && before >= radius + 9 ? 2 : 0));
                case 2 -> styled.addAll(fan(step, tiers, tierPool, xs, zs, level, width));
                case 3 -> styled.add(step.with(Style.VEIL, width + 1.0F + broad + 2.0F * (float) extra, 0,
                        drop >= 14 ? 4 : 3));
                case 4 -> styled.add(step.with(Style.SLOT, Math.max(1.0F, width - 0.5F), 0, 0));
                default -> styled.add(theme.broadCurtains()
                        ? step.with(Style.CURTAIN, Math.min(cap + 2.0F, width + 2.5F + broad + 2.0F * (float) extra),
                                0, drop >= 14 ? 3 : drop >= 8 ? 2 : 0)
                        : step.with(Style.CURTAIN, Math.min(cap, width + 1.5F + broad + 2.0F * (float) extra), 0,
                                recess ? 2 + (int) (extra * 5) % 2 : 0));
            }
        }
        return DesertFalls.broaden(styled, themes, half, river, terrain.seed());
    }

    /** Marks the small drops that belong to a run of three or more close together. */
    private static boolean[] terraces(List<Step> steps) {
        boolean[] terrace = new boolean[steps.size()];
        int start = 0;
        for (int k = 1; k <= steps.size(); k++) {
            boolean continues = k < steps.size() && steps.get(k).drop() <= 2 && steps.get(k - 1).drop() <= 2
                    && steps.get(k).index() - steps.get(k - 1).index() <= TERRACE_GAP;
            if (continues) continue;
            if (k - start >= 3 && steps.get(start).drop() <= 2) {
                for (int m = start; m < k; m++) terrace[m] = true;
            }
            start = k;
        }
        return terrace;
    }

    /** Whether the ground rises well above a step's lip on both sides, so its fall can run between sheer walls. */
    private static boolean walled(Step step, float[] xs, float[] zs, float width, int rise,
                                  WatercourseTerrain terrain) {
        int i = Math.max(0, step.index() - 2);
        int from = Math.max(0, i - 3);
        double dx = xs[i] - xs[from];
        double dz = zs[i] - zs[from];
        double length = Math.hypot(dx, dz);
        if (length < 1.0E-3) return false;
        double reach = width + 4;
        for (int side = -1; side <= 1; side += 2) {
            int x = (int) Math.floor(xs[i] - dz / length * reach * side);
            int z = (int) Math.floor(zs[i] + dx / length * reach * side);
            if (terrain.floor(x, z) < step.above() + rise) return false;
        }
        return true;
    }

    /** Path points of the upper water a fan needs before the line of its first lip. */
    private static final int FAN_LEAD = 2;

    /**
     * Whether the water above a fan would come to its first lip. The lines of the tiers lie a set way apart along one
     * axis. A course that runs slanting, or bends just before the fall, gets there later than the path points between
     * tiers tell, and may start or pass the end of the lip on the lower side of it: then rock parts the upper water
     * from the fall, which seems to spring from the ground.
     *
     * @param start the first path point of the water above
     */
    private static boolean reached(Step step, int tiers, int tierPool, int start, float[] xs, float[] zs, float width) {
        int line = step.line() - step.sign() * (tiers - 1) * tierPool;
        int index = step.index() - (tiers - 1) * tierPool;
        double edge = step.sign() > 0 ? line : line + 1;
        for (int i = step.index(); i >= start; i--) {
            double along = step.sign() * ((step.alongX() ? xs[i] : zs[i]) - edge);
            if (along > 0) continue;
            double across = (step.alongX() ? zs[i] : xs[i]) - (step.alongX() ? zs[index] : xs[index]);
            return i - start >= FAN_LEAD && Math.abs(across) <= 1.5F * width;
        }
        return false;
    }

    /**
     * Splits a tall step into tiers that end at the original lip. The water above the step is lowered tier by tier,
     * so the fan is cut into the ground above it, and the lines stay straight and parallel.
     */
    private static List<Step> fan(Step step, int tiers, int tierPool, float[] xs, float[] zs, int[] level,
                                  float width) {
        int drop = step.drop();
        List<Step> result = new ArrayList<>();
        int water = step.above();
        int previousLine = Integer.MIN_VALUE;
        for (int t = 0; t < tiers; t++) {
            int index = step.index() - (tiers - 1 - t) * tierPool;
            int line = step.line() - step.sign() * (tiers - 1 - t) * tierPool;
            int part = drop / tiers + (t < drop % tiers ? 1 : 0);
            int next = t == tiers - 1 ? step.below() : water - part;
            if (previousLine != Integer.MIN_VALUE && step.sign() * (line - previousLine) < 2) {
                return List.of(step.with(Style.CURTAIN, width + 2.0F, 0, 0));
            }
            previousLine = line;
            int stop = t == tiers - 1 ? step.index() : index + tierPool;
            for (int i = index; i < stop; i++) level[i] = next;
            float lip = width + 0.5F + 1.5F * t;
            result.add(new Step(index, step.alongX(), step.sign(), line,
                    step.alongX() ? zs[index] : xs[index], water, next, Style.FAN, lip, 0, 0,
                    t == tiers - 1 ? step.plunge() : 2));
            water = next;
        }
        return result;
    }

    /** Widens and deepens the water around each step for its style, and marks the stretches between sheer walls. */
    private static void shapeSteps(List<Step> steps, float[] half, int[] depth, boolean[] slot,
                                   WatercourseTheme[] theme, boolean river) {
        int count = half.length;
        float[] stream = half.clone();
        for (int k = 0; k < steps.size(); k++) {
            Step step = steps.get(k);
            int i = step.index();
            float width = stream[Math.min(i, count - 1)];
            int next = k + 1 < steps.size() ? steps.get(k + 1).index() : count;
            int drop = step.drop();
            switch (step.style()) {
                case CHASM -> SavannaFalls.spread(step, half, depth, slot, next);
                case BOWL -> {
                    // PunchbowlFalls.spread does this once the falls around it have their pools.
                }
                case TERRACE -> {
                    if (step.form() != null && step.lip() > width) approach(step, half, 6, step.lip());
                    // A wide, shallow pool from this lip to the next.
                    for (int j = i; j < Math.min(next, count); j++) {
                        half[j] = Math.max(half[j], step.lip());
                        depth[j] = 1;
                    }
                }
                case SLOT -> {
                    int end = Math.min(count, Math.max(i + SLOT_RUN, Math.min(next, i + GORGE_SPAN)));
                    for (int j = Math.max(0, i - SLOT_RUN); j < end; j++) slot[j] = true;
                    pool(step, half, depth, width, Math.min(8, 3 + drop / 3), 0);
                }
                default -> {
                    if (step.lip() > width) approach(step, half, step.style() == Style.HORSESHOE
                            ? step.radius() + step.recess() + 4 : 4 + step.recess(),
                            step.style() == Style.HORSESHOE ? step.radius() + 1 + step.recess() : step.lip());
                    // Below an alpine fall the pool spreads into a tarn before the next tier.
                    boolean tarn = theme[i].tarns() && drop >= 4;
                    if (drop >= 4 || step.style() != Style.CASCADE) {
                        pool(step, half, depth, width, Math.min(river ? 20 : 14, 4 + drop / 2) + (tarn ? 6 : 0),
                                tarn ? 2.5F : 0);
                        BasaltFalls.basin(theme[i], step, half, next);
                        DesertFalls.basin(theme[i], step, half, slot, next, river);
                    }
                }
            }
        }
        // Water behind a recess stays shallow, so its roof can be thick enough to stand.
        for (Step step : steps) {
            if (step.recess() <= 0) continue;
            int reach = step.style() == Style.HORSESHOE ? step.radius() + step.recess() + 2 : step.recess() + 2;
            for (int j = Math.max(0, step.index() - reach); j < step.index(); j++) depth[j] = Math.min(depth[j], 2);
        }
    }

    /** Widens the water just above a lip to the lip's width, tapering in from upstream. */
    private static void approach(Step step, float[] half, int length, float lip) {
        int i = step.index();
        for (int j = Math.max(0, i - length); j < i; j++) {
            float near = Math.min(1.0F, (float) (length - (i - j)) / 3 + 0.34F);
            half[j] = Math.max(half[j], half[j] + (lip - half[j]) * near);
        }
    }

    /** A plunge pool below a lip, as wide as the lip at first, narrowing back to the stream. */
    private static void pool(Step step, float[] half, int[] depth, float width, int length, float extra) {
        int i = step.index();
        int count = half.length;
        float lip = (step.style() == Style.HORSESHOE ? step.radius() + 1 : step.lip()) + extra;
        int full = (step.style() == Style.HORSESHOE ? step.radius() + 1 : 2) + (int) extra;
        for (int j = i; j < Math.min(count, i + length); j++) {
            float fade = j - i < full ? 1.0F : 1.0F - (float) (j - i - full) / Math.max(1, length - full);
            half[j] = Math.max(half[j], width + (lip + 0.5F - width) * fade);
            if (j - i < Math.max(full, length * 2 / 3)) depth[j] = Math.max(depth[j], step.plunge());
        }
    }

    /** Rounds the lattice path's corners by corner cutting, keeping both ends in place. */
    private static List<double[]> smooth(List<Node> nodes) {
        List<double[]> path = new ArrayList<>();
        for (Node node : nodes) path.add(new double[]{node.x() + 0.5, node.z() + 0.5});
        for (int pass = 0; pass < 2; pass++) {
            List<double[]> next = new ArrayList<>();
            next.add(path.getFirst());
            for (int i = 0; i < path.size() - 1; i++) {
                double[] a = path.get(i);
                double[] b = path.get(i + 1);
                next.add(new double[]{0.75 * a[0] + 0.25 * b[0], 0.75 * a[1] + 0.25 * b[1]});
                next.add(new double[]{0.25 * a[0] + 0.75 * b[0], 0.25 * a[1] + 0.75 * b[1]});
            }
            next.add(path.getLast());
            path = next;
        }
        return path;
    }

    /** Points one block apart along a path. */
    private static List<double[]> resample(List<double[]> path) {
        List<double[]> points = new ArrayList<>();
        points.add(path.getFirst());
        double carried = 0;
        for (int i = 0; i < path.size() - 1; i++) {
            double[] a = path.get(i);
            double[] b = path.get(i + 1);
            double length = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double t = 1.0 - carried;
            while (t <= length) {
                double f = t / length;
                points.add(new double[]{a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f});
                t += 1.0;
            }
            carried = length - (t - 1.0);
        }
        return points;
    }

    private static final long SHORE_SALT = 0x53686F7265536861L;
    private static final long WANDER_SALT = 0x57616E6465725368L;
    /** The narrowest a channel gets, as half its width. */
    private static final float LEAST_HALF = 1.0F;
    /** How far single blocks of a shore stand in or out of its line. */
    private static final float RAGGED_SHORE = 0.5F;
    /** Path points between the places a shore swells or narrows. */
    private static final double SHORE_LENGTH = 6;
    /** Path points beside a lip where the shores keep their width, and over which they come loose from it. */
    private static final int LIP_CALM = 2;
    private static final float LIP_EASE = 4;

    /**
     * Lets each shore swell and narrow on its own along the course. The shores by a lip, by other water and around a
     * sinkhole stay where they are.
     *
     * @param first the first point that may change
     * @param calm  how many points at the end may not
     */
    private static float[][] shores(float[] half, List<Step> steps, int first, int calm, long seed) {
        int count = half.length;
        float[][] shore = new float[2][count];
        for (int i = first; i < count - calm; i++) {
            float loose = Math.min(1, Math.min(first == 0 ? LIP_EASE : i - first, count - calm - i) / LIP_EASE);
            for (Step step : steps) {
                int before = LIP_CALM + (step.style() == Style.HORSESHOE ? step.radius() + step.recess() : step.recess());
                int away = i < step.index() ? step.index() - i - before : i - step.index() - LIP_CALM;
                loose = Math.min(loose, Math.max(0, away) / LIP_EASE);
            }
            if (loose <= 0) continue;
            float swing = Math.min(2.2F, 0.5F + 0.3F * half[i]);
            for (int side = 0; side < 2; side++) {
                double drift = 0.15 + WatercourseBanks.noise(seed + side, i / SHORE_LENGTH, 0);
                shore[side][i] = (float) Math.max(LEAST_HALF - half[i], loose * swing * drift);
            }
        }
        return shore;
    }

    /** How far a brook and a river may stray from their planned line, and path points between their bends. */
    private static final double BROOK_STRAY = 4.5;
    private static final double RIVER_STRAY = 8;
    private static final double BROOK_BEND = 13;
    private static final double RIVER_BEND = 24;
    /** Path points at either end over which a course keeps to its line. */
    private static final int STRAY_EASE = 16;
    /** Path points between the readings of how steep the land beside a course is. */
    private static final int STRAY_SPACING = 6;

    /**
     * Gives long straight stretches gentle bends. A plan runs between points of a coarse lattice, so left alone it
     * crosses level land in ruled lines. Bends are smaller where the land falls away to one side, where they would
     * lead the water off its slope, and where the course already turns. Both ends stay where they are.
     */
    private static List<double[]> wander(List<double[]> path, Watercourse course, WatercourseTerrain terrain) {
        int count = path.size();
        if (count < 2 * STRAY_EASE) return path;
        boolean river = course.cell().region();
        double most = river ? RIVER_STRAY : BROOK_STRAY;
        double bend = river ? RIVER_BEND : BROOK_BEND;
        long seed = WatercoursePlanner.mix(terrain.seed() ^ WANDER_SALT ^ course.cell().salt(), course.cell().x(),
                course.cell().z());
        // Some courses wriggle in short turns and others drift in longer ones.
        double tight = new java.util.SplittableRandom(seed).nextDouble();
        bend *= 1.05 - 0.5 * tight;
        most *= 1 - 0.35 * tight;
        // How freely the course bends at every few points, eased between them.
        double[] free = new double[count / STRAY_SPACING + 2];
        double[][] across = new double[count][];
        for (int i = 0; i < count; i++) {
            double[] a = path.get(Math.max(0, i - STRAY_SPACING));
            double[] b = path.get(Math.min(count - 1, i + STRAY_SPACING));
            double length = Math.max(1.0E-3, Math.hypot(b[0] - a[0], b[1] - a[1]));
            across[i] = new double[]{-(b[1] - a[1]) / length, (b[0] - a[0]) / length};
        }
        for (int s = 0; s < free.length; s++) {
            int i = Math.min(count - 1, s * STRAY_SPACING);
            double[] point = path.get(i);
            double[] before = across[Math.max(0, i - 10)];
            double[] after = across[Math.min(count - 1, i + 10)];
            double straight = Math.clamp((before[0] * after[0] + before[1] * after[1] - 0.6) / 0.35, 0.0, 1.0);
            double reach = most + 1;
            int tilt = terrain.floor((int) Math.floor(point[0] + across[i][0] * reach),
                    (int) Math.floor(point[1] + across[i][1] * reach))
                    - terrain.floor((int) Math.floor(point[0] - across[i][0] * reach),
                    (int) Math.floor(point[1] - across[i][1] * reach));
            free[s] = (0.35 + 0.65 * straight) / (1 + Math.abs(tilt) / (1.2 * reach));
        }
        List<double[]> bent = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double t = (double) i / STRAY_SPACING;
            int s = (int) t;
            double loose = free[s] + (free[s + 1] - free[s]) * (t - s);
            loose *= WatercourseBanks.fade(Math.clamp(Math.min(i, count - 1 - i) / (double) STRAY_EASE, 0.0, 1.0));
            double off = most * loose * Math.clamp(1.5 * WatercourseBanks.noise(seed, i / bend, 0), -1.0, 1.0);
            double[] point = path.get(i);
            bent.add(new double[]{point[0] + across[i][0] * off, point[1] + across[i][1] * off});
        }
        return resample(bent);
    }

    private static boolean water(WatercourseTerrain terrain, double[] point) {
        return terrain.water(blockX(point), blockZ(point));
    }

    private static int blockX(double[] point) {
        return (int) Math.floor(point[0]);
    }

    private static int blockZ(double[] point) {
        return (int) Math.floor(point[1]);
    }

    boolean intersects(int minX, int minZ, int maxX, int maxZ) {
        if (sea != null) return sea.covers(minX, minZ, maxX, maxZ);
        if (lowX0 <= maxX && minX <= lowX1 && lowZ0 <= maxZ && minZ <= lowZ1) return true;
        if (this.minX > maxX || minX > this.maxX || this.minZ > maxZ || minZ > this.maxZ) return false;
        if (source != null && source.reaches(minX, minZ, maxX, maxZ)) return true;
        if (great != null && great.minX <= maxX && minX <= great.maxX && great.minZ <= maxZ && minZ <= great.maxZ) return true;
        if (tiered != null && tiered.minX <= maxX && minX <= tiered.maxX && tiered.minZ <= maxZ && minZ <= tiered.maxZ) return true;
        if (swallow != null && swallow.x() - swallow.reach() <= maxX && minX <= swallow.x() + swallow.reach()
                && swallow.z() - swallow.reach() <= maxZ && minZ <= swallow.z() + swallow.reach()) return true;
        if (spiral != null && spiral.minX <= maxX && minX <= spiral.maxX && spiral.minZ <= maxZ && minZ <= spiral.maxZ) return true;
        if (colossal != null && colossal.covers(minX, minZ, maxX, maxZ)) return true;
        if (circle != null) return true;
        if (keyhole != null && keyhole.covers(minX, minZ, maxX, maxZ)) return true;
        for (int bx = Math.floorDiv(minX, BUCKET); bx <= Math.floorDiv(maxX, BUCKET); bx++) {
            for (int bz = Math.floorDiv(minZ, BUCKET); bz <= Math.floorDiv(maxZ, BUCKET); bz++) {
                if (buckets.containsKey(WatercourseTerrain.key(bx, bz))) return true;
            }
        }
        return false;
    }

    /** The water level the course is carved at in a column, as a course joining it there must meet it. */
    int levelAt(int x, int z) {
        if (great != null && great.upper(x, z)) return great.above;
        if (tiered != null && tiered.water(x, z) != Integer.MIN_VALUE) return tiered.water(x, z);
        if (spiral != null && spiral.wet(x, z)) return spiral.levelAt(x, z);
        if (circle != null) return circle.above;
        if (sea != null) return sea.level;
        int at = closest(x, z);
        return spot(at, (int) Math.floor(xs[at]), (int) Math.floor(zs[at])).level();
    }

    /** The path point closest to a column, however far away. */
    private int closest(int x, int z) {
        int best = 0;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            double distance = Math.hypot(xs[i] - x - 0.5, zs[i] - z - 0.5);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    /** Whether a column lies in the shaft a course drains down into a cave. */
    boolean sinkAt(int x, int z) {
        return sink != null && sink.contains(x, z);
    }

    /** The path point nearest a column, or null when the column is beyond the banks. */
    Probe nearest(int x, int z) {
        if (circle != null) return circle.nearest(x, z);
        if (sea != null) return sea.nearest(x, z);
        Probe stream = nearestStream(x, z);
        if (great != null) return great.nearest(stream, x, z);
        if (tiered != null) return tiered.nearest(stream, x, z);
        if (spiral != null) stream = spiral.nearest(stream, x, z);
        if (swallow != null) stream = swallow.nearest(stream, x, z, count - 1);
        if (stream != null && stream.source()) return stream;
        if (colossal != null) return colossal.nearest(stream, x, z);
        if (keyhole != null) return keyhole.nearest(stream, x, z);
        if (source == null) return stream;
        double inside = source.around(x, z);
        return inside > bank + BEYOND || stream != null && stream.inside() <= inside ? stream : new Probe(0, inside, true);
    }

    private Probe nearestStream(int x, int z) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return null;
        int[] near = buckets.get(WatercourseTerrain.key(Math.floorDiv(x, BUCKET), Math.floorDiv(z, BUCKET)));
        if (near == null) return null;
        double cx = x + 0.5;
        double cz = z + 0.5;
        int best = -1;
        double bestDistance = Double.MAX_VALUE;
        for (int i : near) {
            double dx = xs[i] - cx;
            double dz = zs[i] - cz;
            double distance = dx * dx + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        double inside = Math.sqrt(bestDistance) - half[best];
        if (shore != null && inside < bank + BEYOND + widestShore) inside -= shore(best, x, z);
        if (twin != null) inside = twin.clip(best, x, z, inside);
        LongRivers.Lake lake = lakes.isEmpty() ? null : lake(best);
        if (lake != null) inside = Math.min(inside, lake.inside(x, z));
        Step fall = savanna(best);
        Probe own = fall == null || fall.style() != Style.CHASM ? null : fall.form().probe(fall.index(), inside, x, z);
        if (own != null) {
            best = own.index();
            inside = own.inside();
        }
        if (bowled != null) {
            Probe pool = bowled.bowl().probe(bowled.index(), best, inside, x, z);
            if (pool != null) return pool.inside() <= bankAt(pool.index()) ? pool : null;
        }
        if (inside <= -ISLAND_CHANNEL) {
            double land = onIsland(x, z);
            if (land <= 0 && fall != null) land = SavannaFalls.onIsle(fall, x, z);
            if (land > 0) inside = land;
        }
        return inside <= bankAt(best) ? new Probe(best, inside, false) : null;
    }

    /** The savanna fall a path point lies near enough to for its form to matter, or null. */
    private Step savanna(int index) {
        for (Step step : savanna) {
            int way = index - step.index();
            if (way >= -step.form().reach() - 8 && way <= step.form().after()) return step;
        }
        return null;
    }

    /**
     * How far the banks beside path point {@code index} reach. They draw in towards water the terrain already has,
     * where the land lies low anyway and every column of theirs has to be told apart from that water.
     */
    double bankAt(int index) {
        if (bank <= NEAR_BANK) return bank;
        int left = outletSurface == Integer.MIN_VALUE ? count : count - 1 - index;
        if (course.source().type() == SourceType.OVERFLOW) left = Math.min(left, index);
        return NEAR_BANK + (bank - NEAR_BANK) * Math.clamp((left - END_WINDOW) / (double) END_WINDOW, 0.0, 1.0)
                + BEYOND * Math.clamp((left - 2 * END_WINDOW) / (double) END_WINDOW, 0.0, 1.0) - (tight == null ? 0 : tight[index]);
    }

    /** How far beyond the usual width the water reaches at a column nearest path point {@code index}. */
    private double shore(int index, int x, int z) {
        double reach = reach(index, x, z);
        return reach == 0 ? 0 : Math.max(LEAST_HALF - half[index],
                reach + RAGGED_SHORE * WatercourseBanks.noise(seed ^ SHORE_SALT, x / 2.7, z / 2.7));
    }

    /** The same without the ragged edge. */
    private double reach(int index, int x, int z) {
        int a = Math.max(0, index - 2);
        int b = Math.min(count - 1, index + 2);
        double side = (xs[b] - xs[a]) * (z + 0.5 - zs[index]) - (zs[b] - zs[a]) * (x + 0.5 - xs[index]);
        return shore[side >= 0 ? 0 : 1][index];
    }

    /**
     * What the course makes of a column nearest path point {@code index}. Near steps the level follows each step's lip
     * rather than the nearest point, so lips are straight or, for a horseshoe, round.
     */
    Spot spot(int index, int x, int z) {
        return spot(index, x, z, Double.NaN);
    }

    /** The same with the bed as it lies {@code inside} the water's edge, not just as deep as the course is there. */
    Spot spot(int index, int x, int z, double inside) {
        int result = level[index];
        boolean started = false;
        Step passed = null;
        Step ahead = null;
        for (Step step : steps) {
            if (step.index() < index - window) continue;
            if (step.index() > index + window) break;
            if (slide != null && slide.parts(index, step.index())) continue;
            if (!started) {
                result = step.above();
                started = true;
            }
            if (!below(step, index, x, z)) {
                ahead = step;
                break;
            }
            result = step.below();
            passed = step;
        }
        int water = Double.isNaN(inside) || inside > 0 ? depth[index] : depthAt(index, x, z, inside, passed, ahead);
        // A horseshoe's pool reaches back above its lip, and is as deep there as below it.
        if (floor == null && passed != null && index < passed.index()) water = Math.max(water, passed.plunge());
        // The bed rises towards a lip, so the pool above it is held by rock.
        if (ahead != null) water = Math.min(water, WatercourseRims.depth(ahead, x, z, seed));
        Step recess = ahead != null && ahead.recessed(x, z) ? ahead : null;
        return new Spot(result, water, sheer[index], recess);
    }

    /** How far from its line a course needs its water to stay in one piece. */
    private static final double THREAD = 1.5;

    /**
     * Whether a column lies on the line the course itself takes on its way to a step. A course that bends close above
     * a fall can pass beside the end of its lip, where no rock may stand.
     */
    boolean onItsWay(Step step, int x, int z) {
        int from = Math.max(0, step.index() - window);
        for (int i = from; i <= step.index(); i++) {
            if (Math.hypot(xs[i] - x - 0.5, zs[i] - z - 0.5) < THREAD) return true;
        }
        return false;
    }

    /** The rock that leans out over the pools of falls in a jungle, by the index of their steps. */
    final java.util.Map<Integer, java.util.Optional<JungleFalls.Brow>> brows = new java.util.concurrent.ConcurrentHashMap<>();

    /** What {@link WatercourseRims} leaves open of each lip. */
    final java.util.Map<Step, WatercourseRims.Spill> spills = new java.util.concurrent.ConcurrentHashMap<>();

    /** The next step down from a column nearest path point {@code index}, or null when it lies below them all. */
    Step ahead(int index, int x, int z) {
        for (Step step : steps) {
            if (step.index() < index - window) continue;
            if (step.index() > index + window) break;
            if (slide != null && slide.parts(index, step.index())) continue;
            if (!below(step, index, x, z)) return step;
        }
        return null;
    }

    /** How far past the ends of a lip its straight line still parts the upper water from the lower. */
    private static final double LIP_END = 1.5;

    /** Path points beyond a lip's own reach up to which its line decides which water a column takes. */
    private static final int LIP_SPAN = 4;

    /**
     * Whether a column nearest path point {@code index} takes the water level below a step. The line of a lip has no
     * ends, so it decides only near the lip, both along the course and across it. Further off the path does. Otherwise
     * a course that bends back across the line would be cut off there from the water before it, and a pool wider than
     * its lip would drain over the line a second time, in a sheet of its own with thin rock left between the two.
     */
    private static boolean below(Step step, int index, int x, int z) {
        int way = index - step.index();
        if (step.style() == Style.CHASM) return Math.abs(way) <= step.form().span() ? step.lower(x, z) : way > 0;
        if (step.style() == Style.BOWL) return way >= 0 || step.lower(x, z);
        if (Math.abs(way) > span(step)) return way > 0;
        return Math.abs(step.across(x, z)) <= step.lip() + LIP_END ? step.lower(x, z) : way >= 0;
    }

    /** How many path points on either side of a step its lip decides which water a column takes. */
    private static double span(Step step) {
        if (step.style() == Style.CHASM) return step.form().straight();
        return LIP_SPAN + (step.style() == Style.HORSESHOE ? step.radius() + step.recess()
                : step.lip() + Math.max(0, step.bow()));
    }

    /** Path points over which a straightened stretch goes back to the bends of the course. */
    private static final int STRAIGHT_EASE = 10;
    /** How many path points in a row have to lie above a lip again for the course to have crossed it twice. */
    private static final int BACK = 2;

    /**
     * The first step whose lip the course crosses more than once, or null. A bend close to a wide lip can lead back
     * over its line, where the water would have to climb to the level above the fall again.
     */
    private static Step crossed(List<Step> steps, float[] xs, float[] zs) {
        for (Step step : steps) {
            int span = (int) Math.ceil(span(step));
            boolean passed = false;
            int back = 0;
            for (int i = Math.max(0, step.index() - span); i <= Math.min(xs.length - 1, step.index() + span); i++) {
                boolean below = below(step, i, (int) Math.floor(xs[i]), (int) Math.floor(zs[i]));
                back = passed && !below ? back + 1 : 0;
                if (back >= BACK) return step;
                passed |= below;
            }
        }
        return null;
    }

    /** Whether a course would cross the lip of a step at one of its points more than once. */
    static boolean crosses(Step step, float[] xs, float[] zs) {
        return crossed(List.of(step), xs, zs) != null;
    }

    /** This brook with other pools and steps in some stretches, which begin and end at the levels it has there. */
    WatercourseShape laid(List<CherryFalls.Lay> lays) {
        int[] level = this.level.clone();
        float[] half = this.half.clone();
        int[] depth = this.depth.clone();
        boolean[] slot = this.slot.clone();
        WatercourseTheme[] theme = this.theme.clone();
        float[][] shore = {this.shore[0].clone(), this.shore[1].clone()};
        float[] lean = floor.lean();
        List<Step> steps = new ArrayList<>(this.steps);
        List<WatercourseReaches.Island> islands = new ArrayList<>(this.islands);
        for (CherryFalls.Lay lay : lays) {
            steps.removeIf(step -> step.index() > lay.from() && step.index() <= lay.to());
            steps.addAll(lay.steps());
            islands.removeIf(island -> {
                int at = closest((int) Math.floor(island.x()), (int) Math.floor(island.z()));
                return at >= lay.from() - 6 && at < lay.to() + 6;
            });
            for (int i = lay.from(); i < lay.to(); i++) {
                int k = i - lay.from();
                // Its ends are as wide as the brook they go over into.
                float much = Math.min(1, (Math.min(k, lay.to() - 1 - i) + 0.5F) / 5);
                level[i] = lay.level()[k];
                half[i] += (lay.half()[k] - half[i]) * much;
                for (int side = 0; side < 2; side++) shore[side][i] += (lay.shore()[side][k] - shore[side][i]) * much;
                depth[i] = lay.depth()[k];
                for (Step step : this.steps) {
                    // The basin of a fall above and the lip of one below keep their room.
                    int way = i - step.index();
                    if (step.index() <= lay.from() && way < 4 + step.drop() / 2
                            || step.index() > lay.to() && -way < 5 + step.recess() + step.radius()) {
                        half[i] = Math.max(half[i], this.half[i]);
                        depth[i] = Math.max(depth[i], this.depth[i]);
                    }
                }
                slot[i] = false;
                lean[i] = 0;
                theme[i] = WatercourseTheme.CHERRY;
            }
        }
        steps.sort(java.util.Comparator.comparingInt(Step::index));
        var shape = new WatercourseShape(course, xs, zs, level, half, depth, steps, slot, theme, outletSurface, sink, shore, seed, source);
        shape.floor = floor.with(level, depth, lean);
        shape.islands = List.copyOf(islands);
        // A slide in one of the stretches is gone with them.
        if (slide != null && lays.stream().noneMatch(lay -> lay.from() < slide.to && slide.from < lay.to())) shape.slide = slide;
        shape.ponds = ponds;
        shape.hot = hot;
        // Every chunk the new banks reach has to know of the brook from the old ones.
        float[] tight = new float[count];
        int reach = window - 3 + BEYOND;
        for (CherryFalls.Lay lay : lays) {
            for (int i = lay.from(); i < lay.to(); i++) {
                tight[i] = (float) Math.max(0, half[i] + Math.max(shore[0][i], shore[1][i]) + RAGGED_SHORE + bankAt(i) - reach);
            }
        }
        shape.tight = tight;
        return shape;
    }

    /** The same path without bends around one of its points. */
    private static List<double[]> straightened(List<double[]> path, int at, int reach) {
        int from = Math.max(0, at - reach);
        int to = Math.min(path.size() - 1, at + reach);
        double[] a = path.get(from);
        double[] b = path.get(to);
        List<double[]> straight = new ArrayList<>(path);
        for (int i = from + 1; i < to; i++) {
            double t = (double) (i - from) / (to - from);
            double[] point = path.get(i);
            double much = WatercourseBanks.fade(Math.clamp(Math.min(i - from, to - i) / (double) STRAIGHT_EASE, 0.0, 1.0));
            straight.set(i, new double[]{point[0] + (a[0] + (b[0] - a[0]) * t - point[0]) * much,
                    point[1] + (a[1] + (b[1] - a[1]) * t - point[1]) * much});
        }
        return resample(straight);
    }

    /** Path points over which a slot's walls ease into slopes. */
    private static final int SHEER_EASE = 4;

    private static float[] sheer(boolean[] slot) {
        float[] sheer = new float[slot.length];
        for (int i = 0; i < slot.length; i++) {
            if (!slot[i]) continue;
            int near = SHEER_EASE;
            for (int d = 1; d < SHEER_EASE && near == SHEER_EASE; d++) {
                if (i >= d && !slot[i - d] || i + d < slot.length && !slot[i + d]) near = d;
            }
            sheer[i] = (float) near / SHEER_EASE;
        }
        return sheer;
    }

    /** How far along the path a bank may lie from where the straight line of a lip would put it. */
    private static final double LIP_LINE = 3;
    /** How far beyond the end of a lip the ground beside it follows its line all the same. */
    private static final double LIP_SIDE = 8;
    /** How steeply the rock beside a fall rises from its pool, in blocks up for each one away. */
    private static final double FACE = 2.2;
    private static final long FACE_SALT = 0x4661636546616C6CL;

    /**
     * What the ground beside a course goes by.
     *
     * @param level the water it belongs to
     * @param foot  how high the rock that holds the water above a fall reaches here
     * @param low   the height low ground is built up to
     * @param high  the height high ground is cut down to
     */
    record Bank(int level, double foot, double low, double high) {}

    /**
     * What a bank rises from. Away from falls that is the water beside it. Beside a fall the ground comes down from
     * the upper water to the lower in a slope of rock, broken by buttresses and hollows, instead of in a cliff along
     * the line of the lip. Past a bend that line would cut across ground beside other water, so the way along the
     * path has the last word on which side of a lip a bank lies.
     *
     * <p>That slope only tells rock at a fall and what lies under it how high the ground is held. The ground itself is
     * shaped to {@link #lie}, which has no line at the lip.
     *
     * @param excess how far the column lies from the water
     */
    Bank bank(WatercourseTerrain terrain, int index, int x, int z, double excess) {
        int water = level[index];
        double up = 0;
        double lower = 0;
        double jag = 2;
        boolean started = false;
        for (Step step : steps) {
            if (step.index() < index - window) continue;
            if (step.index() > index + window) break;
            if (slide != null && slide.parts(index, step.index())) continue;
            if (!started) water = step.above();
            started = true;
            double way = index + 0.5 - step.index();
            // Close to the end of a lip the water above it still stands beside the line, whatever the path does there.
            double end = Math.abs(step.across(x, z)) - step.lip() - LIP_END;
            // The arms of a horseshoe come down to its pool where they have no water left to hold.
            double past = Math.max(step.past(x, z), WatercourseRims.tip(this, step, x, z, seed));
            past = Math.clamp(past, way - LIP_LINE - Math.clamp(LIP_SIDE - end, 0.0, LIP_SIDE),
                    way + LIP_LINE);
            if (past > 0) water = step.below();
            double width = Math.min(8, 1.2 + step.drop() * 0.3) * (0.7 + 0.1 * Math.min(excess, 8));
            if (Math.abs(past) > 2 * width) continue;
            if (jag == 2) {
                jag = 0.65 * WatercourseBanks.noise(seed ^ FACE_SALT, x / 4.5, z / 4.5)
                        + 0.35 * WatercourseBanks.noise(seed ^ FACE_SALT + 1, x / 2.3, z / 2.3);
            }
            double down = WatercourseBanks.fade(Math.clamp((past + width * (1 + jag)) / (2 * width), 0.0, 1.0));
            // The water above a fall keeps firm ground beside it.
            if (past > 0) {
                up += step.drop() * (1 - down);
            } else {
                lower += step.drop() * down * Math.clamp((excess - 1) / 2, 0.0, 1.0);
            }
        }
        if (up > 0) {
            // The rock beside the pool stands back from it in ledges of uneven depth, however high the falls are.
            double back = 0.6 * WatercourseBanks.noise(seed ^ FACE_SALT + 2, x / 5.5, z / 5.5)
                    + 0.4 * WatercourseBanks.noise(seed ^ FACE_SALT + 3, x / 2.6, z / 2.6);
            up = Math.min(up, Math.max(0, FACE * excess * (1 + 0.6 * back) + 4 * back));
        }
        Lie lie = lie(terrain, water, x, z, excess);
        if (!lakes.isEmpty() && !started) lie = LongRivers.shore(lake(index), terrain, lie, x, z, excess, bankAt(index));
        lie = FallWalls.broken(terrain, lie, water, x, z, excess, bankAt(index));
        double low = lie.low();
        double most = lie.high();
        Step near = savanna(index);
        if (near != null) {
            double high = near.form().isle(near, x, z, near.past(x, z));
            if (high > 0) return new Bank(near.above(), near.above() + high, near.above() + high, near.above() + high);
            if (near.style() == Style.CHASM && water == near.below()) {
                double edge = near.form().edge(x, z);
                up = Math.max(up, edge);
                low = Math.max(low, water + edge);
                most = Math.max(Math.max(low, most), water + near.form().cliff(x, z, excess));
            }
        }
        if (land != null) {
            // Between the pool of a fall and other water just as high only a low spit is left, not a wall.
            double besides = besides(x, z, water);
            // It rises faster and faster away from that water, into the hill where there is one.
            double hill = Math.max(0, besides - SPIT / 2.0);
            double spit = water + SPIT_RISE * Math.min(excess, besides) + hill * hill * 1.2;
            for (Step step : steps) if (step.below() == water) spit = Math.min(spit, water + SPIT_RISE * excess + shut(step, x, z));
            spit = Math.max(low, spit);
            most = Math.min(most, spit);
            up = Math.min(up, Math.max(0, spit - water));
        }
        return new Bank(water, water + up - lower, low, most);
    }

    /** How far from water a spit between it and a fall's pool reaches, and how much it rises for each block. */
    private static final int SPIT = 8;
    private static final double SPIT_RISE = 0.45;

    /** How far the land in front of a fall lies open. */
    private static final int OPEN = 14;

    /** How much higher than a gentle bank the land may stand in the hollow a fall comes down into: nothing right in front of it. */
    private static double shut(Step step, int x, int z) {
        double past = step.past(x, z);
        if (past <= 0) return Double.MAX_VALUE;
        double lip = Math.max(0, 5 - past);
        double aside = Math.max(0, Math.abs(step.across(x, z)) - step.lip() - 3);
        double beyond = Math.max(0, past - OPEN);
        return 1.2 * lip * lip + 0.35 * aside * aside + 0.35 * beyond * beyond;
    }

    /** From where on the land in a hollow rises to what it was, and by how much a block it may fall from land that stays. */
    private static final int HOLLOW = 5;
    private static final double FALLS_OFF = 2.5;
    private static final int LOOK = 8;

    /**
     * How far land that stands in front of a fall comes down where the river itself stays as it was, or null where it
     * doesn't. Without this a spur there would end in a wall where the river's new banks do. A real hillside stays.
     */
    Bank hollow(WatercourseTerrain terrain, int index, int x, int z, double inside) {
        int ground = oldGround(x, z);
        double high = open(index, x, z, inside);
        if (high >= ground) return null;
        // Whatever water lies around it, and the ground that holds it, stays.
        high = Math.max(high, bank(terrain, index, x, z, Math.max(1, inside)).low());
        int water = Math.max(level[index], oldLevel[index]);
        for (int dx = -LOOK; dx <= LOOK; dx++) {
            for (int dz = -LOOK; dz <= LOOK; dz++) {
                int beside = oldWater(x + dx, z + dz);
                if (beside != RiverReader.DRY) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) <= 2) water = Math.max(water, beside);
                    continue;
                }
                int other = oldGround(x + dx, z + dz);
                double least = other - FALLS_OFF * Math.hypot(dx, dz);
                if (least <= high) continue;
                Probe probe = nearest(x + dx, z + dz);
                if (probe == null || kept(probe.index()) && open(probe.index(), x + dx, z + dz, probe.inside()) >= other) high = least;
            }
        }
        high = Math.max(high, water + 1);
        return high >= ground ? null : new Bank(level[index], level[index], level[index], high);
    }

    /** How high land in the hollow in front of a fall may stand. */
    private double open(int index, int x, int z, double inside) {
        double rise = Double.MAX_VALUE;
        for (Step step : steps) if (level[index] == step.below()) rise = Math.min(rise, shut(step, x, z));
        // The river's middle line may cross dry land where it turns.
        double excess = Math.max(1, inside);
        double edge = Math.max(0, excess - HOLLOW);
        return level[index] + 1 + SPIT_RISE * excess + rise + 1.2 * edge * edge;
    }

    /** How far a column of a finished river's bank lies from other water at the level its falls come down to. */
    private double besides(int x, int z, int water) {
        double nearest = Double.MAX_VALUE;
        if (water != level[count - 1]) return nearest;
        for (int dx = -SPIT; dx <= SPIT; dx++) {
            for (int dz = -SPIT; dz <= SPIT; dz++) {
                if (land.water(x + dx, z + dz) != water || dx * dx + dz * dz >= Math.min(nearest, SPIT * SPIT + 1)) continue;
                Probe probe = nearest(x + dx, z + dz);
                // Only water across the bank counts, not the pool on this side of it.
                if (probe == null || probe.inside() > BESIDE) nearest = dx * dx + dz * dz;
            }
        }
        return nearest == Double.MAX_VALUE ? nearest : Math.sqrt(nearest);
    }

    /**
     * What the water around a column allows its ground.
     *
     * @param low  how high it has to stand at least, to hold higher water in a slope and not in a wall
     * @param high how high it may stand at most
     */
    record Lie(double low, double high) {}

    /**
     * How high the ground may stand beside all the water around. Every stretch of water has a say of its own, by nothing
     * but how far it lies: no ground stands higher than a slope up from it, nor lower than a slope down from it. The
     * strictest one counts, so the ground beside water is never steeper than these slopes, whichever water is nearest.
     * What lies between the two slopes stays as it was.
     *
     * @param water  the level of the nearest water, and {@code excess} how far off that is
     */
    Lie lie(WatercourseTerrain terrain, int water, int x, int z, double excess) {
        float[] lift = lift(terrain);
        double more = 0;
        double most = WatercourseBanks.shore(water, excess);
        int[] near = buckets.get(WatercourseTerrain.key(Math.floorDiv(x, BUCKET), Math.floorDiv(z, BUCKET)));
        double low = water - WatercourseBanks.dyke(excess);
        double kept = water - WatercourseBanks.fall(excess, BANK + BEYOND);
        double high = Double.MAX_VALUE;
        if (near != null) {
            for (int i : near) {
                double away = Math.hypot(xs[i] - x - 0.5, zs[i] - z - 0.5) - extent(i, x, z);
                if (twin != null) away = twin.clip(i, x, z, away);
                double reach = bankAt(i);
                if (away > reach) continue;
                low = Math.max(low, level[i] - WatercourseBanks.dyke(away));
                kept = Math.max(kept, level[i] - WatercourseBanks.fall(away, reach));
                high = Math.min(high, level[i] + WatercourseBanks.rise(away, reach, lift[i]));
                more = Math.max(more, WatercourseBanks.close(excess, reach, lift[i]));
            }
        }
        if (source != null && source.reaches(x, z, x, z)) {
            int reach = BANK + BEYOND;
            double away = source.open(x, z, reach);
            if (away <= reach) {
                low = Math.max(low, source.level - WatercourseBanks.dyke(away));
                kept = Math.max(kept, source.level - WatercourseBanks.fall(away, reach));
                high = Math.min(high, source.level + WatercourseBanks.rise(away, reach, lift[0]));
                more = Math.max(more, WatercourseBanks.close(excess, reach, lift[0]));
            }
        }
        // Beside a fall the slope down from the upper water stays, although it lies high above the lower.
        high = Math.min(high, most + more);
        low = Math.min(low, most);
        return new Lie(low, Math.max(Math.max(low, Math.min(kept, most)), high));
    }

    /** See {@link #lift(WatercourseTerrain)}. Worked out when the first chunk needs it, the same in every thread. */
    private volatile float[] lift;

    /**
     * How much higher than a usual slope the land stands where the banks beside each path point end. Water that lies
     * deep in a hill needs steeper banks there, or they would end in a wall. Evened out along the path, so that the
     * banks don't change from one block to the next.
     */
    private float[] lift(WatercourseTerrain terrain) {
        float[] lift = this.lift;
        if (lift != null) return lift;
        lift = new float[count];
        if (!reworked()) {
            for (int i = 0; i < count; i += LIFT_SPACING) {
                double reach = bankAt(i);
                int land = Integer.MIN_VALUE;
                // All around, as the land behind a fall is what stands highest over the pool below it.
                for (int side = 0; side < LIFT_SIDES; side++) {
                    double angle = 2 * Math.PI * side / LIFT_SIDES;
                    double out = half[i] + reach;
                    land = Math.max(land, terrain.floor((int) Math.floor(xs[i] + Math.cos(angle) * out),
                            (int) Math.floor(zs[i] + Math.sin(angle) * out)));
                }
                lift[i] = (float) Math.max(0, land - level[i] - WatercourseBanks.rise(reach, reach, 0));
            }
            for (int i = 1; i < count; i++) lift[i] = Math.max(lift[i], lift[i - 1] - LIFT_EASE);
            for (int i = count - 2; i >= 0; i--) lift[i] = Math.max(lift[i], lift[i + 1] - LIFT_EASE);
        }
        this.lift = lift;
        return lift;
    }

    /** Path points from one place the height of the land beside the banks is looked up at to the next. */
    private static final int LIFT_SPACING = 4;
    private static final int LIFT_SIDES = 8;
    /** How much {@link #lift} may change from one path point to the next. */
    private static final float LIFT_EASE = 0.5F;

    /** How far the water of a path point reaches towards a column, but for the raggedness of its shore. */
    private double extent(int i, int x, int z) {
        if (shore == null) return half[i];
        int a = Math.max(0, i - 2);
        int b = Math.min(count - 1, i + 2);
        double side = (xs[b] - xs[a]) * (z + 0.5 - zs[i]) - (zs[b] - zs[a]) * (x + 0.5 - xs[i]);
        return Math.max(LEAST_HALF, half[i] + shore[side >= 0 ? 0 : 1][i]);
    }

    /** Whether the land has water of its own at the columns near either end, shared by every chunk that carves them. */
    private final java.util.concurrent.ConcurrentHashMap<Long, Boolean> endWater = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The surface of the water the terrain already has at a column near either end of the course, or
     * {@link Integer#MIN_VALUE} when it has none. Ground below the level of that water can still be dry, where higher
     * ground closes it in.
     */
    int existingWater(int index, int x, int z, WatercourseTerrain terrain) {
        int surface = index >= count - END_WINDOW ? outletSurface : course.source().y();
        // A course that ends in water of its own meets none, and reading the ground is slow.
        if (surface == Integer.MIN_VALUE) return Integer.MIN_VALUE;
        return endWater.computeIfAbsent(WatercourseTerrain.key(x, z), key -> terrain.floor(x, z) < surface
                && terrain.surface(x, z) >= surface) ? surface : Integer.MIN_VALUE;
    }

    private volatile WatercourseCoves coves;

    /** The dry low ground beside the water this course flows into, worked out when it is first carved. */
    WatercourseCoves coves(WatercourseTerrain terrain) {
        WatercourseCoves found = coves;
        if (found != null) return found;
        synchronized (this) {
            if (coves == null) coves = new WatercourseCoves(this, terrain, land == null ? outletSurface : Integer.MIN_VALUE);
            return coves;
        }
    }

    private volatile WatercourseBasins basins;

    /** The dry basins the course would leave beside its water, worked out when it is first carved. */
    WatercourseBasins basins(WatercourseTerrain terrain) {
        WatercourseBasins found = basins;
        if (found != null) return found;
        synchronized (this) {
            if (basins == null) basins = new WatercourseBasins(this, terrain);
            return basins;
        }
    }

    /** Whether a column lies in or beside water of the course that stands at a level. */
    boolean beside(int x, int z, int at) {
        if (circle != null) return circle.beside(x, z, at);
        if (sea != null) return sea.level == at && sea.nearest(x, z) != null;
        Probe probe = nearest(x, z);
        if (probe == null) return false;
        if (probe.source() && tiered != null) return tiered.beside(x, z) == at;
        if (probe.source() && swallow != null && swallow.owns(x, z)) return false;
        if (probe.source() && spiral != null && spiral.owns(x, z)) return spiral.wet(x, z) && spiral.levelAt(x, z) == at;
        if (probe.source() && colossal != null) return colossal.below == at && !colossal.upper(x, z);
        if (probe.source() && keyhole != null) return keyhole.beside(x, z, at);
        if (probe.source()) return great != null ? great.below == at && !great.upper(x, z) : source.level == at;
        return level[probe.index()] == at;
    }

    /** Whether the column at nearest point {@code index} may lie over water the terrain already has. */
    boolean nearEnd(int index) {
        return land == null && (index >= count - END_WINDOW
                || course.source().type() == SourceType.OVERFLOW && index < END_WINDOW);
    }

    int length() {
        return count;
    }
}
