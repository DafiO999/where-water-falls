package wherewaterfalls;

import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Outline;
import wherewaterfalls.UndergroundRiver.Spring;
import wherewaterfalls.UndergroundRiver.Strand;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Pools that gather the water coming down into an underground river's halls, where there is room for them. Under a
 * thin fall from the roof or a side stream lies either a wide pool of the hall's lake, or a stair of up to three
 * basins in a mound of rock, each running over its rim into the next and the last into the lake.
 *
 * <p>All of it follows from the finished plan of the river and random numbers of its own, so it changes nothing else
 * about the river. The basins only say where water should stand and how high; what lies beside it is made to hold it
 * by {@link UndergroundFeature}, as everywhere in a river.
 *
 * @param basins the basins of each stair from its top down
 * @param landings where that water meets the lake
 */
record UndergroundPools(List<Basin> basins, List<Landing> landings) {
    private static final long POOL_SALT = 0x506F6F6C73556E64L;
    /** How wide the rim around a basin is. */
    static final double RIM = 1.3;
    /** How steeply the rock below a rim falls away, in blocks down for each one outwards. */
    private static final double FLANK = 1.5;
    /** How far beyond its rim nothing stands before an outlet. */
    private static final double FRONT = 2.5;
    /** Open blocks needed above a basin. */
    private static final int ROOM = 5;
    /** How often a stair of each length is drawn before a shorter one is. */
    private static final int TRIES = 10;

    /**
     * A basin held above the lake.
     *
     * @param level its water surface
     * @param outX  the direction its water leaves in
     * @param mouth half the width of its outlet
     * @param side  how far beside the outlet a second one lies, or 0 without one
     */
    record Basin(double x, double z, Outline rim, int level, double outX, double outZ, double mouth, double side) {
        /** How far a place lies outside the basin's water, negative inside it. */
        double beyond(double cx, double cz) {
            return Math.hypot(cx - x, cz - z) - rim.at(Math.atan2(cz - z, cx - x));
        }

        boolean outlet(double cx, double cz) {
            if ((cx - x) * outX + (cz - z) * outZ <= 0) return false;
            double across = (cz - z) * outX - (cx - x) * outZ;
            return Math.abs(across) < mouth || side != 0 && Math.abs(across - side) < 0.8;
        }
    }

    /**
     * A pool of the lake itself, with a channel from it to {@code toX}, {@code toZ} further out in the lake.
     *
     * @param steps how many basins run down to it
     */
    record Landing(double x, double z, Outline rim, double toX, double toZ, int level, int steps) {}

    /**
     * What the basins make of a place in a hall.
     *
     * @param level the water surface, or the ground where it is dry
     * @param depth how deep the water is, or 0 on dry ground
     */
    record Spot(int level, int depth) {}

    /** What the basins make of a place, or null where they leave it alone. {@code fine} frays their edges. */
    Spot at(double cx, double cz, double fine) {
        double flank = Double.NEGATIVE_INFINITY;
        for (Basin basin : basins) {
            double beyond = basin.beyond(cx, cz) + fine * 0.45;
            if (beyond <= 0) return new Spot(basin.level, beyond < -2.2 ? 3 : beyond < -1 ? 2 : 1);
            if (beyond <= RIM) {
                return basin.outlet(cx, cz) ? new Spot(basin.level, 1) : new Spot(basin.level + (fine > 0.4 ? 1 : 0), 0);
            }
            // The rock keeps out of the way of its water, or it would be raised to hold it back.
            if (beyond < RIM + FRONT && basin.outlet(cx, cz)) continue;
            flank = Math.max(flank, basin.level - 0.6 - (beyond - RIM) * FLANK + fine);
        }
        return flank == Double.NEGATIVE_INFINITY ? null : new Spot((int) Math.floor(flank), 0);
    }

    /** How far a place lies outside the pools of the lake that falls land in, negative inside them. */
    double beyond(double cx, double cz, double fine) {
        double nearest = Double.MAX_VALUE;
        for (Landing landing : landings) {
            double pool = Math.hypot(cx - landing.x, cz - landing.z)
                    - landing.rim.at(Math.atan2(cz - landing.z, cx - landing.x)) + fine * 0.5;
            double dx = landing.toX - landing.x;
            double dz = landing.toZ - landing.z;
            double at = Math.clamp(((cx - landing.x) * dx + (cz - landing.z) * dz) / Math.max(1e-6, dx * dx + dz * dz), 0, 1);
            double channel = Math.hypot(landing.x + dx * at - cx, landing.z + dz * at - cz) - 1.7 + fine * 0.6;
            nearest = Math.min(nearest, Math.min(pool, channel));
        }
        return nearest;
    }

