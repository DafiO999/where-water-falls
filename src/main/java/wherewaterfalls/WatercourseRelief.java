package wherewaterfalls;

import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.List;
import java.util.Optional;

/**
 * Gives the falls of the surface courses their relief. A relief is worked out once for a whole fall, from the shapes
 * alone, and kept with the course, so every chunk the fall crosses writes its own share of the same one.
 */
final class WatercourseRelief {
    private static final long SALT = 0x52656C6965665761L;
    /** Columns looked at beyond the ends of a lip, and above and below it. */
    private static final int SIDE = 4;
    private static final int BACK = 6;
    private static final int FRONT = 9;
    /** How often a fall is drawn at most until it is neither plain nor scattered. */
    private static final int GOES = 6;

    private WatercourseRelief() {}

    /** The part of the land a step's relief may change. */
    record Area(int x0, int z0, int x1, int z1) {
        static Area of(Step step) {
            if (step.style() == Style.CHASM) {
                int[] land = step.form().bounds();
                return new Area(land[0], land[1], land[2], land[3]);
            }
            boolean round = step.style() == Style.HORSESHOE;
            int across = (int) Math.ceil(round ? Math.max(step.lip(), step.radius() + step.recess()) : step.lip()) + SIDE;
            int back = BACK + (round ? step.radius() : 0);
            int center = (int) Math.floor(step.center());
            int front = FRONT + (int) Math.ceil(step.bow());
            int from = step.sign() > 0 ? step.line() - back : step.line() - front;
            int to = step.sign() > 0 ? step.line() + front : step.line() + back;
            return step.alongX() ? new Area(from, center - across, to, center + across)
                    : new Area(center - across, from, center + across, to);
        }

        boolean meets(int minX, int minZ, int maxX, int maxZ) {
            return x0 <= maxX && x1 >= minX && z0 <= maxZ && z1 >= minZ;
        }
    }

    /** Puts the reliefs of the falls around a chunk into its columns; {@code field[0][0]} lies at x0, z0. */
    static void apply(WatercoursePlanner planner, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        int x1 = x0 + field.length - 1;
        int z1 = z0 + field.length - 1;
        for (WatercourseShape shape : shapes) {
            for (Step step : shape.steps) {
                Area area = Area.of(step);
                if (!area.meets(x0, z0, x1, z1)) continue;
                FallRelief relief = of(planner, shape, step);
                if (relief == null) continue;
                for (int x = Math.max(x0, area.x0); x <= Math.min(x1, area.x1); x++) {
                    for (int z = Math.max(z0, area.z0); z <= Math.min(z1, area.z1); z++) {
                        FallRelief.Face face = relief.face(x, z);
                        Column column = field[x - x0][z - z0];
                        if (face == null || column.kind() != Kind.WATER
                                || column.level() != step.above() && column.level() != step.below()) {
                            continue;
                        }
                        field[x - x0][z - z0] = column.with(face);
                    }
                }
            }
            if (shape.great != null) shape.great.apply(planner, shape, field, x0, z0);
            if (shape.tiered != null) shape.tiered.apply(field, x0, z0);
            if (shape.spiral != null) shape.spiral.apply(planner, shape, field, x0, z0);
            if (shape.colossal != null) shape.colossal.apply(planner, shape, field, x0, z0);
            if (shape.circle != null) shape.circle.apply(planner, shape, field, x0, z0);
            if (shape.keyhole != null) shape.keyhole.apply(planner, shape, field, x0, z0);
        }
    }

    /** The relief of a step, or null where it has none. */
    static FallRelief of(WatercoursePlanner planner, WatercourseShape shape, Step step) {
        // A squeezed brook falls clear of the rock in one strand.
        if (step.drop() < FallRelief.LOWEST || step.style() == Style.BOWL) return null;
        return shape.reliefs.computeIfAbsent(step.index(),
                index -> Optional.ofNullable(relief(planner, shape, step, Area.of(step)))).orElse(null);
    }

    /** Whether two planners give the falls of the same course the same reliefs. */
    static boolean same(WatercoursePlanner one, WatercourseShape a, WatercoursePlanner two, WatercourseShape b) {
        for (int i = 0; i < a.steps.size(); i++) {
            if (!FallRelief.same(of(one, a, a.steps.get(i)), of(two, b, b.steps.get(i)))) return false;
            if (!JungleFalls.same(one, a, two, b, i)) return false;
        }
        if (!RockArcs.Group.same(RockArcs.of(one, a), RockArcs.of(two, b))) return false;
        if (!FallenTrees.Group.same(FallenTrees.of(one, a), FallenTrees.of(two, b))) return false;
        if (!FallTreasures.of(one, a).equals(FallTreasures.of(two, b))) return false;
        if (a.great != null && !FallRelief.same(a.great.relief(one, a), b.great.relief(two, b))) return false;
        if (a.great != null && !FallRelief.same(a.great.inner(one, a), b.great.inner(two, b))) return false;
        for (int i = 0; a.spiral != null && i < a.spiral.reliefs(); i++) {
            if (!FallRelief.same(a.spiral.relief(one, a, i), b.spiral.relief(two, b, i))) return false;
        }
        if (a.colossal != null && !FallRelief.same(a.colossal.relief(one, a), b.colossal.relief(two, b))) return false;
        if (a.circle != null && !FallRelief.same(a.circle.relief(one, a), b.circle.relief(two, b))) return false;
        for (int h = 0; a.keyhole != null && h < a.keyhole.holeCount(); h++) {
            if (!FallRelief.same(a.keyhole.relief(one, a, h), b.keyhole.relief(two, b, h))) return false;
        }
        return true;
    }

