package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The relief of a single fall, above or below ground: columns of rock at uneven depths and heights that the water
 * breaks over, notches bitten into its lip, dry noses that part it into strands, and rocks at its foot. It is drawn
 * anew for every fall from a seed of its own.
 *
 * <p>The rock is drawn first. Then the water is worked out block by block with the game's own rules for flowing water,
 * so what is written into the world is already at rest and never changes. Where water would leave the fall, or run
 * where nothing is known to hold it, the rock that sent it there is taken away and the water is worked out again.
 */
final class FallRelief {
    /** The lowest fall that gets a relief underground. */
    static final int LEAST = 3;
    /** The same above ground, where broad falls of two blocks are common. */
    static final int LOWEST = 2;

    /** What a fall is made of around its lip, column by column, before it has a relief. */
    static final class Site {
        final int x0;
        final int z0;
        final int width;
        final int length;
        /** The water levels above and below the fall. */
        final int above;
        final int below;
        /** Each column's water level, or {@link #DRY}. */
        final int[] water;
        /** The solid block under the water. */
        final int[] bed;
        /** The highest open block. */
        final int[] roof;
        /** The lowest and highest open block of a hollow under the bed; none where the first is the higher. */
        final int[] hollowLow;
        final int[] hollowHigh;
        /** For a column without water, the height up to which it holds water, or may be filled to hold it. */
        final int[] holds;
        /** Columns with water that must stay as they are. */
        final boolean[] fixed;
        /** Whether water of the lip that the relief cuts off from the pool behind it becomes rock. */
        boolean whole;
        /** Whether lava falls here, which runs less far and never makes new sources. */
        boolean lava;
        /** How often a fall is drawn anew until one drawing suits it; see {@link Draft#suits}. */
        int goes = 1;
        /** Whether this is a great horseshoe fall, which has a calm relief of its own. */
        boolean great;
        /** Whether the pool below is deeper than it is told here, so nothing may stand in it. */
        boolean deep;
        /** Whether this is a fall of a watercourse above ground, where rock should part the water and little lies loose. */
        boolean surface;

        Site(int x0, int z0, int width, int length, int above, int below) {
            this.x0 = x0;
            this.z0 = z0;
            this.width = width;
            this.length = length;
            this.above = above;
            this.below = below;
            int size = width * length;
            water = new int[size];
            bed = new int[size];
            roof = new int[size];
            hollowLow = new int[size];
            hollowHigh = new int[size];
            holds = new int[size];
            fixed = new boolean[size];
            java.util.Arrays.fill(water, DRY);
            java.util.Arrays.fill(roof, Integer.MAX_VALUE);
            java.util.Arrays.fill(hollowLow, 1);
            java.util.Arrays.fill(holds, below);
        }

        int at(int x, int z) {
            return (x - x0) * length + z - z0;
        }

        boolean inside(int x, int z) {
            return x >= x0 && z >= z0 && x < x0 + width && z < z0 + length;
        }
    }

    static final int DRY = Integer.MIN_VALUE;

    /**
     * How strongly a fall shows each part of a relief, from 0 for not at all to about 1.
     *
     * @param ledges how far its ledges stand out
     * @param notch  how much of its lip is bitten back
     * @param nose   how likely dry rock parts it
     * @param foot   how many rocks lie at its foot
     * @param humps  how much of its lip rounded humps of rock close, which part the water into strands
     * @param domes  how much of it runs down rounded domes of rock
     */
    record Taste(double ledges, double notch, double nose, double foot, double humps, double domes) {
        Taste(double ledges, double notch, double nose, double foot, double humps) {
            this(ledges, notch, nose, foot, humps, 0);
        }

        Taste(double ledges, double notch, double nose, double foot) {
            this(ledges, notch, nose, foot, 0);
        }
    }

    /**
     * What a relief makes of a column: the blocks from height {@code from} up. Everything below is as it was.
     *
     * @param hold how high ground beside this column has to stand above the pool, or {@link #DRY}
     * @param dry  whether no water runs here at all
     */
    record Face(int from, byte[] cells, int pool, int hold, boolean dry) {
        /** A column of rock standing in still water, at least as high as that. */
        static Face rock(int from, int top, int pool) {
            byte[] cells = new byte[top + 2 - from];
            for (int y = from; y <= top; y++) cells[y - from] = ROCK;
            return new Face(from, cells, pool, DRY, true);
        }

        /** A column of a fall that froze, with the gaps in it, over still water or ground. */
        static Face ice(int from, boolean[] ice, int pool) {
            byte[] cells = new byte[ice.length];
            for (int k = 0; k < ice.length; k++) cells[k] = ice[k] ? ROCK : OPEN;
            return new Face(from, cells, pool, DRY, false);
        }

        /** A ledge of rock right under a fall whose water breaks on it, one block deep, and runs off in front. */
        static Face ledge(int from, int rock, int top, int pool) {
            byte[] cells = new byte[top + 1 - from];
            for (int y = from; y <= top; y++) cells[y - from] = y <= rock ? ROCK : y <= pool ? WATER : y == top ? 7 : FALLING;
            return new Face(from, cells, pool, rock + 1, false);
        }

        /** The water that runs off such a ledge and falls into the pool in front of it. */
        static Face runoff(int top, int pool) {
            byte[] cells = new byte[top - pool];
            for (int y = pool + 1; y <= top; y++) cells[y - pool - 1] = y == top ? (byte) 7 : FALLING;
            return new Face(pool + 1, cells, pool, DRY, false);
        }

        private byte cell(int y) {
            return cells[y - from];
        }

        boolean covers(int y) {
            return y >= from && y < from + cells.length;
        }

        int top() {
            return from + cells.length - 1;
        }

        boolean rock(int y) {
            return covers(y) && cell(y) == ROCK;
        }

        boolean flows(int y) {
            return covers(y) && cell(y) > 0;
        }

        /** How strong flowing water is, from 1 to 7, or 8 where it falls. */
        int amount(int y) {
            return cell(y);
        }

        /** The highest rock, or {@link #DRY} where there is none. */
        int crest() {
            for (int y = top(); y >= from; y--) if (cell(y) == ROCK) return y;
            return DRY;
        }

        /** Adds what this column needs held beside it. */
        void held(List<int[]> ranges) {
            if (hold != DRY) ranges.add(new int[]{pool + 1, hold});
        }
    }

    private static final byte OPEN = 0;
    private static final byte ROCK = -1;
    private static final byte WATER = -2;
    private static final byte BANK = -3;
    /** Falling water; flowing water has its strength, from 1 to 7. */
    private static final byte FALLING = 8;

    private static final long SALT = 0x46616C6C52656C69L;
    private static final int[] DX = {1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 1, -1};
    /** How far the game looks for a way down for flowing water. */
    private static final int SLOPE = 4;
    /** How often rock that sends water astray is taken away before the fall is left plain. */
    private static final int TRIES = 12;
    /**
     * The same for a great fall. Its lip is so long that water goes astray somewhere in nearly every drawing, and a
     * few such places must not cost the whole fall its relief.
     */
    private static final int GREAT_TRIES = 36;
    /** The furthest any rock stands out from the face. */
    private static final int FURTHEST = 4;
    /** Columns kept as they are beside water of another level, so the reliefs of two falls never meet. */
    private static final int APART = 3;
    /** The least share of the foot of the lip that water has to run down. */
    private static final double WET = 0.74;
    /** The share under which a fall counts as closed. */
    private static final double CLOSED = 0.5;
    /** The share of a pool that rock may cut off from the fall. */
    private static final double DAMMED = 0.25;
    /** A taste for notches that leaves every lip whole. */
    private static final double UNBITTEN = -9;
    /** The highest fall that counts as low, and the least columns of its lip that make it a broad one. */
    private static final int LOW = 4;
    private static final int BROAD = 7;
    /** How likely each rock in the lip of a broad low fall is at least: it shows more there than anything on the face. */
    private static final double LOW_NOSE = 0.55;
    /** The widest share of a lip that may hang in one smooth pane where the fall is small, and where it is great. */
    private static final double PANE_SMALL = 0.6;
    private static final double PANE_GREAT = 0.45;
    /** How many columns of a lip there are to each strand at least, or the fall is too scattered. */
    private static final double STRAND_WIDTH = 2.6;
    /** The share of a lip that may stand dry, apart from the rocks that split the fall. */
    private static final double BARE = 0.18;
    /** How well a drawing suits its fall, from 0 to 1, to be taken without looking at others. */
    private static final double SUITS = 0.78;
    /** How little the fronts of two strands lie apart on average, in blocks, where they show as one pane. */
    private static final double EVEN = 0.3;
    /** How far they lie apart at least where they show as two strands. */
    private static final double UNEVEN = 0.6;
    /** Lips with fewer columns than this may hang in one pane. */
    private static final int NARROW = 4;
    /** The least columns of dry rock that may stand in the water by themselves. */
    private static final int HEAP = 3;
    /** How high, as a share of the fall, a rock has to stand to part it. */
    private static final double PARTING = 0.5;
    /** How far a single column may rise above what stands beside it. */
    private static final int SPUR = 3;

    private final Site site;
    private final int size;
    private final Face[] faces;

    private FallRelief(Site site, Face[] faces) {
        this.site = site;
        this.faces = faces;
        size = faces.length;
    }

    /** What the relief makes of a column, or null where it leaves it alone. */
    Face face(int x, int z) {
        return site.inside(x, z) ? faces[site.at(x, z)] : null;
    }

