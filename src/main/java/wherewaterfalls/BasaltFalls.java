package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;

/**
 * The falls of two themes that stand in a dark wall. Beside a fall of {@link WatercourseTheme#BASALT} the ground is a
 * wall of upright columns whose tops step up and down in groups, with broken ones at their foot. Beside a fall of
 * {@link WatercourseTheme#COASTAL} it is a layered cliff under a grassy headland, with ledges, notches and here and
 * there a cave, and boulders lie in the surf.
 *
 * <p>There is no plan of a wall. How high it stands follows from the fall and the land beside it, and its columns and
 * ledges from noise, so it bends with the land and no two are the same. Everything comes from the shapes, the ground
 * as it was and the world seed, so every chunk makes the same of a column. A wall only ever takes the place of banks:
 * nothing of it stands in a pool.
 */
final class BasaltFalls {
    private static final long CELL_SALT = 0x426173616C743037L;
    private static final long GROUP_SALT = 0x47726F7570303741L;
    private static final long FRONT_SALT = 0x46726F6E74303742L;
    private static final long PATCH_SALT = 0x5061746368303743L;
    private static final long LOOK_SALT = 0x4C6F6F6B73303744L;
    private static final long TOP_SALT = 0x546F707330374561L;
    private static final long LEDGE_SALT = 0x4C65646765303746L;
    private static final long CAVE_SALT = 0x4361766530374761L;
    private static final long SURF_SALT = 0x5375726630374861L;
    private static final long COVE_SALT = 0x436F766530374961L;

    /** The lowest fall that stands in a wall. */
    private static final int LEAST = 5;
    /** How far apart the middles of columns lie. */
    private static final double CELL = 2.6;
    /** Marks a bank whose height is that of a wall: more than its top block, less than a block. */
    private static final double MARK = 0.4;
    /** How far beside a lip its line still tells which side of the fall a place lies on, against the path. */
    private static final double LINE = 6;
    /** The furthest from a lip its wall reaches. */
    private static final int FURTHEST = 26;
    /** How far away water on two sides leaves too little land between them for a wall. */
    private static final int STRIP = 3;

    /** The relief behind the falls: low ledges close to the face, and no rock in the lip or out in the pool. */
    static final FallRelief.Taste TASTE = new FallRelief.Taste(0.55, 0.3, 0, 0);

    private BasaltFalls() {}

    /** Whether a theme has its falls here. */
    static boolean owns(WatercourseTheme theme) {
        return theme == WatercourseTheme.BASALT || theme == WatercourseTheme.COASTAL;
    }

    /** Whether a bank is part of a wall. */
    static boolean wall(Column column) {
        return column.kind() == Kind.BANK && owns(column.theme()) && column.foot() == Math.floor(column.foot()) + MARK;
    }

    /** The highest block a wall is built up to. */
    static int raised(Column column) {
        return (int) Math.floor(column.stand());
    }

    /** The highest block of a wall: what stands higher is cut down to it. */
    static int height(Column column) {
        return (int) Math.floor(column.top());
    }

    /** How far apart the game works out the noise of the land. Between those places it draws straight lines. */
    private static final int GRID = 4;

    /**
     * How high the land stands, to about a block. Reading the noise is most of what planning takes, so it is only read
     * where the game reads it too, once for sixteen columns.
     */
    private static double ground(WatercourseTerrain terrain, int x, int z) {
        int x0 = Math.floorDiv(x, GRID) * GRID;
        int z0 = Math.floorDiv(z, GRID) * GRID;
        double dx = (double) (x - x0) / GRID;
        double dz = (double) (z - z0) / GRID;
        double near = terrain.floor(x0, z0);
        if (dx > 0) near += (terrain.floor(x0 + GRID, z0) - near) * dx;
        if (dz == 0) return near;
        double far = terrain.floor(x0, z0 + GRID);
        if (dx > 0) far += (terrain.floor(x0 + GRID, z0 + GRID) - far) * dx;
        return near + (far - near) * dz;
    }

    // The columns.

