package wherewaterfalls;

import net.minecraft.tags.BiomeTags;
import wherewaterfalls.StillWater.Canvas;
import wherewaterfalls.StillWater.Form;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Mouths where a course comes to the sea or a large lake over low land: shallow arms leave it one after the other and find
 * their own way to the shore, with bars of sand or gravel between them and a few low ones out in the shallows. The
 * course itself goes on as it did, as the widest of them.
 */
final class RiverMouths {
    /** How many of the courses that come out over low land spread into a fan. Others have no room for one. */
    private static final double SHARE = 0.8;
    private static final long BAR_SALT = 0x4261727353616E64L;
    /** How high above the water the land may lie where an arm crosses it, and where a bar takes its place. */
    private static final double HIGH = 3.6;
    private static final double LOW = 2.6;
    /** How far out into the shallows bars lie, and how deep the water may be there. */
    private static final double OUT = 21;
    private static final int SHALLOW = 6;

    private RiverMouths() {}

    /** A place on the way of an arm, and half its width there. */
    private record Point(double x, double z, double half) {}

    /** The mouth of a course, or null where it has none or the land has no room for it. */
    static StillWater plan(RiverPonds.Planner land, SplittableRandom random) {
        WatercourseShape shape = land.shape;
        var outlet = shape.course.outlet();
        boolean sea = outlet.type() == Watercourse.OutletType.SEA;
        // It belongs to the last stretch of the course.
        if (land.end != shape.count - 1) return null;
        if (!sea && outlet.type() != Watercourse.OutletType.LAKE || random.nextDouble() >= SHARE * land.terrain.settings().common(Setting.MOUTHS, Setting.MOUTHS_COMMON) || shape.sink != null) return null;
        int water = outlet.y();
        int last = shape.count - 1;
        if (shape.level[last] != water) return null;
        // Where the course meets the shore.
        int shore = last;
        while (shore > last - 34 && shore > 2 && wet(land.terrain, (int) Math.floor(shape.xs[shore]), (int) Math.floor(shape.zs[shore]), water)) shore -= 2;
        int calm = shore;
        while (calm > land.start + 3 && shape.level[calm - 1] == water && shore - calm < 80) calm--;
        double roll = random.nextDouble();
        int run = (int) (shape.river ? 24 + 40 * roll : 11 + 17 * roll);
        run = Math.min(run, shore - calm - 3);
        if (run < (shape.river ? 12 : 7)) return null;
        int apex = shore - run;
        int x = (int) Math.floor(shape.xs[shore]);
        int z = (int) Math.floor(shape.zs[shore]);
        if (land.terrain.nearVillage(x, z) || shape.slot[apex] || WaterfallBiomes.floating(land.terrain.biome(x, water, z))) return null;
        if (land.terrain.biome(x, water, z).is(BiomeTags.IS_BADLANDS)) return null;

        double ax = shape.xs[apex];
        double az = shape.zs[apex];
        double heading = Math.atan2(shape.zs[last] - az, shape.xs[last] - ax);
        if (!sea && !large(land, shape.xs[shore], shape.zs[shore], heading)) return null;
        long salt = random.nextLong();
        int wanted = 2 + (int) ((shape.river ? 3.4 : 1.6) * random.nextDouble());
        double spread = Math.toRadians(30 + 34 * random.nextDouble());
        List<List<Point>> arms = new ArrayList<>();
        int side = random.nextBoolean() ? 1 : -1;
        for (int k = 0; k < wanted; k++) {
            // They leave on either side in turn, the outermost of them first.
            int rank = k / 2;
            double turn = side * spread * (1 - 0.42 * rank) * (0.8 + 0.4 * random.nextDouble());
            int leaves = Math.min(shore - 3, apex + (int) (run * (0.32 * rank + 0.3 * random.nextDouble())));
            double half = shape.river ? 1.2 + 1.3 * random.nextDouble() : 0.9 + 0.5 * random.nextDouble();
            List<Point> arm = arm(land, leaves, heading, turn, half, water, run, salt + 31 * k);
            if (arm != null) arms.add(arm);
            side = -side;
        }
        if (arms.isEmpty()) return null;
        double minX = Math.min(ax, shape.xs[last]), maxX = Math.max(ax, shape.xs[last]);
        double minZ = Math.min(az, shape.zs[last]), maxZ = Math.max(az, shape.zs[last]);
        for (List<Point> arm : arms) {
            for (Point point : arm) {
                minX = Math.min(minX, point.x);
                maxX = Math.max(maxX, point.x);
                minZ = Math.min(minZ, point.z);
                maxZ = Math.max(maxZ, point.z);
            }
        }
        double beyond = 7;
        Canvas canvas = new Canvas(minX - beyond, minZ - beyond, maxX + beyond, maxZ + beyond);
        flood(canvas, land, water);
        for (List<Point> arm : arms) dig(canvas, shape, arm, water, salt);
        int bars = bars(canvas, land, arms, water, apex, shore, heading, shape.river ? OUT : OUT * 0.6, salt);
        canvas.drop(10, StillWater.BAR);
        canvas.deepen(2, salt);
        StillWater mouth = canvas.finish(Form.MOUTH, shape.theme[Math.max(0, shore - 1)], shore,
                arms.size() + (arms.size() == 1 ? " arm" : " arms") + (bars > 60 ? " and bars" : ""));
        return mouth.area >= 24 ? mouth : null;
    }