    /** How many columns of tall bare rock the water leaves standing in the fall. */
    int poles() {
        int poles = 0;
        for (Face face : faces) if (face != null && face.dry && face.crest() > site.below + 5) poles++;
        return poles;
    }

    /** The water levels the fall runs from and to. */
    int above() {
        return site.above;
    }

    int below() {
        return site.below;
    }

    /** Whether two reliefs, either of which may be missing, are the same block for block. */
    static boolean same(FallRelief a, FallRelief b) {
        if (a == null || b == null) return a == b;
        if (a.site.x0 != b.site.x0 || a.site.z0 != b.site.z0 || a.size != b.size) return false;
        for (int c = 0; c < a.size; c++) {
            Face one = a.faces[c];
            Face two = b.faces[c];
            if (one == null || two == null) {
                if (one != two) return false;
            } else if (one.from != two.from || one.hold != two.hold || one.dry != two.dry
                    || !java.util.Arrays.equals(one.cells, two.cells)) {
                return false;
            }
        }
        return true;
    }

    /** Where a fall's water really lands, once its relief is known. */
    static WaterfallEffects.Impact landing(java.util.Collection<java.util.Optional<FallRelief>> reliefs,
                                           WaterfallEffects.Impact impact) {
        var base = impact.base();
        for (var found : reliefs) {
            FallRelief relief = found.orElse(null);
            if (relief == null || relief.site.below != base.getY() - 1
                    || !relief.site.inside(base.getX(), base.getZ())) {
                continue;
            }
            var landing = relief.landing(base.getX(), base.getZ());
            if (landing != null) {
                return new WaterfallEffects.Impact(landing, impact.width(), impact.height(), impact.direction(), impact.cavern(),
                        impact.plume());
            }
        }
        return impact;
    }

    /** The falling block just above the pool nearest a place, for the spray and sound of the fall, or null. */
    private net.minecraft.core.BlockPos landing(int x, int z) {
        int best = -1;
        double nearest = Double.MAX_VALUE;
        for (int c = 0; c < size; c++) {
            Face face = faces[c];
            int y = site.below + 1;
            if (site.water[c] != site.below || face != null && (!face.flows(y) || face.amount(y) != FALLING
                    || !face.flows(y + 1) || face.amount(y + 1) != FALLING)) {
                continue;
            }
            if (face == null && !beside(site, c, site.above)) continue;
            double away = Math.hypot(site.x0 + c / site.length - x, site.z0 + c % site.length - z);
            if (away < nearest) {
                nearest = away;
                best = c;
            }
        }
        return best < 0 ? null
                : new net.minecraft.core.BlockPos(site.x0 + best / site.length, site.below + 1, site.z0 + best % site.length);
    }

    private static boolean beside(Site site, int c, int level) {
        for (int d = 0; d < 4; d++) {
            int n = next(site, c, d);
            if (n >= 0 && site.water[n] == level) return true;
        }
        return false;
    }

    private static int next(Site site, int c, int d) {
        int x = c / site.length + DX[d];
        int z = c % site.length + DZ[d];
        return x < 0 || z < 0 || x >= site.width || z >= site.length ? -1 : x * site.length + z;
    }

    /** Draws a relief for a fall, or returns null when it has no room for one. */
    static FallRelief of(Site site, Taste taste, long seed) {
        if (site.above - site.below < LOWEST) return null;
        if (site.great) return great(site, taste, seed);
        if (taste.humps > 0) {
            Face[] parted = parted(site, taste, seed);
            if (parted != null) return new FallRelief(site, parted);
            taste = new Taste(taste.ledges, taste.notch, taste.nose, taste.foot);
        }
        // Some drawings lose nearly all rock again because it sends water astray, others come out in too many pieces.
        FallRelief best = null;
        double most = -1;
        // Where all of them shut the pool in, a few more are drawn with nothing in the lip and at the foot.
        for (int go = 0; go < site.goes || go < 2 * site.goes && site.goes > 1 && most < 2; go++) {
            if (go == site.goes) taste = new Taste(taste.ledges * 0.7, UNBITTEN, 0, 0, 0, 0);
            // Where there is no room before the fall, only its lip can break it up, and rock there surely parts it.
            else if (site.surface && go == site.goes / 2) {
                taste = new Taste(taste.ledges, taste.notch + 0.5, taste.nose > 0 ? 1 : 0, taste.foot, 0, taste.domes);
            }
            Draft[] last = new Draft[1];
            FallRelief relief = drawn(site, taste, go == 0 ? seed : WatercoursePlanner.mix(seed, go, site.above), go > 0, last);
            if (relief == null) continue;
            boolean open = last[0].leads();
            // Any drawing that lets the water go on is better than all that shut it in.
            double suits = last[0].suits() + (open ? 2 : 0);
            if (suits <= most) continue;
            best = relief;
            most = suits;
            if (suits >= 2 + SUITS) break;
        }
        return best;
    }

    /** How often a great fall is drawn anew until one drawing is sound. */
    private static final int GREAT_GOES = 3;

    /** The relief of a great horseshoe fall, or null if nothing holds its water. */
    private static FallRelief great(Site site, Taste taste, long seed) {
        FallRelief sound = null;
        for (int go = 0; go < GREAT_GOES; go++) {
            Draft draft = new Draft(site, taste, WatercoursePlanner.mix(seed ^ SALT ^ (long) go << 32, site.above, site.below), go > 0);
            Face[] faces = draft.faces();
            if (faces == null || draft.running() < WET || dams(site, faces)) continue;
            FallRelief relief = new FallRelief(site, faces);
            if (draft.leads()) return relief;
            if (sound == null) sound = relief;
        }
        return sound;
    }

    /** One drawing of a fall, or null. Its draft is put into {@code last}. */
    private static FallRelief drawn(Site site, Taste taste, long seed, boolean careful, Draft[] last) {
        Draft draft = new Draft(site, taste, WatercoursePlanner.mix(seed ^ SALT, site.above, site.below), careful);
        Face[] faces = draft.faces();
        if (faces != null && draft.running() < WET) {
            // Too much of the fall stands dry, so it is drawn without the rock in its lip.
            draft = new Draft(site, new Taste(taste.ledges, taste.notch, 0, taste.foot, 0, taste.domes),
                    WatercoursePlanner.mix(seed ^ SALT, site.above, site.below), careful);
            faces = draft.faces();
        }
        if (faces != null && draft.running() < CLOSED) {
            // Over a low fall the water can sink into a notch that ends at rock in front of it.
            draft = new Draft(site, new Taste(taste.ledges, UNBITTEN, 0, taste.foot, 0, taste.domes * 0.5),
                    WatercoursePlanner.mix(seed ^ SALT, site.above, site.below), careful);
            faces = draft.faces();
            if (draft.running() < CLOSED) return null;
        }
        if (faces != null && dams(site, faces)) {
            draft = new Draft(site, new Taste(taste.ledges * 0.5, UNBITTEN, 0, 0),
                    WatercoursePlanner.mix(seed ^ SALT, site.above, site.below), careful);
            faces = draft.faces();
            if (faces != null && (draft.running() < CLOSED || dams(site, faces))) return null;
        }
        last[0] = draft;
        return faces == null ? null : new FallRelief(site, faces);
    }

    /** How often a fall is drawn anew until humps part it. */
    private static final int GOES = 5;

    /**
     * A fall parted by humps. Water that goes astray takes the rock around it away again, humps included, most often
     * where the lip is bitten back too. So more are tried with a whole lip, and the first that keeps a hump is taken,
     * or else the first that is sound; null when none is.
     */
    private static Face[] parted(Site site, Taste taste, long seed) {
        Face[] sound = null;
        for (int go = 0; go < GOES; go++) {
            Taste now = go == 0 ? taste : new Taste(taste.ledges * (1 - 0.15 * go), UNBITTEN, 0, go < 2 ? taste.foot : 0, taste.humps,
                    taste.domes);
            Draft draft = new Draft(site, now, WatercoursePlanner.mix(seed ^ SALT ^ (long) go << 32, site.above, site.below), false);
            Face[] faces = draft.faces();
            if (faces == null || draft.running() < CLOSED || dams(site, faces)) continue;
            if (site.goes > 1 && !draft.leads()) continue;
            if (draft.parted() && (!site.surface || draft.parts() > 0)) return faces;
            if (sound == null) sound = faces;
        }
        return sound;
    }

    /** Whether rock at the foot of a fall keeps its water from running on, as in a short channel before the next fall. */
    private static boolean dams(Site site, Face[] faces) {
        int whole = pool(site, null);
        return whole - pool(site, faces) > whole * DAMMED;
    }

    /** How many columns of the pool the water that falls into it reaches, or stand in it as rock. */
    private static int pool(Site site, Face[] faces) {
        boolean[] seen = new boolean[site.water.length];
        IntArrayList open = new IntArrayList();
        int count = 0;
        for (int c = 0; c < seen.length; c++) {
            if (site.water[c] != site.below) continue;
            if (faces != null && faces[c] != null && faces[c].dry()) count++;
            else if (beside(site, c, site.above)) {
                seen[c] = true;
                open.add(c);
            }
        }
        for (int i = 0; i < open.size(); i++) {
            for (int d = 0; d < 4; d++) {
                int n = next(site, open.getInt(i), d);
                if (n < 0 || seen[n] || site.water[n] != site.below || faces != null && faces[n] != null && faces[n].dry()) {
                    continue;
                }
                seen[n] = true;
                open.add(n);
            }
        }
        return count + open.size();
    }

