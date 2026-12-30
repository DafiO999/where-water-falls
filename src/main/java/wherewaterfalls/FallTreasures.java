package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.loot.LootTable;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Small finds at some of the falls above ground: a barrel between rocks at the foot of the water, something in the dry hollow
 * behind it, a barrel sunk into the ground under a heap of stones, what a fisher left on a flat bank, and in dry land a patch of
 * loose sand or gravel worth brushing. Each is a handful of blocks drawn from the seed and laid on the land as it is there.
 *
 * <p>They are planned once for each course, from the plans alone and after everything else that lies there. A find lies wholly
 * inside one chunk, so that chunk can look at the real ground first and lay all of it or nothing, whichever chunk comes first.
 */
final class FallTreasures {
    private static final long SALT = 0x46616C6C54726561L;
    private static final long WALL_SALT = 0x5765657054726561L;
    private static final long LOOT_SALT = 0x46616C6C4C6F6F74L;
    /** How likely a low fall has one, how much more likely with every block it is higher, and at the most. */
    private static final double CHANCE = 0.17;
    private static final double HIGHER = 0.012;
    private static final double LIKELIEST = 0.5;
    private static final double AT_WALLS = 0.35;
    /** The most of one course, and how far apart they are. */
    private static final int MOST = 3;
    private static final int APART = 64;
    /** Places the water lands at so close to each other belong to one fall. */
    private static final int ONE_FALL = 24;
    /** How far from where the water lands a find may lie, on top of half the width of the fall. */
    private static final int REACH = 11;
    private static final int FURTHEST = 20;
    /** How far from the edge of the water it lies. */
    private static final double NEAREST = 1.2;
    private static final double INLAND = 6;
    private static final int HIGHEST = 3;
    /** By how many of the places the water of one fall lands at. */
    private static final int SPOTS = 4;
    /** How many places are looked at for each form. */
    private static final int TRIES = 60;
    private static final int TRIES_FLAT = 240;
    /** How far the real ground may differ from the planned one, as beaches in dry land are cut deeper, and that of a part from the rest. */
    private static final int OFF = 4;
    private static final int UNEVEN = 1;
    /** How far water that lands on rock instead of in the pool splashes into a hollow. */
    private static final int SPLASH = 5;
    /** The least share of a find that has to fit the real ground. */
    private static final double MOST_OF_IT = 0.6;

    static final WatercoursePlanner.Stats PLANNED = new WatercoursePlanner.Stats();
    static final WatercoursePlanner.Stats BUILT = new WatercoursePlanner.Stats();
    static final WatercoursePlanner.Stats LEFT_OUT = new WatercoursePlanner.Stats();
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");

    private FallTreasures() {}

    enum Form {
        ROCKS("Between rocks", 10),
        HOLLOW("Behind the water", 60),
        CAIRN("Under a heap of stones", 26),
        CAMP("Fisher's leftovers", 28),
        DIG("Loose ground to brush", 0);

        final String name;
        private final double weight;

        Form(String name, double weight) {
            this.name = name;
            this.weight = weight;
        }

        private double weight(Climate climate) {
            if (this == DIG) return climate == Climate.DRY ? 40 : climate == Climate.SAVANNA ? 12 : 0;
            // Nobody fishes for long in the desert, and snow would hide a lid in the ground.
            if (this == CAMP && climate == Climate.DRY) return 6;
            return this == CAIRN && climate == Climate.COLD ? 0 : weight;
        }
    }

    /** What the land around is like, which decides what is found there. */
    enum Climate {
        GREEN, COLD, JUNGLE, SWAMP, DRY, SAVANNA;

        static Climate of(WatercourseTerrain terrain, int x, int y, int z) {
            Holder<Biome> biome = terrain.biome(x, y, z);
            // A river's own biome tells nothing about the land it runs through.
            int[][] around = {{24, 0}, {-24, 0}, {0, 24}, {0, -24}};
            for (int i = 0; i < around.length && biome.is(BiomeTags.IS_RIVER); i++) biome = terrain.biome(x + around[i][0], y, z + around[i][1]);
            if (WaterfallBiomes.jungle(biome)) return JUNGLE;
            if (WaterfallBiomes.savanna(biome)) return SAVANNA;
            if (WaterfallBiomes.desert(biome) || WaterfallBiomes.canyon(biome)) return DRY;
            if (WaterfallBiomes.swamp(biome) || biome.is(Biomes.MANGROVE_SWAMP)) return SWAMP;
            return biome.is(BiomeTags.IS_TAIGA) || biome.value().getBaseTemperature() < 0.3F ? COLD : GREEN;
        }

        /** How often a pot stands in the place of a barrel or a chest. */
        private double pots() {
            return switch (this) {
                case DRY -> 0.45;
                case JUNGLE -> 0.35;
                case SAVANNA -> 0.25;
                default -> 0;
            };
        }

