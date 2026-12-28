package wherewaterfalls;

import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;

/**
 * The shores of big lakes. They take their form from the land behind them: hills keep their tops and come down to the water
 * in broken slopes, with ledges, gullies and here and there a cliff, and level land ends in a beach. Where the land falls away
 * the lake lies behind a ridge that is higher and broader in some places than in others and goes over into the land all the
 * further out the lower that lies.
 *
 * <p>Nothing here is built up or cut down to a height of its own. Low ground is brought a share of the way up to the ridge
 * and high ground a share of the way down to the slope, so what is uneven about the land stays so in the shore. The shares
 * end well before the shores do.
 */
final class LakeShores {
    /** How far from the water ground always comes up to it, so no thin wall holds a lake. */
    private static final double FIRM = 4;
    /** Parts of a whole the shares are kept in, and where the second of them and the mark for rock lie in a number. */
    private static final int WHOLE = 1000;
    private static final int KEEP = 10;
    private static final int ROCK = 20;

    private LakeShores() {}

    /**
     * What a lake asks of the ground beside it, in blocks over its water.
     *
     * @param low   the ridge that low ground is brought up to, by the share {@code raise} of the way
     * @param high  the slope that high ground is brought down to, but for the share {@code keep} of what stands over it
     */
    record Lie(double low, double raise, double high, double keep) {
        /** The ground that this makes of some other. */
        double of(double ground) {
            double raised = Math.max(ground, ground + (low - ground) * raise);
            return Math.max(raised, Math.min(ground, high + Math.max(0, ground - high) * keep));
        }

        /** This, passing over from other shores that begin beside it: all theirs where {@code share} is 0. */
        Lie from(double theirLow, double theirHigh, double share) {
            double from = theirLow + (low - theirLow) * share;
            return new Lie(from, 1 + (raise - 1) * share, Math.max(from, theirHigh + (high - theirHigh) * share), keep * share);
        }

        /** This, passing over from land that is not built up, but cut to a height. */
        Lie from(double theirHigh, double share) {
            return new Lie(low, raise * share, theirHigh + (high - theirHigh) * share, keep * share);
        }
    }

    /**
     * @param off    how far a place lies from the water
     * @param reach  how far out the shores end
     * @param land   about how high the land lies there over the water
     * @param rugged how hilly the land around is, from 0 to 1
     */
    static Lie lie(long seed, int x, int z, double off, double reach, double land, double rugged) {
        double hill = 0.65 * noise(seed, x, z, 58) + 0.45 * noise(seed + 1, x, z, 26);
        double broad = noise(seed + 2, x, z, 41);
        double small = noise(seed + 3, x, z, 12);
        double tiny = noise(seed + 4, x, z, 6.5);
        double low = 0;
        double raise = 0;
        // The ridge that holds the lake. The lower the land behind it lies, the longer the slope down to it.
        double crest = 0.7 + (2.6 + 4.2 * rugged) * Math.max(0, 0.3 + 1.5 * hill) + 0.5 * small;
        crest = Math.max(0, crest * (1 + 0.35 * noise(seed + 20, x, z, 15)));
        // It comes up slowly and stands well back from the water, or it would be a bank along the shore.
        double back = Math.min(Math.max(1, 0.5 * reach), 7 + 2.2 * crest * (1 + 0.5 * noise(seed + 19, x, z, 24)));
        double rising = crest * WatercourseBanks.fade(Math.min(1, off / back));
        if (land < rising) {
            double start = Math.min(0.35 * reach, FIRM + 5 * Math.max(0, broad) + 3 * Math.max(0, hill) + 0.8 * crest);
            double most = Math.max(1, reach - start);
            double wide = Math.clamp(14 + 3.2 * (rising - land) * (1 + 0.4 * broad) + 9 * noise(seed + 5, x, z, 17), Math.min(9, most), most);
            double out = Math.max(0, off - start) / wide;
            // Halfway down it swells and sinks back, or its slope would run along the shore all the way.
            if (out < 1) out = Math.clamp(out + 1.1 * out * (1 - out) * noise(seed + 18, x, z, 28), 0.0, 1.0);
            raise = out >= 1 ? 0 : Math.pow(1 - out, 1.25 + 0.4 * noise(seed + 6, x, z, 33));
            // Spurs run down from it, with hollows between them, which are flatter where it is steep already.
            double steep = (rising - land) / wide;
            low = rising + (2.5 + 2 * rugged) * Math.clamp(1.3 - 1.6 * steep, 0.4, 1.0) * (1.2 * noise(seed + 17, x, z, 20) + 0.6 * small + 0.4 * tiny) * WatercourseBanks.fade(Math.clamp((off - FIRM) / 9, 0.0, 1.0));
            // Ravines run down where the land falls away far below, or the slope would lie around the lake like a cone.
            double deep = Math.clamp((rising - land - 12) / 22, 0.0, 1.0);
            if (deep > 0) {
                double ravine = Math.max(0, 1 - 2.8 * Math.abs(noise(seed + 21, x, z, 38) + 0.25 * small));
                low -= 0.34 * (rising - land) * deep * ravine * WatercourseBanks.fade(Math.clamp((off - 2 * FIRM) / 16, 0.0, 1.0));
            }
        }
        double high = 0;
        double keep = 1;
        if (land > -3) {
            double bluff = bluff(seed, x, z, land - 0.35 * off);
            // Gullies cut into steep shores, and where nothing cuts into them they come out as spurs.
            double gully = Math.max(0, 1 - 3.4 * Math.abs(noise(seed + 7, x, z, 31))) * bluff;
            double along = Math.max(0, off * (1 + 0.4 * noise(seed + 8, x, z, 19)) + (3 * small + 1.3 * tiny) * Math.min(1, off / 5)
                    - 8 * gully * WatercourseBanks.fade(Math.min(1, off / 10)));
            high = 0.5 + 0.35 * tiny + (0.07 + 1.9 * bluff * bluff) * along + (0.012 + 0.06 * bluff) * along * along;
            high = Math.max(0.3, ledges(seed, x, z, high, Math.clamp(1.2 * bluff + 0.5 * broad, 0, 0.9)));
            keep = 0.1 + 0.9 * WatercourseBanks.fade(Math.clamp((off - 0.12 * reach) / Math.max(Math.max(1, 0.5 * reach), 0.55 * reach + 9 * broad), 0.0, 1.0));
        }
        return new Lie(low, raise, high, keep);
    }