    /** The drawing of one relief. Heights here are counted from the surface of the pool, which is 0. */
    private static final class Draft {
        private final Site site;
        private final Taste taste;
        private final long seed;
        private final int size;
        /** The height of the fall. */
        private final int drop;
        /** Heights worked out: the pool's surface, the fall and one block above the lip. */
        private final int tall;
        private final boolean[] upper;
        private final boolean[] lower;
        /** Columns that may change. */
        private final boolean[] free;
        /** For a column below, the column of the lip it lies nearest to and how far from it; for one above, likewise. */
        private final int[] root;
        private final double[] away;
        /** The lowest and highest block of rock a column gets; the first is the higher where it gets none. */
        private final int[] low;
        private final int[] high;
        /** Columns of the lip that are bitten back rather than raised. */
        private final boolean[] notched;
        /** The rocks of the lip that split the fall. */
        private final boolean[] spike;
        private final byte[] block;
        private final byte[] flow;
        private final int[] need;
        /** Columns whose shape decided where water runs, which must stay as drawn. */
        private final boolean[] looked;
        /** The water that flows without any relief, or null where that is plain to see. */
        private byte[] before;
        private final IntArrayList wet = new IntArrayList();
        private final List<Integer> astray = new ArrayList<>();
        /** Whether only the very blocks that send water astray go at first, not everything around them. */
        private final boolean careful;

        Draft(Site site, Taste taste, long seed, boolean careful) {
            this.careful = careful || site.surface;
            this.site = site;
            this.taste = taste;
            this.seed = seed;
            size = site.water.length;
            drop = site.above - site.below;
            tall = drop + 2;
            upper = new boolean[size];
            lower = new boolean[size];
            free = new boolean[size];
            root = new int[size];
            away = new double[size];
            low = new int[size];
            high = new int[size];
            notched = new boolean[size];
            spike = new boolean[size];
            block = new byte[size * tall];
            flow = new byte[size * tall];
            need = new int[size];
            looked = new boolean[size];
        }

        Face[] faces() {
            if (!survey()) return null;
            // A long lip can end beside water of a third level, which its water runs into with or without a relief.
            if (thirdLevel()) {
                build();
                run();
                before = flow.clone();
            }
            draw();
            for (int attempt = 0; attempt < (site.great ? GREAT_TRIES : TRIES); attempt++) {
                if (taste.humps > 0) cling();
                if (site.whole) strays();
                if (site.deep) hung();
                build();
                run();
                check();
                if (astray.isEmpty()) {
                    if (site.surface && attempt < TRIES - 1 && lone()) continue;
                    return changed() ? result() : null;
                }
                for (int c : astray) {
                    // Everything drawn right around the place goes, and more the longer it takes.
                    int reach = site.great ? Math.min(FURTHEST, attempt / 4) : careful ? attempt / 3 : 1 + attempt / 4;
                    int cx = c / site.length;
                    int cz = c % site.length;
                    for (int x = Math.max(0, cx - reach); x <= Math.min(site.width - 1, cx + reach); x++) {
                        for (int z = Math.max(0, cz - reach); z <= Math.min(site.length - 1, cz + reach); z++) {
                            clear(x * site.length + z);
                        }
                    }
                }
            }
            return null;
        }

        /** Finds the lip, the columns on both sides of it, and which of them may change. */
        private boolean survey() {
            IntArrayList lip = new IntArrayList();
            for (int c = 0; c < size; c++) {
                upper[c] = site.water[c] == site.above;
                lower[c] = site.water[c] == site.below;
            }
            for (int c = 0; c < size; c++) if (upper[c] && beside(c, lower)) lip.add(c);
            if (lip.isEmpty()) return false;
            for (int c = 0; c < size; c++) {
                clear(c);
                if (!upper[c] && !lower[c]) continue;
                double nearest = Double.MAX_VALUE;
                for (int i = 0; i < lip.size(); i++) {
                    int other = lip.getInt(i);
                    double distance = distance(c, other);
                    if (distance < nearest) {
                        nearest = distance;
                        root[c] = other;
                    }
                }
                away[c] = nearest;
                free[c] = !site.fixed[c] && nearest <= FURTHEST + 1 && clearOfOthers(c);
            }
            return true;
        }

        /** Whether water that belongs to neither pool stands right beside the lip. */
        private boolean thirdLevel() {
            for (int c = 0; c < size; c++) {
                if (site.water[c] != DRY && !upper[c] && !lower[c] && site.water[c] < site.above && beside(c, upper)) return true;
            }
            return false;
        }

        /** Whether a column lies well away from the edge of the site, and from water at any other level. */
        private boolean clearOfOthers(int c) {
            int cx = c / site.length;
            int cz = c % site.length;
            if (cx < 2 || cz < 2 || cx >= site.width - 2 || cz >= site.length - 2) return false;
            for (int x = Math.max(0, cx - APART + 1); x <= Math.min(site.width - 1, cx + APART - 1); x++) {
                for (int z = Math.max(0, cz - APART + 1); z <= Math.min(site.length - 1, cz + APART - 1); z++) {
                    int n = x * site.length + z;
                    boolean other = site.water[n] != DRY && !upper[n] && !lower[n];
                    if (other && Math.abs(x - cx) + Math.abs(z - cz) < APART) return false;
                    if (site.fixed[n] && Math.max(Math.abs(x - cx), Math.abs(z - cz)) <= 1) return false;
                }
            }
            return true;
        }

        private double distance(int a, int b) {
            return Math.hypot(a / site.length - b / site.length, a % site.length - b % site.length);
        }

        private boolean beside(int c, boolean[] kind) {
            for (int d = 0; d < 4; d++) {
                int n = next(site, c, d);
                if (n >= 0 && kind[n]) return true;
            }
            return false;
        }

        /** Whether a column still holds the water of the pool above, up to its surface. */
        private boolean pool(int c) {
            return upper[c] && !notched[c] && high[c] < low[c];
        }

        /** Closes with rock what notches and noses leave of the pool above in a few columns of the lip by themselves. */
        private void strays() {
            boolean[] seen = new boolean[size];
            for (int c = 0; c < size; c++) {
                if (!free[c] || seen[c] || !pool(c)) continue;
                IntArrayList group = new IntArrayList();
                group.add(c);
                seen[c] = true;
                // Water that reaches columns nothing may change is part of the pool.
                boolean joined = false;
                for (int i = 0; i < group.size(); i++) {
                    int at = group.getInt(i);
                    joined |= !free[at];
                    for (int x = at / site.length - 1; x <= at / site.length + 1; x++) {
                        for (int z = at % site.length - 1; z <= at % site.length + 1; z++) {
                            if (x < 0 || z < 0 || x >= site.width || z >= site.length) continue;
                            int n = x * site.length + z;
                            if (seen[n] || !pool(n)) continue;
                            seen[n] = true;
                            group.add(n);
                        }
                    }
                }
                if (joined || group.size() > WatercourseStrays.FEW) continue;
                for (int i = 0; i < group.size(); i++) {
                    int at = group.getInt(i);
                    low[at] = site.bed[at] + 1 - site.below;
                    high[at] = drop;
                }
            }
        }

        private void clear(int c) {
            low[c] = 1;
            high[c] = 0;
            notched[c] = false;
            spike[c] = false;
        }

        private double noise(int salt, int c, double scale) {
            return WatercourseBanks.noise(seed + salt * 0x9E3779B97F4A7C15L, (site.x0 + c / site.length) / scale,
                    (site.z0 + c % site.length) / scale);
        }

        /** A number from -1 to 1 that has nothing to do with that of the next column. */
        private double jitter(int salt, int c) {
            long mixed = WatercoursePlanner.mix(seed + salt * 0x9E3779B97F4A7C15L, site.x0 + c / site.length, site.z0 + c % site.length);
            return (mixed >>> 40) / (double) (1 << 23) - 1;
        }

        // --- the rock ---

        private void draw() {
            if (site.great) {
                bays();
                return;
            }
            SplittableRandom random = new SplittableRandom(seed);
            double bold = 0.75 + 0.5 * random.nextDouble();
            // A few ledges, unevenly spaced, the lower ones reaching further out.
            int count = Math.max(1, (int) Math.round((drop < 6 ? 1 : 0.7 + drop / 6.5) * (0.75 + 0.5 * random.nextDouble())));
            double[] at = new double[count];
            double[] out = new double[count];
            double most = Math.min(FURTHEST, (1.1 + drop / 7.0) * taste.ledges * bold);
            for (int k = 0; k < count; k++) {
                at[k] = drop * (k + 0.55 + 0.5 * random.nextDouble()) / (count + 0.6);
                out[k] = most * (1 - 0.75 * k / count) * (0.75 + 0.5 * random.nextDouble());
                // A ledge that reached as far as the one below would hide it behind one smooth sheet.
                if (k > 0) out[k] = Math.max(0.6, Math.min(out[k], out[k - 1] - 0.8));
            }
            double rough = 0.9 + 0.08 * drop + random.nextDouble();
            double hollow = 0.3 + 0.3 * random.nextDouble();
            boolean flat = broad();
            for (int c = 0; c < size; c++) {
                if (!lower[c] || !free[c] || away[c] > FURTHEST + 0.5) continue;
                int from = root[c];
                // Neighbouring columns differ, and wider hollows and buttresses run up the whole face.
                double fine = noise(1, from, 1.7);
                double broad = noise(2, from, 3.4);
                double fin = jitter(0, from);
                int top = 0;
                for (int k = 0; k < count; k++) {
                    double reach = Math.max(0.75, out[k] * (1 + 0.6 * broad)) + 0.7 * fine + 0.7 * fin
                            + 0.5 * noise(10 + k, from, 2.6)
                            - (broad + 0.4 * fine < -hollow && k > 0 ? 9 : 0);
                    if (away[c] > reach + 0.45) continue;
                    // The front of a ledge crumbles.
                    double worn = noise(3 + k, from, 1.5) * rough + 0.4 * rough * fin + noise(20 + k, c, 1.6) * 0.8 - (away[c] - 1) * 0.35;
                    top = Math.max(top, (int) Math.round(at[k] + worn));
                }
                if (hollowAt(from)) {
                    brow(c, from, broad, fine);
                    continue;
                }
                if (flat) top = apron(c, from, bold);
                if (top >= 1) stand(c, Math.min(top, drop - 1));
            }
            notches();
            noses(random);
            if (taste.humps > 0) humps();
            grooves();
            settle();
            domes();
            if (site.surface) heaps(random, lip().size(), great(lip().size()));
            else foot();
        }

