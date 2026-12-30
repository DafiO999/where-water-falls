package wherewaterfalls;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Interval;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.GradientFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.SimpleDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BlendDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.CacheFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.InterpolatedFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.IntervalSelectFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.LerpFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.RangeChoiceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SplineFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Finds the top of the land of single columns, block for block where the game's own base column has it but several times
 * cheaper. The game works out all the noise of a column, caves in the open sky included, and the land around it anew
 * for each one. This asks two cheaper noises first, which never lie below the real one: where they leave a block empty,
 * it is empty. And it keeps what it learns of the land around a column for the columns beside it.
 */
final class NoiseHeights {
    /** Heights the parts of a column that are worked out at once start at a multiple of, so they hold whole cells. */
    private static final int PIECE = 16;
    /** Blocks of a column worked out at once with each density. Most of the work is the same for one block or many. */
    private static final int[] PIECES = {Integer.MAX_VALUE, 6 * PIECE, PIECE};
    /** More than rounding can put between two noises that should be the same. */
    private static final float ROUNDING = 1.0E-3F;
    /** The terrain noise of the game adds up octaves of together one, each of which stays within two. */
    private static final float TERRAIN_NOISE = 2;

    private final RandomState random;
    private final NoiseGeneratorSettings settings;
    private final Aquifer.FluidPicker fluids;
    /** The density of the land, from noises that are cheap and never below it to the density itself. */
    private final DensitySampler[] densities;
    private final Around around = new Around();
    /** Whether the rough height of the land is one for the whole column, as in the game, and can be shared. */
    private final boolean shares;

    NoiseHeights(NoiseBasedChunkGenerator generator, RandomState random) {
        this.random = random;
        settings = generator.generatorSettings().value();
        DensityFunction density = settings.noiseRouter().finalDensity();
        densities = new DensitySampler[]{random.getSampler(new Bound(true, false).rewrite(density)),
                random.getSampler(new Bound(true, true).rewrite(density)), random.getSampler(sparing(density))};
        shares = settings.aquifers().map(config -> (config.surfaceLevel().domainAxes() & DensityFunction.AXIS_Y) == 0)
                .orElse(false);
        // As the generator has them.
        var lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        var sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        int deep = Math.min(-54, settings.seaLevel());
        fluids = (x, y, z) -> y < deep ? lava : sea;
    }

    /** Reads columns for one thread. */
    final class Reader {
        private final SamplerContext context = SamplerContext.builder().useBufferArena(new DensityBufferPool(0))
                .enableCaches().build();
        private final DensitySamplerSet samplers = random.samplersWithContext(context);
        private final int low;
        private final int height;
        /** What is known of each density in the column being read, and from which height up. */
        private final float[][] known;
        private final int[] from = new int[densities.length];
        private Aquifer aquifer;
        private int aquiferX;
        private int aquiferZ;
        /** The top block of the last column that is not air, and its top solid block. */
        int surface;
        int floor;

        Reader(LevelHeightAccessor heights) {
            var whole = settings.noiseSettings().clampToHeightAccessor(heights);
            low = whole.minY();
            height = whole.height();
            known = new float[densities.length][Math.max(0, height)];
        }