    /** One column of basalt: a block near its middle, and a number of its own. */
    private record Cell(int x, int z, long hash) {
        /** A share from 0 to 1, a different one for each {@code which} from 0 to 4. */
        double share(int which) {
            return (hash >>> 12 * which & 0xFFF) / 4096.0;
        }
    }

    /** A block near the middle of the column of basalt a block belongs to, for {@link ColossalFalls}. */
    static int[] middle(long seed, int x, int z) {
        Cell cell = cell(seed, x, z);
        return new int[]{cell.x, cell.z};
    }

    /** The column of basalt a block belongs to. Their middles are scattered, so no two have the same outline. */
    private static Cell cell(long seed, int x, int z) {
        int gx = (int) Math.floor(x / CELL);
        int gz = (int) Math.floor(z / CELL);
        double best = Double.MAX_VALUE;
        double bestX = 0;
        double bestZ = 0;
        long bestHash = 0;
        for (int i = gx - 1; i <= gx + 1; i++) {
            for (int j = gz - 1; j <= gz + 1; j++) {
                long hash = WatercoursePlanner.mix(seed ^ CELL_SALT, i, j);
                double cx = (i + 0.15 + 0.7 * ((hash & 0xFFFF) / 65536.0)) * CELL;
                double cz = (j + 0.15 + 0.7 * ((hash >>> 16 & 0xFFFF) / 65536.0)) * CELL;
                double away = (cx - x - 0.5) * (cx - x - 0.5) + (cz - z - 0.5) * (cz - z - 0.5);
                if (away >= best) continue;
                best = away;
                bestX = cx;
                bestZ = cz;
                bestHash = hash;
            }
        }
        return new Cell((int) Math.floor(bestX), (int) Math.floor(bestZ), WatercoursePlanner.mix(bestHash, 7, 0));
    }

    // Where a wall stands and how high.

    /**
     * The bank beside a fall as part of its wall, or null where there is none.
     *
     * @param excess how far the bank lies from the water
     * @param level  the water it belongs to
     */
    static Column bank(WatercourseShape shape, WatercourseTerrain terrain, int index, int x, int z, double excess, int level,
                       double sheer) {
        WatercourseTheme theme = shape.theme[index];
        if (!owns(theme) || shape.reworked() || sheer > 0) return null;
        boolean near = false;
        for (Step step : shape.steps) {
            int way = index - step.index();
            near |= step.drop() >= LEAST && way < FURTHEST + LINE && way > -FURTHEST - LINE && shape.theme[step.index()] == theme;
        }
        if (!near) return null;
        long seed = terrain.seed();
        boolean basalt = theme == WatercourseTheme.BASALT;
        // All of a basalt column is worked out at its middle, so it is as high in every block.
        Cell cell = basalt ? cell(seed, x, z) : null;
        int px = basalt ? cell.x : x;
        int pz = basalt ? cell.z : z;
        double from = excess;
        if (basalt) {
            WatercourseShape.Probe probe = shape.nearest(px, pz);
            if (probe != null && probe.inside() > 0 && Math.abs(probe.index() - index) < 8) from = probe.inside();
        }
        double wanted = Double.NEGATIVE_INFINITY;
        int drop = 0;
        for (Step step : shape.steps) {
            if (step.drop() < LEAST || shape.theme[step.index()] != theme) continue;
            double way = index + 0.5 - step.index();
            double past = Math.clamp(step.past(px, pz), way - LINE, way + LINE);
            double top = stands(step, past, basalt);
            if (top <= wanted) continue;
            wanted = top;
            drop = step.drop();
        }
        if (wanted < level + 2) return null;

        double group = WatercourseBanks.noise(seed ^ GROUP_SALT, px / 9.0, pz / 9.0);
        double fine = basalt ? cell.share(0) : 0.5 + 0.5 * WatercourseBanks.noise(seed ^ GROUP_SALT + 1, x / 3.6, z / 3.6);
        wanted += basalt ? 1 + 3.2 * group + 2.6 * fine : 1 + 1.8 * group + 0.8 * fine;
        double ground = ground(terrain, px, pz);
        // Where the land falls away the wall can't stand much above it, and goes down with it.
        wanted = Math.min(wanted, ground + (basalt ? 0.28 * drop + 1.5 : 0.2 * drop));
        if (excess < STRIP + 1 && strip(shape, x, z, level)) {
            // Land left standing between two arms of a pool comes down to low rocks.
            double low = level + 1 + MARK;
            return Column.bank(level, excess, 1, low, low, 0, theme, shape.course.cell().key());
        }
        if (wanted < level + 2) return null;
        double front = front(seed, cell, x, z);
        double top;
        // Behind the front of the wall land that is about as high as it stays as it is.
        double slack = Math.clamp((from - front - 1.5) / 3, 0.0, 1.0);
        if (from < front) {
            top = level + Math.min(broken(seed, cell, x, z, drop), from < 0.6 * front ? 2 : 6);
            top = Math.min(top, Math.max(level, wanted - 1));
        } else {
            top = behind(wanted, ground, from - front, shape.bankAt(index) - front);
            if (!basalt) top = Math.min(top, ledge(seed, x, z, level, wanted, from - front));
        }
        double built = Math.max(level, Math.floor(top + 0.5 - slack)) + MARK;
        return Column.bank(level, excess, 1, built, built, 0, theme, shape.course.cell().key())
                .between(built, Math.max(level, Math.floor(top + 0.5 + slack)) + MARK);
    }