        /**
         * The calm relief of a great fall. Broad shelves run along parts of the wall and let the water break once or
         * twice, bays between them leave it falling clear, a few buttresses stand out through it, and rock lies in heaps
         * at the foot. All of it is several blocks across: single columns that differ would only fray so long a curtain.
         */
        private void bays() {
            if (site.deep) {
                drapes();
                return;
            }
            SplittableRandom random = new SplittableRandom(seed);
            int shelves = drop < 16 ? 1 + random.nextInt(2) : 2 + random.nextInt(2);
            double[] at = new double[shelves];
            for (int k = 0; k < shelves; k++) at[k] = drop * (k + 0.55 + 0.4 * random.nextDouble()) / (shelves + 0.5);
            double broad = 7 + 4 * random.nextDouble();
            for (int c = 0; c < size; c++) {
                if (!lower[c] || !free[c] || away[c] > FURTHEST + 0.5) continue;
                int from = root[c];
                double edge = 0.35 * noise(1, c, 2.2);
                if (hollowAt(from)) {
                    brow(c, from, noise(2, from, 5), 0.5 * noise(3, from, 4));
                    continue;
                }
                int top = 0;
                for (int k = 0; k < shelves; k++) {
                    // Each shelf comes and goes along the wall on its own; the lower ones reach further out.
                    double reach = 1.1 + 2.9 * noise(10 + k, from, broad) + 1.1 * (1 - at[k] / drop) + edge;
                    if (away[c] > reach + 0.5) continue;
                    double tilt = 0.14 * drop * noise(20 + k, from, broad) + 0.8 * noise(30 + k, c, 3);
                    top = Math.max(top, (int) Math.round(at[k] + tilt - 0.5 * (away[c] - 1)));
                }
                if (top >= 1) stand(c, Math.min(top, drop - 1));
            }
            for (int c = 0; c < size; c++) {
                // The lip has worn back over whole stretches, to one height each.
                if (!upper[c] || !free[c] || !beside(c, lower) || hollowAt(c)) continue;
                int bed = site.bed[c] - site.below;
                if (bed < 3 || noise(40, c, 6) < 0.42) continue;
                low[c] = high[c] = bed - 1;
                notched[c] = true;
            }
            buttresses(random);
            settle();
            for (int c = 0; c < size && !site.deep; c++) {
                if (!lower[c] || !free[c] || high[c] >= low[c] || away[c] > FURTHEST + 0.5) continue;
                double heap = noise(60, c, 3.4) + 0.5 * noise(61, c, 9);
                if (heap > 0.38) stand(c, (int) Math.min(3, (heap - 0.38) * 7));
            }
            heaped();
        }

        /**
         * The relief of a fall into an open hall, where no wall stands behind the water. Rock hangs from the lip in broad
         * drapes, thick at the top and longest in their middle; water breaks on them and runs off at uneven depths, and
         * between them it falls clear.
         */
        private void drapes() {
            for (int c = 0; c < size; c++) {
                if (!lower[c] || !free[c] || away[c] > FURTHEST + 0.5) continue;
                int from = root[c];
                double broad = noise(2, from, 6.2) + 0.2 * noise(3, c, 2.4);
                if (broad < 0.06) continue;
                double out = 0.9 + 3.4 * broad;
                if (away[c] > out + 0.5) continue;
                double share = 1 - (away[c] - 1) / (out + 0.6);
                int top = Math.min(drop - 1, site.bed[from] - site.below) - (int) Math.round((away[c] - 1) * (0.7 + 0.5 * noise(4, from, 3.2)));
                int down = (int) Math.round((2 + drop * (0.1 + 0.6 * broad)) * share * (1 + 0.2 * jitter(5, c)));
                down = Math.min(down, top - (int) (0.35 * drop));
                if (down < 1) continue;
                low[c] = top - down;
                high[c] = top;
            }
            for (int c = 0; c < size; c++) {
                // The lip has worn back over whole stretches, above the hall and down to one height each.
                if (!upper[c] || !free[c] || !beside(c, lower)) continue;
                int bed = site.bed[c] - site.below;
                if (bed - 1 <= site.hollowHigh[c] - site.below || noise(40, c, 5) < 0.3) continue;
                low[c] = high[c] = bed - 1;
                notched[c] = true;
            }
        }

        /** Takes away what is left of drapes that lost their hold on the lip or on one behind them, and would float. */
        private void hung() {
            for (double ring = 1.5; ring <= FURTHEST + 1.5; ring += 0.5) {
                for (int c = 0; c < size; c++) {
                    if (!lower[c] || high[c] < low[c] || away[c] <= ring - 0.5 || away[c] > ring) continue;
                    boolean held = beside(c, upper);
                    for (int d = 0; d < 4 && !held; d++) {
                        int n = next(site, c, d);
                        held = n >= 0 && lower[n] && away[n] < away[c] && high[n] >= low[n] && low[n] <= high[c] && high[n] >= low[c];
                    }
                    if (!held) clear(c);
                }
            }
        }

        /** Takes posts and crumbs out of the rock at the foot: each block of a heap leans on others about as high. */
        private void heaped() {
            for (int go = 0; go < 2; go++) {
                for (int c = 0; c < size; c++) {
                    if (!lower[c] || !free[c] || high[c] < low[c] || away[c] <= 1.1) continue;
                    int first = 0;
                    int second = 0;
                    int beside = 0;
                    for (int d = 0; d < 4; d++) {
                        int n = next(site, c, d);
                        if (n < 0 || !lower[n] || high[n] < low[n]) continue;
                        beside++;
                        if (high[n] > first) {
                            second = first;
                            first = high[n];
                        } else second = Math.max(second, high[n]);
                    }
                    if (beside < 2) clear(c);
                    else high[c] = Math.min(high[c], second + 1);
                }
            }
        }

        /** The least columns of lip for each buttress. */
        private static final int BUTTRESS = 24;

        /** Rock ribs from the foot of a great fall up to its lip, some through it and some just under the water. */
        private void buttresses(SplittableRandom random) {
            IntArrayList lip = new IntArrayList();
            for (int c = 0; c < size; c++) if (upper[c] && free[c] && beside(c, lower) && !hollowAt(c)) lip.add(c);
            if (lip.size() < BUTTRESS) return;
            int wanted = 1 + random.nextInt(Math.max(1, lip.size() / BUTTRESS));
            List<double[]> found = new ArrayList<>();
            for (int tries = 0; tries < 40 && found.size() < wanted; tries++) {
                int middle = lip.getInt(random.nextInt(lip.size()));
                double radius = 1.7 + 1.2 * random.nextDouble();
                boolean apart = open(middle) > radius + 5;
                for (double[] other : found) apart &= distance(middle, (int) other[0]) > radius + other[1] + 8;
                if (!apart) continue;
                found.add(new double[]{middle, radius});
                boolean dry = random.nextDouble() < 0.6;
                double lean = 0.1 + 0.14 * random.nextDouble();
                int k = found.size();
                for (int c = 0; c < size; c++) {
                    if (!free[c]) continue;
                    double beyond = distance(upper[c] ? c : root[c], middle);
                    if (upper[c]) {
                        if (!dry || beyond > radius) continue;
                        low[c] = site.bed[c] + 1 - site.below;
                        high[c] = drop + (beyond < radius - 1 ? 1 : 0);
                        notched[c] = false;
                    } else if (lower[c] && !hollowAt(root[c]) && beyond <= radius + 1.5 && away[c] <= FURTHEST) {
                        double fall = drop * (lean * (away[c] - 1) + 0.3 * Math.max(0, beyond - radius) + 0.08 * noise(50 + k, c, 2.5));
                        int top = (int) Math.round(drop - (dry ? 0.4 : 1.6) - fall);
                        if (top > high[c] && top >= 1) stand(c, Math.min(top, dry ? drop : drop - 1));
                    }
                }
            }
        }

        /** Whether this is a low broad fall above ground, too low for ledges one above the other. */
        private boolean broad() {
            if (site.goes == 1 || drop > LOW) return false;
            int lip = 0;
            for (int c = 0; c < size; c++) if (upper[c] && beside(c, lower)) lip++;
            return drop < LEAST || lip >= BROAD;
        }

