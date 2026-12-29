package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Trees that came down by the water: across a brook as a bridge, caught in a fall, wedged together where it is narrow, or lying
 * at its foot and along its banks. Most falls have none. They look like the game's own fallen trees: {@link TreeTrunk} lays each
 * straight and level on the land as it is there, and {@link WoodWater} works out how the water parts around it.
 *
 * <p>All wood of a course is planned once, from the plans alone, and every chunk builds its own share. Pools and beds keep
 * their levels: a jam lies in a lip the water drops over anyway, so what it holds back is the pool that is there.
 */
final class FallenTrees {
    private static final long SALT = 0x46616C6C656E5472L;
    /** How likely each kind is by a fall in thick forest. */
    private static final double JAM = 0.10;
    private static final double CAUGHT = 0.16;
    private static final double BRIDGE = 0.07;
    private static final double FOOT = 0.17;
    /** The same along every stretch of a course with no fall in it. */
    private static final double BRIDGE_ALONG = 0.10;
    private static final double BANK_ALONG = 0.12;
    /** How long such a stretch is, in path points, and how far from a fall it lies. */
    private static final int STRETCH = 56;
    private static final int OFF_FALLS = 12;
    /** The most of one course, and how far apart they are. */
    private static final int MOST = 4;
    private static final int APART = 44;
    /** The highest lip a jam lies in, and the widest half of one. */
    private static final int JAM_DROP = 4;
    private static final float JAM_HALF = 5;
    /** The share of a fall that has to go on falling around what lies in it. */
    private static final double RUNS = 0.45;
    private static final double JAM_RUNS = 0.25;
    /** How long a trunk one block thick may be, and one of two: no longer than those the game has. */
    private static final int LOG = 11;
    private static final int GIANT = 17;
    /** The furthest any wood reaches from where it is listed. */
    private static final int REACH = 32;

    private static final WatercoursePlanner.Stats PLANNED = new WatercoursePlanner.Stats();
    private static final LongAdder TRIED = new LongAdder();
    private static final LongAdder ASTRAY = new LongAdder();

    private FallenTrees() {}

    enum Form {
        BRIDGE("Fallen tree as a bridge"),
        CAUGHT("Trunk caught in a fall"),
        JAM("Log jam"),
        FOOT("Wood at the foot of a fall"),
        BANK("Wood on the bank"),
        STANDING("Cherry tree over a pool");

        final String name;

        Form(String name) {
            this.name = name;
        }
    }

    /**
     * What lies in one place.
     *
     * @param shape  the course it belongs to
     * @param look   how it lies, for the command
     * @param blocks the wood and the mushrooms on it
     * @param water  the water that runs differently because of it, by its strength, or 0 where none does any more
     * @param side   the direction it is best seen from, as an angle
     */
    record Piece(WatercourseShape shape, Form form, String look, int x, int y, int z, double side, Long2ObjectLinkedOpenHashMap<BlockState> blocks,
                         Long2ByteOpenHashMap water) {
        boolean meets(int minX, int minZ, int maxX, int maxZ) {
            return x - REACH <= maxX && x + REACH >= minX && z - REACH <= maxZ && z + REACH >= minZ;
        }
    }

    /** The wood of one course, kept with its shape. */
    static final class Group {
        private static final Group NONE = new Group(List.of());
        private final List<Piece> pieces;

        private Group(List<Piece> pieces) {
            this.pieces = pieces;
        }

        static boolean same(Group a, Group b) {
            if (a.pieces.size() != b.pieces.size()) return false;
            for (int i = 0; i < a.pieces.size(); i++) {
                Piece one = a.pieces.get(i);
                Piece two = b.pieces.get(i);
                if (one.form != two.form || !one.look.equals(two.look) || !one.blocks.equals(two.blocks) || !one.water.equals(two.water)) return false;
            }
            return true;
        }
    }

    // --- planning ---

    static Group of(WatercoursePlanner planner, WatercourseShape shape) {
        Group found = shape.wood;
        if (found != null) return found;
        // Planned without a lock, as this asks for other courses. Two threads come to the same wood.
        long start = System.nanoTime();
        List<Piece> pieces = plan(planner, shape.cherry == null ? shape : shape.cherry.old);
        if (shape.cherry != null) {
            // What lay by the falls that aren't there any more is gone, and trees stand by the pools instead.
            pieces = new ArrayList<>(pieces);
            pieces.removeIf(piece -> shape.cherry.near(piece.x, piece.z, 20));
            pieces.addAll(CherryTrees.plan(planner, shape));
        }
        found = pieces.isEmpty() ? Group.NONE : new Group(pieces);
        PLANNED.add(System.nanoTime() - start);
        shape.wood = found;
        return found;
    }