    /** Finds room for pools in every hall of a river. */
    static UndergroundPools of(UndergroundRiver river) {
        var pools = new UndergroundPools(new ArrayList<>(), new ArrayList<>());
        for (Drop drop : river.drops) {
            if (drop.hall() < 0 || drop.height() < 7 || drop.lip() < river.length()) continue;
            if (river.treasure != null && drop.hall() == river.treasure.hall()) continue;
            int lip = drop.lip();
            var random = random(river, (int) Math.floor(river.points.x[lip]), (int) Math.floor(river.points.z[lip]));
            if (random.nextDouble() > 0.7) continue;
            double heading = Math.atan2(river.points.dz[lip], river.points.dx[lip]);
            pools.gather(river, river.halls.get(drop.hall()), drop, random, river.points.x[lip] + Math.cos(heading) * 1.4,
                    river.points.z[lip] + Math.sin(heading) * 1.4, heading, river.points.half[lip] + 1.6,
                    Math.min(3, (drop.height() - 3) / 3));
        }
        for (Spring spring : river.springs) {
            Hall hall = null;
            for (Hall other : river.halls) {
                double dx = spring.x() + 0.5 - other.x();
                double dz = spring.z() + 0.5 - other.z();
                if (spring.pool() == other.pool() && Math.hypot(dx, dz) < other.rim().at(Math.atan2(dz, dx))) hall = other;
            }
            // Springs in the mouth of a gallery have a pool of their own, and a hidden room is left as it was drawn.
            if (hall == null || river.treasure != null && hall == river.halls.get(river.treasure.hall())) continue;
            var random = random(river, spring.x(), spring.z());
            double x = spring.x() + 0.5;
            double z = spring.z() + 0.5;
            pools.gather(river, hall, null, random, x, z, Math.atan2(hall.z() - z, hall.x() - x), 2.4,
                    (random.nextInt(8) + 3) / 3);
        }
        for (Hall hall : river.halls) {
            if (hall.theme() == UndergroundTheme.LIMESTONE
                    && (river.treasure == null || hall != river.halls.get(river.treasure.hall()))) {
                pools.rimstone(river, hall);
            }
            if (hall.theme() == UndergroundTheme.HOT_SPRING) HotSpringHalls.pools(pools, river, hall);
        }
        return new UndergroundPools(List.copyOf(pools.basins), List.copyOf(pools.landings));
    }

    private static final long RIMSTONE_SALT = 0x52696D7374303636L;