        /**
         * How high the rock before a low fall stands: here it runs out in steps far into the pool, there the water drops
         * straight down, and where one goes over into the other changes along the lip.
         */
        private int apron(int c, int from, double bold) {
            double run = 0.35 + 1.1 * noise(90, from, 4.6) + 0.6 * noise(91, from, 2.1) + 0.2 * jitter(90, from);
            if (run <= 0.1) return 0;
            double reach = Math.min(FURTHEST, (0.8 + 3 * run) * bold * Math.max(0.7, taste.ledges));
            return (int) Math.round((drop - 0.5) * (1 - (away[c] - 1) / reach) + 0.45 * noise(92, c, 1.5));
        }

        /** The columns of the lip. */
        private IntArrayList lip() {
            IntArrayList lip = new IntArrayList();
            for (int c = 0; c < size; c++) if (upper[c] && beside(c, lower)) lip.add(c);
            return lip;
        }

        /** How great a fall is, from 0 for a low narrow one to 1 for a high wide one. */
        private double great(int width) {
            return 0.6 * Math.min(1, Math.max(0, (drop - 2) / 12.0)) + 0.4 * Math.min(1, Math.max(0, (width - 4) / 14.0));
        }

        /** A few heaps of fallen rock at the foot, each against the bank or against rock of the fall. */
        private void heaps(SplittableRandom random, int width, double great) {
            int count = (int) Math.floor(taste.foot * (0.4 + width / 11.0) * (0.6 + 0.6 * great) + 0.6 * random.nextDouble());
            IntArrayList places = new IntArrayList();
            for (int c = 0; c < size; c++) {
                if (lower[c] && free[c] && high[c] < low[c] && away[c] < 3.5 && leans(c)) places.add(c);
            }
            for (int k = 0; k < count && !places.isEmpty(); k++) {
                int middle = places.getInt(random.nextInt(places.size()));
                double radius = 1.2 + 0.9 * random.nextDouble();
                for (int c = 0; c < size; c++) {
                    if (!lower[c] || !free[c] || high[c] >= low[c] || away[c] > FURTHEST + 0.5 || hollowAt(root[c])) continue;
                    double part = distance(c, middle) / radius;
                    if (part > 1) continue;
                    stand(c, part < 0.6 && drop > LOW ? 1 : 0);
                }
            }
        }

        /** Whether a column of the pool touches land, or rock that stands out of the pool. */
        private boolean leans(int c) {
            for (int d = 0; d < 4; d++) {
                int n = next(site, c, d);
                if (n >= 0 && (site.water[n] == DRY || lower[n] && low[n] <= 0 && high[n] >= 1)) return true;
            }
            return false;
        }

        /** Takes away stumps of one or two columns that stand in the water by themselves; returns whether there were any. */
        private boolean lone() {
            boolean[] seen = new boolean[size];
            boolean any = false;
            for (int c = 0; c < size; c++) {
                if (seen[c] || !dry(c)) continue;
                IntArrayList group = new IntArrayList();
                group.add(c);
                seen[c] = true;
                boolean leans = false;
                for (int i = 0; i < group.size(); i++) {
                    int at = group.getInt(i);
                    int ax = at / site.length;
                    int az = at % site.length;
                    for (int x = Math.max(0, ax - 1); x <= Math.min(site.width - 1, ax + 1); x++) {
                        for (int z = Math.max(0, az - 1); z <= Math.min(site.length - 1, az + 1); z++) {
                            int n = x * site.length + z;
                            leans |= site.water[n] == DRY;
                            if (seen[n] || !dry(n)) continue;
                            seen[n] = true;
                            group.add(n);
                        }
                    }
                }
                // Taller rock parts the water, as it should.
                int stump = Math.max(1, drop / 4);
                if (leans || group.size() >= HEAP || group.intStream().anyMatch(at -> spike[at] || high[at] > stump)) continue;
                any = true;
                for (int i = 0; i < group.size(); i++) clear(group.getInt(i));
            }
            return any;
        }

        /** Whether a column shows as rock above the water of its pool, with no water running over it. */
        private boolean dry(int c) {
            if (!free[c] || high[c] < low[c] || notched[c] || upper[c] && high[c] < drop || lower[c] && low[c] > 0) return false;
            for (int j = Math.max(1, high[c] + 1); j < tall; j++) if (flow[c * tall + j] > 0) return false;
            return true;
        }

        private static final long DOME_SALT = 0x446F6D6573303636L;

        /** Rounded rock that has grown out of the face under the water, wide at its foot and smooth on top. */
        private void domes() {
            if (taste.domes <= 0 || drop < 4) return;
            SplittableRandom random = new SplittableRandom(seed ^ DOME_SALT);
            IntArrayList lip = new IntArrayList();
            for (int c = 0; c < size; c++) if (upper[c] && free[c] && beside(c, lower)) lip.add(c);
            if (lip.isEmpty()) return;
            int count = Math.max(1, (int) Math.round(lip.size() / 3.4 * taste.domes * (0.6 + 0.8 * random.nextDouble())));
            for (int k = 0; k < count; k++) {
                int middle = lip.getInt(random.nextInt(lip.size()));
                double radius = 2.2 + 1.9 * random.nextDouble();
                double tall = Math.min(drop * (0.4 + 0.5 * random.nextDouble()), radius * 2.6);
                double out = 1 + Math.max(0, FURTHEST + 0.5 - radius) * random.nextDouble();
                double dx = 0;
                double dz = 0;
                for (int d = 0; d < 4; d++) {
                    int n = next(site, middle, d);
                    if (n < 0 || !lower[n]) continue;
                    dx += DX[d];
                    dz += DZ[d];
                }
                double way = Math.hypot(dx, dz);
                if (way == 0) continue;
                dx /= way;
                dz /= way;
                for (int c = 0; c < size; c++) {
                    if (!lower[c] || !free[c] || away[c] > FURTHEST + 0.5 || hollowAt(root[c])) continue;
                    double cx = c / site.length - middle / site.length;
                    double cz = c % site.length - middle % site.length;
                    // Back to the face it is as high as in its middle, so no gap is left behind it.
                    double along = Math.max(0, cx * dx + cz * dz - out);
                    double part = Math.hypot(along, cx * dz - cz * dx) / radius + 0.12 * noise(80 + k, c, 2.1);
                    if (part >= 1) continue;
                    part = Math.max(0, part);
                    int top = Math.min(drop - 1, (int) Math.round(tall * Math.sqrt(1 - part * part)));
                    if (top < 1 || high[c] >= low[c] && high[c] >= top) continue;
                    stand(c, top);
                }
            }
        }

        /**
         * Lets no rock stand on its own before the face: each column is no higher than the one it leans on towards the
         * lip, and further out never rises far above everything else around it.
         */
        private void settle() {
            for (double ring = 1.5; ring <= FURTHEST + 1.5; ring += 0.5) {
                for (int c = 0; c < size; c++) {
                    if (!lower[c] || high[c] < low[c] || low[c] > 0 || away[c] <= ring - 0.5 || away[c] > ring) continue;
                    int behind = 0;
                    int others = 0;
                    for (int d = 0; d < 4; d++) {
                        int n = next(site, c, d);
                        if (n < 0 || !lower[n]) continue;
                        int top = high[n] >= low[n] && low[n] <= 0 ? high[n] : 0;
                        if (away[n] < away[c] - 0.2 && top > behind) {
                            others = Math.max(others, behind);
                            behind = top;
                        } else others = Math.max(others, top);
                    }
                    high[c] = Math.min(high[c], Math.min(behind, others + SPUR));
                    if (high[c] < 1) clear(c);
                }
            }
        }

        /**
         * Cuts back single columns of rock right under the lip, so their strands fall straight down the wall while the
         * ones beside them break further out. Without this a high ledge shows as one smooth pane.
         */
        private void grooves() {
            if (drop < 5) return;
            for (int c = 0; c < size; c++) {
                if (!lower[c] || low[c] > 0 || high[c] < 3 || away[c] > 1.1 || high[c] >= drop || site.surface && spike[c]) continue;
                double cut = jitter(70, c);
                if (cut > 0.2) high[c] = Math.max(1, (int) Math.round(high[c] * (0.75 * (1.2 - cut))));
            }
        }

        /** Rock from the bed of the pool up to a height. */
        private void stand(int c, int top) {
            low[c] = Math.min(0, site.bed[c] + 1 - site.below);
            high[c] = top;
        }

        private boolean hollowAt(int c) {
            return site.hollowLow[c] <= site.hollowHigh[c];
        }

        /** Rock that juts out under a lip with a hollow behind its fall, so the sheet hangs at uneven depths. */
        private void brow(int c, int from, double broad, double fine) {
            if (away[c] > 1.1 || broad + 0.5 * fine < 0.12) return;
            int bed = site.bed[from] - site.below;
            if (bed < 3) return;
            low[c] = bed - 1 - (fine > 0.1 && bed > 3 ? 1 : 0);
            high[c] = fine > 0 ? drop - 1 : bed;
        }

        /** Bites the lip back a block or two in places, down to a ledge below the bed of the water above. */
        private void notches() {
            double least = 0.55 - 0.5 * taste.notch;
            for (int c = 0; c < size; c++) if (upper[c] && beside(c, lower)) notch(c, least);
            for (int c = 0; c < size; c++) {
                if (upper[c] && !beside(c, lower) && away[c] < 1.1 && notched[root[c]] && surrounded(c)) {
                    notch(c, least + 0.35);
                }
            }
        }