    /** Whether a place lies between two arms of water no higher than its own or on an islet, where a wall would stand in it as a pillar. */
    private static boolean strip(WatercourseShape shape, int x, int z, int level) {
        return floods(shape, x, z, -1, 0, level) && floods(shape, x, z, 1, 0, level)
                || floods(shape, x, z, 0, -1, level) && floods(shape, x, z, 0, 1, level);
    }

    private static boolean floods(WatercourseShape shape, int x, int z, int dx, int dz, int level) {
        for (int k = 2; k <= STRIP; k++) {
            int ax = x + dx * k;
            int az = z + dz * k;
            WatercourseShape.Probe probe = shape.nearest(ax, az);
            if (probe != null && probe.inside() <= 0 && shape.spot(probe.index(), ax, az).level() <= level + 2) return true;
        }
        return false;
    }

    /** How high the wall of a fall stands so far past its lip, or nothing beyond its reach. */
    private static double stands(Step step, double past, boolean basalt) {
        int drop = step.drop();
        if (past < 0) {
            // Shoulders beside the water above the lip.
            double reach = 4 + 0.3 * drop;
            return past < -reach ? Double.NEGATIVE_INFINITY : step.above() - 1.5 * WatercourseBanks.fade(-past / reach);
        }
        double reach = Math.min(FURTHEST, (basalt ? 7 : 9) + 0.9 * drop);
        if (past > reach) return Double.NEGATIVE_INFINITY;
        return step.above() - drop * WatercourseBanks.fade(Math.clamp((past / reach - 0.3) / 0.7, 0.0, 1.0));
    }

    /** How far from the water the wall begins, with what broke off it lying in front. */
    private static double front(long seed, Cell cell, int x, int z) {
        if (cell != null) {
            return 0.7 + 1.5 * cell.share(1) + 0.9 * WatercourseBanks.noise(seed ^ FRONT_SALT, cell.x / 7.0, cell.z / 7.0);
        }
        return 1.3 + 1.1 * WatercourseBanks.noise(seed ^ FRONT_SALT, x / 6.0, z / 6.0)
                + 0.5 * WatercourseBanks.noise(seed ^ FRONT_SALT, x / 2.7, z / 2.7);
    }

    /** How high what lies in front of a wall reaches above the water. */
    private static double broken(long seed, Cell cell, int x, int z, int drop) {
        double heap = 0.5 + 0.5 * WatercourseBanks.noise(seed ^ FRONT_SALT + 1, x / 5.0, z / 5.0);
        double share = cell == null ? 0.5 + 0.5 * WatercourseBanks.noise(seed ^ FRONT_SALT + 2, x / 2.4, z / 2.4) : cell.share(2);
        return Math.min(cell == null ? 3 : 6, 1.5 + 0.28 * drop) * heap * (0.6 + 0.6 * share);
    }