        private String pot() {
            return this == JUNGLE ? "chests/fall_pot_jungle" : "chests/fall_pot_dry";
        }
    }

    /**
     * One block of a find.
     *
     * @param ground the ground of its column as planned
     * @param up     how far above that it lies, 0 in its place
     * @param loot   the table of what is in it, or null
     * @param needed whether the find is nothing without it
     */
    record Part(int x, int ground, int z, int up, BlockState state, String loot, boolean needed) {}

    /**
     * A find.
     *
     * @param x      where what holds the loot is
     * @param facing the side it is reached from
     * @param height how high the fall is it lies at
     */
    record Treasure(Form form, Climate climate, int x, int y, int z, Direction facing, int height, List<Part> parts) {
        String holder() {
            for (Part part : parts) if (part.loot != null) return part.state.getBlock().getDescriptionId().replaceAll(".*\\.", "");
            return "nothing";
        }

        /** Whether a place is kept clear of plants, so that it can be seen and reached. */
        private boolean near(int px, int pz) {
            for (Part part : parts) {
                if (Math.abs(part.x - px) + Math.abs(part.z - pz) <= (part.loot != null ? 1 : 0)) return true;
            }
            return false;
        }
    }

    /** The finds of one course or weeping wall, and at how many falls they were looked for. */
    record Group(int falls, List<Treasure> treasures) {
        static final Group NONE = new Group(0, List.of());
    }

    // --- planning ---

    static Group of(WatercoursePlanner planner, WatercourseShape shape) {
        Group found = shape.treasures;
        if (found != null) return found;
        // Planned without a lock, as this asks for other courses. Two threads come to the same finds.
        long start = System.nanoTime();
        found = plan(planner, shape.cherry == null ? shape : shape.cherry.old);
        if (shape.cherry != null) {
            found = new Group(found.falls, found.treasures.stream().filter(treasure -> !shape.cherry.near(treasure.x, treasure.z, 18)).toList());
        }
        PLANNED.add(System.nanoTime() - start);
        shape.treasures = found;
        return found;
    }

    /** Where the water of one fall lands. */
    private record Foot(List<WaterfallEffects.Impact> impacts, int height) {}

    private static List<Foot> feet(List<WaterfallEffects.Impact> impacts) {
        List<Foot> feet = new ArrayList<>();
        List<WaterfallEffects.Impact> left = new ArrayList<>(impacts);
        while (!left.isEmpty()) {
            List<WaterfallEffects.Impact> fall = new ArrayList<>(List.of(left.removeFirst()));
            for (int i = 0; i < fall.size(); i++) {
                BlockPos at = fall.get(i).base();
                for (var others = left.iterator(); others.hasNext(); ) {
                    var other = others.next();
                    if (Math.hypot(other.base().getX() - at.getX(), other.base().getZ() - at.getZ()) > ONE_FALL) continue;
                    fall.add(other);
                    others.remove();
                }
            }
            feet.add(new Foot(fall, fall.stream().mapToInt(WaterfallEffects.Impact::height).max().orElse(0)));
        }
        return feet;
    }

    private static Group plan(WatercoursePlanner planner, WatercourseShape shape) {
        double common = planner.terrain().settings().common(Setting.OPEN_TREASURE, Setting.OPEN_TREASURE_COMMON);
        // A river that was already there stays as it is.
        if (common == 0 || shape.reworked() || shape.alone || shape.impacts.isEmpty()) return Group.NONE;
        var cell = shape.course.cell();
        var random = new SplittableRandom(WatercoursePlanner.mix(planner.terrain().seed() ^ SALT ^ cell.salt(), cell.x(), cell.z()));
        List<Foot> feet = feet(shape.impacts);
        List<Treasure> found = new ArrayList<>();
        for (Foot foot : feet) {
            var own = random.split();
            if (own.nextDouble() >= common * Math.min(LIKELIEST, CHANCE + HIGHER * (foot.height - 3)) || found.size() >= MOST) continue;
            // The water of a wide fall lands in many places, and only by some of them is there room.
            List<WaterfallEffects.Impact> left = new ArrayList<>(foot.impacts);
            Treasure treasure = null;
            for (int i = 0; i < SPOTS && treasure == null && !left.isEmpty(); i++) {
                var impact = left.get(own.nextInt(left.size()));
                BlockPos at = impact.base();
                int reach = Math.min(FURTHEST, impact.width() / 2 + REACH);
                left.removeIf(other -> Math.hypot(other.base().getX() - at.getX(), other.base().getZ() - at.getZ()) < reach);
                if (found.stream().anyMatch(other -> Math.hypot(other.x - at.getX(), other.z - at.getZ()) < APART)
                        || planner.terrain().nearVillage(at.getX(), at.getZ()) || planner.terrain().nearBuilding(at.getX(), at.getZ(), 2)) break;
                var land = TreasureLand.Course.of(planner, shape, at.getX(), at.getZ(), reach + 6);
                treasure = new Search(planner.terrain(), land, at, reach, foot.height).find(own.split());
            }
            if (treasure != null) found.add(treasure);
        }
        return new Group(feet.size(), List.copyOf(found));
    }