        /** Finds the heights of a column. False where it holds nothing solid. */
        boolean read(int x, int z) {
            if (height <= 0) return false;
            water(x, z);
            Arrays.fill(from, Integer.MAX_VALUE);
            boolean open = true;
            for (int y = low + height - 1; y >= low; y--) {
                // More density can only make a block solid, never turn air to water.
                BlockState state = aquifer.computeSubstance(x, y, z, density(0, x, y, z) + ROUNDING);
                if (state == null) state = aquifer.computeSubstance(x, y, z, density(1, x, y, z) + ROUNDING);
                if (state == null) state = aquifer.computeSubstance(x, y, z, density(2, x, y, z));
                if (state == null) state = Blocks.STONE.defaultBlockState();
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

        /** One of the densities at a block of the column, which is read from the top down. */
        private float density(int which, int x, int y, int z) {
            if (y < from[which]) {
                int top = Math.floorDiv(y, PIECE) * PIECE + PIECE;
                from[which] = PIECES[which] >= top - low ? low : top - PIECES[which];
                var volume = new DensityVolume(1, top - from[which], 1, x, from[which], z);
                try (ScopedDensityBuffer sampled = densities[which].bind(context).sampleVolume(volume)) {
                    for (int i = 0; i < volume.sizeY(); i++) known[which][from[which] - low + i] = sampled.get(i);
                }
            }
            return known[which][y - low];
        }

        /** The waters over and in the land. All columns of a cell of them see the same ones. */
        private void water(int x, int z) {
            int cellX = x - 5 >> 4;
            int cellZ = z - 5 >> 4;
            if (aquifer != null && aquiferX == cellX && aquiferZ == cellZ) return;
            aquiferX = cellX;
            aquiferZ = cellZ;
            if (settings.aquifers().isEmpty()) {
                aquifer = Aquifer.createDisabled(fluids);
                return;
            }
            Aquifer.Config config = settings.aquifers().get();
            DensityFunction level = config.surfaceLevel();
            aquifer = config.create(function -> shares && function == level
                            ? around.over(samplers.get(level).sampler()).bind(context) : samplers.get(function),
                    random.getOrCreateRandomFactory(Identifier.withDefaultNamespace("aquifer")),
                    new DensityVolume(16, height, 16, (cellX << 4) + 5, low, (cellZ << 4) + 5), fluids);
        }
    }

    /** The rough height of the land every fourth block, which waters ask for in wide squares around them. */
    private static final class Around {
        private static final int SIDE = 64;
        private static final int TILES = 1024;

        private final LinkedHashMap<Long, float[]> tiles = new LinkedHashMap<>(256, 0.75F, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, float[]> eldest) {
                return size() > TILES;
            }
        };

        private synchronized float[] tile(long key) {
            return tiles.computeIfAbsent(key, ignored -> {
                float[] tile = new float[SIDE * SIDE];
                Arrays.fill(tile, Float.NaN);
                return tile;
            });
        }

        /** The same heights as the game's sampler, kept for all who ask again. */
        DensitySampler over(DensitySampler game) {
            return new DensitySampler() {
                private long last;
                private float[] tile;

                @Override
                public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
                    DensitySampler.sampleVolumeNaive(context, output, volume, this);
                }

                @Override
                public float sampleValue(SamplerContext context, int x, int y, int z) {
                    if (((x | z) & 3) != 0) return game.sampleValue(context, x, y, z);
                    int quartX = QuartPos.fromBlock(x);
                    int quartZ = QuartPos.fromBlock(z);
                    long key = WatercourseTerrain.key(Math.floorDiv(quartX, SIDE), Math.floorDiv(quartZ, SIDE));
                    if (tile == null || last != key) {
                        tile = tile(key);
                        last = key;
                    }
                    int index = Math.floorMod(quartX, SIDE) * SIDE + Math.floorMod(quartZ, SIDE);
                    float known = tile[index];
                    if (Float.isNaN(known)) tile[index] = known = game.sampleValue(context, x, y, z);
                    return known;
                }
            };
        }
    }

    /** A function that is asked about each point alone, so that it can leave out what does not matter there. */
    private record Pointwise(DensityFunction input) implements DensityFunction {
        @Override
        public DensitySampler compileSampler(CompileContext context) {
            DensitySampler sampler = input.compileSampler(context);
            return new DensitySampler() {
                @Override
                public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
                    DensitySampler.sampleVolumeNaive(context, output, volume, sampler);
                }

                @Override
                public float sampleValue(SamplerContext context, int x, int y, int z) {
                    return sampler.sampleValue(context, x, y, z);
                }
            };
        }

        @Override
        public DensityFunction rewriteChildren(DfRewriteRule rule) {
            return new Pointwise(rule.rewrite(input));
        }

        @Override
        public Interval range() {
            return input.range();
        }

        @Override
        public int domainAxes() {
            return input.domainAxes();
        }

