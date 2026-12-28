package wherewaterfalls;

import net.minecraft.core.BlockPos;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.List;

/** The finished land around a fall as {@link FallTreasures} looks at it, worked out from the plans alone. */
interface TreasureLand {
    int NONE = Integer.MIN_VALUE;

    /** The ground beside the water that something may be set down on, or {@link #NONE}. */
    int shore(int x, int z);

    /** The dry floor of a hollow behind falling water, or {@link #NONE}. */
    int hollow(int x, int z);

    /** How far a place on the shore lies from the water's edge. */
    double away(int x, int z);

    /** The surface of the water a place on the shore belongs to. */
    int water(int x, int z);

    boolean solid(int x, int y, int z);

    /** Whether water stands, runs or falls in a block. */
    boolean wet(int x, int y, int z);

    /** Whether something else was laid in a block already. */
    boolean taken(int x, int y, int z);

    WatercourseTheme theme(int x, int z);

    default boolean open(int x, int y, int z) {
        return !solid(x, y, z) && !wet(x, y, z) && !taken(x, y, z);
    }

    /** Whether water touches a block from a side or from above. */
    default boolean splashed(int x, int y, int z) {
        for (int[] side : WatercourseDecoration.SIDES) if (wet(x + side[0], y, z + side[1])) return true;
        return wet(x, y, z) || wet(x, y + 1, z);
    }

    /** The land around a course. */
    record Course(WoodLand land, FallenTrees.Share wood) implements TreasureLand {
        /** @param x the middle of what will be looked at */
        static Course of(WatercoursePlanner planner, WatercourseShape shape, int x, int z, int reach) {
            List<WatercourseShape> shapes = planner.shapesTouching(x - reach, z - reach, x + reach, z + reach);
            return new Course(new WoodLand(planner, shape), FallenTrees.Share.of(planner, shapes, x - reach, z - reach, x + reach, z + reach));
        }

        @Override
        public int shore(int x, int z) {
            Column column = land.column(x, z);
            if (column.kind() != Kind.BANK || !land.own(x, z) || WatercourseRims.crowned(column)) return NONE;
            return land.ground(x, z);
        }

        @Override
        public int hollow(int x, int z) {
            Column column = land.column(x, z);
            return column.kind() == Kind.WATER && column.recessed() && column.under() == column.floor() && land.own(x, z) ? column.floor() : NONE;
        }

        @Override
        public double away(int x, int z) {
            Column column = land.column(x, z);
            return column.kind() == Kind.BANK ? column.excess() : 0;
        }

        @Override
        public int water(int x, int z) {
            return land.column(x, z).level();
        }

        @Override
        public boolean solid(int x, int y, int z) {
            return land.solid(x, y, z) || boss(x, y, z);
        }

        /** Whether rock stands out from the walls of a hollow here. */
        private boolean boss(int x, int y, int z) {
            Column column = land.column(x, z);
            if (!column.recessed() || column.kind() != Kind.WATER) return false;
            Column[] beside = new Column[4];
            // In the order the carving looks at them in.
            int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int i = 0; i < 4; i++) beside[i] = land.column(x + sides[i][0], z + sides[i][1]);
            return WatercourseHollows.boss(column, beside, x, y, z, land.terrain.seed());
        }

        @Override
        public boolean wet(int x, int y, int z) {
            return land.fluid(x, y, z) != 0;
        }

        @Override
        public boolean taken(int x, int y, int z) {
            return wood.at(new BlockPos(x, y, z));
        }

        @Override
        public WatercourseTheme theme(int x, int z) {
            return land.column(x, z).theme();
        }
    }

    /** The land around a weeping wall. */
    record Weeping(WeepingWalls.Wall wall) implements TreasureLand {
        /** How far from its pools the shore of a wall reaches. */
        private static final int REACH = 6;

        private int ground(int x, int z) {
            int c = wall.index(x, z);
            return c < 0 ? NONE : wall.ground[c];
        }

        private byte water(int x, int y, int z) {
            int c = wall.index(x, z);
            return c < 0 || y < wall.lowest() || y > wall.highest() ? 0 : wall.water.get(WeepingWalls.Wall.key(c, y));
        }

        @Override
        public int shore(int x, int z) {
            int c = wall.index(x, z);
            return c < 0 || wall.wet[c] || water(x, wall.ground[c] + 1, z) != 0 || water(x, z) == NONE ? NONE : wall.ground[c];
        }

        @Override
        public int hollow(int x, int z) {
            return NONE;
        }

        /** The nearest column of the wall's pools, or null. */
        private int[] pool(int x, int z) {
            int[] best = null;
            double nearest = REACH;
            for (int dx = -REACH; dx <= REACH; dx++) {
                for (int dz = -REACH; dz <= REACH; dz++) {
                    int c = wall.index(x + dx, z + dz);
                    double away = Math.hypot(dx, dz);
                    if (c < 0 || !wall.pool(c) || away >= nearest) continue;
                    nearest = away;
                    best = new int[]{dx, dz, c};
                }
            }
            return best;
        }

        @Override
        public double away(int x, int z) {
            int[] pool = pool(x, z);
            return pool == null ? REACH : Math.hypot(pool[0], pool[1]) - 0.5;
        }

        @Override
        public int water(int x, int z) {
            int[] pool = pool(x, z);
            if (pool == null) return NONE;
            int y = wall.ground[pool[2]];
            while (water(x + pool[0], y + 1, z + pool[1]) == WeepingWalls.STILL) y++;
            return y;
        }

        @Override
        public boolean solid(int x, int y, int z) {
            int ground = ground(x, z);
            return ground != NONE && y <= ground && water(x, y, z) == 0;
        }

        @Override
        public boolean wet(int x, int y, int z) {
            return water(x, y, z) != 0;
        }

        @Override
        public boolean taken(int x, int y, int z) {
            // Beyond what the wall knows nothing is sure.
            return ground(x, z) == NONE;
        }

        @Override
        public WatercourseTheme theme(int x, int z) {
            return wall.theme;
        }
    }
}