    /** The same for a weeping wall. */
    static Group of(WatercourseTerrain terrain, WeepingWalls.Wall wall) {
        Group found = wall.treasures;
        if (found != null) return found;
        long start = System.nanoTime();
        var random = new SplittableRandom(wall.seed ^ WALL_SALT);
        List<Treasure> one = List.of();
        if (random.nextDouble() < AT_WALLS * terrain.settings().common(Setting.OPEN_TREASURE, Setting.OPEN_TREASURE_COMMON)) {
            List<BlockPos> pools = new ArrayList<>();
            for (int c = 0; c < wall.ground.length; c++) {
                if (wall.pool(c)) pools.add(new BlockPos(wall.x0 + c / wall.deep, wall.ground[c], wall.z0 + c % wall.deep));
            }
            if (!pools.isEmpty()) {
                BlockPos at = pools.get(random.nextInt(pools.size()));
                var land = new TreasureLand.Weeping(wall);
                int water = land.water(at.getX(), at.getZ());
                Treasure treasure = water == TreasureLand.NONE ? null
                        : new Search(terrain, land, at.atY(water + 1), REACH, wall.highest() - water).find(random);
                if (treasure != null) one = List.of(treasure);
            }
        }
        found = new Group(1, one);
        PLANNED.add(System.nanoTime() - start);
        wall.treasures = found;
        return found;
    }