        private void notch(int c, double least) {
            if (!free[c] || noise(40, root[c], 2.3) + 0.35 * noise(41, c, 1.3) < least) return;
            int bed = site.bed[c] - site.below;
            int top = bed - 1;
            if (!hollowAt(c)) top -= (int) (Math.abs(noise(42, c, 1.8)) * Math.min(5, bed / 1.5));
            if (top < 1 || hollowAt(c) && top <= site.hollowHigh[c] - site.below) return;
            low[c] = top;
            high[c] = top;
            notched[c] = true;
        }

        /** Whether a column has water of the same height on every side, so the lip can move back past it. */
        private boolean surrounded(int c) {
            for (int d = 0; d < 4; d++) {
                int n = next(site, c, d);
                if (n < 0 || !upper[n]) return false;
            }
            return true;
        }

        /** Dry rock that stands in the lip and down the face below it, broad at its foot, and parts the water. */
        private void noses(SplittableRandom random) {
            IntArrayList lip = new IntArrayList();
            for (int c = 0; c < size; c++) if (upper[c] && free[c] && beside(c, lower)) lip.add(c);
            double width = lip.size();
            if (width < 4) return;
            int most = (int) Math.floor(width / 7);
            // The wider the lip, the more often rock splits the fall.
            double odds = site.surface && taste.nose < 1 ? taste.nose * (0.75 + Math.min(0.55, width / 35.0)) : taste.nose;
            if (broad()) odds = Math.max(odds, LOW_NOSE);
            for (int k = 0; k < Math.max(1, most); k++) {
                double roll = random.nextDouble();
                int middle = lip.getInt(random.nextInt(lip.size()));
                double radius = 0.5 + random.nextDouble() * Math.min(1.2, width / 10);
                int crown = random.nextInt(2);
                double lean = 0.35 + 0.5 * random.nextDouble();
                if (roll > odds) continue;
                // Most of the lip has to stay open.
                int closed = 0;
                for (int i = 0; i < lip.size(); i++) {
                    int c = lip.getInt(i);
                    if (raised(c) || distance(c, middle) <= radius) closed++;
                }
                if (closed > width * 0.3) continue;
                for (int c = 0; c < size; c++) {
                    if (!free[c]) continue;
                    double beyond = distance(upper[c] ? c : root[c], middle);
                    if (upper[c]) {
                        if (beyond > radius) continue;
                        low[c] = site.bed[c] + 1 - site.below;
                        high[c] = drop + (beyond < radius - 0.9 ? crown : 0);
                        notched[c] = false;
                        spike[c] = true;
                    } else if (lower[c] && !hollowAt(root[c]) && away[c] < 3.2) {
                        // Steps down away from the lip and to either side.
                        double fall = (away[c] - 1) * lean * 0.45 * drop + Math.max(0, beyond - radius) * 0.7 * drop
                                + 0.12 * drop * noise(50 + k, c, 1.4) + (away[c] > 1.5 ? 1 : 0);
                        int top = (int) Math.round(drop - 0.4 - fall);
                        if (beyond > radius + 1.2 || top < 1 || top <= high[c]) continue;
                        stand(c, Math.min(top, drop));
                        spike[c] = true;
                    }
                }
            }
        }

        private static final long HUMP_SALT = 0x48756D7046616C6CL;
        /** The least open water between two humps, in blocks. */
        private static final double STRAND = 1.6;
        /** How often a place for another hump is looked for. */
        private static final int SEARCHES = 24;

        /**
         * Rounded humps from the pool up into the lip, side by side with strands of water between them. Each swells out
         * from the face and is steepest at its foot, where a nose slopes evenly.
         */
        private void humps() {
            SplittableRandom random = new SplittableRandom(seed ^ HUMP_SALT);
            IntArrayList lip = new IntArrayList();
            for (int c = 0; c < size; c++) if (upper[c] && free[c] && beside(c, lower)) lip.add(c);
            int width = lip.size();
            if (width < 5) return;
            List<double[]> stand = new ArrayList<>();
            for (int k = 0; k < SEARCHES; k++) {
                int middle = lip.getInt(random.nextInt(width));
                double radius = 0.5 + random.nextDouble() * Math.min(1.5, width / 8.0);
                int crown = random.nextInt(3) == 0 ? 1 : 0;
                double out = 1.4 + random.nextDouble() * Math.min(2.4, drop / 5.0);
                double round = 1.6 + 1.6 * random.nextDouble();
                // Before a hollow, a hump stands as a pillar or hangs from the lip as a beard, down to this share of the fall.
                double hang = random.nextDouble() < 0.4 ? 0 : 0.3 + 0.35 * random.nextDouble();
                // Water runs past a hump on both sides, so it stands off the ends of the lip.
                boolean apart = open(middle) >= radius + STRAND;
                for (double[] other : stand) apart &= distance(middle, (int) other[0]) >= radius + other[1] + STRAND;
                if (!apart) continue;
                int closed = 0;
                for (int i = 0; i < width; i++) {
                    int c = lip.getInt(i);
                    if (raised(c) || distance(c, middle) <= radius) closed++;
                }
                if (closed > width * taste.humps) continue;
                stand.add(new double[]{middle, radius});
                hump(middle, radius, crown, out, round, hang);
            }
        }

        /** How far a column lies from the nearest one without water. */
        private double open(int c) {
            double nearest = Double.MAX_VALUE;
            for (int n = 0; n < size; n++) if (site.water[n] == DRY) nearest = Math.min(nearest, distance(c, n));
            return nearest;
        }

        private void hump(int middle, double radius, int crown, double out, double round, double hang) {
            for (int c = 0; c < size; c++) {
                if (!free[c]) continue;
                double beyond = distance(upper[c] ? c : root[c], middle);
                if (upper[c]) {
                    if (beyond > radius) continue;
                    low[c] = site.bed[c] + 1 - site.below;
                    high[c] = drop + (beyond < radius - 0.4 ? crown : 0);
                    notched[c] = false;
                } else if (lower[c] && beyond <= radius + 0.4) {
                    double swell = (away[c] - 0.5) / (out + 0.7 * noise(80, c, 1.7));
                    if (swell >= 1.2 || swell <= 0) continue;
                    int top = (int) Math.round(drop * (1 - 0.8 * Math.pow(swell, round)) - 0.5
                            + 0.1 * drop * noise(81, c, 1.5));
                    top = Math.min(top, drop);
                    if (hang > 0 && hollowAt(root[c])) {
                        // Longest in its middle, and shorter the further it stands out.
                        int end = (int) Math.round(drop * (hang + 0.3 * swell + 0.12 * beyond) + noise(82, c, 1.4));
                        if (top < Math.max(end, 2)) continue;
                        low[c] = Math.max(end, 2);
                        high[c] = top;
                    } else if (top >= 1 && top > high[c]) stand(c, top);
                }
            }
        }

        /** Takes away rock that hangs in front of the face with nothing between them any more. */
        private void cling() {
            for (double ring = 1.5; ring <= FURTHEST + 1.5; ring += 0.5) {
                for (int c = 0; c < size; c++) {
                    if (!lower[c] || low[c] <= 0 || high[c] < low[c] || away[c] <= ring - 0.4 || away[c] > ring + 0.1) continue;
                    boolean held = false;
                    for (int d = 0; d < 4; d++) {
                        int n = next(site, c, d);
                        held |= n >= 0 && lower[n] && away[n] < away[c] - 0.2 && low[n] <= high[c] && high[n] >= low[c]
                                && high[n] >= low[n];
                    }
                    if (!held) clear(c);
                }
            }
        }

        /** Whether a hump still stands in the lip. */
        private boolean parted() {
            for (int c = 0; c < size; c++) if (raised(c) && beside(c, lower)) return true;
            return false;
        }

        private boolean raised(int c) {
            return upper[c] && !notched[c] && high[c] >= low[c];
        }

        /** Rocks around the foot, always against others or in small heaps. */
        private void foot() {
            double least = 0.75 - 0.5 * taste.foot;
            for (int c = 0; c < size; c++) {
                if (!lower[c] || !free[c] || high[c] >= low[c] || away[c] > FURTHEST + 0.5) continue;
                double heap = noise(60, c, 1.9) + 0.4 * noise(61, c, 1.1);
                if (heap < least + 0.06 * away[c]) continue;
                stand(c, heap > least + 0.3 && drop > 4 ? 1 : 0);
            }
        }

        // --- the water ---

        private void build() {
            java.util.Arrays.fill(flow, (byte) 0);
            java.util.Arrays.fill(need, DRY);
            java.util.Arrays.fill(looked, false);
            wet.clear();
            astray.clear();
            for (int c = 0; c < size; c++) {
                int water = site.water[c];
                for (int j = 0; j < tall; j++) {
                    int y = site.below + j;
                    byte cell;
                    if (water == DRY) cell = BANK;
                    else if (y > site.roof[c]) cell = ROCK;
                    else if (y > water) cell = OPEN;
                    else if (y > site.bed[c]) cell = WATER;
                    else if (y >= site.hollowLow[c] && y <= site.hollowHigh[c]) cell = OPEN;
                    else cell = ROCK;
                    if (high[c] >= low[c]) {
                        if (j >= low[c] && j <= high[c]) cell = ROCK;
                        else if (notched[c] && j > high[c] && y <= site.roof[c]) cell = OPEN;
                    }
                    block[c * tall + j] = cell;
                }
            }
            for (int c = 0; c < size; c++) {
                if (!upper[c]) continue;
                for (int j = 1; j <= drop; j++) {
                    if (block[c * tall + j] != WATER) continue;
                    for (int d = 0; d < 4; d++) {
                        int n = next(site, c, d);
                        if (n < 0 || block[n * tall + j] != OPEN) continue;
                        wet.add(c * tall + j);
                        break;
                    }
                }
            }
        }