    private static List<Piece> plan(WatercoursePlanner planner, WatercourseShape shape) {
        // The view along a cliff river stays open, and a river that was already there stays as it is.
        if (shape.cliff != null || shape.reworked() || shape.alone || !planner.settings().on(Setting.TREES)) return List.of();
        var cell = shape.course.cell();
        var random = new SplittableRandom(WatercoursePlanner.mix(planner.terrain().seed() ^ SALT ^ cell.salt(), cell.x(), cell.z()));
        List<Piece> pieces = new ArrayList<>();
        Place place = null;
        for (Step step : shape.steps) {
            var own = random.split();
            double roll = own.nextDouble();
            if (roll >= JAM + CAUGHT + BRIDGE + FOOT || pieces.size() >= MOST) continue;
            if (place == null) place = new Place(planner, shape);
            WoodKind.Stock stock = place.stock(step.index());
            if (roll >= (JAM + CAUGHT + BRIDGE + FOOT) * stock.share()) continue;
            place.add(pieces, step, step.index(), form(roll / stock.share()), stock.drift(), own);
        }
        for (int at = STRETCH / 2; at < shape.count - STRETCH / 3; at += STRETCH) {
            var own = random.split();
            double roll = own.nextDouble();
            int index = at + own.nextInt(STRETCH / 2) - STRETCH / 4;
            if (roll >= BRIDGE_ALONG + BANK_ALONG || pieces.size() >= MOST || nearFall(shape, index)) continue;
            if (place == null) place = new Place(planner, shape);
            WoodKind.Stock stock = place.stock(index);
            if (roll >= (BRIDGE_ALONG + BANK_ALONG) * stock.share()) continue;
            place.add(pieces, null, index, roll < BRIDGE_ALONG * stock.share() ? Form.BRIDGE : Form.BANK, stock.drift(), own);
        }
        long seed = planner.terrain().seed() ^ cell.key();
        int[] number = {0};
        pieces.removeIf(piece -> !Wanted.at(planner.settings(), Setting.TREES_COMMON, seed, number[0]++, 0));
        return List.copyOf(pieces);
    }

    private static Form form(double roll) {
        return roll < JAM ? Form.JAM : roll < JAM + CAUGHT ? Form.CAUGHT : roll < JAM + CAUGHT + BRIDGE ? Form.BRIDGE : Form.FOOT;
    }

    private static boolean nearFall(WatercourseShape shape, int index) {
        for (Step step : shape.steps) if (Math.abs(step.index() - index) < OFF_FALLS) return true;
        return false;
    }

    /** Looks for room for the wood of a course. */
    private static final class Place {
        private final WatercoursePlanner planner;
        private final WatercourseShape shape;
        private final WatercourseTerrain terrain;
        private final WoodLand land;
        private Holder<Biome> biome;
        private boolean drift;

        Place(WatercoursePlanner planner, WatercourseShape shape) {
            this.planner = planner;
            this.shape = shape;
            terrain = planner.terrain();
            land = new WoodLand(planner, shape);
        }

        /** What lies about around a point of the path. A river's own biome tells nothing, so the land beside it counts. */
        WoodKind.Stock stock(int index) {
            int at = Math.clamp(index, 0, shape.count - 1);
            WoodKind.Stock best = WoodKind.Stock.NONE;
            int[][] around = {{0, 0}, {20, 0}, {-20, 0}, {0, 20}, {0, -20}};
            for (int[] off : around) {
                Holder<Biome> here = terrain.biome((int) shape.xs[at] + off[0], shape.level[at] + 4, (int) shape.zs[at] + off[1]);
                WoodKind.Stock stock = WoodKind.stock(here);
                if (biome == null || off[0] == 0 && off[1] == 0 || stock.share() > best.share()) {
                    best = stock;
                    biome = here;
                }
            }
            return best;
        }

        void add(List<Piece> pieces, Step step, int index, Form form, boolean drift, SplittableRandom random) {
            // What the water carried far lies where it dropped it.
            this.drift = drift;
            if (drift) form = step == null ? Form.BANK : Form.FOOT;
            if (form == Form.JAM && (step.drop() < 2 || step.drop() > JAM_DROP || step.lip() > JAM_HALF || round(step))) form = Form.CAUGHT;
            if (form == Form.CAUGHT && step.drop() < 2) form = Form.FOOT;
            int tries = switch (form) {
                case BRIDGE -> 14;
                case CAUGHT -> 12;
                case JAM -> 6;
                case FOOT, BANK, STANDING -> 7;
            };
            for (int i = 0; i < tries; i++) {
                TRIED.increment();
                Piece piece = switch (form) {
                    case BRIDGE -> bridge(index, step, random.split());
                    case CAUGHT -> caught(step, random.split());
                    case JAM -> jam(step, random.split());
                    case FOOT, BANK, STANDING -> ashore(form, index, step, random.split());
                };
                land.clear();
                if (piece == null || !clear(piece)) continue;
                for (Piece other : pieces) if (Math.hypot(other.x - piece.x, other.z - piece.z) < APART) return;
                pieces.add(piece);
                return;
            }
        }