    /** Whether a lake is as wide as a fan needs, looking out from where the course reaches it. */
    private static boolean large(RiverPonds.Planner land, double x, double z, double heading) {
        int wet = 0;
        for (int far = 10; far <= 34; far += 12) {
            for (int side = -1; side <= 1; side++) {
                double angle = heading + 0.6 * side;
                if (land.wet(x + Math.cos(angle) * far, z + Math.sin(angle) * far)) wet++;
            }
        }
        return wet >= 6;
    }

    private static boolean wet(WatercourseTerrain terrain, int x, int z, int water) {
        return terrain.floor(x, z) < water && terrain.surface(x, z) == water;
    }

    /** The way of an arm from the course to the shore, or null where it doesn't get there over low land. */
    private static List<Point> arm(RiverPonds.Planner land, int leaves, double heading, double turn, double half, int water, int run, long salt) {
        WatercourseShape shape = land.shape;
        double x = shape.xs[leaves];
        double z = shape.zs[leaves];
        List<Point> way = new ArrayList<>();
        int out = 0;
        double wide = shape.river ? 1 : 0.7;
        for (int k = 0; k < 2.3 * run + 14; k++) {
            // It swings out first and then turns towards the sea.
            double part = Math.min(1, k / (0.75 * run));
            double angle = heading + turn * (1.55 - 1.0 * part) + 0.75 * WatercourseBanks.noise(salt, k / 11.0, 0.5);
            x += Math.cos(angle);
            z += Math.sin(angle);
            var spot = land.spot(shape, x, z);
            boolean own = spot.off() <= 1;
            if (!own && !land.free(x, z, new RiverPonds.Spot(Math.min(spot.off(), 20), spot.index()))) return null;
            double uneven = half * (1 + 0.35 * WatercourseBanks.noise(salt + 1, k / 6.0, 0.5)) + wide * 0.5 * part;
            way.add(new Point(x, z, uneven));
            if (land.wet(x, z) && wet(land.terrain, (int) Math.floor(x), (int) Math.floor(z), water)) {
                if (++out >= 4) return k < 8 ? null : way;
            } else {
                out = 0;
                if (!own && land.shaped(x, z, spot) > water + HIGH) return null;
            }
        }
        return null;
    }

    /** Marks the water the land has by itself, reading only the columns near its shore one by one. */
    private static void flood(Canvas canvas, RiverPonds.Planner land, int water) {
        WatercourseTerrain terrain = land.terrain;
        for (int i = 0; i < canvas.mark.length; i++) {
            int x = canvas.x0 + i / canvas.length;
            int z = canvas.z0 + i % canvas.length;
            int cx = Math.floorDiv(x, 8) * 8;
            int cz = Math.floorDiv(z, 8) * 8;
            int deep = 0;
            int high = 0;
            for (int k = 0; k < 4; k++) {
                int floor = terrain.floor(cx + 8 * (k & 1), cz + 8 * (k >> 1));
                if (floor < water - 2) deep++;
                if (floor >= water + 2) high++;
            }
            if (high == 4 || deep < 4 && !wet(terrain, x, z, water)) continue;
            canvas.mark[i] = StillWater.SEA;
            canvas.level[i] = water;
        }
    }

