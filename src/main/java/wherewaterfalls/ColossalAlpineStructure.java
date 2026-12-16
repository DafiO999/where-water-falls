package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static wherewaterfalls.ColossalAlpineDesign.FOOT;
import static wherewaterfalls.ColossalAlpineDesign.FRONT;
import static wherewaterfalls.ColossalAlpineDesign.MAX_SIDE;
import static wherewaterfalls.ColossalAlpineDesign.MIN_SIDE;
import static wherewaterfalls.ColossalAlpineDesign.REAR;
import static wherewaterfalls.ColossalAlpineDesign.SUMMIT;

final class ColossalAlpineStructure extends Structure {
    static final MapCodec<ColossalAlpineStructure> CODEC = simpleCodec(ColossalAlpineStructure::new);
    static final StructureType<ColossalAlpineStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final int MIN_RISE = 70;
    private static final int MAX_RISE = 86;

    ColossalAlpineStructure(StructureSettings settings) {
        super(settings);
    }

    @Override
    public StructureType<?> type() {
        return TYPE;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        ChunkPos chunk = context.chunkPos();
        long seed = context.random().nextLong();
        int rotation = context.random().nextInt(4);
        var heights = new Long2IntOpenHashMap();
        for (int ring = 0; ring <= 2; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    int x = chunk.getMiddleBlockX() + 16 * dx;
                    int z = chunk.getMiddleBlockZ() + 16 * dz;
                    for (int turn = 0; turn < 4; turn++) {
                        Direction down = Direction.from2DDataValue(rotation + turn);
                        var probe = new ColossalAlpineDesign(seed, x, z, down, (seed & 1) != 0, 0, 0);
                        var design = fit(context, heights, probe);
                        if (design == null) continue;
                        BlockPos head = design.at(-7, -62, design.rise());
                        var stub = new GenerationStub(head, builder -> builder.addPiece(new Piece(design)));
                        if (!context.isValidBiome(stub) || !SiteProbe.grounded(context, head)) continue;
                        if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                            LogUtils.getLogger().info("Planned colossal alpine cascade at {}, {}, {} facing {} (mirrored {}, drop {}, design seed {})",
                                    x, design.pool(), z, down, design.mirror(), design.rise(), seed);
                        }
                        return Optional.of(stub);
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static ColossalAlpineDesign fit(GenerationContext context, Long2IntOpenHashMap heights, ColossalAlpineDesign probe) {
        int foot = floor(context, heights, probe, 0, 55);
        int head = floor(context, heights, probe, -7, -62);
        int middle = floor(context, heights, probe, 0, -5);
        if (foot < context.chunkGenerator().getSeaLevel() + 4 || head - foot < 48 || head - foot > 108
                || middle - foot < 15 || middle - foot > 74) return null;

        int[] basin = {
                foot, floor(context, heights, probe, -35, 52), floor(context, heights, probe, 35, 52),
                floor(context, heights, probe, 0, 37), floor(context, heights, probe, 0, 71)
        };
        Arrays.sort(basin);
        int pool = basin[2] + 1;
        int rise = Math.clamp(head - pool, MIN_RISE, MAX_RISE);
        if (basin[0] < pool - 22 || basin[4] > pool + 28
                || pool + FOOT < context.heightAccessor().getMinY()
                || pool + SUMMIT > context.heightAccessor().getMaxY()) return null;
        if (Math.abs(middle - pool - Math.round(rise * 0.55f)) > 26) return null;
        for (int side : new int[]{-29, 14}) {
            int shoulder = floor(context, heights, probe, side, -59) - pool - rise;
            if (shoulder < -36 || shoulder > 36) return null;
        }
        // The rear toe has little room for a talus slope. A lake here needs a real saddle behind it.
        if (floor(context, heights, probe, -9, -85) < pool + rise - 30) return null;
        for (int side : new int[]{-33, 15}) {
            if (floor(context, heights, probe, side, -79) < pool + rise - 40) return null;
        }

        return new ColossalAlpineDesign(probe.seed(), probe.x(), probe.z(), probe.down(), probe.mirror(), pool, rise);
    }

    private static int floor(GenerationContext context, Long2IntOpenHashMap heights, ColossalAlpineDesign design,
                             int side, int row) {
        BlockPos pos = design.at(side, row, 0);
        return heights.computeIfAbsent(ChunkPos.pack(pos.getX(), pos.getZ()), key ->
                context.chunkGenerator().getBaseHeight(pos.getX(), pos.getZ(), Heightmap.Types.OCEAN_FLOOR_WG,
                        context.heightAccessor(), context.randomState()) - 1);
    }

    static final class Piece extends StructurePiece {
        private final ColossalAlpineDesign design;

        Piece(ColossalAlpineDesign design) {
            super(PIECE, 0, BoundingBox.fromCorners(design.at(MIN_SIDE, REAR, FOOT), design.at(MAX_SIDE, FRONT, SUMMIT)));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalAlpineDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getBooleanOr("mirror", false),
                    tag.getIntOr("pool", 80), tag.getIntOr("rise", MIN_RISE));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("seed", design.seed());
            tag.putInt("x", design.x());
            tag.putInt("z", design.z());
            tag.putInt("dir", design.down().get2DDataValue());
            tag.putBoolean("mirror", design.mirror());
            tag.putInt("pool", design.pool());
            tag.putInt("rise", design.rise());
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunk, BlockPos pivot) {
            int minX = Math.max(chunkBox.minX(), boundingBox.minX());
            int maxX = Math.min(chunkBox.maxX(), boundingBox.maxX());
            int minZ = Math.max(chunkBox.minZ(), boundingBox.minZ());
            int maxZ = Math.min(chunkBox.maxZ(), boundingBox.maxZ());
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            List<Tree> trees = new ArrayList<>();
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    var column = new Column(level, design, x, z, canopy);
                    int turf = column.build(impacts);
                    if (turf != Integer.MIN_VALUE && x >= minX + 3 && x <= maxX - 3 && z >= minZ + 3 && z <= maxZ - 3) {
                        column.offerTree(turf, trees);
                    }
                }
            }
            for (Tree tree : trees) tree.place(level, chunkBox, boundingBox);
            var access = level.getChunk(chunk.x(), chunk.z());
            WaterfallEffects.addImpacts(access, impacts);
            WaterfallEffects.addFootprint(access, boundingBox);
            canopy.commit(level, access);
        }
    }

    private static final class Column {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState RUN = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        private static final BlockState WET_ROCK = Blocks.ANDESITE_SLAB.defaultBlockState()
                .setValue(BlockStateProperties.WATERLOGGED, true);

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalAlpineDesign design;
        private final int x;
        private final int z;
        private final int side;
        private final int row;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalAlpineDesign design, int x, int z, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.design = design;
            this.x = x;
            this.z = z;
            side = design.across(x, z);
            row = design.along(x, z);
        }

        int build(List<WaterfallEffects.Impact> impacts) {
            var water = design.water(side, row);
            double blend = design.blend(side, row);
            int nearby = Integer.MIN_VALUE;
            boolean bank = false;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                var neighbor = design.water(side + direction.getStepX(), row + direction.getStepZ());
                if (neighbor == null) {
                    bank = true;
                } else {
                    nearby = Math.max(nearby, neighbor.top());
                }
            }
            if (water == null && blend == 0 && nearby == Integer.MIN_VALUE) return Integer.MIN_VALUE;
            int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1 - design.pool();
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 - design.pool();
            if (water != null) {
                buildWater(water, Math.max(water.top(), nearby), bank, ground, surface, impacts);
                return Integer.MIN_VALUE;
            }
            return buildLand(blend, nearby, ground, surface);
        }

        private int buildLand(double blend, int nearby, int ground, int surface) {
            int shaped = design.rockSurface(side, row);
            int cap = design.bankHeight(side, row, ground, shaped, blend);
            if (nearby != Integer.MIN_VALUE) {
                int bankHeight = nearby + 6 + design.boulder(side, row);
                cap = Math.clamp(cap, nearby + 1, bankHeight);
            }
            if (cap < FOOT + 4 || cap > SUMMIT - 2 || surface >= SUMMIT
                    || (cap == ground && nearby == Integer.MIN_VALUE)) return Integer.MIN_VALUE;

            double rocky = design.rocky(side, row);
            boolean snowy = design.snow(side, row, cap);
            boolean turf = !snowy && nearby == Integer.MIN_VALUE && rocky < -0.1 && cap > 1;
            int bottom = Math.max(FOOT, Math.min(ground - 2, cap - (nearby == Integer.MIN_VALUE ? 4 : 13)));
            for (int y = bottom; y <= Math.max(cap, surface); y++) {
                if (y > cap) {
                    set(y, AIR);
                } else if (turf && y >= cap - 2) {
                    set(y, (y == cap ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState());
                } else if (y == cap && nearby == 0 && rocky < 0.16) {
                    set(y, scree());
                } else if (y >= cap - 3 || y > ground || nearby != Integer.MIN_VALUE || !get(y).isSolidRender()) {
                    set(y, strata(y));
                }
            }
            if (snowy && blend > 0.3) {
                set(cap + 1, (rocky < -0.3 ? Blocks.SNOW_BLOCK : Blocks.SNOW).defaultBlockState());
            } else if (turf && design.roll(side, row, 91, 10) == 0) {
                set(cap + 1, (rocky < -0.65 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState());
            }
            return turf && blend >= 0.55 ? cap : Integer.MIN_VALUE;
        }

        private void buildWater(ColossalAlpineDesign.Water water, int incoming, boolean bank, int ground, int surface,
                                List<WaterfallEffects.Impact> impacts) {
            int top = water.top();
            int bed = water.bed();
            int roof = water.roofed() ? top + 3 + design.boulder(side, row) : incoming;
            int bottom = Math.max(FOOT, Math.min(ground - 1, bed - 5));
            for (int y = bottom; y <= Math.min(SUMMIT, Math.max(roof, surface)); y++) {
                BlockState state;
                if (y < bed) {
                    state = strata(y);
                } else if (y == bed) {
                    state = scree();
                } else if (y < top || y == top && water.roofed()) {
                    state = WATER;
                } else if (y == top) {
                    state = surfaceWater(water, incoming, bank);
                } else if (water.roofed() && y <= roof) {
                    state = strata(y);
                } else if (y <= incoming) {
                    state = FALL;
                } else {
                    state = AIR;
                }
                set(y, state);
                if (state == FALL || state == RUN && water.channel()) {
                    level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
                }
            }
            int drop = incoming - top;
            if (drop >= 7 && Math.floorMod(side + 1, 5) == 0 && row > -45 && row < 38) {
                impacts.add(new WaterfallEffects.Impact(design.at(side, row, top + 1), 4, drop, design.down()));
            }
        }

        private BlockState surfaceWater(ColossalAlpineDesign.Water water, int incoming, boolean bank) {
            if (!water.channel()) {
                // Keep the tarn level and leave the deeper center of the snowbound head lake open.
                return water.top() > 0 && water.depth() > 3 ? RUN : WATER;
            }
            if (incoming > water.top()) return WATER;
            // A waterlogged riffle supplies the exposed water without freezing into a plug.
            return bank || design.roll(side, row, 92, 13) == 0 ? WET_ROCK : RUN;
        }

        private BlockState scree() {
            int material = design.roll(Math.floorDiv(side, 2), Math.floorDiv(row, 2), 81, 10);
            return (material < 4 ? Blocks.GRAVEL : material < 7 ? Blocks.ANDESITE : Blocks.TUFF).defaultBlockState();
        }

        private BlockState strata(int y) {
            double seam = design.noise(side + y / 3, row - y / 5, 17, 83);
            int bed = Math.floorDiv(y + (int) (9 * seam), 7);
            double mineral = design.noise(side + 3 * bed, row - 4 * bed, 10, 84);
            double bedding = TerrainBlend.bedding(design.seed(), side, row, y);
            Block material = seam < -0.67 ? Blocks.GRANITE : mineral + bedding * 0.40 > 0.47 ? Blocks.TUFF
                    : mineral + bedding * 0.32 > -0.08 ? Blocks.ANDESITE : Blocks.STONE;
            return material.defaultBlockState();
        }

        void offerTree(int turf, List<Tree> trees) {
            if (turf < 4 || turf > design.rise() * 0.72 || design.rocky(side, row) > (side < 0 ? -0.12 : -0.47)
                    || design.roll(side, row, 93, 17) != 0) return;
            BlockPos base = design.at(side, row, turf + 1);
            if (trees.stream().anyMatch(tree -> tree.base().distSqr(base) < 26)) return;
            trees.add(new Tree(base, 7 + design.roll(side, row, 94, 8)));
        }

        private BlockState get(int y) {
            return level.getBlockState(pos.set(x, design.pool() + y, z));
        }

        private void set(int y, BlockState state) {
            pos.set(x, design.pool() + y, z);
            if (y >= FOOT && y <= SUMMIT) {
                canopy.note(pos, state);
                if (level.getBlockState(pos).equals(state)) return;
                level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            }
        }
    }

    private record Tree(BlockPos base, int height) {
        void place(WorldGenLevel level, BoundingBox chunk, BoundingBox piece) {
            for (int y = 0; y < height; y++) {
                BlockPos trunk = base.above(y);
                if (!chunk.isInside(trunk) || !piece.isInside(trunk) || !replaceable(level, trunk)) return;
            }
            for (int y = 0; y < height; y++) {
                level.setBlock(base.above(y), Blocks.SPRUCE_LOG.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            BlockState leaves = Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true);
            for (int dy = height / 3; dy <= height; dy++) {
                int remaining = height - dy;
                int radius = Math.min(3, (remaining + 2) / 3) - (dy % 3 == 2 && remaining > 1 ? 1 : 0);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (Math.abs(dx) + Math.abs(dz) > radius + (radius == 1 ? 0 : 1)) continue;
                        BlockPos twig = base.offset(dx, dy, dz);
                        if (piece.isInside(twig) && replaceable(level, twig)) level.setBlock(twig, leaves, Block.UPDATE_CLIENTS);
                    }
                }
            }
        }

        private static boolean replaceable(WorldGenLevel level, BlockPos pos) {
            BlockState state = level.getBlockState(pos);
            return state.isAir() || state.is(Blocks.SNOW) || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.FERN)
                    || state.is(Blocks.SPRUCE_LEAVES);
        }
    }
}