    /** How high the ground stands behind the front of a wall, where it goes over into the land. */
    private static double behind(double wanted, double ground, double back, double room) {
        double ease = Math.clamp((room - back) / 4, 0.0, 1.0);
        if (ground > wanted) {
            double cut = Math.min(ground, wanted + 0.9 * back + 0.3 * back * back);
            return ground + (cut - ground) * ease;
        }
        // The top of the wall is a few blocks wide; from there its columns step down to the land behind it.
        double high = wanted - ground;
        double width = Math.min(1.5 + 0.8 * high, Math.max(1, room - 2));
        return ground + high * (1 - WatercourseBanks.fade(Math.clamp((back - 1.5) / width, 0.0, 1.0))) * ease;
    }

    /** The top of the ledge a sea cliff has this far behind its front, or no limit where it has none. */
    private static double ledge(long seed, int x, int z, int level, double wanted, double back) {
        double high = wanted - level;
        if (high < 6) return Double.MAX_VALUE;
        double broad = WatercourseBanks.noise(seed ^ LEDGE_SALT, x / 8.0, z / 8.0);
        double other = WatercourseBanks.noise(seed ^ LEDGE_SALT + 1, x / 6.0, z / 6.0);
        double first = 0.8 + 1.9 * broad;
        if (back < first) return level + high * (0.32 + 0.12 * other);
        if (back < first + 0.6 + 1.7 * other) return level + high * (0.68 + 0.12 * broad);
        return Double.MAX_VALUE;
    }

    /** Whether soil lies on a wall's top: on headlands, while bare columns get their moss later. */
    static boolean keepsSoil(Column column) {
        return column.theme() == WatercourseTheme.COASTAL && column.excess() > 2.5;
    }

    // What a wall is hollowed out to.

    /** The furthest from the water a wall is hollowed out. */
    private static final double HOLLOW = 6;

    /**
     * Where one column of blocks of a wall is open. The front columns of basalt end in uneven groups above the foot of
     * the wall, where they broke off. A sea cliff is notched along its softer layers, and where it is high enough the
     * sea has worn a cave into it. Its floor stays above the water.
     */
    static final class Hollow {
        private final long seed;
        private final int x;
        private final int z;
        private final double excess;
        /** What is open from one height to another: under broken columns, or a cave. */
        private final double from;
        private final double to;
        /** How the layers of a sea cliff lie, or null where nothing is notched. */
        private final Look look;

        private Hollow(Column column, int x, int z, long seed) {
            this.seed = seed;
            this.x = x;
            this.z = z;
            excess = column.excess();
            int level = column.level();
            int high = height(column) - level;
            double low = level;
            double open = level;
            if (column.theme() == WatercourseTheme.BASALT) {
                look = null;
                Cell cell = cell(seed, x, z);
                if (excess <= front(seed, cell, x, z) + 1.3) {
                    double group = WatercourseBanks.noise(seed ^ LEDGE_SALT, cell.x / 7.0, cell.z / 7.0);
                    low = level + 2 + 2 * cell.share(4);
                    if (group >= -0.05) open = level + high * (0.22 + 0.5 * group + 0.16 * cell.share(3));
                }
            } else {
                look = look(column, seed);
                double cave = WatercourseBanks.noise(seed ^ CAVE_SALT, x / 7.5, z / 7.5) - 0.32;
                if (cave > 0 && high >= 9) open = level + Math.min(0.5 * high, 1.5 + 11 * cave) * (1 - 0.1 * excess);
            }
            from = low;
            to = open;
        }

        boolean at(int y) {
            if (y > from && y < to) return true;
            return look != null && WatercourseBanks.noise(seed ^ CAVE_SALT + 1, x / 9.0, look.layer(seed, x, y, z) * 1.7, z / 9.0)
                    > 0.3 + 0.18 * excess;
        }
    }

    /** Where a column of a wall is open, or null where it is solid or no wall. */
    static Hollow hollow(Column column, int x, int z, long seed) {
        return wall(column) && column.excess() <= HOLLOW && height(column) - column.level() >= 7
                ? new Hollow(column, x, z, seed) : null;
    }

    // The rock.