    private static void dig(Canvas canvas, WatercourseShape shape, List<Point> arm, int water, long salt) {
        for (Point point : arm) {
            int reach = (int) Math.ceil(point.half + 1);
            for (int x = (int) Math.floor(point.x) - reach; x <= point.x + reach; x++) {
                for (int z = (int) Math.floor(point.z) - reach; z <= point.z + reach; z++) {
                    int i = canvas.at(x, z);
                    if (i < 0 || canvas.mark[i] != StillWater.SHORE) continue;
                    double off = Math.hypot(x + 0.5 - point.x, z + 0.5 - point.z) - point.half
                            + 0.4 * WatercourseBanks.noise(salt + 9, x / 3.1, z / 3.1);
                    if (off > 0) continue;
                    WatercourseShape.Probe probe = shape.nearest(x, z);
                    canvas.water(x, z, water, StillWater.WATER);
                    canvas.course[i] = probe != null && probe.inside() <= 0;
                }
            }
        }
    }

    /** Lays bars on the low land between the arms and in the shallows before them. Returns how many blocks of them. */
    private static int bars(Canvas canvas, RiverPonds.Planner land, List<List<Point>> arms, int water, int apex, int shore,
                            double heading, double out, long salt) {
        WatercourseShape shape = land.shape;
        double sx = shape.xs[shore];
        double sz = shape.zs[shore];
        double ax = shape.xs[apex];
        double az = shape.zs[apex];
        double fan = Math.hypot(sx - ax, sz - az);
        // How widely the arms fan out to either side, seen from where the first of them leaves.
        double left = -0.12;
        double right = 0.12;
        for (List<Point> arm : arms) {
            Point end = arm.getLast();
            double angle = Math.IEEEremainder(Math.atan2(end.z - az, end.x - ax) - heading, 2 * Math.PI);
            left = Math.min(left, angle);
            right = Math.max(right, angle);
        }
        double thick = 0.12 + 0.25 * WatercourseBanks.noise(salt + 12, 0.5, 0.5);
        int laid = 0;
        for (int x = canvas.x0; x < canvas.x0 + canvas.width; x++) {
            for (int z = canvas.z0; z < canvas.z0 + canvas.length; z++) {
                int i = canvas.at(x, z);
                if (i < 0 || canvas.mark[i] != StillWater.SHORE && canvas.mark[i] != StillWater.SEA) continue;
                double dx = x + 0.5 - ax;
                double dz = z + 0.5 - az;
                double angle = Math.IEEEremainder(Math.atan2(dz, dx) - heading, 2 * Math.PI);
                double far = Math.hypot(dx, dz);
                double beside = Math.max(left - angle, angle - right) * far;
                if (beside > 4 || far > fan + out + 6) continue;
                if (canvas.mark[i] == StillWater.SHORE) {
                    if (beside > 1.5 || land.ground(x, z) > water + LOW) continue;
                    canvas.mark[i] = StillWater.BAR;
                    laid++;
                    continue;
                }
                // Low ridges across the way the water comes, fewer and smaller further out.
                WatercourseShape.Probe probe = shape.nearest(x, z);
                if (probe != null && probe.inside() < 2.2 || land.ground(x, z) < water - SHALLOW) continue;
                double open = Double.MAX_VALUE;
                for (List<Point> arm : arms) {
                    for (int k = arm.size() - 1; k >= Math.max(0, arm.size() - 9); k--) {
                        Point point = arm.get(k);
                        open = Math.min(open, Math.hypot(x + 0.5 - point.x, z + 0.5 - point.z) - point.half);
                    }
                }
                if (open < 1.6) continue;
                double u = (dx * Math.cos(heading) + dz * Math.sin(heading)) / 6.5;
                double v = (dz * Math.cos(heading) - dx * Math.sin(heading)) / 12;
                double ridge = WatercourseBanks.noise(salt ^ BAR_SALT, u, v) + 0.3 * WatercourseBanks.noise(salt ^ BAR_SALT + 1, x / 3.7, z / 3.7);
                double gone = Math.max(0, (far - fan) / out);
                if (ridge < 0.18 - thick + 0.75 * gone + 0.12 * Math.max(0, beside)) continue;
                canvas.mark[i] = StillWater.BAR;
                laid++;
            }
        }
        return laid;
    }
}
