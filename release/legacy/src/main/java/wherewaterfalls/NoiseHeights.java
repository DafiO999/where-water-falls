package wherewaterfalls;

import net.minecraft.core.QuartPos;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Reads single columns of the land, block for block as the game's own base column has them, in versions before 26.3.
 * There the game puts all its noises together anew for each column it is asked for, which takes far longer than asking them.
 * This puts them together once for each thread, asks only for the heights it needs, and keeps what columns beside each
 * other have in common.
 */
final class NoiseHeights {
    private final RandomState random;
    private final NoiseGeneratorSettings settings;
    private final Aquifer.FluidPicker fluids;
    private final ThreadLocal<Noise> noise = ThreadLocal.withInitial(Noise::new);

    NoiseHeights(NoiseBasedChunkGenerator generator, RandomState random) {
        this.random = random;
        settings = generator.generatorSettings().value();
        // As the generator has them.
        var lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        var sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        int deep = Math.min(-54, settings.seaLevel());
        fluids = (x, y, z) -> y < deep ? lava : sea;
    }

    /** Finds the heights of columns for one thread. */
    final class Reader {
        private final int low;
        private final int height;
        /** The top block of the last column that is not air, and its top solid block. */
        int surface;
        int floor;

        Reader(LevelHeightAccessor heights) {
            var whole = settings.noiseSettings().clampToHeightAccessor(heights);
            low = whole.minY();
            height = whole.height();
        }

        /** Finds the heights of a column. False where it holds nothing solid. */
        boolean read(int x, int z) {
            Noise asked = noise.get();
            boolean open = true;
            for (int y = low + height - 1; y >= low; y--) {
                BlockState state = asked.block(x, y, z);
                if (open && Heightmap.Types.WORLD_SURFACE_WG.isOpaque().test(state)) {
                    surface = y;
                    open = false;
                }
                if (!open && Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(state)) {
                    floor = y;
                    return true;
                }
            }
            return false;
        }
    }

    /** A column of the land, of which each block is worked out when it is asked for. */
    static final class Column {
        private final IntFunction<BlockState> blocks;

        private Column(IntFunction<BlockState> blocks) {
            this.blocks = blocks;
        }

        BlockState getBlock(int y) {
            return blocks.apply(y);
        }
    }

    /** The column of any generator, by this if there is one for it. */
    static Column column(NoiseHeights known, net.minecraft.world.level.chunk.ChunkGenerator generator, int x, int z,
                         LevelHeightAccessor heights, RandomState random) {
        if (known == null) return new Column(generator.getBaseColumn(x, z, heights, random)::getBlock);
        var whole = known.settings.noiseSettings().clampToHeightAccessor(heights);
        int low = whole.minY();
        BlockState[] blocks = new BlockState[Math.max(0, whole.height())];
        return new Column(y -> {
            int i = y - low;
            if (i < 0 || i >= blocks.length) return Blocks.AIR.defaultBlockState();
            if (blocks[i] == null) blocks[i] = known.noise.get().block(x, y, z);
            return blocks[i];
        });
    }

    /** All the noises of the land, put together for one thread. */
    private final class Noise {
        /** Chunks whose waters are asked for before the chunk they ask about the land is made anew, as it keeps all it learns. */
        private static final int CHUNKS = 4096;

        private final DensityFunction density = new Assembly(settings.noiseSettings().getCellWidth(), settings.noiseSettings().getCellHeight(),
                settings.noiseSettings().minY(), settings.noiseSettings().height()).of(random.router().finalDensity());
        private final Point point = new Point();
        private NoiseChunk around;
        private int used;
        private Aquifer aquifer;
        private int aquiferX;
        private int aquiferZ;

        BlockState block(int x, int y, int z) {
            point.x = x;
            point.y = y;
            point.z = z;
            double solid = density.compute(point);
            if (solid > 0) return settings.defaultBlock();
            BlockState state = waters(x >> 4, z >> 4).computeSubstance(point, solid);
            return state == null ? settings.defaultBlock() : state;
        }