        /** Whether nothing else stands where a piece would lie. */
        private boolean clear(Piece piece) {
            return !terrain.nearVillage(piece.x, piece.z) && !RockArcs.near(RockArcs.of(planner, shape), piece.x, piece.z)
                    && !terrain.nearBuilding(piece.x, piece.z, 2);
        }

        private WoodKind kind(SplittableRandom random) {
            return drift ? WoodKind.drift(random) : WoodKind.of(biome, random);
        }

        /** The direction the water runs at a point of the path. */
        private double way(int index) {
            int from = Math.max(0, index - 3);
            int to = Math.min(shape.count - 1, index + 3);
            return Math.atan2(shape.zs[to] - shape.zs[from], shape.xs[to] - shape.xs[from]);
        }

        // --- bridges ---

        /** A trunk from bank to bank, over a brook or just above a lip. */
        private Piece bridge(int index, Step step, SplittableRandom random) {
            int at = step == null ? index + random.nextInt(13) - 6 : index - 1 - random.nextInt(random.nextBoolean() ? 5 : 14)
                    + (random.nextInt(3) == 0 ? 3 + random.nextInt(14) : 0);
            if (at < 6 || at >= shape.count - 6 || shape.half[at] > 9) return null;
            double crossing = way(at) + (random.nextBoolean() ? 1 : -1) * Math.PI / 2;
            Direction way = TreeTrunk.toward(crossing);
            // The water is wider for a trunk that lies askew over it.
            double wet = (2 * shape.half[at] + 1) / Math.cos(Math.atan2(way.getStepZ(), way.getStepX()) - crossing);
            int rootSide = 1 + random.nextInt(3);
            int length = (int) Math.ceil(wet) + rootSide + 1 + random.nextInt(3);
            WoodKind kind = kind(random);
            // Only trees that grow thick reach over wide water.
            int thick = kind.giant() && (length > LOG || wet > 5 && random.nextInt(3) == 0) ? 2 : 1;
            if (length > (thick == 1 ? LOG : GIANT)) return null;
            TreeTrunk trunk = new TreeTrunk(land, kind);
            if (!trunk.lay(shape.xs[at] - way.getStepX() * (wet / 2 + rootSide), shape.zs[at] - way.getStepZ() * (wet / 2 + rootSide), way,
                    length, thick, false)) return null;
            if (trunk.buried > 3 || trunk.from > 1 || trunk.to < trunk.steps - 1) return null;
            // Both ends on dry ground, water between them, and air between that and the wood.
            if (land.water(trunk.x(trunk.from), trunk.z(trunk.from)) != WoodLand.DRY
                    || land.water(trunk.x(trunk.to), trunk.z(trunk.to)) != WoodLand.DRY) return null;
            int over = 0;
            int most = 0;
            for (int k = trunk.from; k <= trunk.to; k++) {
                int water = land.water(trunk.x(k), trunk.z(k));
                if (water == WoodLand.DRY) continue;
                if (trunk.low[k] <= water) return null;
                over++;
                most = Math.max(most, trunk.low[k] - water);
            }
            if (over < 2 || most > 16) return null;
            trunk.draw();
            if (trunk.still + trunk.falling > 0) return null;
            trunk.mushrooms(random);
            boolean stump = trunk.stump(random);
            int middle = (trunk.from + trunk.to) / 2;
            return piece(Form.BRIDGE, String.format(Locale.ROOT, "%s, %d long, %d thick, %d over the water%s", kind.name(), length, thick, most,
                    stump ? ", with a stump" : ""), trunk.x(middle), trunk.low[middle], trunk.z(middle), way(at) + (random.nextBoolean() ? 0.5 : -0.5),
                    trunk.blocks, 0);
        }

        // --- in the fall ---

        private static boolean round(Step step) {
            return step.style() == Style.HORSESHOE || step.style() == Style.CHASM || step.style() == Style.BOWL;
        }