    /** Looks for room at one fall. */
    private static final class Search {
        private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
        /** The eight places around one. */
        private static final int[][] AROUND = {{1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
        /** Where a fire can have burned beside what stands there. */
        private static final int[][] FIRES = {{2, 0}, {2, 1}, {1, 2}, {0, 2}, {-1, 2}, {-2, 1}, {-2, 0}, {-2, -1}, {-1, -2}, {0, -2}, {1, -2}, {2, -1}};
        private static final int WALK = 260;

        private final WatercourseTerrain terrain;
        private final TreasureLand land;
        private final BlockPos foot;
        private final int reach;
        private final int height;
        private Climate climate;
        private final List<Part> parts = new ArrayList<>();
        /** The one that is made now, and its chunk. */
        private Form form;
        private int cx;
        private int cz;

        /** @param foot where the water lands, a block above the pool */
        Search(WatercourseTerrain terrain, TreasureLand land, BlockPos foot, int reach, int height) {
            this.terrain = terrain;
            this.land = land;
            this.foot = foot;
            this.reach = reach;
            this.height = height;
        }

        /** A place where something could lie. */
        private record Place(int x, int ground, int z) {}

        /** Every place on the shore by the pool, or in the hollows behind the water, that isn't at the edge of its chunk. */
        private List<Place> places(boolean hollow) {
            List<Place> places = new ArrayList<>();
            for (int x = foot.getX() - reach; x <= foot.getX() + reach; x++) {
                if ((x & 15) == 0 || (x & 15) == 15) continue;
                for (int z = foot.getZ() - reach; z <= foot.getZ() + reach; z++) {
                    if ((z & 15) == 0 || (z & 15) == 15 || Math.hypot(x - foot.getX(), z - foot.getZ()) > reach) continue;
                    if (hollow) {
                        int floor = land.hollow(x, z);
                        if (floor != TreasureLand.NONE && Math.abs(floor - foot.getY()) <= 6) places.add(new Place(x, floor, z));
                        continue;
                    }
                    // What is quickly known comes first.
                    double away = land.away(x, z);
                    if (away < NEAREST || away > INLAND) continue;
                    int water = land.water(x, z);
                    if (Math.abs(water - foot.getY() + 1) > 1) continue;
                    int ground = land.shore(x, z);
                    if (ground >= water && ground <= water + HIGHEST) places.add(new Place(x, ground, z));
                }
            }
            return places;
        }

        Treasure find(SplittableRandom random) {
            climate = Climate.of(terrain, foot.getX(), foot.getY() + 2, foot.getZ());
            List<Place> shore = places(false);
            List<Place> hollows = places(true);
            List<Form> left = new ArrayList<>(List.of(Form.values()));
            left.removeIf(one -> one.weight(climate) == 0 || (one == Form.HOLLOW ? hollows : shore).isEmpty());
            if (left.isEmpty()) return null;
            while (!left.isEmpty()) {
                double all = 0;
                for (Form next : left) all += next.weight(climate);
                double roll = random.nextDouble() * all;
                Form next = left.getLast();
                for (Form one : left) {
                    if ((roll -= one.weight(climate)) >= 0) continue;
                    next = one;
                    break;
                }
                left.remove(next);
                var own = random.split();
                List<Place> open = new ArrayList<>(next == Form.HOLLOW ? hollows : shore);
                for (int i = 0; i < (next == Form.ROCKS || next == Form.HOLLOW ? TRIES : TRIES_FLAT) && !open.isEmpty(); i++) {
                    // Any of those left, whose place the last one takes.
                    int at = own.nextInt(open.size());
                    Place place = open.set(at, open.getLast());
                    open.removeLast();
                    Treasure treasure = look(next, place, own.split());
                    if (treasure != null) return treasure;
                }
            }
            return null;
        }

        private Treasure look(Form form, Place place, SplittableRandom random) {
            int x = place.x;
            int ground = place.ground;
            int z = place.z;
            // What lies beside it has to be in the same chunk.
            cx = x >> 4;
            cz = z >> 4;
            this.form = form;
            parts.clear();
            Direction facing = switch (form) {
                case ROCKS -> rocks(x, ground, z, random);
                case HOLLOW -> hollow(x, ground, z, random);
                case CAIRN -> cairn(x, ground, z, random);
                case CAMP -> camp(x, ground, z, random);
                case DIG -> dig(x, ground, z, random);
            };
            if (facing == null) return null;
            Part holder = parts.getFirst();
            if (!reached(x + facing.getStepX(), z + facing.getStepZ(), ground)) return null;
            return new Treasure(form, climate, x, ground + holder.up, z, facing, height, List.copyOf(parts));
        }

        // --- the land ---

        /** The ground a part of this form may lie on, in the find's own chunk. */
        private int ground(int x, int z) {
            if (x >> 4 != cx || z >> 4 != cz) return TreasureLand.NONE;
            return floor(x, z);
        }

        private int floor(int x, int z) {
            return form == Form.HOLLOW ? land.hollow(x, z) : land.shore(x, z);
        }

        /** Whether a part can lie so high over the ground of a place, dry and with nothing in its way. */
        private boolean room(int x, int ground, int z, int up) {
            if (ground == TreasureLand.NONE || !land.solid(x, ground, z) || land.taken(x, ground, z)) return false;
            if (land.splashed(x, ground + up, z)) return false;
            return up == 0 ? land.solid(x, ground - 1, z) && land.open(x, ground + 1, z) : land.open(x, ground + up, z);
        }

        private boolean stands(int x, int z, int ground) {
            int floor = floor(x, z);
            return floor != TreasureLand.NONE && Math.abs(floor - ground) <= 1 && land.open(x, floor + 1, z) && land.open(x, floor + 2, z);
        }

        /** Whether one can walk to a place out of the water. */
        private boolean reached(int x, int z, int ground) {
            var queue = new LongArrayFIFOQueue();
            var seen = new LongOpenHashSet();
            for (int y = ground + 1; y >= ground - 1; y--) {
                if (!walkable(x, y, z)) continue;
                queue.enqueue(BlockPos.asLong(x, y, z));
                seen.add(BlockPos.asLong(x, y, z));
                break;
            }
            while (!queue.isEmpty() && seen.size() < WALK) {
                long at = queue.dequeueLong();
                for (Direction side : SIDES) {
                    int nx = BlockPos.getX(at) + side.getStepX();
                    int nz = BlockPos.getZ(at) + side.getStepZ();
                    int y = BlockPos.getY(at);
                    for (int next = y + 1; next >= y - 1; next--) {
                        if (land.solid(nx, next + 1, nz) || land.solid(nx, next + 2, nz)) continue;
                        // Out of the water onto ground as high as its surface.
                        if (next == y && (land.wet(nx, y, nz) || land.wet(nx, y + 1, nz))) return true;
                        if (walkable(nx, next, nz) && seen.add(BlockPos.asLong(nx, next, nz))) queue.enqueue(BlockPos.asLong(nx, next, nz));
                    }
                }
            }
            return false;
        }

        private boolean walkable(int x, int y, int z) {
            if (!land.solid(x, y, z) || land.solid(x, y + 1, z) || land.solid(x, y + 2, z)) return false;
            for (Part part : parts) if (part.x == x && part.z == z && part.up > 0) return false;
            return !land.taken(x, y + 1, z) && !land.taken(x, y + 2, z);
        }

        // --- what they are made of ---

        /** The rock that has come down from the walls here. */
        private BlockState stone(int x, int z, SplittableRandom random) {
            BlockState state = land.theme(x, z).boulder(random.nextInt(100));
            return state.getBlock() instanceof FallingBlock || state.is(Blocks.SNOW_BLOCK) ? Blocks.COBBLESTONE.defaultBlockState() : state;
        }

        /** The same as a half block, or whole where there is none of its kind. */
        private static BlockState low(BlockState stone) {
            Block slab = RockSlabs.slabOf(stone);
            return slab == null ? stone : slab.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM);
        }

        private void add(int x, int ground, int z, int up, BlockState state) {
            parts.add(new Part(x, ground, z, up, state, null, false));
        }

        private void hold(int x, int ground, int z, int up, BlockState state, String loot) {
            parts.add(new Part(x, ground, z, up, state, loot, true));
        }

        /** The loot of a place, in what suits the land: a barrel, a chest or a pot. */
        private void holder(int x, int ground, int z, Direction facing, double chests, SplittableRandom random) {
            double roll = random.nextDouble();
            boolean upright = random.nextInt(3) == 0;
            if (random.nextDouble() < climate.pots()) {
                hold(x, ground, z, 1, pot(random), climate.pot());
            } else if (roll < chests) {
                hold(x, ground, z, 1, Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, facing), table());
            } else {
                hold(x, ground, z, 1, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, upright ? Direction.UP : facing), table());
            }
        }