        @Override
        public MapCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException();
        }
    }

    /** A choice between two functions that leaves out the one no point of what is asked for takes. */
    private record Pick(RangeChoiceFunction choice) implements DensityFunction {
        @Override
        public DensitySampler compileSampler(CompileContext context) {
            DensitySampler input = choice.input().compileSampler(context);
            DensitySampler within = choice.whenInRange().compileSampler(context);
            DensitySampler beyond = choice.whenOutOfRange().compileSampler(context);
            return new DensitySampler() {
                private boolean picks(float value) {
                    return value >= choice.minInclusive() && value < choice.maxExclusive();
                }

                @Override
                public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
                    try (ScopedDensityBuffer asked = context.acquireBuffer(volume)) {
                        input.sampleVolume(context, asked, volume);
                        int count = 0;
                        for (int i = 0; i < asked.size(); i++) if (picks(asked.get(i))) count++;
                        if (count > 0) within.sampleVolume(context, output, volume);
                        if (count == asked.size()) return;
                        try (ScopedDensityBuffer other = context.acquireBuffer(volume)) {
                            beyond.sampleVolume(context, other, volume);
                            for (int i = 0; i < asked.size(); i++) if (!picks(asked.get(i))) output.set(i, other.get(i));
                        }
                    }
                }

                @Override
                public float sampleValue(SamplerContext context, int x, int y, int z) {
                    return (picks(input.sampleValue(context, x, y, z)) ? within : beyond).sampleValue(context, x, y, z);
                }
            };
        }

        @Override
        public DensityFunction rewriteChildren(DfRewriteRule rule) {
            return new Pick((RangeChoiceFunction) choice.rewriteChildren(rule));
        }

        @Override
        public Interval range() {
            return choice.range();
        }

        @Override
        public int domainAxes() {
            return choice.domainAxes();
        }

        @Override
        public MapCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException();
        }
    }

    /** The same density, worked out without the parts of it that its other parts leave unused. */
    private static DensityFunction sparing(DensityFunction density) {
        return new DfRewriteRule() {
            @Override
            public DensityFunction rewrite(DensityFunction asked) {
                DensityFunction function = INLINE_REFERENCE.rewrite(asked);
                return switch (function) {
                    // Columns beside each other lie between the same points.
                    case InterpolatedFunction ignored -> function.rewriteChildren(
                            input -> new CacheFunction(new Pointwise(input)));
                    case RangeChoiceFunction choice -> new Pick((RangeChoiceFunction) choice.rewriteChildren(this));
                    default -> function.rewriteChildren(this);
                };
            }
        }.rewrite(density);
    }

    /**
     * Turns a density into one that is never below it, or never above it, by putting the most or the least a noise can be
     * in its place. The flat noises stay, and the noise of the terrain itself where asked for.
     */
    private record Bound(boolean above, boolean terrain) implements DfRewriteRule {
        @Override
        public DensityFunction rewrite(DensityFunction asked) {
            // Kept as it is, so the game knows it for the same in all densities and works it out once.
            if (same(asked)) return asked;
            DensityFunction function = INLINE_REFERENCE.rewrite(asked);
            return switch (function) {
                case BlendedNoise ignored -> DensityFunctions.constant(above ? TERRAIN_NOISE : -TERRAIN_NOISE);
                case CacheFunction ignored -> function.rewriteChildren(this);
                case ClampFunction ignored -> function.rewriteChildren(this);
                // Only near land of older versions, which planning never looks at.
                case BlendDensityFunction ignored -> function.rewriteChildren(this);
                case InterpolatedFunction ignored -> function.rewriteChildren(this);
                case UnaryFunction unary -> of(unary);
                case BinaryFunction binary -> of(binary);
                case LerpFunction lerp when same(lerp.alpha()) && lerp.alpha().range().min() >= 0
                        && lerp.alpha().range().max() <= 1 -> function.rewriteChildren(this);
                case RangeChoiceFunction choice -> of(choice);
                case IntervalSelectFunction select -> of(select);
                default -> end(function);
            };
        }

        private Bound other() {
            return new Bound(!above, terrain);
        }

        /** The most or the least a function can be anywhere. */
        private DensityFunction end(DensityFunction function) {
            return DensityFunctions.constant(above ? function.range().max() : function.range().min());
        }

        /** Whether a function keeps all of its noises. */
        private boolean same(DensityFunction function) {
            return switch (DfRewriteRule.INLINE_REFERENCE.rewrite(function)) {
                case ConstantFunction ignored -> true;
                case GradientFunction ignored -> true;
                case SimpleDensityFunction ignored -> true;
                case BlendedNoise ignored -> terrain;
                case CacheFunction cache -> same(cache.input());
                case BinaryFunction binary -> same(binary.left()) && same(binary.right());
                case UnaryFunction unary -> same(unary.input());
                case ClampFunction clamp -> same(clamp.input());
                case LerpFunction lerp -> same(lerp.alpha()) && same(lerp.first()) && same(lerp.second());
                case SplineFunction spline -> sameChildren(spline);
                case DensityFunction other -> (other.domainAxes() & DensityFunction.AXIS_Y) == 0;
            };
        }

        private boolean sameChildren(DensityFunction function) {
            boolean[] same = {true};
            function.rewriteChildren(child -> {
                same[0] &= same(child);
                return child;
            });
            return same[0];
        }

        private DensityFunction of(UnaryFunction function) {
            DensityFunction input = function.input();
            return switch (function.type()) {
                case CUBE, HALF_NEGATIVE, QUARTER_NEGATIVE, SQUEEZE -> function.rewriteChildren(this);
                case NEGATE -> other().rewrite(input).negate();
                case ABS -> outer(BinaryFunction.Type.MAX, rewrite(input), other().rewrite(input).negate());
                case SQUARE -> above ? outer(BinaryFunction.Type.MAX, rewrite(input).square(), other().rewrite(input).square())
                        : end(function);
                default -> end(function);
            };
        }

        private DensityFunction of(BinaryFunction function) {
            DensityFunction left = function.left();
            DensityFunction right = function.right();
            return switch (function.type()) {
                case ADD, MIN, MAX -> outer(function.type(), rewrite(left), rewrite(right));
                case SUB -> new BinaryFunction(BinaryFunction.Type.SUB, rewrite(left), other().rewrite(right));
                case MUL -> {
                    if (signed(right)) yield product(function, left, right);
                    if (signed(left)) yield product(function, right, left);
                    if (same(right)) yield products(rewrite(left), other().rewrite(left), right);
                    if (same(left)) yield products(rewrite(right), other().rewrite(right), left);
                    yield end(function);
                }
                default -> end(function);
            };
        }

        private static boolean signed(DensityFunction function) {
            return function.range().min() >= 0 || function.range().max() <= 0;
        }

        /** The outermost product of a function with one that never changes its sign. */
        private DensityFunction product(DensityFunction whole, DensityFunction left, DensityFunction right) {
            DensityFunction far = right.range().min() >= 0 ? rewrite(left) : other().rewrite(left);
            DensityFunction most = rewrite(right);
            DensityFunction least = other().rewrite(right);
            // Nothing times without end is nothing one could go by.
            if (endless(far) && nothing(right) || (endless(most) || endless(least)) && nothing(far)) return end(whole);
            if (far.range().min() >= 0) return times(far, most);
            if (far.range().max() <= 0) return times(far, least);
            return most == least ? times(far, most) : products(most, least, far);
        }

        private DensityFunction products(DensityFunction one, DensityFunction two, DensityFunction by) {
            return outer(above ? BinaryFunction.Type.MAX : BinaryFunction.Type.MIN, times(one, by), times(two, by));
        }

        private static DensityFunction times(DensityFunction left, DensityFunction right) {
            return new BinaryFunction(BinaryFunction.Type.MUL, left, right);
        }

        private static boolean nothing(DensityFunction function) {
            return function.range().min() <= 0 && function.range().max() >= 0;
        }

        private static boolean endless(DensityFunction function) {
            return !Float.isFinite(function.range().min()) || !Float.isFinite(function.range().max());
        }

        /** Two functions as one, or only the one that matters where the other is always beyond it. */
        private static DensityFunction outer(BinaryFunction.Type type, DensityFunction left, DensityFunction right) {
            if (type == BinaryFunction.Type.MIN || type == BinaryFunction.Type.MAX) {
                boolean least = type == BinaryFunction.Type.MIN;
                if (left.range().max() <= right.range().min()) return least ? left : right;
                if (right.range().max() <= left.range().min()) return least ? right : left;
            }
            return new BinaryFunction(type, left, right);
        }

        private DensityFunction of(RangeChoiceFunction choice) {
            DensityFunction within = rewrite(choice.whenInRange());
            DensityFunction beyond = rewrite(choice.whenOutOfRange());
            if (same(choice.input())) {
                return new RangeChoiceFunction(choice.input(), choice.minInclusive(), choice.maxExclusive(), within, beyond);
            }
            DensityFunction either = outer(above ? BinaryFunction.Type.MAX : BinaryFunction.Type.MIN, within, beyond);
            // Never below the range, so where even more than the input is within it, the input is too.
            if (choice.input().range().min() < choice.minInclusive()) return either;
            return new RangeChoiceFunction(new Bound(true, terrain).rewrite(choice.input()), choice.minInclusive(),
                    choice.maxExclusive(), within, either);
        }

        private DensityFunction of(IntervalSelectFunction select) {
            if (same(select.input())) return select.rewriteChildren(child -> child == select.input() ? child : rewrite(child));
            DensityFunction either = null;
            for (DensityFunction one : select.functions()) {
                either = either == null ? rewrite(one)
                        : outer(above ? BinaryFunction.Type.MAX : BinaryFunction.Type.MIN, either, rewrite(one));
            }
            return either == null ? end(select) : either;
        }
    }
}