    static FallRelief relief(WatercoursePlanner planner, WatercourseShape shape, Step step, Area area) {
        List<WatercourseShape> shapes = shape.alone || shape.reworked() ? List.of(shape)
                : planner.shapesTouching(area.x0 - WatercourseRims.VIEW, area.z0 - WatercourseRims.VIEW,
                area.x1 + WatercourseRims.VIEW, area.z1 + WatercourseRims.VIEW);
        int width = area.x1 - area.x0 + 1;
        int length = area.z1 - area.z0 + 1;
        // The rock that holds the pools comes first, and the relief fits around it.
        Column[][] columns = WatercourseFeature.columns(shapes, planner.terrain(), area.x0, area.z0, width, length);
        WatercourseStrays.fill(planner, shapes, columns, area.x0, area.z0, false);
        FallRelief.Site site = new FallRelief.Site(area.x0, area.z0, width, length, step.above(), step.below());
        site.whole = !shape.reworked();
        if (step.index() >= 0 || shape.spiral != null) {
            site.goes = GOES;
            site.surface = true;
        } else {
            site.great = true;
        }
        for (int i = 0; i < width; i++) {
            for (int j = 0; j < length; j++) {
                int c = i * length + j;
                Column column = columns[i + 1][j + 1];
                if (column.wet()) {
                    site.water[c] = column.level();
                    site.bed[c] = column.bed();
                    site.fixed[c] = column.kind() == Kind.OUTLET;
                    // The water behind a hole in a cliff has rock over it.
                    if (shape.keyhole != null && column.foot() > column.level()) site.roof[c] = (int) column.foot();
                    if (column.recessed()) {
                        site.hollowLow[c] = column.under() + 1;
                        site.hollowHigh[c] = column.roof();
                    }
                    continue;
                }
                // Ground beside water stands at least as high as that water; a block or two more can be filled in.
                int holds = step.below() + 2;
                for (int d = 0; d < 4; d++) {
                    Column beside = columns[i + 1 + (d == 0 ? 1 : d == 1 ? -1 : 0)][j + 1 + (d == 2 ? 1 : d == 3 ? -1 : 0)];
                    if (beside.wet()) holds = Math.max(holds, beside.level());
                }
                // The rock at a rim and the ledges in a pool stand there anyway.
                if (column.kind() == Kind.BANK && column.excess() == 0) {
                    holds = Math.max(holds, Math.min(step.above(), (int) Math.floor(column.foot())));
                }
                site.holds[c] = holds;
            }
        }
        if (shape.circle != null) shape.circle.open(site);
        // A great fall is no step of its course's path, and looks the same in every theme.
        WatercourseTheme theme = step.index() < 0 ? null : shape.theme[step.index()];
        long seed = WatercoursePlanner.mix(planner.terrain().seed() ^ SALT, step.line() * 31 + (int) step.center(), step.index());
        if (shape.cliff != null) return CliffRivers.sheet(site, seed);
        return FallRelief.of(site, taste(theme, planner.terrain().seed(), shape, step), seed);
    }

    /** The relief of a fall in the look of its theme. */
    private static FallRelief.Taste taste(WatercourseTheme theme, long seed, WatercourseShape shape, Step step) {
        if (theme == null) return taste(step);
        if (theme == WatercourseTheme.CLOUD_FOREST) return JungleFalls.taste(step);
        if (BasaltFalls.owns(theme)) return BasaltFalls.TASTE;
        if (theme == WatercourseTheme.TRAVERTINE) {
            return TravertineFalls.taste(TravertineFalls.look(seed, shape.course.cell().key()), step);
        }
        return DesertFalls.taste(theme, step, taste(step));
    }

    /** What relief suits a style: broad ledges under a curtain, a thin sheet left hanging clear in a veil. */
    private static FallRelief.Taste taste(Step step) {
        return switch (step.style()) {
            case CURTAIN -> new FallRelief.Taste(1.0, 0.65, 0.7, 0.6);
            case HORSESHOE -> new FallRelief.Taste(0.8, 0.45, 0.55, 0.6);
            case FAN -> new FallRelief.Taste(1.1, 0.5, 0.35, 0.4);
            case VEIL -> new FallRelief.Taste(0.7, 0.8, 0.75, 0.7);
            case SLOT -> new FallRelief.Taste(0.8, 0.5, 0.3, 0.5);
            case CASCADE, TERRACE -> new FallRelief.Taste(0.9, 0.5, 0.4, 0.5);
            case CHASM, BOWL -> new FallRelief.Taste(0.9, 0.7, 0.35, 0.35);
        };
    }
}
