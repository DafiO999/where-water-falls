package wherewaterfalls;

import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

/**
 * Shapes the hollow behind water that falls clear of the rock. Spray and frost eat such a place out unevenly: it goes
 * deepest somewhere behind the middle of the fall and closes towards both ends, its roof comes down and its floor
 * rises towards the back, and harder rock stands out between bays.
 */
final class WatercourseHollows {
    private static final long SALT = 0x486F6C6C6F777321L;
    /** The rock between the highest open block and the bed of the water above. */
    private static final int ROOF = 2;
    /** How much further than the hollow is on average its deepest bays go. */
    static final int DEEPER = 2;
    /** The rock laid under a floor that lies dry, for caves may run below it. */
    static final int FOOTING = 4;
    /** Shares of the hollow's height by which the roof comes down and the floor rises where it ends. */
    private static final double ARCH = 0.6;
    private static final double RISE = 0.45;

    /** How much of the walls stands out: the lower, the more. */
    private static final double BOSS = 0.08;

    private WatercourseHollows() {}

    /** The open part of a column, with the block its floor is and the surface of the water on that, if any. */
    record Open(int floor, int under, int roof) {}

    /**
     * What is open in a column above a step whose {@linkplain Step#recess() recess} it may lie in, or null for none.
     *
     * @param bed the solid block under the water that runs over it
     */
    static Open of(Step step, int x, int z, int bed, long seed) {
        if (step.style() == Style.BOWL) return step.bowl().behind(x, z, bed, step.below());
        double across = step.across(x, z);
        double in;
        double end;
        if (step.style() == Style.HORSESHOE) {
            double along = step.along(x, z);
            in = Math.hypot(along, across) - step.radius();
            // Counted along the bite, from its back to where its arms begin.
            double angle = Math.atan2(across, -along);
            across = angle * step.radius();
            end = Math.abs(angle) / (Math.PI / 2);
        } else {
            in = WatercourseRims.bow(step, across) - step.along(x, z);
            end = Math.abs(across) / Math.max(1, step.lip() - 1);
        }
        if (in <= 0 || end >= 1) return null;
        long own = WatercoursePlanner.mix(seed ^ SALT, step.line(), (int) step.center());
        double most = step.recess() + DEEPER;
        double bays = WatercourseBanks.noise(own, across / 2.9, step.above() / 7.0);
        double ribs = WatercourseBanks.noise(own + 1, across / 1.4, 0);
        double reach = Math.min(most, most * (0.6 + 0.5 * bays) * Math.sqrt(1 - end * end) + 1.1 * ribs);
        if (in > reach) return null;
        double back = in / (reach + 0.35);
        int top = bed - ROOF;
        double high = top - step.below();
        double rough = WatercourseBanks.noise(own + 2, x / 2.3, z / 2.3);
        double heap = WatercourseBanks.noise(own + 3, x / 2.3, z / 2.3);
        int roof = top - (int) Math.max(0, Math.round(high * ARCH * back * back * (1 + 0.5 * rough) + 1.3 * rough));
        int rise = (int) Math.max(0, Math.round(high * RISE * back * back * (1 + 0.7 * heap) + 1.1 * heap - 0.5));
        if (roof - step.below() - rise < 2) return null;
        // The pool reaches in under the fall and shoals towards the back.
        if (rise == 0) return new Open(step.below() - Math.max(1, step.plunge() - (int) (1.5 * in)), step.below(), roof);
        return new Open(step.below() + rise, step.below() + rise, roof);
    }

    /**
     * Whether rock stands out into the hollow here, a block from the wall it is part of. A column of the plans is open
     * from one height to another, so without this the walls would run straight up.
     *
     * @param beside the columns on the four sides
     */
    static boolean boss(Column column, Column[] beside, int x, int y, int z, long seed) {
        if (!column.recessed() || y <= column.under() || y > column.roof()) return false;
        if (WatercourseBanks.noise(seed ^ SALT, x / 2.1, y / 1.9, z / 2.1) < BOSS) return false;
        for (Column side : beside) {
            if (side.kind() != Kind.WATER || side.level() != column.level() || y > side.bed()) continue;
            if (!side.recessed() || y <= side.floor() || y > side.roof()) return true;
        }
        return false;
    }
}