        private Aquifer waters(int chunkX, int chunkZ) {
            if (aquifer != null && aquiferX == chunkX && aquiferZ == chunkZ) return aquifer;
            aquiferX = chunkX;
            aquiferZ = chunkZ;
            if (!settings.isAquifersEnabled()) return aquifer = Aquifer.createDisabled(fluids);
            var whole = settings.noiseSettings();
            if (around == null || ++used > CHUNKS) {
                around = new NoiseChunk(1, random, 0, 0, whole, Nothing.INSTANCE, settings, fluids, Blender.empty());
                used = 0;
            }
            return aquifer = Aquifer.create(around, new ChunkPos(chunkX, chunkZ), random.router(), random.aquiferRandom(), whole.minY(),
                    whole.height(), fluids);
        }
    }

    private static final class Point implements DensityFunction.FunctionContext {
        private int x;
        private int y;
        private int z;

        @Override
        public int blockX() {
            return x;
        }

        @Override
        public int blockY() {
            return y;
        }

        @Override
        public int blockZ() {
            return z;
        }
    }

    /** No structure shapes the land that is planned with. */
    private enum Nothing implements DensityFunctions.BeardifierOrMarker {
        INSTANCE;

        @Override
        public double compute(DensityFunction.FunctionContext at) {
            return 0;
        }

        @Override
        public double minValue() {
            return 0;
        }

        @Override
        public double maxValue() {
            return 0;
        }
    }

    /** Puts what the game marks to be kept or drawn between points into parts of ours that do so for any place. */
    private static final class Assembly implements DensityFunction.Visitor {
        private static final DensityFunction ANY = DensityFunctions.zero();
        private static final Class<?> MARKED = DensityFunctions.interpolated(ANY).getClass();
        private static final Field KIND = field(true);
        private static final Field INPUT = field(false);
        private static final Object BETWEEN = get(KIND, DensityFunctions.interpolated(ANY));
        private static final Object FLAT = get(KIND, DensityFunctions.flatCache(ANY));
        private static final Object COLUMN = get(KIND, DensityFunctions.cache2d(ANY));
        private static final Object ONCE = get(KIND, DensityFunctions.cacheOnce(ANY));

        private final Map<DensityFunction, DensityFunction> made = new HashMap<>();
        private final int width;
        private final int high;
        private final int low;
        private final int cells;

        Assembly(int width, int high, int low, int height) {
            this.width = width;
            this.high = high;
            this.low = Math.floorDiv(low, high);
            cells = Math.floorDiv(height, high) + 1;
        }

        DensityFunction of(DensityFunction whole) {
            return whole.mapAll(this);
        }

        @Override
        public DensityFunction apply(DensityFunction function) {
            if (function.getClass() != MARKED) return function;
            return made.computeIfAbsent(function, marked -> {
                Object kind = get(KIND, marked);
                DensityFunction input = (DensityFunction) get(INPUT, marked);
                if (kind == BETWEEN) return new Between(input, width, high, low, cells);
                if (kind == FLAT) return new Flat(input);
                if (kind == COLUMN || kind == ONCE) return new Once(input, kind == ONCE);
                return input;
            });
        }

        /** The names of these are not the same in all versions, but there is one of each sort. */
        private static Field field(boolean kind) {
            for (Field field : MARKED.getDeclaredFields()) {
                if (kind ? field.getType().isEnum() : field.getType() == DensityFunction.class) {
                    field.setAccessible(true);
                    return field;
                }
            }
            throw new IllegalStateException("The game's noises are not what they were");
        }