    /** Lays stairs of rimmed pools at the foot of a limestone hall's walls, where water only seeps down. */
    private void rimstone(UndergroundRiver river, Hall hall) {
        var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ RIMSTONE_SALT, (int) hall.x(),
                (int) hall.z()));
        int wanted = random.nextInt(3);
        for (int i = 0; i < TRIES * wanted && wanted > 0; i++) {
            double angle = between(random, -Math.PI, Math.PI);
            double out = hall.rim().at(angle) * between(random, 0.68, 0.86);
            if (lay(river, hall, null, random, hall.x() + Math.cos(angle) * out, hall.z() + Math.sin(angle) * out,
                    angle + Math.PI, 1.5, 1 + random.nextInt(3), 0.6)) {
                wanted--;
            }
        }
    }

    private static SplittableRandom random(UndergroundRiver river, int x, int z) {
        return new SplittableRandom(WatercoursePlanner.mix(river.key ^ POOL_SALT, x, z));
    }

    /**
     * Lays a stair of basins, or only a wider pool, where water comes down.
     *
     * @param own     the side stream that falls here, or null under a thin fall
     * @param heading the way the stair leads, give or take
     * @param least   the smallest radius of the first basin
     * @param most    the most basins to lay
     */
    private void gather(UndergroundRiver river, Hall hall, Drop own, SplittableRandom random, double x, double z,
                        double heading, double least, int most) {
        for (int steps = most; steps >= 0; steps--) {
            for (int i = 0; i < TRIES; i++) {
                if (lay(river, hall, own, random, x, z, heading, least, steps, own == null ? 1.1 : 0.35)) return;
            }
        }
    }

    boolean lay(UndergroundRiver river, Hall hall, Drop own, SplittableRandom random, double x, double z,
                        double heading, double least, int steps, double turn) {
        int[] levels = new int[steps];
        int level = hall.pool();
        for (int i = steps - 1; i >= 0; i--) {
            level += random.nextInt(4) == 0 ? 3 : 2;
            levels[i] = level;
        }
        List<Basin> stair = new ArrayList<>();
        double way = heading + between(random, -turn, turn);
        double radius = least + between(random, 0.3, 1.8);
        for (int i = 0; i < steps; i++) {
            if (!fits(river, hall, own, x, z, radius + RIM, levels[i], i == 0) || i > 0 && cliff(river, hall, x, z)) return false;
            stair.add(new Basin(x, z, outline(random, radius), levels[i], Math.cos(way), Math.sin(way),
                    Math.min(radius * 0.6, between(random, 0.9, 2.1)),
                    random.nextDouble() < 0.45 ? (random.nextBoolean() ? 1 : -1) * radius * 0.6 : 0));
            double next = between(random, 2.7, 4.6);
            x += Math.cos(way) * (radius + RIM + next * 0.4);
            z += Math.sin(way) * (radius + RIM + next * 0.4);
            way += between(random, -0.5, 0.5);
            radius = next;
        }
        if (steps == 0) radius = Math.max(least, between(random, 3.6, 6.2));
        double angle = Math.atan2(z - hall.z(), x - hall.x());
        double away = Math.hypot(x - hall.x(), z - hall.z());
        // A side stream may fall right by the wall, but no stair of basins leads back into it.
        if (away > hall.rim().at(angle) * 0.95 && (own == null || steps > 0) || blocked(river, x, z, radius)) return false;
        // Straight towards the middle of the hall until the channel is well inside the lake.
        double reach = Math.min(away, Math.max(0, hall.lakeAt(angle) - 2));
        double toX = hall.x() + Math.cos(angle) * reach;
        double toZ = hall.z() + Math.sin(angle) * reach;
        if (steps > 0 && (cliff(river, hall, x, z) || cliff(river, hall, toX, toZ))) return false;
        for (double t = 0.25; t <= 1; t += 0.25) {
            if (blocked(river, x + (toX - x) * t, z + (toZ - z) * t, 1.7)) return false;
        }
        basins.addAll(stair);
        landings.add(new Landing(x, z, outline(random, radius), toX, toZ, hall.pool(), steps));
        return true;
    }

    /** Whether a basin with its rim has room in a hall, clear of the river, of other falls and of every way through. */
    boolean fits(UndergroundRiver river, Hall hall, Drop own, double x, double z, double reach, int level,
                         boolean first) {
        double angle = Math.atan2(z - hall.z(), x - hall.x());
        double share = Math.hypot(x - hall.x(), z - hall.z()) / hall.rim().at(angle);
        if (share > 0.92 && (own == null || !first)) return false;
        if (hall.roof(angle, Math.min(share, 0.85)) < level + ROOM) return false;
        if (blocked(river, x, z, reach)) return false;
        for (int s = 0; s < river.strands.size(); s++) {
            Strand strand = river.strands.get(s);
            if (own != null && own.lip() == strand.to()) continue;
            for (int i = strand.from(); i <= strand.to(); i++) {
                if (near(river.points.x[i], river.points.z[i], x, z, reach + river.points.half[i] + 1.5)) return false;
            }
        }
        for (Drop drop : river.drops) {
            if (drop != own && near(river.points.x[drop.lip()], river.points.z[drop.lip()], x, z,
                    reach + river.points.half[drop.lip()] + 5)) {
                return false;
            }
        }
        for (Spring spring : river.springs) {
            // Another thin fall may come down in the first basin or well clear of it, not on its rim.
            double away = Math.hypot(spring.x() + 0.5 - x, spring.z() + 0.5 - z);
            if (away > reach - RIM - 1.5 && away < reach + 1.5) return false;
        }
        for (Basin basin : basins) if (near(basin.x, basin.z, x, z, reach + basin.rim.reach() + RIM + 2)) return false;
        for (Landing landing : landings) if (near(landing.x, landing.z, x, z, reach + landing.rim.reach() + 1)) return false;
        return true;
    }

    /** Whether rock, a gallery or the shaft of a watercourse from above stands in the way of a pool. */
    private static boolean blocked(UndergroundRiver river, double x, double z, double reach) {
        // A stair may be cut into an island, but not into a pillar that holds the roof.
        for (UndergroundRiver.Rock rock : river.rocks) {
            if (rock.pillar() && near(rock.x(), rock.z(), x, z, reach + rock.radius() + 1.5)) return true;
        }
        for (UndergroundRiver.Way way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) {
                if (near(way.x()[i], way.z()[i], x, z, reach + way.half()[i] + 2)) return true;
            }
        }
        if (river.forms.stream().anyMatch(form -> form.near(x, z, reach + 3))) return true;
        return river.inflow != null && river.inflow.away(x, z) < reach + 7;
    }

    /** Whether a place in a hall belongs to the cliff the river runs on until it falls, which no lake is cut into. */
    private static boolean cliff(UndergroundRiver river, Hall hall, double x, double z) {
        if (hall.wraps()) return false;
        int nearest = 0;
        double least = Double.MAX_VALUE;
        for (int i = 0; i < river.length(); i++) {
            double away = Math.hypot(river.points.x[i] - x, river.points.z[i] - z);
            if (away < least) {
                least = away;
                nearest = i;
            }
        }
        int drop = river.points.drop[nearest];
        return drop >= 0 && nearest <= river.drops.get(drop).lip() && river.drops.get(drop).hall() >= 0
                && river.halls.get(river.drops.get(drop).hall()) == hall;
    }

    private static boolean near(double ax, double az, double bx, double bz, double reach) {
        double dx = ax - bx;
        double dz = az - bz;
        return dx * dx + dz * dz < reach * reach;
    }

    static Outline outline(SplittableRandom random, double radius) {
        return new Outline(radius, between(random, 1, 1.22), between(random, 0, Math.PI), between(random, 0, 0.09),
                between(random, 0, 6.28), between(random, 0, 0.12), between(random, 0, 6.28), 0, 0);
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }
}