        /** Lets the water run until nothing changes any more. */
        private void run() {
            boolean moving = true;
            while (moving) {
                moving = false;
                for (int i = 0; i < wet.size(); i++) {
                    int at = wet.getInt(i);
                    if (block[at] != WATER) {
                        byte now = strength(at);
                        if (now == WATER) {
                            block[at] = WATER;
                            flow[at] = 0;
                            moving = true;
                        } else if (now > flow[at]) {
                            flow[at] = now;
                            moving = true;
                        }
                    }
                    moving |= spread(at);
                }
            }
        }

        /** What the water around a place makes of the water in it, as in the game. */
        private byte strength(int at) {
            int c = at / tall;
            int j = at % tall;
            int sources = 0;
            int most = 0;
            for (int d = 0; d < 4; d++) {
                int n = next(site, c, d);
                if (n < 0) continue;
                int side = n * tall + j;
                if (block[side] == WATER) {
                    sources++;
                    most = 8;
                } else most = Math.max(most, flow[side]);
            }
            if (!site.lava && sources >= 2 && j > 0 && (block[at - 1] == ROCK || block[at - 1] == WATER)) return WATER;
            if (j + 1 < tall && (block[at + 1] == WATER || flow[at + 1] > 0)) return FALLING;
            return (byte) Math.max(0, most - lost());
        }

        /** How much strength the fluid loses with each block. */
        private int lost() {
            return site.lava ? LavaFalls.DROP_OFF : 1;
        }

        private boolean spread(int at) {
            int c = at / tall;
            int j = at % tall;
            boolean source = block[at] == WATER;
            if (j == 0) return false;
            boolean moved = false;
            if (block[at - 1] == OPEN && flow[at - 1] == 0) {
                flow[at - 1] = FALLING;
                wet.add(at - 1);
                moved = true;
            }
            if (!source && hole(at)) return moved;
            int strength = source || flow[at] == FALLING ? 7 : flow[at] - lost();
            if (strength <= 0) return moved;
            int nearest = Integer.MAX_VALUE;
            int[] slopes = new int[4];
            for (int d = 0; d < 4; d++) {
                slopes[d] = -1;
                int n = pass(c, j, d);
                if (n < 0) continue;
                slopes[d] = hole(n * tall + j) ? 0 : slope(n, j, 1, d ^ 1);
                nearest = Math.min(nearest, slopes[d]);
            }
            for (int d = 0; d < 4; d++) {
                if (slopes[d] < 0 || slopes[d] != nearest) continue;
                int side = next(site, c, d) * tall + j;
                if (flow[side] > 0) continue;
                flow[side] = (byte) Math.max(1, strength(side));
                wet.add(side);
                moved = true;
            }
            return moved;
        }

        /** Whether water here can go down, into air or other water. */
        private boolean hole(int at) {
            return at % tall == 0 || block[at - 1] == OPEN || block[at - 1] == WATER;
        }

        /** The column on one side if water can run into it at a height, or -1. Notes the ground that has to stop it. */
        private int pass(int c, int j, int d) {
            int n = next(site, c, d);
            if (n < 0) return -1;
            byte cell = block[n * tall + j];
            if (cell == BANK) {
                if (site.holds[n] < site.below + j) astray.add(c);
                need[c] = Math.max(need[c], site.below + j);
                return -1;
            }
            if (cell != OPEN) return -1;
            looked[n] = true;
            return n;
        }

        private int slope(int c, int j, int depth, int back) {
            int nearest = 1000;
            for (int d = 0; d < 4; d++) {
                if (d == back) continue;
                int n = pass(c, j, d);
                if (n < 0) continue;
                if (hole(n * tall + j)) return depth;
                if (depth < (site.lava ? LavaFalls.SLOPE : SLOPE)) nearest = Math.min(nearest, slope(n, j, depth + 1, d ^ 1));
            }
            return nearest;
        }

        /** The share of the columns right under the lip that water runs down. */
        private double running() {
            return running(false);
        }

        /** The same, either for the whole lip or for what the rocks that split it leave. */
        private double running(boolean open) {
            int all = 0;
            int running = 0;
            for (int c = 0; c < size; c++) {
                if (!lower[c] || !beside(c, upper) || open && spike[c]) continue;
                all++;
                for (int j = drop; j > drop / 2; j--) {
                    if (flow[c * tall + j] == 0) continue;
                    running++;
                    break;
                }
            }
            return all == 0 ? 1 : (double) running / all;
        }

        /** Finds water in columns that can't be changed that isn't there without the relief, and new still water. */
        private void check() {
            for (int c = 0; c < size; c++) {
                if (site.water[c] == DRY) continue;
                boolean plain = !free[c];
                // Ground can't be filled in beside a hollow without closing it.
                if (lower[c] && need[c] != DRY && besideHollow(c)) astray.add(c);
                // Nor may water run off a ledge into the hollow behind the fall.
                if ((site.surface || site.deep) && upper[c] && behind(c)) {
                    astray.add(c);
                    continue;
                }
                for (int j = 1; j < tall; j++) {
                    int at = c * tall + j;
                    if (block[at] == WATER && (notched[c] || site.below + j > site.water[c])
                            || plain && !upper[c] && flow[at] != (before == null ? usual(c, j) : before[at])) {
                        astray.add(c);
                        break;
                    }
                    // Another brook may fall into the wide basin of a great fall. Its water isn't worked out here and stays
                    // as it was, so what it leaves dry says nothing about this fall.
                    if (block[at] == WATER && (!site.great || upper[c] || lower[c])) gaps(c, j);
                }
            }
            if (site.whole) cutOff();
            if (site.whole) dammed();
        }

        /**
         * Finds the last blocks of either pool that drawn rock parts from the rest of it, so that rock goes again. At the
         * foot water that falls into such a hollow makes it part of the fall.
         */
        private void cutOff() {
            boolean[] seen = new boolean[size];
            for (int c = 0; c < size; c++) {
                if (seen[c] || !still(c)) continue;
                IntArrayList group = new IntArrayList();
                group.add(c);
                seen[c] = true;
                boolean joined = false;
                boolean drawn = false;
                for (int i = 0; i < group.size(); i++) {
                    int at = group.getInt(i);
                    int ax = at / site.length;
                    int az = at % site.length;
                    joined |= ax == 0 || az == 0 || ax == site.width - 1 || az == site.length - 1
                            || lower[c] && flow[at * tall + 1] > 0;
                    for (int x = Math.max(0, ax - 1); x <= Math.min(site.width - 1, ax + 1); x++) {
                        for (int z = Math.max(0, az - 1); z <= Math.min(site.length - 1, az + 1); z++) {
                            int n = x * site.length + z;
                            // Water from the fall above runs into it.
                            joined |= site.water[n] > site.above;
                            drawn |= high[n] >= low[n];
                            if (seen[n] || upper[n] != upper[c] || !still(n)) continue;
                            seen[n] = true;
                            group.add(n);
                        }
                    }
                }
                if (!joined && drawn && group.size() <= WatercourseStrays.FEW) astray.addAll(group);
            }
        }

        /**
         * Finds rock that closes the pool between the fall and the way its water leads on, so that the course seems to
         * end there and to spring up again behind it. Only the rock on the shortest way through goes.
         */
        private void dammed() {
            // Everything the falling water reaches, first through water alone and then through what is drawn in the pool.
            int[] rocks = new int[size];
            int[] from = new int[size];
            java.util.Arrays.fill(rocks, Integer.MAX_VALUE);
            IntArrayList now = new IntArrayList();
            for (int c = 0; c < size; c++) {
                from[c] = -1;
                if (!lower[c] || flow[c * tall + 1] <= 0 || !still(c)) continue;
                rocks[c] = 0;
                now.add(c);
            }
            if (now.isEmpty()) return;
            for (int through = 0; !now.isEmpty(); through++) {
                IntArrayList next = new IntArrayList();
                for (int i = 0; i < now.size(); i++) {
                    int c = now.getInt(i);
                    if (rocks[c] != through) continue;
                    for (int d = 0; d < 4; d++) {
                        int n = next(site, c, d);
                        if (n < 0 || !lower[n]) continue;
                        int cost = through + (still(n) ? 0 : 1);
                        if (rocks[n] <= cost) continue;
                        rocks[n] = cost;
                        from[n] = c;
                        (cost == through ? now : next).add(n);
                    }
                }
                now = next;
            }
            boolean[] seen = new boolean[size];
            for (int c = 0; c < size; c++) {
                if (seen[c] || !still(c) || !lower[c] || rocks[c] == 0 || rocks[c] == Integer.MAX_VALUE) continue;
                IntArrayList part = new IntArrayList();
                part.add(c);
                seen[c] = true;
                boolean leads = false;
                int nearest = c;
                for (int i = 0; i < part.size(); i++) {
                    int at = part.getInt(i);
                    if (rocks[at] < rocks[nearest]) nearest = at;
                    for (int d = 0; d < 4; d++) {
                        int n = next(site, at, d);
                        leads |= n < 0;
                        if (n < 0 || seen[n] || !lower[n] || !still(n)) continue;
                        seen[n] = true;
                        part.add(n);
                    }
                }
                if (!leads && part.size() <= WatercourseStrays.FEW) continue;
                for (int at = nearest; at >= 0; at = from[at]) if (!still(at)) astray.add(at);
            }
        }