        private static Object get(Field field, DensityFunction marked) {
            try {
                return field.get(marked);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** A noise that keeps something of what it was asked. Not one of the game's, so it can't be written to a file. */
    private abstract static class Kept implements DensityFunction.SimpleFunction {
        final DensityFunction input;

        Kept(DensityFunction input) {
            this.input = input;
        }

        @Override
        public double minValue() {
            return input.minValue();
        }

        @Override
        public double maxValue() {
            return input.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException();
        }
    }

    /** Keeps the last answer, for a point or for a column. */
    private static final class Once extends Kept {
        private final boolean point;
        private boolean any;
        private int x;
        private int y;
        private int z;
        private double last;

        Once(DensityFunction input, boolean point) {
            super(input);
            this.point = point;
        }

        @Override
        public double compute(DensityFunction.FunctionContext at) {
            if (any && x == at.blockX() && z == at.blockZ() && (!point || y == at.blockY())) return last;
            double found = input.compute(at);
            x = at.blockX();
            y = at.blockY();
            z = at.blockZ();
            any = true;
            return last = found;
        }
    }

    /** A noise without heights, asked for every fourth block. */
    private static final class Flat extends Kept {
        private static final int SLOTS = 1024;

        private final long[] places = new long[SLOTS];
        private final double[] known = new double[SLOTS];
        private final Point point = new Point();

        Flat(DensityFunction input) {
            super(input);
            Arrays.fill(places, Long.MIN_VALUE);
        }

        @Override
        public double compute(DensityFunction.FunctionContext at) {
            int quartX = QuartPos.fromBlock(at.blockX());
            int quartZ = QuartPos.fromBlock(at.blockZ());
            long place = WatercourseTerrain.key(quartX, quartZ);
            int slot = (quartX & 31) << 5 | quartZ & 31;
            if (places[slot] == place) return known[slot];
            point.x = QuartPos.toBlock(quartX);
            point.z = QuartPos.toBlock(quartZ);
            double found = input.compute(point);
            places[slot] = place;
            return known[slot] = found;
        }
    }

    /** A noise that is asked at the corners of cells only and drawn evenly between them, in the order the game does it. */
    private static final class Between extends Kept {
        private static final int SLOTS = 64;

        private final int width;
        private final int high;
        private final int low;
        private final long[] places = new long[SLOTS];
        /** The answers up each line of corners, not a number where it wasn't asked yet. */
        private final double[][] known;
        private final Point point = new Point();

        Between(DensityFunction input, int width, int high, int low, int cells) {
            super(input);
            this.width = width;
            this.high = high;
            this.low = low;
            known = new double[SLOTS][cells];
            Arrays.fill(places, Long.MIN_VALUE);
        }

        @Override
        public double compute(DensityFunction.FunctionContext at) {
            int x = Math.floorDiv(at.blockX(), width);
            int y = Math.floorDiv(at.blockY(), high);
            int z = Math.floorDiv(at.blockZ(), width);
            double up = Math.floorMod(at.blockY(), high) / (double) high;
            double right = Math.floorMod(at.blockX(), width) / (double) width;
            double on = Math.floorMod(at.blockZ(), width) / (double) width;
            double here = side(x, y, z, up, right);
            return on == 0 ? here : here + on * (side(x, y, z + 1, up, right) - here);
        }

        private double side(int x, int y, int z, double up, double right) {
            double here = edge(x, y, z, up);
            return right == 0 ? here : here + right * (edge(x + 1, y, z, up) - here);
        }

        private double edge(int x, int y, int z, double up) {
            double here = corner(x, y, z);
            return up == 0 ? here : here + up * (corner(x, y + 1, z) - here);
        }

        private double corner(int x, int y, int z) {
            long place = WatercourseTerrain.key(x, z);
            int slot = (x & 7) << 3 | z & 7;
            double[] line = known[slot];
            if (places[slot] != place) {
                places[slot] = place;
                Arrays.fill(line, Double.NaN);
            }
            int i = y - low;
            boolean kept = i >= 0 && i < line.length;
            if (kept && !Double.isNaN(line[i])) return line[i];
            point.x = x * width;
            point.y = y * high;
            point.z = z * width;
            double found = input.compute(point);
            if (kept) line[i] = found;
            return found;
        }
    }
}