    private static final BlockState BASALT = upright(Blocks.BASALT);
    private static final BlockState POLISHED = upright(Blocks.POLISHED_BASALT);
    private static final BlockState SLATE = upright(Blocks.DEEPSLATE);

    /**
     * What basalt walls are made of: the main column, one that stands among it, the rock of broad patches, that of the
     * wall's foot, and two for what broke off.
     */
    private static final BlockState[][] COLUMNS = {
            {BASALT, POLISHED, state(Blocks.SMOOTH_BASALT), state(Blocks.SMOOTH_BASALT), state(Blocks.COBBLED_DEEPSLATE), state(Blocks.SMOOTH_BASALT)},
            {BASALT, BASALT, SLATE, SLATE, state(Blocks.COBBLED_DEEPSLATE), state(Blocks.SMOOTH_BASALT)},
            {POLISHED, BASALT, state(Blocks.TUFF), state(Blocks.SMOOTH_BASALT), state(Blocks.TUFF), state(Blocks.SMOOTH_BASALT)},
            {SLATE, BASALT, BASALT, state(Blocks.SMOOTH_BASALT), state(Blocks.COBBLED_DEEPSLATE), SLATE}};

    /** The layers of sea cliffs from the bottom up, over and over. */
    private static final BlockState[][] LAYERS = {
            states(Blocks.STONE, Blocks.ANDESITE, Blocks.STONE, Blocks.TUFF, Blocks.COBBLED_DEEPSLATE),
            states(Blocks.DEEPSLATE, Blocks.TUFF, Blocks.DEEPSLATE, Blocks.SMOOTH_BASALT, Blocks.TUFF),
            states(Blocks.TUFF, Blocks.ANDESITE, Blocks.TUFF, Blocks.STONE, Blocks.CALCITE, Blocks.STONE),
            states(Blocks.ANDESITE, Blocks.SMOOTH_BASALT, Blocks.ANDESITE, Blocks.STONE, Blocks.SMOOTH_BASALT)};
    /** The rock at the foot of each of them. */
    private static final BlockState[] FALLEN = states(Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE, Blocks.ANDESITE,
            Blocks.COBBLESTONE);

    private static BlockState upright(Block block) {
        return block.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
    }

    private static BlockState state(Block block) {
        return block.defaultBlockState();
    }

    private static BlockState[] states(Block... blocks) {
        return java.util.Arrays.stream(blocks).map(Block::defaultBlockState).toArray(BlockState[]::new);
    }

    /**
     * How one course wears its theme.
     *
     * @param mix   which rocks
     * @param size  how wide patches of the other rock are, or how thick layers
     * @param much  how much of a wall those patches take, or how unevenly thick the layers are
     * @param leanX how layers lean
     * @param fold  how far they rise and dip
     * @param green how much grows on it
     */
    private record Look(int mix, double size, double much, double leanX, double leanZ, double fold, double green) {
        /** Which layer of a sea cliff a block lies in, with how far up in it. */
        double layer(long seed, int x, int y, int z) {
            double height = y + x * leanX + z * leanZ + fold * WatercourseBanks.noise(seed ^ PATCH_SALT + 3, x / 21.0, z / 21.0);
            // Some layers are thicker than others.
            return (height + much * WatercourseBanks.noise(seed ^ PATCH_SALT + 4, height / 6.0, mix)) / size;
        }
    }

    private static Look look(Column column, long seed) {
        long hash = WatercoursePlanner.mix(seed ^ LOOK_SALT, Long.hashCode(column.course()), column.theme().ordinal());
        boolean basalt = column.theme() == WatercourseTheme.BASALT;
        double way = (hash & 0xFFF) / 4096.0 * Math.PI * 2;
        double lean = 0.12 * (hash >>> 12 & 0xFFF) / 4096.0;
        double a = (hash >>> 24 & 0xFFF) / 4096.0;
        double b = (hash >>> 36 & 0xFFF) / 4096.0;
        return new Look((int) (hash >>> 60) % 4, basalt ? 7 + 6 * a : 2.4 + 2.2 * a, basalt ? 0.1 + 0.3 * b : 2 + 3 * b,
                Math.cos(way) * lean, Math.sin(way) * lean, 2 + 5 * b, 0.3 * (hash >>> 48 & 0xFFF) / 4096.0);
    }