    /**
     * The same shore where it falls away far below: it comes down in ledges, with soil on them and rock between. There it
     * goes by heights rather than shares, or a cliff that is built over would show through them as one even face.
     */
    static Lie ledged(long seed, int x, int z, double off, double land, Lie lie) {
        double made = land + (lie.low - land) * lie.raise;
        double deep = Math.clamp((lie.low - land - 12) / 22, 0.0, 1.0) * WatercourseBanks.fade(Math.clamp((off - 2 * FIRM) / 8, 0.0, 1.0));
        double sure = deep * WatercourseBanks.fade(Math.clamp((made - land - 1) / 7, 0.0, 1.0));
        if (sure <= 0) return lie;
        // Hollows reach back in it to the land that was there, and what lies between them stands out in buttresses.
        double hollow = Math.clamp(0.3 + 1.1 * noise(seed + 22, x, z, 17) + 0.55 * noise(seed + 23, x, z, 7.5), 0.0, 1.0);
        made -= 0.75 * (made - land) * hollow * sure * WatercourseBanks.fade(Math.clamp((off - 2.5 * FIRM) / 8, 0.0, 1.0));
        double share = 0.85 * sure * Math.clamp(0.75 + 0.5 * noise(seed + 2, x, z, 41), 0.0, 1.0);
        double raise = lie.raise + (1 - lie.raise) * sure;
        double low = land + (ledges(seed, x, z, made, share, 1 + 1.1 * deep) - land) / raise;
        return new Lie(low, raise, lie.high, lie.keep);
    }

    /** How hilly land is taken to be where nobody looked. */
    private static final double HILLY = 0.35;

    /**
     * The heights that ground beside a smaller lake is built up and cut down to, over its water. Those lakes lie on level
     * land and shape less of it, so theirs are heights rather than shares.
     */
    static double[] heights(WatercourseTerrain terrain, long seed, int x, int z, int water, double off, double reach) {
        double land = land(terrain, x, z) - water;
        Lie lie = lie(seed, x, z, off, reach, land, HILLY);
        double low = lie.raise > 0 ? land + (lie.low - land) * lie.raise : land - 1;
        return new double[]{low, Math.max(low, lie.high + Math.max(0, land - lie.high) * lie.keep)};
    }

    /** About how high the land lies, from the lattice whose heights all searches share. */
    static double land(WatercourseTerrain terrain, int x, int z) {
        int x0 = x & -8;
        int z0 = z & -8;
        double tx = (x - x0) / 8.0;
        double tz = (z - z0) / 8.0;
        return (terrain.floor(x0, z0) * (1 - tx) + terrain.floor(x0 + 8, z0) * tx) * (1 - tz)
                + (terrain.floor(x0, z0 + 8) * (1 - tx) + terrain.floor(x0 + 8, z0 + 8) * tx) * tz;
    }

    /** How high ground may stand beside the basin below a big fall: an even bank broken into spurs, hollows and ledges. */
    static double basin(long seed, int x, int z, double off, double reach) {
        double along = Math.max(0, off * (1 + 0.4 * noise(seed + 8, x, z, 19)) + (2.6 * noise(seed + 3, x, z, 12) + 1.3 * noise(seed + 4, x, z, 6.5)) * Math.min(1, off / 5));
        return ledges(seed, x, z, WatercourseBanks.rise(along, reach, 0), Math.clamp(0.45 + 0.6 * noise(seed + 2, x, z, 41), 0, 0.9));
    }

    /** How steep the land stands at the water: 0 for beaches and 1 for bluffs, which high land mostly has. */
    static double bluff(long seed, int x, int z, double land) {
        return Math.clamp(0.16 + 0.75 * noise(seed + 9, x, z, 85) + 0.4 * noise(seed + 10, x, z, 33) + 0.05 * land, 0.0, 1.0);
    }