        /** Where the lip of a step lies along the course, so far across from its middle. */
        private static double lip(Step step, double across) {
            if (step.style() == Style.HORSESHOE) {
                return Math.abs(across) >= step.radius() ? 0 : -Math.sqrt(step.radius() * step.radius() - across * across);
            }
            return WatercourseRims.bow(step, across);
        }

        private static double x(Step step, double along, double across) {
            return step.alongX() ? (step.sign() > 0 ? step.line() : step.line() + 1) + step.sign() * along : step.center() + across;
        }

        private static double z(Step step, double along, double across) {
            return step.alongX() ? step.center() + across : (step.sign() > 0 ? step.line() : step.line() + 1) + step.sign() * along;
        }

        private static double downstream(Step step) {
            return step.alongX() ? step.sign() > 0 ? 0 : Math.PI : step.sign() > 0 ? Math.PI / 2 : -Math.PI / 2;
        }

        private Piece caught(Step step, SplittableRandom random) {
            if (step.style() == Style.CHASM || step.style() == Style.BOWL || step.lip() < 1.5) return null;
            return random.nextDouble() < 0.6 ? over(step, random) : across(step, random);
        }

        /** A trunk the water pushed over the lip, where it stuck: most of it in the pool above, its end out in the air. */
        private Piece over(Step step, SplittableRandom random) {
            double v = (random.nextDouble() * 1.5 - 0.75) * step.lip();
            Direction way = TreeTrunk.toward(downstream(step));
            WoodKind kind = kind(random);
            int length = kind.length(random);
            int out = Math.min(1 + random.nextInt(3), (length - 1) / 2);
            double u = lip(step, v) + 0.5 - length + out;
            TreeTrunk trunk = new TreeTrunk(land, kind);
            if (!trunk.lay(x(step, u, v), z(step, u, v), way, length, 1, true)) return null;
            if (trunk.buried > 1 || trunk.low[0] < step.above() || trunk.low[0] > step.above() + 1) return null;
            trunk.draw();
            return trunk.falling < 1 ? null : parted(step, "over the lip", trunk, v);
        }

        /** A trunk across the way of the water, on the ledges and rocks of the fall. */
        private Piece across(Step step, SplittableRandom random) {
            double v = (random.nextDouble() - 0.5) * step.lip();
            Direction way = TreeTrunk.toward(downstream(step) + (random.nextBoolean() ? 1 : -1) * Math.PI / 2);
            WoodKind kind = kind(random);
            int length = kind.length(random);
            double u = lip(step, v) + 0.5 + 1.4 * random.nextDouble();
            TreeTrunk trunk = new TreeTrunk(land, kind);
            if (!trunk.lay(x(step, u, v) - way.getStepX() * length / 2.0, z(step, u, v) - way.getStepZ() * length / 2.0, way, length, 1, true)) {
                return null;
            }
            if (trunk.buried > 2 || trunk.to - trunk.from < 2 || trunk.from > 2 || trunk.to < trunk.steps - 2) return null;
            // Not down in the pool, where it is only one more log at the foot.
            if (trunk.low[0] < step.below() + 1) return null;
            trunk.draw();
            return trunk.falling < 2 ? null : parted(step, "across the fall", trunk, v);
        }

        private Piece parted(Step step, String how, TreeTrunk trunk, double v) {
            int x = (int) Math.floor(x(step, lip(step, v), v));
            int z = (int) Math.floor(z(step, lip(step, v), v));
            return piece(Form.CAUGHT, String.format(Locale.ROOT, "%s, in a fall of %d", how, step.drop()), x, step.above(), z,
                    downstream(step) + (v > 0 ? 0.35 : -0.35), trunk.blocks, RUNS);
        }