    /** The rock of one column of blocks from top to bottom. */
    static final class Rock {
        private final Look look;
        private final long seed;
        private final int x;
        private final int z;
        private final int level;
        private final BlockState pillar;
        private final double rubble;

        private Rock(Column column, int x, int z, int foot, long seed) {
            look = look(column, seed);
            this.seed = seed;
            this.x = x;
            this.z = z;
            level = foot;
            if (column.theme() == WatercourseTheme.BASALT) {
                Cell cell = cell(seed, x, z);
                BlockState[] rocks = COLUMNS[look.mix];
                double patch = WatercourseBanks.noise(seed ^ PATCH_SALT, cell.x / look.size, cell.z / look.size);
                pillar = patch > 0.45 - look.much ? rocks[2] : cell.share(4) < 0.22 ? rocks[1] : rocks[0];
                rubble = 1 + 2.5 * WatercourseBanks.noise(seed ^ PATCH_SALT + 1, cell.x / 6.0, cell.z / 6.0) + 1.5 * cell.share(3);
            } else {
                pillar = null;
                rubble = 0.8 + 2.2 * WatercourseBanks.noise(seed ^ PATCH_SALT + 1, x / 5.0, z / 5.0);
            }
        }

        BlockState at(int y) {
            if (pillar != null) return y <= level + rubble ? COLUMNS[look.mix][3] : pillar;
            if (y <= level + rubble) return FALLEN[look.mix];
            BlockState[] layers = LAYERS[look.mix];
            return layers[Math.floorMod((int) Math.floor(look.layer(seed, x, y, z)), layers.length)];
        }

        /** The rock a fall breaks over, with moss on it in patches where the land is wet. */
        BlockState face(int y, boolean moss) {
            return moss && WatercourseBanks.noise(seed ^ TOP_SALT + 1, x / 2.6, y / 2.6, z / 2.6) > 0.6
                    ? Blocks.MOSS_BLOCK.defaultBlockState() : at(y);
        }
    }

    /**
     * The rock of a column of blocks, or null for other themes.
     *
     * @param foot the water at the foot of the rock
     */
    static Rock rock(Column column, int x, int z, int foot, long seed) {
        return owns(column.theme()) ? new Rock(column, x, z, foot, seed) : null;
    }