        /** Whether a column holds still water up to the surface of its pool. */
        private boolean still(int c) {
            return upper[c] ? block[c * tall + drop] == WATER : lower[c] && block[c * tall] == WATER;
        }

        /** Finds air left dry beside still water, which only runs towards the nearest way down. */
        private void gaps(int c, int j) {
            for (int d = 0; d < 4; d++) {
                int n = next(site, c, d);
                if (n >= 0 && block[n * tall + j] == OPEN && flow[n * tall + j] == 0) astray.add(n);
            }
        }

        /** Whether water runs in the hollow under a column of the lip. */
        private boolean behind(int c) {
            for (int y = Math.max(site.below + 1, site.hollowLow[c]); y <= site.hollowHigh[c]; y++) {
                if (flow[c * tall + y - site.below] > 0) return true;
            }
            return false;
        }

        private boolean besideHollow(int c) {
            for (int d = 0; d < 4; d++) {
                int n = next(site, c, d);
                if (n >= 0 && hollowAt(n)) return true;
            }
            return false;
        }

        /** The water in a column of a fall without any relief. */
        private int usual(int c, int j) {
            if (!lower[c] || j < 1 || j > drop || !beside(c, upper)) return 0;
            return j == drop ? 8 - lost() : FALLING;
        }

        /**
         * How well the relief suits the fall, from 0 to 1: less the more of it hangs in one smooth pane, and less the more
         * strands of different depth it falls apart into and the more of it stands dry. A great fall is broken up more
         * than a small one.
         */
        private double suits() {
            int[] place = new int[size];
            IntArrayList lip = lip();
            for (int i = 0; i < lip.size(); i++) place[lip.getInt(i)] = i;
            // How far out the front of the fall lies below each column of the lip, height by height.
            double[][] front = new double[lip.size()][drop + 1];
            for (int c = 0; c < size; c++) {
                if (!lower[c] || away[c] > FURTHEST + 1) continue;
                double[] strand = front[place[root[c]]];
                for (int j = 1; j <= drop; j++) {
                    if (block[c * tall + j] == ROCK || flow[c * tall + j] > 0) strand[j] = Math.max(strand[j], away[c]);
                }
            }
            int width = front.length;
            double pane = PANE_SMALL + (PANE_GREAT - PANE_SMALL) * great(width);
            double smooth = width < NARROW ? 0 : Math.max(0, (double) panes(lip, front, EVEN)[0] / width - pane);
            // Rocks that split the fall into flows are as they should be, but a shelf that the water doesn't reach leaves a hole.
            int split = 0;
            for (int i = 0; i < width; i++) if (spike[lip.getInt(i)]) split++;
            double scattered = Math.max(0, panes(lip, front, UNEVEN)[1] - 1 - 2 * split - width / STRAND_WIDTH) / width;
            double dry = Math.max(0, 1 - running(true) - BARE);
            // Water that comes down in one sheet with no rock to part it is the plainest fall of all.
            int wanted = width < 5 ? 0 : 1 + width / 10;
            double whole = wanted == 0 ? 0 : Math.max(0, wanted - parts()) / (double) wanted;
            return Math.max(0, 1 - 0.5 * whole - 2 * smooth - 1.5 * scattered - dry);
        }

        /** How many tall dry rocks stand with water on both sides of them, and so part the fall. */
        private int parts() {
            boolean[] seen = new boolean[size];
            int count = 0;
            for (int c = 0; c < size; c++) {
                if (seen[c] || !dry(c)) continue;
                IntArrayList group = new IntArrayList();
                group.add(c);
                seen[c] = true;
                boolean leans = false;
                int top = 0;
                for (int i = 0; i < group.size(); i++) {
                    int at = group.getInt(i);
                    top = Math.max(top, high[at]);
                    for (int x = Math.max(0, at / site.length - 1); x <= Math.min(site.width - 1, at / site.length + 1); x++) {
                        for (int z = Math.max(0, at % site.length - 1); z <= Math.min(site.length - 1, at % site.length + 1); z++) {
                            int n = x * site.length + z;
                            leans |= site.water[n] == DRY;
                            if (seen[n] || !dry(n)) continue;
                            seen[n] = true;
                            group.add(n);
                        }
                    }
                }
                if (!leans && top >= drop * PARTING) count++;
            }
            return count;
        }

        /** The most columns of the lip whose fronts lie at much the same depth side by side, and how many such panes there are. */
        private int[] panes(IntArrayList lip, double[][] front, double even) {
            int widest = 0;
            int count = 0;
            boolean[] seen = new boolean[front.length];
            for (int i = 0; i < front.length; i++) {
                if (seen[i]) continue;
                IntArrayList pane = new IntArrayList();
                pane.add(i);
                seen[i] = true;
                for (int k = 0; k < pane.size(); k++) {
                    int at = pane.getInt(k);
                    for (int n = 0; n < front.length; n++) {
                        if (seen[n] || distance(lip.getInt(at), lip.getInt(n)) > 1.5) continue;
                        double apart = 0;
                        for (int j = 1; j <= drop; j++) apart += Math.abs(front[at][j] - front[n][j]);
                        if (apart > even * drop) continue;
                        seen[n] = true;
                        pane.add(n);
                    }
                }
                widest = Math.max(widest, pane.size());
                count++;
            }
            return new int[]{widest, count};
        }

        /**
         * Whether still water leads from the fall to every way on, and the water above is as whole as before. Else rock at
         * the foot or in the lip closes a pool, and the course seems to end there and to spring up again behind.
         */
        private boolean leads() {
            boolean[] seen = new boolean[size];
            IntArrayList pool = new IntArrayList();
            for (int c = 0; c < size; c++) {
                if (!lower[c] || flow[c * tall + 1] <= 0 || !still(c)) continue;
                seen[c] = true;
                pool.add(c);
            }
            spread(pool, seen, lower, false);
            for (int c = 0; c < size; c++) {
                if (seen[c] || !lower[c] || !still(c)) continue;
                IntArrayList part = new IntArrayList();
                part.add(c);
                seen[c] = true;
                if (spread(part, seen, lower, false) || part.size() > WatercourseStrays.FEW) return false;
            }
            return whole(upper) && whole(lower);
        }

        /** How many columns of still water make a piece that shows as a pool of its own. */
        private static final int PIECE = 4;

        /** Whether each water on one side of the fall, as it was without rock, is left in one large piece only. */
        private boolean whole(boolean[] in) {
            boolean[] before = new boolean[size];
            boolean[] seen = new boolean[size];
            for (int c = 0; c < size; c++) {
                if (before[c] || !in[c]) continue;
                IntArrayList water = new IntArrayList();
                water.add(c);
                before[c] = true;
                spread(water, before, in, true);
                int pieces = 0;
                for (int i = 0; i < water.size(); i++) {
                    int at = water.getInt(i);
                    if (seen[at] || !still(at)) continue;
                    IntArrayList part = new IntArrayList();
                    part.add(at);
                    seen[at] = true;
                    if ((spread(part, seen, in, false) || part.size() >= PIECE) && ++pieces > 1) return false;
                }
            }
            return true;
        }

        /** Adds all water of a pool that joins a piece of it, through rock or not, and tells whether it leads on out of sight. */
        private boolean spread(IntArrayList part, boolean[] seen, boolean[] in, boolean rock) {
            boolean on = false;
            for (int i = 0; i < part.size(); i++) {
                for (int d = 0; d < 4; d++) {
                    int n = next(site, part.getInt(i), d);
                    on |= n < 0;
                    if (n < 0 || seen[n] || !in[n] || !rock && !still(n)) continue;
                    seen[n] = true;
                    part.add(n);
                }
            }
            return on;
        }

        private boolean changed() {
            for (int c = 0; c < size; c++) if (high[c] >= low[c]) return true;
            return false;
        }

        private Face[] result() {
            Face[] faces = new Face[size];
            for (int c = 0; c < size; c++) {
                if (!free[c]) continue;
                boolean rock = high[c] >= low[c];
                boolean differs = rock;
                boolean flows = false;
                for (int j = 1; j < tall; j++) {
                    int at = c * tall + j;
                    if (lower[c]) differs |= flow[at] != usual(c, j);
                    flows |= flow[at] > 0;
                }
                if (!differs) continue;
                int from = upper[c] ? low[c] : Math.min(1, rock ? low[c] : 1);
                byte[] cells = new byte[tall - from];
                for (int j = from; j < tall; j++) {
                    byte cell = OPEN;
                    if (rock && j >= low[c] && j <= high[c]) cell = ROCK;
                    else if (j >= 0 && flow[c * tall + j] > 0) cell = flow[c * tall + j];
                    else if (j >= 0 && block[c * tall + j] == ROCK) cell = ROCK;
                    cells[j - from] = cell;
                }
                faces[c] = new Face(site.below + from, cells, site.below, need[c], !flows && !looked[c]);
            }
            return faces;
        }
    }
}