        /** A few trunks wedged into a narrow lip, some of them over others, with the pool behind and thin falls between them. */
        private Piece jam(Step step, SplittableRandom random) {
            var blocks = new Long2ObjectLinkedOpenHashMap<BlockState>();
            int wanted = 3 + random.nextInt(2);
            int laid = 0;
            double wide = 2 * step.lip() + 1;
            WoodKind kind = kind(random);
            for (int tries = 0; tries < 8 * wanted && laid < wanted; tries++) {
                var own = random.split();
                // The first two lie across the water, the others also along it.
                boolean across = laid < 2 || own.nextBoolean();
                double v = (own.nextDouble() - 0.5) * wide * (laid < 2 ? 0.3 : 0.8);
                Direction way = TreeTrunk.toward(downstream(step) + (across ? own.nextBoolean() ? 1 : -1 : own.nextBoolean() ? 0 : 2) * Math.PI / 2);
                int length = laid < 2 ? Math.min(LOG, (int) wide + 1 + own.nextInt(3)) : kind.length(own);
                double u = lip(step, v) - 2 + 2.5 * own.nextDouble();
                TreeTrunk trunk = new TreeTrunk(land, kind);
                if (!trunk.lay(x(step, u, v) - way.getStepX() * length / 2.0, z(step, u, v) - way.getStepZ() * length / 2.0, way, length, 1, true)) continue;
                int y = trunk.low[0];
                if (trunk.buried > 2 || trunk.to - trunk.from < 2 || trunk.hangs > 5 || y < step.above() || y > step.above() + 2) continue;
                trunk.draw();
                trunk.pile();
                trunk.blocks.forEach(blocks::putIfAbsent);
                laid++;
            }
            if (laid < 3) return null;
            int x = (int) Math.floor(x(step, 0, 0));
            int z = (int) Math.floor(z(step, 0, 0));
            return piece(Form.JAM, String.format(Locale.ROOT, "%d trunks of %s in a lip %.0f wide, %d down", laid, kind.name(), wide, step.drop()), x,
                    step.above(), z, downstream(step) + (random.nextBoolean() ? 0.3 : -0.3), blocks, JAM_RUNS);
        }

        // --- on the ground ---

        /** A log by the pool under a fall or on the bank, with the stump it broke off in line with it, now and then two. */
        private Piece ashore(Form form, int index, Step step, SplittableRandom random) {
            int at = step == null ? index + random.nextInt(9) - 4 : index + 2 + random.nextInt(10);
            if (at < 4 || at >= shape.count - 4) return null;
            double way = way(at);
            double hand = random.nextBoolean() ? 1 : -1;
            double off = shape.half[at] + (step == null ? 1.5 : 0) + 3.5 * random.nextDouble();
            double x = shape.xs[at] - Math.sin(way) * hand * off;
            double z = shape.zs[at] + Math.cos(way) * hand * off;
            var blocks = new Long2ObjectLinkedOpenHashMap<BlockState>();
            WoodKind kind = kind(random);
            int wanted = random.nextDouble() < 0.2 ? 2 : 1;
            int laid = 0;
            int longest = 0;
            boolean stump = false;
            LongOpenHashSet taken = new LongOpenHashSet();
            for (int tries = 0; tries < 5 * wanted && laid < wanted; tries++) {
                var own = random.split();
                Direction along = Direction.from2DDataValue(own.nextInt(4));
                int length = kind.length(own);
                // The second lies apart from the first, or they would look as if someone had stacked them.
                double apart = laid == 0 ? 0 : 5;
                TreeTrunk trunk = new TreeTrunk(land, kind);
                if (!trunk.lay(x + apart * (2 * own.nextDouble() - 1) - along.getStepX() * length / 2.0,
                        z + apart * (2 * own.nextDouble() - 1) - along.getStepZ() * length / 2.0, along, length, 1, true)) continue;
                if (trunk.buried > 1 || trunk.hangs > 2 || trunk.deep > 2 || Math.abs(trunk.low[0] - shape.level[at]) > 4) continue;
                trunk.draw();
                if (trunk.falling > 0 || crosses(taken, trunk)) continue;
                trunk.mushrooms(own);
                if (!drift && !stump) stump = trunk.stump(own);
                trunk.pile();
                trunk.blocks.forEach(blocks::putIfAbsent);
                longest = Math.max(longest, length);
                laid++;
            }
            if (laid == 0) return null;
            int px = (int) Math.floor(x);
            int pz = (int) Math.floor(z);
            return piece(form, String.format(Locale.ROOT, "%d %s, up to %d long%s", laid, kind.name(), longest, stump ? ", with a stump" : ""), px,
                    land.height(px, pz), pz, way - hand * Math.PI / 2 + 0.5, blocks, 1);
        }

