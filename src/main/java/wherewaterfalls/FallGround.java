package wherewaterfalls;

import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;

import java.util.List;

/**
 * Where a theme lays its own rock, moss and rubble: on its falls and around their feet, and in a narrow edge along the
 * water between them. That edge comes and goes, and past it the land is as it was before the course.
 */
final class FallGround {
    private static final long EDGE_SALT = 0x46616C6C47726E64L;
    /** The lowest drop that is dressed. Lower steps are rapids in the land's own rock. */
    private static final int LEAST = 4;
    /** How far a theme reaches around a low fall, how much further for each block a fall is higher, and at the most. */
    private static final double REACH = 5;
    private static final double HIGHER = 0.4;
    private static final double MOST = 12;
    /** Above the lip a theme ends sooner than below it, by this factor. */
    private static final double BEHIND = 1.3;
    private static final long RIVER_SALT = 0x4564676557617465L;
    /** How far a theme reaches from the water between the falls, how close to a fall that counts, and how long a stretch is. */
    private static final double RIVER = 4.5;
    private static final double EDGE = 0.85;
    private static final double STRETCH = 17;
    /** How far it reaches around the shaft of a sinkhole. */
    private static final double SINK = 5;

    private FallGround() {}

    /**
     * How close a column is to a fall of its course, from 1 at the fall down to 0 where nothing of the theme is left. The
     * water's edge away from the falls counts as some way off a fall.
     */
    static double near(List<WatercourseShape> shapes, Column column, int x, int z) {
        double nearest = edge(column, x, z);
        for (WatercourseShape shape : shapes) {
            if (shape.course.cell().key() != column.course()) continue;
            for (Step step : shape.steps) {
                if (step.drop() < LEAST) continue;
                double reach = Math.min(MOST, REACH + HIGHER * step.drop());
                double aside = Math.max(0, Math.abs(step.across(x, z)) - step.lip());
                if (aside >= reach) continue;
                double past = step.past(x, z);
                double away = Math.hypot(aside, past < 0 ? -BEHIND * past : Math.max(0, past - 1));
                nearest = Math.max(nearest, 1 - away / reach);
            }
            nearest = Math.max(nearest, PunchbowlFalls.near(shape, x, z));
            if (shape.sink != null) {
                double away = Math.hypot(x + 0.5 - shape.sink.x(), z + 0.5 - shape.sink.z()) - shape.sink.radius();
                nearest = Math.max(nearest, Math.min(1, 1 - away / SINK));
            }
            if (shape.spiral != null) nearest = Math.max(nearest, shape.spiral.near(x, z));
            if (shape.great != null) {
                var site = shape.great.site;
                double away = shape.great.form != null ? shape.great.fromLip(x, z)
                        : Math.abs(Math.hypot(x + 0.5 - site.x(), z + 0.5 - site.z()) - site.radius());
                nearest = Math.max(nearest, 1 - away / MOST);
            }
            if (shape.slide != null) nearest = Math.max(nearest, shape.slide.near(x, z));
            if (shape.tiered != null) nearest = Math.max(nearest, shape.tiered.near(x, z));
            if (shape.colossal != null) nearest = Math.max(nearest, shape.colossal.near(x, z));
            if (shape.circle != null) nearest = Math.max(nearest, shape.circle.near(x, z, REACH));
            if (shape.keyhole != null) nearest = Math.max(nearest, shape.keyhole.near(x, z));
        }
        return nearest;
    }

    /** The same for the edge of the water anywhere along a course, which wears the theme in some stretches and not in others. */
    private static double edge(Column column, int x, int z) {
        if (column.kind() != Kind.WATER && column.kind() != Kind.BANK) return 0;
        double excess = column.kind() == Kind.WATER ? 0 : Math.max(0, column.excess());
        if (excess >= RIVER) return 0;
        double stretch = 0.8 + 1.6 * WatercourseBanks.noise(column.course() ^ RIVER_SALT, x / STRETCH, z / STRETCH);
        return EDGE * (1 - excess / RIVER) * Math.clamp(stretch, 0.0, 1.0);
    }

    /** Whether the theme shows in a block so near to a fall. It runs out in an uneven edge. */
    static boolean shows(double near, long seed, int x, int y, int z) {
        return near > 0 && near > 0.3 + 0.35 * WatercourseBanks.noise(seed ^ EDGE_SALT, x / 3.6, y / 3.6, z / 3.6);
    }
}
