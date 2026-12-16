package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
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

import static wherewaterfalls.ColossalSandstoneDesign.BACK;
import static wherewaterfalls.ColossalSandstoneDesign.END;
import static wherewaterfalls.ColossalSandstoneDesign.HALF_WIDTH;
import static wherewaterfalls.ColossalSandstoneDesign.MAIN_POOL;

/** The large version of plate 02, carved into badlands relief a chunk at a time. */
final class ColossalSandstoneStructure extends Structure {
    static final MapCodec<ColossalSandstoneStructure> CODEC = simpleCodec(ColossalSandstoneStructure::new);
    static final StructureType<ColossalSandstoneStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final int MIN_DROP = 66;
    private static final int MAX_DROP = 82;
    private static final int FOUNDATION = 22;
    private static final int ABOVE_LAKE = 26;

    ColossalSandstoneStructure(StructureSettings settings) {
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
        int direction = context.random().nextInt(4);
        for (int ring = 0; ring <= 2; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    int x = chunk.getMiddleBlockX() + dx * 16;
                    int z = chunk.getMiddleBlockZ() + dz * 16;
                    for (int turn = 0; turn < 4; turn++) {
                        Direction down = Direction.from2DDataValue(direction + turn);
                        var axis = new ColossalSandstoneDesign(seed, x, z, down, 0, MIN_DROP);
                        ColossalSandstoneDesign design = fit(context, axis);
                        if (design == null || !SiteProbe.grounded(context, design.at(0, -40, design.lake()))) continue;
                        if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                            LogUtils.getLogger().info("Planned colossal sandstone canyon at {}, {}, {} facing {} (main drop {}, lake Y {})",
                                    x, design.base(), z, down, design.drop(), design.base() + design.lake());
                        }
                        return Optional.of(new GenerationStub(design.at(0, -40, design.lake()),
                                builder -> builder.addPiece(new Piece(design, context.heightAccessor().getMaxY()))));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static ColossalSandstoneDesign fit(GenerationContext context, ColossalSandstoneDesign probe) {
        int sea = context.chunkGenerator().getSeaLevel();
        int head = ground(context, probe, 0, -47);
        if (head < sea + 33) return null;
        BlockPos rim = probe.at(0, -42, head);
        var biome = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(rim.getX()),
                QuartPos.fromBlock(rim.getY()), QuartPos.fromBlock(rim.getZ()));
        if (!WaterfallBiomes.canyon(biome)) return null;
        int foot = ground(context, probe, 0, 62);
        if (foot < sea - 2 || foot > head + 5) return null;

        int[] high = new int[9];
        int index = 0;
        for (int side : new int[]{-21, 0, 21}) {
            for (int row : new int[]{-63, -47, -31}) {
                high[index++] = ground(context, probe, side, row);
            }
        }
        Arrays.sort(high);
        int median = high[4];
        int base = Math.max(sea + 3, Math.min(foot - 2, median - 48));
        int drop = Math.clamp(median - base - 3, MIN_DROP, MAX_DROP);
        var design = new ColossalSandstoneDesign(probe.seed(), probe.x(), probe.z(), probe.down(), base, drop);
        if (high[1] < base + 26 || high[7] - high[1] > 50 || high[7] > base + design.lake() + 21
                || base + design.lake() + ABOVE_LAKE >= context.heightAccessor().getMaxY()) return null;
        int left = ground(context, probe, -28, 34);
        int right = ground(context, probe, 28, 34);
        int floor = ground(context, probe, 0, 20);
        if (Math.min(left, right) < base + 9 || Math.max(left, right) < base + 20
                || floor > base + design.crest() + 10 || foot < base - 6) return null;
        return design;
    }

    private static int ground(GenerationContext context, ColossalSandstoneDesign design, int side, int row) {
        BlockPos pos = design.at(side, row, 0);
        return context.chunkGenerator().getBaseHeight(pos.getX(), pos.getZ(), Heightmap.Types.OCEAN_FLOOR_WG,
                context.heightAccessor(), context.randomState()) - 1;
    }

    static final class Piece extends StructurePiece {
        private final ColossalSandstoneDesign design;

        Piece(ColossalSandstoneDesign design, int maxY) {
            super(PIECE, 0, BoundingBox.fromCorners(design.at(-HALF_WIDTH, BACK, -FOUNDATION),
                    design.at(HALF_WIDTH, END, Math.min(maxY - design.base(), design.lake() + ABOVE_LAKE))));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalSandstoneDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getIntOr("base", 70), tag.getIntOr("drop", MIN_DROP));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("seed", design.seed());
            tag.putInt("x", design.x());
            tag.putInt("z", design.z());
            tag.putInt("dir", design.down().get2DDataValue());
            tag.putInt("base", design.base());
            tag.putInt("drop", design.drop());
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunk, BlockPos pivot) {
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new Slice(level, design, boundingBox, x, z, canopy).build(impacts);
                }
            }
            var access = level.getChunk(chunk.x(), chunk.z());
            WaterfallEffects.addImpacts(access, impacts);
            WaterfallEffects.addFootprint(access, boundingBox);
            canopy.commit(level, access);
        }
    }

    private static final class Slice {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        private static final List<Block> BANDS = List.of(Blocks.RED_SANDSTONE, Blocks.RED_SANDSTONE,
                Blocks.DYED_TERRACOTTA.orange(), Blocks.TERRACOTTA, Blocks.RED_SANDSTONE,
                Blocks.DYED_TERRACOTTA.brown(), Blocks.DYED_TERRACOTTA.orange(), Blocks.CUT_RED_SANDSTONE,
                Blocks.RED_SANDSTONE, Blocks.SANDSTONE);

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalSandstoneDesign d;
        private final BoundingBox box;
        private final int x;
        private final int z;
        private final int side;
        private final int row;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Slice(WorldGenLevel level, ColossalSandstoneDesign map, BoundingBox box, int x, int z, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.d = map;
            this.box = box;
            this.x = x;
            this.z = z;
            this.side = map.side(x, z);
            this.row = map.row(x, z);
        }

        void build(List<WaterfallEffects.Impact> impacts) {
            var column = d.column(side, row);
            var water = column.water();
            double blend = d.blend(side, row);
            if (blend == 0 && water == null && column.incoming() == Integer.MIN_VALUE) return;

            int natural = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1 - d.base();
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 - d.base();
            if (natural < -9 && water == null && column.incoming() == Integer.MIN_VALUE && blend < 0.45) return;
            int cap = (int) Math.round(natural + (d.plateau(side, row) - natural) * blend);
            int island = d.islandCap(side, row);
            if (island > 0) cap = island;
            if (column.boulder() > 0) cap = d.pool(row) + column.boulder();
            if (water == null) cap = Math.max(cap, column.incoming());
            cap = Math.min(cap, d.washCeiling(column));
            int low = Math.min(Math.min(natural - 2, cap - 4), water == null ? -9 : water.bed() - 6);
            if (d.recessZone(side, row)) low = Math.min(low, MAIN_POOL - 3);
            int high = Math.max(Math.max(surface, cap), column.incoming());
            var left = d.column(side - 1, row);
            var right = d.column(side + 1, row);
            var front = d.column(side, row + 1);
            var back = d.column(side, row - 1);
            int adjoiningWash = Math.min(Math.min(d.washCeiling(left), d.washCeiling(right)),
                    Math.min(d.washCeiling(front), d.washCeiling(back)));
            boolean grassy = cap >= d.lake() && (island > 0 || d.roll(Math.floorDiv(side, 5), Math.floorDiv(row, 5), 10) < 3)
                    && (column.incoming() == Integer.MIN_VALUE || cap > column.incoming() + 1);
            int vineBand = 9 + d.roll(side, row, 13);
            boolean damp = row >= 7 && row <= 40 && d.roll(side, row, 13) == 0;

            for (int y = Math.max(low, -FOUNDATION); y <= Math.min(box.maxY() - d.base(), high + 1); y++) {
                if (water != null && y > water.bed() && y <= column.incoming()) {
                    set(y, y <= water.top() ? WATER : FALL);
                } else if (d.open(column, y)) {
                    if (damp && y >= vineBand && y < vineBand + 4 && !d.open(left, y) && y < cap) {
                        set(y, Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(d.down().getClockWise()), true));
                    } else {
                        set(y, AIR);
                    }
                } else if (y > cap) {
                    set(y, AIR);
                } else if (water != null && y == water.bed()) {
                    set(y, bed(y));
                } else if (y == cap && grassy) {
                    set(y, Blocks.GRASS_BLOCK.defaultBlockState());
                } else if (y == cap - 1 && grassy) {
                    set(y, Blocks.COARSE_DIRT.defaultBlockState());
                } else if (y == cap && row > 40 && cap < 10 && column.boulder() == 0) {
                    set(y, Blocks.SANDSTONE.defaultBlockState());
                } else {
                    boolean face = y > adjoiningWash || d.open(left, y) || d.open(right, y)
                            || d.open(front, y) || d.open(back, y);
                    boolean bedrock = water != null && y >= water.bed() - 5 && y <= water.bed();
                    if (face || bedrock || column.boulder() > 0 || y >= natural - 3 || !get(y).isSolidRender()) {
                        set(y, rock(y, face));
                    }
                }
            }

            if (grassy && get(cap).is(Blocks.GRASS_BLOCK) && get(cap + 1).isAir() && d.roll(side, row, 10) < 3) {
                set(cap + 1, Blocks.SHORT_DRY_GRASS.defaultBlockState());
            }
            if (water != null && column.incoming() - water.top() >= 3
                    && Math.floorMod(side, row == 0 ? 5 : 7) == 0) {
                impacts.add(new WaterfallEffects.Impact(d.at(side, row, water.top() + 1),
                        row == 0 ? 6 : 4, column.incoming() - water.top(), d.down()));
            }
        }

        private BlockState bed(int y) {
            int grain = d.roll(Math.floorDiv(side, 3), Math.floorDiv(row, 4), 10);
            if (row > 4 && grain < 6) return Blocks.SAND.defaultBlockState();
            if (row >= 0 && grain < 8) return Blocks.SMOOTH_SANDSTONE.defaultBlockState();
            if (row < -28 && grain < 3) return Blocks.CLAY.defaultBlockState();
            return rock(y, true);
        }

        private BlockState rock(int y, boolean face) {
            int layer = d.band(side, row, y);
            int patch = d.roll(Math.floorDiv(side, 5) + layer, Math.floorDiv(row, 6), 11);
            if (face && row > 2 && row < 37 && y >= MAIN_POOL - 1 && y <= MAIN_POOL + 7 && patch < 2) {
                return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
            }
            if (patch == 0) return Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState();
            return BANDS.get(Math.floorMod(layer, BANDS.size())).defaultBlockState();
        }

        private BlockState get(int y) {
            return level.getBlockState(pos.set(x, d.base() + y, z));
        }

        private void set(int y, BlockState state) {
            pos.set(x, d.base() + y, z);
            if (!box.isInside(pos) || !level.isInsideBuildHeight(pos)) return;
            canopy.note(pos, state);
            if (level.getBlockState(pos).equals(state)) return;
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (state == FALL) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }
}