        /** Whether a trunk lies over or right beside another; remembers where it lies if not. */
        private boolean crosses(LongOpenHashSet taken, TreeTrunk trunk) {
            for (int k = 0; k <= trunk.steps; k++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) if (taken.contains(WatercourseTerrain.key(trunk.x(k) + dx, trunk.z(k) + dz))) return true;
                }
            }
            for (int k = 0; k <= trunk.steps; k++) taken.add(WatercourseTerrain.key(trunk.x(k), trunk.z(k)));
            return false;
        }

        /** Works out the water around what was laid, and returns it all, or null where too little of the fall would run on. */
        private Piece piece(Form form, String look, int x, int y, int z, double side, Long2ObjectLinkedOpenHashMap<BlockState> blocks,
                            double runs) {
            LongOpenHashSet solid = new LongOpenHashSet();
            for (var entry : blocks.long2ObjectEntrySet()) {
                BlockState state = entry.getValue();
                long at = entry.getLongKey();
                if (Math.abs(BlockPos.getX(at) - x) > REACH || Math.abs(BlockPos.getZ(at) - z) > REACH) return null;
                if (lies(state)) solid.add(at);
            }
            WoodWater.Parting parting = WoodWater.around(land, solid);
            if (parting == null) {
                ASTRAY.increment();
                return null;
            }
            if (parting.share() < runs) return null;
            for (long at : parting.changes().keySet()) {
                if (Math.abs(BlockPos.getX(at) - x) > REACH || Math.abs(BlockPos.getZ(at) - z) > REACH) return null;
                // Water that runs somewhere new would wash a mushroom away.
                blocks.remove(at);
            }
            return new Piece(shape, form, look, x, y, z, side, blocks, parting.changes());
        }
    }

    // --- building ---

    /** What lies in a chunk and the eight around it. */
    static final class Share {
        private static final Share NONE = new Share(null, null);
        private final Long2ObjectOpenHashMap<BlockState> blocks;
        private final Long2ByteOpenHashMap water;

        private Share(Long2ObjectOpenHashMap<BlockState> blocks, Long2ByteOpenHashMap water) {
            this.blocks = blocks;
            this.water = water;
        }

        static Share of(WatercoursePlanner planner, List<WatercourseShape> shapes, int x0, int z0, int x1, int z1) {
            Share share = NONE;
            for (WatercourseShape shape : shapes) {
                for (Piece piece : FallenTrees.of(planner, shape).pieces) {
                    if (!piece.meets(x0, z0, x1, z1)) continue;
                    if (share == NONE) share = new Share(new Long2ObjectOpenHashMap<>(), new Long2ByteOpenHashMap());
                    share.blocks.putAll(piece.blocks);
                    share.water.putAll(piece.water);
                }
            }
            return share;
        }

        /** Wood that was laid without a course. */
        static Share of(it.unimi.dsi.fastutil.longs.Long2ObjectMap<BlockState> blocks) {
            return new Share(new Long2ObjectOpenHashMap<>(blocks), new Long2ByteOpenHashMap());
        }

        /** Whether this lays something in a place, or changed its water. */
        boolean at(BlockPos pos) {
            return blocks != null && (blocks.containsKey(pos.asLong()) || water.containsKey(pos.asLong()));
        }

        /** Whether a block here was laid with the wood. */
        boolean laid(BlockPos pos) {
            return blocks != null && blocks.containsKey(pos.asLong());
        }

        /** Puts back what other features cut into in a complete chunk, and returns how many blocks that took. */
        int mend(ServerLevel level, LevelChunk chunk) {
            if (blocks == null) return 0;
            int mended = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (var entry : water.long2ByteEntrySet()) {
                if (!within(chunk, pos.set(entry.getLongKey()))) continue;
                BlockState state = flow(entry.getByteValue());
                BlockState now = chunk.getBlockState(pos);
                if (now.getFluidState().equals(state.getFluidState()) && (!state.isAir() || now.isAir())) continue;
                chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE);
                if (!state.isAir()) {
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(),
                            level.nextSubTickCount()));
                }
                mended++;
            }
            for (var entry : blocks.long2ObjectEntrySet()) {
                if (!within(chunk, pos.set(entry.getLongKey())) || !lies(entry.getValue())) continue;
                BlockState now = chunk.getBlockState(pos);
                if (now.is(entry.getValue().getBlock()) || !gives(now)) continue;
                chunk.setBlockState(pos, entry.getValue(), Block.UPDATE_SKIP_ON_PLACE);
                mended++;
            }
            return mended;
        }

        private static boolean within(LevelChunk chunk, BlockPos pos) {
            return pos.getX() >> 4 == chunk.getPos().x() && pos.getZ() >> 4 == chunk.getPos().z();
        }
    }

    /** The wood in a chunk and around it as far as a tree reaches. */
    static Share around(WatercoursePlanner planner, int x0, int z0) {
        return Share.of(planner, planner.shapesTouching(x0 - 17, z0 - 17, x0 + 32, z0 + 32), x0 - 16, z0 - 16, x0 + 31, z0 + 31);
    }

    /** Whether something is wood, rather than what grows on it. */
    private static boolean lies(BlockState state) {
        return state.hasProperty(RotatedPillarBlock.AXIS);
    }

    /** Whether a block makes way for wood: air, water, plants and leaves, but not the ground or a tree. */
    private static boolean gives(BlockState state) {
        return state.isAir() || !state.getFluidState().isEmpty() || state.canBeReplaced() || !state.isSolidRender();
    }

    private static BlockState flow(int strength) {
        return strength == 0 ? Blocks.AIR.defaultBlockState()
                : strength == WoodLand.FALLING ? Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock()
                : Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 8 - strength);
    }

    /** Lays a chunk's share of the wood, once the courses themselves are carved. */
    static void build(WorldGenLevel level, List<WatercourseShape> shapes, int x0, int z0) {
        Share share = Share.of(WatercoursePlanner.of(level.getLevel()), shapes, x0, z0, x0 + 15, z0 + 15);
        if (share.blocks == null) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (var entry : share.water.long2ByteEntrySet()) {
            if (!inside(pos.set(entry.getLongKey()), x0, z0)) continue;
            level.setBlock(pos, flow(entry.getByteValue()), Block.UPDATE_CLIENTS);
            if (entry.getByteValue() > 0) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
        // The wood first, then what hangs and grows on it.
        for (boolean wood : new boolean[]{true, false}) {
            for (var entry : share.blocks.long2ObjectEntrySet()) {
                BlockState state = entry.getValue();
                if (lies(state) != wood || !inside(pos.set(entry.getLongKey()), x0, z0)) continue;
                BlockState now = level.getBlockState(pos);
                if (wood ? !gives(now) : !now.isAir()) continue;
                level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            }
        }
        // A tree that stands grows out of soil, also where stones were laid at the water.
        for (WatercourseShape shape : shapes) {
            if (shape.cherry == null) continue;
            for (Piece piece : of(WatercoursePlanner.of(level.getLevel()), shape).pieces) {
                if (piece.form != Form.STANDING || !inside(pos.set(piece.x, piece.y, piece.z), x0, z0)) continue;
                if (WatercourseTheme.bandable(level.getBlockState(pos)) || level.getBlockState(pos).is(Blocks.CALCITE)) {
                    level.setBlock(pos, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    private static boolean inside(BlockPos pos, int x0, int z0) {
        return pos.getX() >= x0 && pos.getX() < x0 + 16 && pos.getZ() >= z0 && pos.getZ() < z0 + 16;
    }

    // --- the command ---

    /** {@code /wwf wood [radius]}: what lies around the player, nearest first, each with a place to see it from. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("wood").executes(context -> list(context.getSource(), 512))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 128)));
    }

    /** The most places listed one by one. */
    private static final int LISTED = 60;

    private static List<Piece> find(ServerLevel level, List<WatercourseShape> shapes, int x, int z, int radius) {
        var planner = WatercoursePlanner.of(level);
        return shapes.parallelStream().flatMap(shape -> of(planner, shape).pieces.stream())
                .filter(piece -> Math.abs(piece.x - x) <= radius && Math.abs(piece.z - z) <= radius)
                .sorted(Comparator.comparingDouble(piece -> Math.hypot(piece.x - x, piece.z - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        List<WatercourseShape> shapes = planner.shapesTouching(x - radius, z - radius, x + radius, z + radius);
        List<Piece> found = find(source.getLevel(), shapes, x, z, radius);
        Map<Form, Integer> kinds = new EnumMap<>(Form.class);
        for (Piece piece : found) kinds.merge(piece.form, 1, Integer::sum);
        for (Piece piece : found.subList(0, Math.min(LISTED, found.size()))) {
            reply(source, String.format(Locale.ROOT, "%s at %d %d %d: %s, %s", piece.form.name, piece.x, piece.y, piece.z, piece.look,
                    planner.terrain().biome(piece.x, piece.y + 4, piece.z).getRegisteredName().replace("minecraft:", "")));
            reply(source, "  /tp @s " + view(planner.terrain(), piece, 15));
        }
        long falls = 0;
        for (WatercourseShape shape : shapes) {
            for (Step step : shape.steps) {
                if (Math.abs(step.alongX() ? step.line() - x : step.center() - x) <= radius
                        && Math.abs(step.alongX() ? step.center() - z : step.line() - z) <= radius) falls++;
            }
        }
        reply(source, String.format(Locale.ROOT, "%d places with wood within %d blocks, %d courses, %d falls, %.1f per 100 falls: %s", found.size(), radius,
                shapes.size(), falls, 100.0 * found.size() / Math.max(1, falls), kinds));
        return found.size();
    }

    /** A place to stand and see a piece from, over the ground around it. */
    private static String view(WatercourseTerrain terrain, Piece piece, double back) {
        double best = Double.MAX_VALUE;
        String view = "";
        for (int way = 0; way < 2; way++) {
            double angle = piece.side + way * Math.PI;
            double px = piece.x + 0.5 + Math.cos(angle) * back;
            double pz = piece.z + 0.5 + Math.sin(angle) * back;
            double y = piece.y + 5;
            for (int k = 1; k <= 5; k++) {
                y = Math.max(y, terrain.surface((int) (piece.x + (px - piece.x) * k / 4), (int) (piece.z + (pz - piece.z) * k / 4)) + 3);
            }
            // From below a fall rather than from above it.
            double worth = y + 3 * way;
            if (worth >= best) continue;
            best = worth;
            view = String.format(Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", px, y, pz, Math.toDegrees(Math.atan2(-(piece.x - px), piece.z - pz)),
                    Math.toDegrees(Math.atan2(y + 1.6 - piece.y, back)));
        }
        return view;
    }

    /** Compares what lies in loaded land with what was planned there, and looks for wood that nothing carries. */
    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(level);
        List<String> faults = new ArrayList<>();
        int all = 0;
        int missing = 0;
        int loose = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (Piece piece : find(level, planner.shapesTouching(x - radius, z - radius, x + radius, z + radius), x, z, radius)) {
            LongOpenHashSet held = new LongOpenHashSet();
            LongOpenHashSet open = new LongOpenHashSet();
            for (var entry : piece.blocks.long2ObjectEntrySet()) {
                pos.set(entry.getLongKey());
                if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null || !lies(entry.getValue())) continue;
                all++;
                BlockState now = level.getBlockState(pos);
                if (gives(now) && !now.is(entry.getValue().getBlock())) {
                    if (missing++ < 5) faults.add("missing " + pos.toShortString() + " in " + piece.form + ": " + now + " for " + entry.getValue());
                    continue;
                }
                open.add(entry.getLongKey());
            }
            // Under every column of wood: how far down the ground is, against what the plan says.
            WoodLand land = new WoodLand(planner, piece.shape);
            var lowest = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
            for (long at : open) lowest.merge(WatercourseTerrain.key(BlockPos.getX(at), BlockPos.getZ(at)), BlockPos.getY(at), Math::min);
            int off = 0;
            String worst = "";
            for (var entry : lowest.long2IntEntrySet()) {
                int cx = (int) (entry.getLongKey() >> 32);
                int cz = (int) entry.getLongKey();
                int y = entry.getIntValue() - 1;
                while (y > level.getMinY() && !level.getBlockState(pos.set(cx, y, cz)).isSolidRender()) y--;
                int planned = land.ground(cx, cz);
                if (Math.abs(Math.min(planned, entry.getIntValue() - 1) - y) > 1) {
                    off++;
                    worst = cx + " " + cz + " " + land.column(cx, cz).kind() + " planned " + planned + ", is " + y;
                }
            }
            if (off > 0) faults.add("ground differs under " + off + " of " + lowest.size() + " columns of " + piece.form + ": " + worst);
            // Everything must hang together with a block that stands on the ground or in the water.
            var queue = new it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue();
            for (long at : open) {
                BlockState under = level.getBlockState(pos.set(at).move(0, -1, 0));
                if (!open.contains(pos.asLong()) && (under.isSolidRender() || !under.getFluidState().isEmpty())) {
                    held.add(at);
                    queue.enqueue(at);
                }
            }
            while (!queue.isEmpty()) {
                long at = queue.dequeueLong();
                for (BlockPos near : BlockPos.betweenClosed(pos.set(at).offset(-1, -1, -1), pos.set(at).offset(1, 1, 1))) {
                    if (open.contains(near.asLong()) && held.add(near.asLong())) queue.enqueue(near.asLong());
                }
            }
            if (held.size() < open.size()) {
                loose += open.size() - held.size();
                faults.add((open.size() - held.size()) + " loose in " + piece.form + " at " + piece.x + " " + piece.y + " " + piece.z);
            }
        }
        reply(source, "Wood audit: " + all + " blocks, " + missing + " missing, " + loose + " loose");
        faults.stream().limit(12).forEach(fault -> reply(source, fault));
        return missing + loose;
    }

    /** What planning it has cost so far, for {@code /wwf cost}. */
    static String cost() {
        return String.format(Locale.ROOT, "Courses given fallen wood: %d in %.0f ms, %d places tried, %d where the water went astray;"
                + " %.0f ms to find what lies around, %.0f ms to work out %d chunks", PLANNED.count(), PLANNED.millis(), TRIED.sum(), ASTRAY.sum(),
                WoodLand.NEIGHBOURS.millis(), WoodLand.FIELDS.millis(), WoodLand.FIELDS.count());
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