    /** Lays a slope into ledges of uneven height, by a share of the way. */
    private static double ledges(long seed, int x, int z, double high, double share) {
        return ledges(seed, x, z, high, share, 1);
    }

    private static double ledges(long seed, int x, int z, double high, double share, double much) {
        if (share <= 0) return high;
        double tall = (4.2 + 1.8 * noise(seed + 11, x, z, 47)) * much;
        double shift = 0.8 * noise(seed + 12, x, z, 38);
        double up = high / tall + shift;
        double whole = Math.floor(up);
        double step = whole + WatercourseBanks.fade(Math.clamp((up - whole - 0.5) / 0.4, 0.0, 1.0));
        return high + ((step - shift) * tall - high) * share;
    }

    /**
     * How deep a lake is. The bed goes on as the shore begins, with shelves and drops, and lies higher where the lake
     * drowned a hill.
     *
     * @param off  how far a place lies from the shore
     * @param land about how high the land lay there over the water
     * @param most how deep the middle of the lake is
     */
    static double depth(long seed, int x, int z, double off, double land, double most) {
        double small = noise(seed + 13, x, z, 13);
        double uneven = 1.7 * noise(seed + 14, x, z, 37) + 0.9 * small;
        double from = Math.max(0, off - 1);
        double way = Math.max(0, from * (1 + 0.55 * noise(seed + 15, x, z, 23)) + (4.5 * small + 2 * noise(seed + 16, x, z, 6)) * Math.min(1, from / 7));
        double steep = 0.14 + 0.8 * bluff(seed, x, z, 0.6 * land);
        double down = Math.min(most + 2 * uneven, 1.2 + steep * way + 0.004 * way * way + uneven * Math.min(1, from / 8));
        down = 1.2 + (down - 1.2) * (1 - 0.6 * WatercourseBanks.fade(Math.clamp((land - 2) / 14, 0.0, 1.0)));
        // A hollow of the land stays as deep as it is, but its sides go down no faster than one can wade.
        return Math.max(down, Math.min(-land, 1.2 + 0.8 * way));
    }

    // --- in the columns of the ground ---

    /** Parts of a block that heights are kept in beside the shares, and where they lie in that number. */
    private static final double FINE = 64;
    private static final int LOW = 21;
    private static final int HIGH = 37;
    private static final long SET = 1L << 53;

    /** What a lake asks of a column, in one number that is never 0. {@code rock} is for places too steep for soil. */
    static long packed(Lie lie, boolean rock) {
        return SET | part(lie.raise) | (long) part(lie.keep) << KEEP | (rock ? 1L << ROCK : 0)
                | (fine(lie.low) & 0xFFFFL) << LOW | (fine(Math.max(lie.low, lie.high)) & 0xFFFFL) << HIGH;
    }

    private static long fine(double height) {
        return Math.round(FINE * Math.clamp(height, -500.0, 500.0));
    }

    /** The shares and the mark for rock in such a number, which a column keeps for its ground. */
    static int kept(long packed) {
        return (int) (packed & (1L << LOW) - 1);
    }

    static double low(long packed) {
        return (short) (packed >> LOW) / FINE;
    }

    static double high(long packed) {
        return (short) (packed >> HIGH) / FINE;
    }

    private static int part(double share) {
        return (int) Math.round(WHOLE * Math.clamp(share, 0.0, 1.0));
    }

    /** Low ground once it is brought up to the ridge. */
    static int raise(Column column, int ground) {
        double share = (column.floor() & (1 << KEEP) - 1) / (double) WHOLE;
        return Math.max(ground, (int) Math.floor(ground + (column.stand() - ground) * share + 0.5));
    }

    /** High ground once it has come down to the slope. */
    static int cut(Column column, int ground) {
        double share = (column.floor() >> KEEP & (1 << KEEP) - 1) / (double) WHOLE;
        return Math.min(ground, (int) Math.floor(column.top() + Math.max(0, ground - column.top()) * share + 0.5));
    }

    /** Whether rock shows at such a column where it was shaped. */
    static boolean rock(Column column) {
        return (column.floor() & 1 << ROCK) != 0;
    }

    /** What such ground is built up of: the soil that lay there, or the rock of the place where that would not stay. */
    static BlockState ground(WorldGenLevel level, net.minecraft.core.BlockPos.MutableBlockPos pos, Column column, BlockState surface, int ground) {
        if (!rock(column)) return surface;
        BlockState found = Blocks.STONE.defaultBlockState();
        for (int y = ground; y > ground - 9; y--) {
            BlockState state = WatercourseDecoration.natural(level.getBlockState(pos.setY(y)));
            if (level.getBlockState(pos).is(state.getBlock()) && WatercourseFeature.holds(state) && !(state.getBlock() instanceof FallingBlock)) {
                found = state;
                break;
            }
        }
        return found;
    }

    private static double noise(long seed, double x, double z, double wide) {
        return WatercourseBanks.noise(seed, x / wide, z / wide);
    }
}