        private static BlockState pot(SplittableRandom random) {
            return Blocks.DECORATED_POT.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, SIDES[random.nextInt(4)]);
        }

        private String table() {
            return "chests/fall_" + climate.name().toLowerCase(Locale.ROOT);
        }

        /** The side of a place that is open to stand on and nearest to the water, or null. */
        private Direction front(int x, int ground, int z, SplittableRandom random) {
            Direction best = null;
            double least = Double.MAX_VALUE;
            for (Direction side : SIDES) {
                int nx = x + side.getStepX();
                int nz = z + side.getStepZ();
                double worth = random.nextDouble();
                if (!stands(nx, nz, ground)) continue;
                if (form == Form.HOLLOW) worth += land.solid(x - side.getStepX(), ground + 1, z - side.getStepZ()) ? 0 : 2;
                else worth += 2 * land.away(nx, nz);
                if (worth >= least) continue;
                least = worth;
                best = side;
            }
            return best;
        }

        // --- the forms ---

        /** Wedged between a few rocks that came down with the water, open to one side. */
        private Direction rocks(int x, int ground, int z, SplittableRandom random) {
            if (!room(x, ground, z, 1) || !land.open(x, ground + 2, z)) return null;
            Direction front = front(x, ground, z, random);
            if (front == null) return null;
            holder(x, ground, z, front, 0.25, random);
            BlockState stone = stone(x, z, random);
            BlockState other = stone(x, z, random);
            int wanted = 3 + random.nextInt(3);
            int beside = 0;
            int laid = 0;
            int first = random.nextInt(8);
            int turn = random.nextBoolean() ? 3 : 5;
            int tall = random.nextInt(wanted + 1);
            for (int i = 0; i < 8 && laid < wanted; i++) {
                int[] off = AROUND[(first + turn * i) % 8];
                // The way to it stays free.
                if (off[0] * front.getStepX() + off[1] * front.getStepZ() > 0) continue;
                int g = ground(x + off[0], z + off[1]);
                if (g == TreasureLand.NONE || Math.abs(g - ground) > 1 || !room(x + off[0], g, z + off[1], 1)) continue;
                add(x + off[0], g, z + off[1], 1, laid == 1 ? other : stone);
                if (laid == tall && g <= ground && room(x + off[0], g, z + off[1], 2)) add(x + off[0], g, z + off[1], 2, random.nextBoolean() ? low(stone) : stone);
                if (off[0] == 0 || off[1] == 0) beside++;
                laid++;
            }
            // Rock of the bank that rises beside it does as well.
            for (Direction side : SIDES) if (side != front && land.solid(x + side.getStepX(), ground + 1, z + side.getStepZ())) beside++;
            return beside >= 1 && laid >= 2 ? front : null;
        }

        /** Against the back of the dry hollow behind the water, with a stone or a pot beside it. */
        private Direction hollow(int x, int ground, int z, SplittableRandom random) {
            if (!room(x, ground, z, 1)) return null;
            if (!land.open(x, ground + 2, z)) return null;
            for (int dx = -SPLASH; dx <= SPLASH; dx++) {
                for (int dz = Math.abs(dx) - SPLASH; dz <= SPLASH - Math.abs(dx); dz++) {
                    for (int up = 1; up <= 3; up++) {
                        if (land.wet(x + dx, ground + up, z + dz) && land.solid(x + dx, ground + up - 1, z + dz)) return null;
                    }
                }
            }
            Direction front = front(x, ground, z, random);
            if (front == null) return null;
            holder(x, ground, z, front, 0.5, random);
            boolean pots = random.nextDouble() < climate.pots();
            int wanted = random.nextInt(3);
            int first = random.nextInt(8);
            for (int i = 0; i < 8 && wanted > 0; i++) {
                int[] off = AROUND[(first + 3 * i) % 8];
                if (off[0] * front.getStepX() + off[1] * front.getStepZ() > 0) continue;
                int g = ground(x + off[0], z + off[1]);
                if (g == TreasureLand.NONE || Math.abs(g - ground) > 1 || !room(x + off[0], g, z + off[1], 1)) continue;
                if (pots) {
                    parts.add(new Part(x + off[0], g, z + off[1], 1, pot(random), climate.pot(), false));
                    pots = false;
                } else {
                    BlockState stone = stone(x, z, random);
                    add(x + off[0], g, z + off[1], 1, random.nextBoolean() ? low(stone) : stone);
                }
                wanted--;
            }
            return front;
        }

        /** A barrel sunk into the ground up to its lid, and a small heap of stones beside it that marks the place. */
        private Direction cairn(int x, int ground, int z, SplittableRandom random) {
            if (land.away(x, z) < 2 || !room(x, ground, z, 0) || !land.open(x, ground + 2, z)) return null;
            for (Direction side : SIDES) if (!land.solid(x + side.getStepX(), ground, z + side.getStepZ())) return null;
            Direction front = front(x, ground, z, random);
            if (front == null) return null;
            hold(x, ground, z, 0, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP), table());
            BlockState stone = stone(x, z, random);
            // The heap stands on one side of the lid, highest right beside it.
            int middle = random.nextInt(8);
            int wanted = 3 + random.nextInt(3);
            int laid = 0;
            for (int i = 0; i < 8 && laid < wanted; i++) {
                int dx = AROUND[middle][0];
                int dz = AROUND[middle][1];
                if (i > 0) {
                    int[] off = AROUND[(middle + 3 * i) % 8];
                    dx += off[0];
                    dz += off[1];
                }
                if (dx == 0 && dz == 0 || dx == front.getStepX() && dz == front.getStepZ()) continue;
                int g = ground(x + dx, z + dz);
                boolean fits = g != TreasureLand.NONE && Math.abs(g - ground) <= 1 && room(x + dx, g, z + dz, 1);
                if (i == 0 && (!fits || !room(x + dx, g, z + dz, 2))) return null;
                if (!fits) continue;
                add(x + dx, g, z + dz, 1, i == 0 || random.nextInt(5) < 2 ? stone : low(stone));
                if (i == 0) add(x + dx, g, z + dz, 2, random.nextInt(3) > 0 ? low(stone) : stone);
                laid++;
            }
            return laid >= 3 ? front : null;
        }

        /** A barrel, a fire that went out long ago and a log to sit on, on a flat piece of the bank. */
        private Direction camp(int x, int ground, int z, SplittableRandom random) {
            if (land.away(x, z) < 1.5 || !room(x, ground, z, 1) || !land.open(x, ground + 2, z)) return null;
            Direction front = front(x, ground, z, random);
            if (front == null) return null;
            holder(x, ground, z, front, 0.15, random);
            // Only wood keeps here.
            if (parts.getFirst().state.is(Blocks.DECORATED_POT)) {
                parts.set(0, new Part(x, ground, z, 1, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, front), null, true));
            }
            parts.set(0, new Part(x, ground, z, 1, parts.getFirst().state, "chests/fall_camp", true));
            int[] fire = null;
            int start = random.nextInt(FIRES.length);
            int step = random.nextBoolean() ? 5 : 7;
            for (int i = 0; i < FIRES.length && fire == null; i++) {
                int[] at = FIRES[(start + step * i) % FIRES.length];
                if (ground(x + at[0], z + at[1]) == ground && room(x + at[0], ground, z + at[1], 1) && land.open(x + at[0], ground + 2, z + at[1])) fire = at;
            }
            if (fire == null) return null;
            parts.add(new Part(x + fire[0], ground, z + fire[1], 1, Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, false)
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, SIDES[random.nextInt(4)]), null, true));
            WoodKind wood = climate == Climate.DRY ? WoodKind.drift(random) : WoodKind.of(terrain.biome(x, ground + 1, z), random);
            int first = random.nextInt(4);
            for (int i = 0; i < 8; i++) {
                Direction side = SIDES[first + i & 3];
                Direction along = side.getClockWise();
                int lx = x + fire[0] + 2 * side.getStepX();
                int lz = z + fire[1] + 2 * side.getStepZ();
                int shift = random.nextInt(2);
                boolean fits = true;
                for (int k = 0; k < 2; k++) {
                    int px = lx + (k - shift) * along.getStepX();
                    int pz = lz + (k - shift) * along.getStepZ();
                    fits &= Math.abs(px - x) + Math.abs(pz - z) > 1 && ground(px, pz) == ground && room(px, ground, pz, 1);
                }
                if (!fits) continue;
                for (int k = 0; k < 2; k++) {
                    parts.add(new Part(lx + (k - shift) * along.getStepX(), ground, lz + (k - shift) * along.getStepZ(), 1, wood.along(along.getAxis()), null, true));
                }
                return front;
            }
            return null;
        }

        /** A patch of loose ground with something in it, and now and then a pot that still stands there. */
        private Direction dig(int x, int ground, int z, SplittableRandom random) {
            if (land.away(x, z) < 2 || !room(x, ground, z, 0)) return null;
            Direction front = front(x, ground, z, random);
            if (front == null) return null;
            boolean sand = climate == Climate.DRY && land.theme(x, z) != WatercourseTheme.SANDSTONE;
            BlockState loose = (sand ? Blocks.SAND : Blocks.GRAVEL).defaultBlockState();
            BlockState hiding = (sand ? Blocks.SUSPICIOUS_SAND : Blocks.SUSPICIOUS_GRAVEL).defaultBlockState();
            hold(x, ground, z, 0, hiding, "archaeology/fall_dig");
            long noise = random.nextLong();
            double wide = 1.2 + 0.8 * random.nextDouble();
            int more = random.nextInt(3);
            // Loose sand looks like any other, so a pot always marks it.
            boolean pot = random.nextDouble() < 0.45 || sand;
            int laid = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dz == 0 || Math.hypot(dx, dz) + 1.3 * WatercourseBanks.noise(noise, dx / 1.3, dz / 1.3) > wide) continue;
                    int g = ground(x + dx, z + dz);
                    if (g == TreasureLand.NONE || Math.abs(g - ground) > 1 || land.away(x + dx, z + dz) < 1.5 || !room(x + dx, g, z + dz, 0)) continue;
                    laid++;
                    boolean another = more > 0 && laid % 3 == 2;
                    if (another) more--;
                    parts.add(new Part(x + dx, g, z + dz, 0, another ? hiding : loose, another ? "archaeology/fall_dig" : null, false));
                    if (pot && !another && (sand || laid >= 3) && (dx != front.getStepX() || dz != front.getStepZ()) && room(x + dx, g, z + dz, 1)) {
                        parts.add(new Part(x + dx, g, z + dz, 1, pot(random), climate.pot(), sand));
                        pot = false;
                    }
                }
            }
            return laid >= 3 && laid <= 8 && !(sand && pot) ? front : null;
        }
    }

    // --- laying them ---

    /** Lays the finds of the courses in a chunk, once everything but the plants is there. */
    static void build(WorldGenLevel level, List<WatercourseShape> shapes, int x0, int z0) {
        var planner = WatercoursePlanner.of(level.getLevel());
        for (WatercourseShape shape : shapes) build(level, of(planner, shape), x0, z0);
    }

    static void build(WorldGenLevel level, Group group, int x0, int z0) {
        for (Treasure treasure : group.treasures) {
            if (treasure.x >> 4 != x0 >> 4 || treasure.z >> 4 != z0 >> 4) continue;
            String fault = lay(level, treasure);
            (fault == null ? BUILT : LEFT_OUT).add(0);
            if (fault != null && LOG_PLACEMENTS) LOGGER.info("Left out a find at {} {} {}, {}: {}", treasure.x, treasure.y, treasure.z, treasure.form, fault);
        }
    }

    /** Whether something lies in or right beside a column, which stays free of plants. */
    static boolean near(List<WatercourseShape> shapes, int x, int z) {
        for (WatercourseShape shape : shapes) {
            Group group = shape.treasures;
            if (group == null) continue;
            for (Treasure treasure : group.treasures) if (treasure.near(x, z)) return true;
        }
        return false;
    }

    /** Takes leaves off the finds in a complete chunk, as trees that grow later can bury them. */
    static void uncover(LevelChunk chunk, Group group) {
        if (group == null) return;
        ChunkPos at = chunk.getPos();
        for (Treasure treasure : group.treasures) {
            if (treasure.x >> 4 != at.x() || treasure.z >> 4 != at.z()) continue;
            for (Part part : treasure.parts) {
                if (part.loot == null) continue;
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(part.x, part.ground + part.up + OFF, part.z);
                while (pos.getY() >= part.ground + part.up - OFF && !chunk.getBlockState(pos).is(part.state.getBlock())) pos.move(Direction.DOWN);
                int y = pos.getY();
                if (y < part.ground + part.up - OFF) continue;
                bare(chunk, pos.set(part.x, y + 1, part.z));
                // The way to it is in the same chunk.
                if (part != treasure.parts.getFirst()) continue;
                for (int up = 0; up <= 2; up++) bare(chunk, pos.set(part.x + treasure.facing.getStepX(), y + up, part.z + treasure.facing.getStepZ()));
            }
        }
    }

    private static void bare(LevelChunk chunk, BlockPos pos) {
        if (chunk.getBlockState(pos).is(BlockTags.LEAVES)) chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_SKIP_ON_PLACE);
    }

    /** The ground of a column as it really is, near the height it was planned at, or {@link TreasureLand#NONE}. */
    private static int ground(WorldGenLevel level, Part part, int off, int reach) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(part.x, 0, part.z);
        for (int y = part.ground + off + reach; y >= part.ground + off - reach; y--) {
            if (!firm(level.getBlockState(pos.setY(y)))) continue;
            return firm(level.getBlockState(pos.setY(y + 1))) ? TreasureLand.NONE : y;
        }
        return TreasureLand.NONE;
    }

    private static boolean firm(BlockState state) {
        return WatercourseFeature.holds(state) && !WaterfallCanopy.foliage(state);
    }

    private static boolean gives(BlockState state) {
        return state.isAir() || state.canBeReplaced() && state.getFluidState().isEmpty();
    }

    /** Lays a find on the ground that is there, or nothing of it and tells why. */
    private static String lay(WorldGenLevel level, Treasure treasure) {
        List<Part> parts = treasure.parts;
        int[] grounds = new int[parts.size()];
        int off = 0;
        int fits = 0;
        for (int i = 0; i < grounds.length; i++) {
            Part part = parts.get(i);
            // Behind the water the roof is near, and the floor is as planned.
            int ground = ground(level, part, off, i == 0 ? treasure.form == Form.HOLLOW ? UNEVEN : OFF : treasure.form == Form.CAMP ? 0 : UNEVEN);
            String fault = ground == TreasureLand.NONE ? "no ground" : blocked(level, part, ground, treasure.form == Form.CAIRN && i == 0);
            // What carries another stone is already missing if that one is left out.
            if (fault == null && part.up > 1 && grounds[i - 1] == TreasureLand.NONE) fault = "nothing to lie on";
            if (fault != null && (part.needed || i == 0)) return fault + " at " + part.x + " " + part.ground + " " + part.z + " for " + part.state.getBlock();
            grounds[i] = fault == null ? ground : TreasureLand.NONE;
            if (i == 0) off = ground - part.ground;
            if (fault == null) fits++;
        }
        if (treasure.form == Form.HOLLOW && splashes(level, parts.getFirst(), grounds[0])) return "water lands on rock beside it";
        if (treasure.form != Form.HOLLOW && fits < MOST_OF_IT * grounds.length) return "too little of it fits";
        for (int i = 0; i < grounds.length; i++) {
            if (grounds[i] == TreasureLand.NONE) continue;
            Part part = parts.get(i);
            BlockPos at = new BlockPos(part.x, grounds[i] + part.up, part.z);
            BlockState above = level.getBlockState(at.above());
            if (above.getBlock() instanceof DoublePlantBlock || part.up == 0 && gives(above) && !above.isAir()) {
                level.setBlock(at.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            level.setBlock(at, part.state, Block.UPDATE_CLIENTS);
            if (part.loot != null) fill(level, at, part.loot);
        }
        return null;
    }

    /** Whether water lands on rock close by, as far as the chunk tells; the plan has looked at the rest. */
    private static boolean splashes(WorldGenLevel level, Part part, int ground) {
        for (int dx = -SPLASH; dx <= SPLASH; dx++) {
            for (int dz = Math.abs(dx) - SPLASH; dz <= SPLASH - Math.abs(dx); dz++) {
                if (part.x + dx >> 4 != part.x >> 4 || part.z + dz >> 4 != part.z >> 4) continue;
                for (int up = 1; up <= 3; up++) {
                    BlockPos at = new BlockPos(part.x + dx, ground + up, part.z + dz);
                    if (!level.getFluidState(at).isEmpty() && firm(level.getBlockState(at.below()))) return true;
                }
            }
        }
        return false;
    }

    /** What keeps a part from lying on a piece of ground, or null. */
    private static String blocked(WorldGenLevel level, Part part, int ground, boolean closed) {
        BlockPos at = new BlockPos(part.x, ground + part.up, part.z);
        if (part.up > 0 ? !gives(level.getBlockState(at)) : !firm(level.getBlockState(at.below()))) return "no room";
        if (!gives(level.getBlockState(at.above()))) return "no room above";
        if (!level.getFluidState(at.above()).isEmpty()) return "water above";
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos beside = at.relative(side);
            // What the chunks around hold is not finished yet; the plan has looked at that.
            if (beside.getX() >> 4 != at.getX() >> 4 || beside.getZ() >> 4 != at.getZ() >> 4) continue;
            if (!level.getFluidState(beside).isEmpty()) return "water beside";
            if (closed && !firm(level.getBlockState(beside))) return "open side";
        }
        return null;
    }

    private static ResourceKey<LootTable> table(String path) {
        return ResourceKey.create(Registries.LOOT_TABLE, Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, path));
    }

    /** What is in it follows from the place, so it is the same whichever chunk comes first. */
    private static void fill(WorldGenLevel level, BlockPos at, String loot) {
        long seed = WatercoursePlanner.mix(level.getSeed() ^ LOOT_SALT, at.getX(), at.getZ());
        if (level.getBlockEntity(at) instanceof BrushableBlockEntity hidden) hidden.setLootTable(table(loot), seed);
        else {
            RandomizableContainer.setBlockEntityLootTable(level, RandomSource.create(seed), at, table(loot));
            Riches.settle(level.getLevel(), level, at, table(loot), Setting.OPEN_TREASURE_RICH);
        }
    }
}
