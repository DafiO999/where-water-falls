package wherewaterfalls;

import java.util.List;

/**
 * A planned watercourse: where its water comes from, the path it takes down the land and where the water ends up.
 * Plans are pure data computed from the terrain noise, so every chunk the course crosses rebuilds the same one.
 *
 * @param cell     the planning cell the course belongs to
 * @param source   where the water starts
 * @param nodes    the course from the source to the outlet, one node per lattice step; the last node is the outlet
 * @param segments the course split into channels, cascades and falls, covering every step between nodes
 * @param outlet   the water the course drains into
 */
record Watercourse(Cell cell, Source source, List<Node> nodes, List<Segment> segments, Outlet outlet) {

    /**
     * A planning cell on one of the watercourse grids: the local grid of brooks and streams, or the region grid of
     * rivers.
     */
    record Cell(int x, int z, boolean region) {
        private static final long REGION_KEY = 0x5269766572526567L;

        Cell(int x, int z) {
            this(x, z, false);
        }

        /** A key for the cell, different on the two grids. */
        long key() {
            return WatercourseTerrain.key(x, z) ^ (region ? REGION_KEY : 0);
        }

        /** Mixed into the seed of everything random about the cell's course, so the two grids differ. */
        long salt() {
            return region ? REGION_KEY : 0;
        }
    }

    enum SourceType {
        /** A lake on level high ground that spills over its rim. */
        HIGHLAND_LAKE,
        /** Water rising from a slope, a cliff face or a cave mouth. */
        SPRING,
        /** Meltwater from ice and snow in cold peaks. */
        GLACIER,
        /** The overflow of water the terrain already holds above the rest of the land. */
        OVERFLOW
    }

    /** @param y the water surface at the source */
    record Source(SourceType type, int x, int y, int z) {}

    /**
     * One step of the course.
     *
     * @param ground the top of the solid terrain at this point, before carving
     * @param level  the water surface here; never higher than the node upstream of it
     */
    record Node(int x, int z, int ground, int level) {
        /** How deep the channel must be cut below the terrain to keep the water flowing. */
        int cut() {
            return Math.max(0, ground - level);
        }
    }

    enum SegmentType {
        /** Level water between banks. */
        CHANNEL,
        /** A run of short steps, each one to four blocks. */
        CASCADE,
        /** A single drop of five blocks or more. */
        FALL
    }

    /**
     * A stretch of the course between two nodes.
     *
     * @param from   index of the first node
     * @param to     index of the last node
     * @param top    water level at the first node
     * @param bottom water level at the last node
     */
    record Segment(SegmentType type, int from, int to, int top, int bottom) {
        int drop() {
            return top - bottom;
        }
    }

    enum OutletType {
        SEA,
        RIVER,
        LAKE,
        /** Another course, joined part way along. */
        TRIBUTARY,
        /** A cave below the course: the water drains down a shaft into a pool on the cave floor or the cave's water. */
        UNDERGROUND,
        /** A pool of the course's own at its end, for a course built on request where the land holds no water. */
        POOL
    }

    /**
     * Where the water ends up.
     *
     * @param y     the surface of the water it drains into; for an underground outlet, the pool in the cave
     * @param joins the course this one flows into, for a tributary
     */
    record Outlet(OutletType type, int x, int y, int z, Cell joins) {}

    int length() {
        double length = 0;
        for (int i = 1; i < nodes.size(); i++) {
            length += Math.hypot(nodes.get(i).x() - nodes.get(i - 1).x(), nodes.get(i).z() - nodes.get(i - 1).z());
        }
        return (int) Math.round(length);
    }

    /** How far the water drops on the surface, from the source to the last node. */
    int drop() {
        return source.y() - nodes.getLast().level();
    }

    long count(SegmentType type) {
        return segments.stream().filter(segment -> segment.type() == type).count();
    }

    int minX() {
        return nodes.stream().mapToInt(Node::x).min().orElseThrow();
    }

    int maxX() {
        return nodes.stream().mapToInt(Node::x).max().orElseThrow();
    }

    int minZ() {
        return nodes.stream().mapToInt(Node::z).min().orElseThrow();
    }

    int maxZ() {
        return nodes.stream().mapToInt(Node::z).max().orElseThrow();
    }
}