    /** The lowest water a column's ground stands over: beside a lip that is the water below the fall. */
    static int foot(Column[][] field, int fx, int fz) {
        Column column = field[fx][fz];
        int foot = column.level();
        if (column.kind() != Kind.BANK || !owns(column.theme())) return foot;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Column beside = field[fx + dx][fz + dz];
                if (beside.kind() != Kind.NONE) foot = Math.min(foot, beside.level());
            }
        }
        return foot;
    }

    /** Whether a bank is part of a rock face, in a wall or in line with the lip of a fall. */
    static boolean bare(Column[][] field, int fx, int fz) {
        return wall(field[fx][fz]) || field[fx][fz].level() - foot(field, fx, fz) >= LEAST;
    }

    /** What has fallen from a wall, for a number from 0 to 99 that is close to that of the places around. */
    static BlockState fallen(Column column, int roll, long seed) {
        int mix = look(column, seed).mix;
        if (column.theme() == WatercourseTheme.BASALT) return COLUMNS[mix][roll < 60 ? 4 : 5];
        return roll < 60 ? FALLEN[mix] : LAYERS[mix][0];
    }

    // What grows on it.

    /** Grass on the top of a wall and on its foot in patches, with a little moss, and bare rock between them beside the fall. */
    static void top(WorldGenLevel level, Column column, int x, int z, BlockPos.MutableBlockPos pos, double near) {
        long seed = level.getSeed();
        int y = height(column) + 3;
        while (y >= column.level() && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        if (y < column.level() || y > height(column) + 2) return;
        BlockState state = level.getBlockState(pos);
        boolean soil = Waterscape.isSoil(state);
        if (!soil && !Waterscape.isTerrain(state) && !state.isSolidRender()) return;
        boolean basalt = column.theme() == WatercourseTheme.BASALT;
        if (!basalt && y <= column.level() + 1 && shingle(level, column, x, y, z, pos)) return;
        // The headland, and land further off, keep what lies on them.
        if (soil && column.excess() > (basalt ? 7 : 2.5)) return;
        BlockPos above = new BlockPos(x, y + 1, z);
        if (!WatercourseDecoration.lush(level, column.theme(), above)) return;
        double patch = WatercourseBanks.noise(seed ^ TOP_SALT, x / 5.5, z / 5.5)
                + 0.35 * WatercourseBanks.noise(seed ^ TOP_SALT, x / 2.1, z / 2.1) + look(column, seed).green;
        // Only the rock beside the fall is bare; the land behind it is grown over like any other.
        if (near <= 0) patch = Math.max(patch, 0.3);
        long roll = (WatercoursePlanner.mix(seed ^ TOP_SALT, x, z) >>> 1) % 100;
        if (patch < 0) {
            if (soil) level.setBlock(pos.set(x, y, z), new Rock(column, x, z, column.level(), seed).at(y), Block.UPDATE_CLIENTS);
            return;
        }
        // Grass grows on it, and moss in a few places by the water.
        boolean grass = y > column.level() + 3 || patch < 0.55;
        level.setBlock(pos.set(x, y, z), (grass ? Blocks.GRASS_BLOCK : Blocks.MOSS_BLOCK).defaultBlockState(), Block.UPDATE_CLIENTS);
        if (grass && roll < 12) {
            level.setBlock(above, (roll < 3 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState(), Block.UPDATE_CLIENTS);
        } else if (!grass && roll < 5) {
            level.setBlock(above, Blocks.MOSS_CARPET.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        // It hangs down over the edge a little.
        for (int k = 1; k <= 2 && near > 0 && patch > 0.4 + 0.3 * k && y - k > column.level() + 1; k++) {
            if (Waterscape.isTerrain(level.getBlockState(pos.set(x, y - k, z)))) {
                level.setBlock(pos, Blocks.MOSS_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    /** Shingle washed up between the rocks at the foot of a sea cliff. */
    private static boolean shingle(WorldGenLevel level, Column column, int x, int y, int z, BlockPos.MutableBlockPos pos) {
        if (WatercourseBanks.noise(level.getSeed() ^ SURF_SALT + 1, x / 5.0, z / 5.0) < -0.1) return false;
        if (!WatercourseFeature.holds(level.getBlockState(pos.set(x, y - 1, z)))) return false;
        level.setBlock(pos.set(x, y, z), Blocks.GRAVEL.defaultBlockState(), Block.UPDATE_CLIENTS);
        return true;
    }

    // The sea.

    /** How far apart boulders in the surf can lie, and the deepest water they stand in. */
    private static final int BOULDERS = 7;
    private static final int SURF = 6;

    /**
     * Water that a course flows into, with how high a boulder in it reaches as its foot. Boulders lie to the sides of
     * the stream and away from where a fall lands.
     */
    static Column surf(WatercourseShape shape, WatercourseTerrain terrain, int index, int x, int z, double inside, int surface,
                       Column water) {
        if (water.theme() != WatercourseTheme.COASTAL || shape.reworked() || inside < 1 || index < shape.count / 2) return water;
        long seed = terrain.seed();
        double high = 0;
        for (int i = Math.floorDiv(x, BOULDERS) - 1; i <= Math.floorDiv(x, BOULDERS) + 1; i++) {
            for (int j = Math.floorDiv(z, BOULDERS) - 1; j <= Math.floorDiv(z, BOULDERS) + 1; j++) {
                long hash = WatercoursePlanner.mix(seed ^ SURF_SALT, i, j);
                if ((hash & 0xFF) > 130) continue;
                double wide = 1.5 + 1.5 * (hash >>> 8 & 0xFF) / 256.0;
                double cx = i * BOULDERS + 1.5 + 4 * (hash >>> 16 & 0xFF) / 256.0;
                double cz = j * BOULDERS + 1.5 + 4 * (hash >>> 24 & 0xFF) / 256.0;
                double away = Math.hypot(x + 0.5 - cx, z + 0.5 - cz) / wide
                        + 0.25 * WatercourseBanks.noise(seed ^ SURF_SALT, x / 1.8, z / 1.8);
                if (away < 1) high = Math.max(high, 0.6 + (wide - 0.6) * Math.sqrt(1 - Math.max(0, away)));
            }
        }
        if (high == 0 || ground(terrain, x, z) < surface - SURF) return water;
        for (Step step : shape.steps) {
            if (step.drop() >= 2 && step.index() > index - 16 && Math.abs(step.past(x, z)) < 5
                    && Math.abs(step.across(x, z)) < step.lip() + 3) return water;
        }
        return new Column(Kind.OUTLET, water.level(), water.bed(), 0, 0, surface + Math.floor(high), surface, 0, Integer.MIN_VALUE, 0, 0,
                water.theme(), true, water.course());
    }

    /** Puts a boulder of the surf into a column of the sea, from its floor up. */
    static void boulder(WorldGenLevel level, Column column, int x, int z, BlockPos.MutableBlockPos pos) {
        if (column.theme() != WatercourseTheme.COASTAL || column.foot() <= column.level()) return;
        int top = height(column);
        int floor = column.level();
        while (floor > column.level() - SURF && !WatercourseFeature.holds(level.getBlockState(pos.set(x, floor, z)))) floor--;
        if (!WatercourseFeature.holds(level.getBlockState(pos.set(x, floor, z)))) return;
        long seed = level.getSeed();
        boolean lush = WatercourseDecoration.lush(level, column.theme(), pos.set(x, top + 1, z));
        for (int y = floor + 1; y <= top; y++) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (WatercourseFeature.holds(state)) return;
            boolean moss = lush && y == top && WatercourseBanks.noise(seed ^ TOP_SALT, x / 2.6, z / 2.6) > 0.1;
            level.setBlock(pos, moss ? Blocks.MOSS_BLOCK.defaultBlockState()
                    : fallen(column, WatercourseBeds.patch(seed ^ SURF_SALT, 3.5, x, y, z), seed), Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Rounds the pool below a fall into a basin for the wall to bend around, wider and longer the higher the fall.
     *
     * @param next the first path point below the next step
     */
    static void basin(WatercourseTheme theme, Step step, float[] half, int next) {
        if (!owns(theme) || step.drop() < LEAST) return;
        boolean basalt = theme == WatercourseTheme.BASALT;
        double wide = Math.min(basalt ? 10 : 8, half[step.index()] + 0.5 + (basalt ? 0.22 : 0.12) * step.drop());
        double length = Math.min(basalt ? 22 : 16, 7 + 0.7 * step.drop());
        int end = Math.min((int) Math.ceil(step.index() + length), Math.min(next - 5, half.length));
        for (int j = step.index(); j < end; j++) {
            // Widest a third of the way down, and closing in a round shore.
            double way = (j + 0.5 - step.index()) / length;
            double out = way < 0.35 ? (0.35 - way) / 0.8 : (way - 0.35) / 0.65;
            half[j] = (float) Math.max(half[j], wide * Math.sqrt(Math.max(0, 1 - out * out)));
        }
    }

    /** The deepest a course cuts into the land before the sea, and over how much of its way. */
    private static final int COVE = 14;
    private static final int DEEPER = 7;
    private static final int COVE_SPAN = 30;

    /**
     * Gathers the last drops of a course before the sea into one fall, so it pours from the headland into a cove.
     * Water is only ever lowered.
     *
     * @param from the first path point of the coast
     */
    static void cove(int[] level, int from, long key) {
        int most = COVE + (int) ((WatercoursePlanner.mix(key ^ COVE_SALT, 0, 0) >>> 1) % DEEPER);
        int sea = level[level.length - 1];
        int first = -1;
        for (int i = Math.max(from, level.length - COVE_SPAN); i < level.length && first < 0; i++) {
            if (i > 0 && level[i] < level[i - 1] && level[i] - sea <= most) first = i;
        }
        if (first < 0 || level[first - 1] - sea < LEAST) return;
        for (int i = first; i < level.length; i++) level[i] = Math.min(level[i], sea);
    }
}
