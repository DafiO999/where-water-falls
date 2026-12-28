package wherewaterfalls;

import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Seep;
import wherewaterfalls.UndergroundRiver.Way;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * The outer end of a gallery: a winding gully with broken sides that runs down under an overhang of the land and on
 * into the dark. A few take in a brook, which drops over the side of the gully and runs a little way in.
 *
 * <p>Every number is kept for each point of the gallery, those before {@code from} unused.
 *
 * @param from   the first point shaped this way; the gallery before it is an ordinary one
 * @param lip    the first point under the open sky
 * @param bow    how far the edge of the overhang bends back, in blocks along the way for each block beside it
 * @param ground the height of the ground, between blocks too, so its edges don't run straight across
 * @param left   how far the ground reaches on the side where {@code side} is negative
 * @param right  the same on the other side
 * @param steep  how steeply the sides rise beyond that, in blocks for each block outwards
 * @param brook  the water that runs in, or null
 * @param remains what is left all along the gallery of the water that once fell through it
 */
record UndergroundMouth(long seed, int from, int lip, double bow, float[] ground, float[] left, float[] right,
                        float[] steep, Brook brook, List<Puddle> remains) {
    private static final int NONE = Integer.MIN_VALUE;
    /** Highest a side rises above the ground before it surely meets the land. */
    private static final int HIGHEST = 18;
    /** How far from its line a gully can still cut the land. */
    static final int REACH = 18;
    /** How far from the edge of the overhang a brook can rise. */
    static final int BROOK_REACH = 28;
    /** Half the width of the trodden line, which stays free of rubble. */
    private static final double TRODDEN = 1.3;

    /**
     * A brook that rises near a mouth and falls into it. Its points run with the water, one block apart.
     *
     * @param lip the last point above the fall
     * @param sky how high the land over its upper part is open
     */
    record Brook(double[] x, double[] z, int[] level, float[] half, int lip, int sky, WaterfallEffects.Impact impact) {
        boolean same(Brook other) {
            return other != null && Arrays.equals(x, other.x) && Arrays.equals(z, other.z)
                    && Arrays.equals(level, other.level) && Arrays.equals(half, other.half) && lip == other.lip
                    && sky == other.sky && Objects.equals(impact, other.impact);
        }

        Brook heard(WaterfallEffects.Impact impact) {
            return new Brook(x, z, level, half, lip, sky, impact);
        }
    }

    /**
     * One block of water sunk into the ground of a gallery.
     *
     * @param spring the height of a source in the rock over it whose water trickles down into it, or
     *               {@link Integer#MIN_VALUE}
     */
    record Puddle(int x, int z, int spring) {}

    boolean same(UndergroundMouth other) {
        return other != null && seed == other.seed && from == other.from && lip == other.lip && bow == other.bow
                && Arrays.equals(ground, other.ground) && Arrays.equals(left, other.left)
                && Arrays.equals(right, other.right) && Arrays.equals(steep, other.steep)
                && (brook == null ? other.brook == null : brook.same(other.brook)) && remains.equals(other.remains);
    }

    UndergroundMouth with(Brook brook) {
        return new UndergroundMouth(seed, from, lip, bow, ground, left, right, steep, brook, remains);
    }

    UndergroundMouth with(List<Puddle> remains) {
        return new UndergroundMouth(seed, from, lip, bow, ground, left, right, steep, brook, remains);
    }

    /** The point of a gallery nearest a column. */
    static int nearest(Way way, double cx, double cz) {
        int index = 0;
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i < way.size(); i++) {
            double dx = way.x()[i] - cx;
            double dz = way.z()[i] - cz;
            double square = dx * dx + dz * dz;
            if (square < nearest) {
                nearest = square;
                index = i;
            }
        }
        return index;
    }

    /**
     * What the mouth makes of a column, or {@code before}, what the river made of it, where the mouth leaves it alone.
     *
     * @param index the nearest point of the gallery
     */
    Column column(Way way, List<Seep> seeps, Column before, int index, int x, int z, UndergroundTheme.Look look) {
        if (before != null && !before.solid()) return before;
        double cx = x + 0.5;
        double cz = z + 0.5;
        double broad = UndergroundRiver.noise(seed, x / 6.5, 0, z / 6.5);
        double fine = UndergroundRiver.noise(seed + 1, x / 2.6, 0, z / 2.6);
        Column dry = index < from ? before : gully(way, seeps, before, index, cx, cz, x, z, broad, fine, look);
        if (brook == null) return dry;

        int near = -1;
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i < brook.x.length; i++) {
            double dx = brook.x[i] - cx;
            double dz = brook.z[i] - cz;
            double square = dx * dx + dz * dz;
            if (square < nearest) {
                nearest = square;
                near = i;
            }
        }
        double edge = Math.sqrt(nearest) - brook.half[near] - fine * 0.4;
        boolean above = near <= brook.lip;
        int level = brook.level[near];
        if (edge <= 0) {
            boolean open = above || dry != null && !dry.solid() && dry.outside();
            int roof = above ? brook.sky : dry != null && !dry.solid() ? Math.max(dry.roof(), level + 3) : level + 3;
            return new Column(false, level - (edge < -0.9 ? 2 : 1), level, NONE, roof, NONE, 0, NONE, NONE, 0, false,
                    look, NONE, open, false);
        }
        if (!above || edge > 7) return dry;
        // Its own shallow banks, and in the gully a shoulder of rock that carries it out to where it falls.
        boolean gully = dry != null && !dry.solid() && dry.outside();
        double bank = edge < 3 ? level + 0.3 + edge * 0.9 + Math.max(0, fine) : Double.MAX_VALUE;
        double shoulder = level - Math.max(0, edge - 1) * (2.2 + broad) + fine * 0.8;
        double beside = Math.sqrt(square(way.x()[index] - cx) + square(way.z()[index] - cz));
        double floor = Math.min(gully ? dry.floor() : Double.MAX_VALUE, bank);
        if (gully && beside > TRODDEN) floor = Math.max(floor, Math.min(level, shoulder));
        if (floor == Double.MAX_VALUE) return dry;
        return open((int) Math.floor(floor), gully ? Math.max(dry.roof(), brook.sky) : brook.sky, look);
    }

    private Column gully(Way way, List<Seep> seeps, Column before, int index, double cx, double cz, int x, int z,
                         double broad, double fine, UndergroundTheme.Look look) {
        int last = way.size() - 1;
        int behind = Math.max(0, index - 1);
        int ahead = Math.min(last, index + 1);
        double tx = way.x()[ahead] - way.x()[behind];
        double tz = way.z()[ahead] - way.z()[behind];
        double run = Math.max(1.0e-6, Math.hypot(tx, tz));
        double dx = cx - way.x()[index];
        double dz = cz - way.z()[index];
        double distance = Math.hypot(dx, dz);
        double at = index + Math.clamp((dx * tx + dz * tz) / run, -0.5, 0.5);
        double side = (dz * tx - dx * tz) / run;

        double core = Math.max(1.25, along(side > 0 ? right : left, at) + broad * 0.9 + fine * 0.35);
        double beyond = distance - core;
        // Level across the trodden line, uneven beside it.
        double loose = Math.clamp((distance - 0.8) / 1.6, 0.0, 1.0);
        double base = along(ground, at) + loose * (broad + fine * 0.45);
        int rubble = 0;
        if (distance > TRODDEN) {
            double stones = UndergroundRiver.noise(seed + 2, x / 2.1, 0, z / 2.1);
            rubble = stones > 0.62 && distance > 1.9 ? 2 : stones > 0.36 ? 1 : 0;
        }
        int sky = way.sky()[Math.max(index, lip)];
        boolean open = at + broad * 1.6 * Math.min(1, distance / 1.5) - bow * distance >= lip;
        int floor;
        int roof;
        if (open) {
            double rough = UndergroundRiver.noise(seed + 3, x / 8.0, 0, z / 8.0);
            double up = Math.max(0, beyond) * Math.clamp(along(steep, at) * (1 + 0.55 * rough), 0.5, 5);
            // Some of the rock breaks into ledges.
            if (rough > 0.05 && up > 1) up = Math.floor(up / 2.6) * 2.6 + Math.min(0.9, up % 2.6);
            if (up > 1) up += fine * 0.5;
            if (up > HIGHEST) return before;
            floor = (int) Math.floor(base + up) + rubble;
            roof = sky;
            if (floor >= roof - 1) return before;
        } else {
            double t = distance / (core + 0.2);
            Column rock = at > lip - 4 && beyond < HIGHEST ? shell(floor(base), look) : before;
            if (t >= 1) return rock;
            floor = (int) Math.floor(base + (t > 0.62 ? (t - 0.62) * 4 + Math.max(0, fine) : 0)) + rubble;
            roof = floor(along(ground, at)) + Math.max(t < 0.6 ? 3 : 2, (int) Math.round(
                    way.height()[index] * Math.sqrt(1 - t * t) + broad * 1.1 + fine * 0.7));
            if (roof < floor + 2) return rock;
        }
        for (Seep seep : seeps) {
            if (Math.abs(way.floor()[index] - seep.level()) > 1 || floor > seep.level()) continue;
            double rim = seep.rim().at(Math.atan2(cz - seep.z(), cx - seep.x()));
            double bent = (Math.hypot(cx - seep.x(), cz - seep.z()) + fine * 0.5) / rim;
            if (bent >= 1) continue;
            return new Column(false, seep.level() - (bent < 0.55 ? 2 : 1), seep.level(), NONE,
                    Math.max(roof, seep.level() + 2), NONE, 0, NONE, NONE, 0, false, look, NONE, open, false);
        }
        return open ? open(floor, roof, look) : new Column(false, floor, NONE, NONE, roof, NONE, 0, NONE, NONE, 0, false,
                look, NONE, false, false);
    }

    /** Ground under the open sky. */
    private static Column open(int floor, int roof, UndergroundTheme.Look look) {
        return new Column(false, floor, NONE, NONE, roof, NONE, 0, NONE, NONE, 0, false, look, NONE, true, false);
    }

    /** Untouched rock that a mouth opens beside, whose face is weathered. */
    private static Column shell(int floor, UndergroundTheme.Look look) {
        return new Column(true, floor, NONE, NONE, floor + 1, NONE, 0, NONE, NONE, 0, false, look, NONE, true, false);
    }

    private static double along(float[] values, double at) {
        int low = Math.clamp((int) Math.floor(at), 0, values.length - 1);
        int high = Math.min(values.length - 1, low + 1);
        double part = Math.clamp(at - low, 0.0, 1.0);
        return values[low] * (1 - part) + values[high] * part;
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }

    private static double square(double value) {
        return value * value;
    }

    /**
     * What the ground of a gully is made of, or null to leave what is there.
     *
     * @param surface the block that lay on the land here before
     * @param cut     how deep under the land the ground lies now
     * @param gentle  whether it lies about level with the ground beside it
     * @param firm    whether the block under it holds loose ground up
     * @param humid   whether moss grows here
     */
    static BlockState ground(long seed, BlockState surface, BlockState now, int cut, boolean gentle, boolean firm,
                             boolean humid, int x, int y, int z) {
        double patch = UndergroundRiver.noise(seed + 4, x / 5.0, y / 4.0, z / 5.0);
        double grain = UndergroundRiver.noise(seed + 5, x / 4.4, y / 4.4, z / 4.4);
        if (surface.is(BlockTags.SAND)) {
            boolean red = surface.is(Blocks.RED_SAND);
            if (firm && gentle && cut < 5 + patch * 4) return surface;
            return block(red ? Blocks.RED_SANDSTONE : Blocks.SANDSTONE);
        }
        if (surface.is(Blocks.SNOW_BLOCK) || surface.is(Blocks.POWDER_SNOW)) {
            return gentle && patch > -0.3 ? block(Blocks.SNOW_BLOCK) : null;
        }
        boolean soil = Waterscape.isSoil(surface);
        if (soil && gentle && cut < 3.5 + patch * 5) return surface;
        if (firm && grain > 0.42) return block(Blocks.GRAVEL);
        if (soil && grain > 0.12) return block(Blocks.COARSE_DIRT);
        if (grain > -0.15) return block(humid ? patch > 0.15 ? Blocks.MOSS_BLOCK : Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE);
        if (grain > -0.4) return block(Blocks.COBBLESTONE);
        // Bare dirt without grass looks dug.
        return now.is(Blocks.DIRT) ? block(humid ? Blocks.ROOTED_DIRT : Blocks.COARSE_DIRT) : null;
    }

    /** The bed of the brook. */
    static BlockState bed(long seed, boolean humid, int x, int y, int z) {
        double grain = UndergroundRiver.noise(seed + 6, x / 1.6, y / 1.6, z / 1.6);
        return block(grain > 0.35 ? Blocks.CLAY : grain > 0 ? Blocks.STONE
                : grain > -0.35 && humid ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE);
    }

    /** What weather makes of a block in the side of a gully, or null to leave it. */
    static BlockState face(long seed, BlockState now, boolean humid, int x, int y, int z) {
        double grain = UndergroundRiver.noise(seed + 7, x / 3.2, y / 2.2, z / 3.2);
        if (now.is(Blocks.DIRT)) {
            return grain > 0.3 ? block(humid ? Blocks.ROOTED_DIRT : Blocks.COARSE_DIRT) : grain < -0.45 ? block(Blocks.COARSE_DIRT) : null;
        }
        if (!Waterscape.isBandable(now)) return null;
        if (grain > 0.4) return block(humid ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE);
        if (grain > 0.2) return block(Blocks.COBBLESTONE);
        return grain < -0.45 ? block(Blocks.ANDESITE) : null;
    }

    private static BlockState block(Block block) {
        return block.defaultBlockState();
    }
}
