package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static wherewaterfalls.ColossalCloudForestDesign.CANOPY;
import static wherewaterfalls.ColossalCloudForestDesign.FOUNDATION;
import static wherewaterfalls.ColossalCloudForestDesign.FRONT;
import static wherewaterfalls.ColossalCloudForestDesign.HALF_WIDTH;
import static wherewaterfalls.ColossalCloudForestDesign.REAR;

/** Plate 03: a lake on a jungle ridge, feeding terraced streams that join below the veil. */
final class ColossalCloudForestStructure extends Structure {
    static final MapCodec<ColossalCloudForestStructure> CODEC = simpleCodec(ColossalCloudForestStructure::new);
    static final StructureType<ColossalCloudForestStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final int MIN_RISE = 62;
    private static final int MAX_RISE = 82;
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();
    private static final WaterfallPlatform.Attachment<List<WaterColumn>> WATER_COLUMNS = WaterfallPlatform.attachment(
            "cloud_forest_water_columns",
            WaterColumn.CODEC.listOf());

    static void register() {
        WaterfallPlatform.onChunkLoad(ColossalCloudForestStructure::clearLateVegetation, WATER_COLUMNS);
    }

    private record WaterColumn(BlockPos bottom, int top, int incoming, int ceiling) {
        private static final Codec<WaterColumn> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("bottom").forGetter(WaterColumn::bottom),
                Codec.INT.fieldOf("top").forGetter(WaterColumn::top),
                Codec.INT.fieldOf("incoming").forGetter(WaterColumn::incoming),
                Codec.INT.fieldOf("ceiling").forGetter(WaterColumn::ceiling)
        ).apply(instance, WaterColumn::new));
    }

    // A neighboring chunk can decorate across the boundary after this piece has been built.
    // At first load the neighboring decoration steps have finished. The attachment also survives a partial save.
    private static void clearLateVegetation(ServerLevel level, LevelChunk chunk) {
        List<WaterColumn> columns = WATER_COLUMNS.get(chunk);
        if (columns == null) return;
        for (WaterColumn column : columns) {
            BlockPos bottom = column.bottom();
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, bottom.getX() & 15, bottom.getZ() & 15);
            BlockPos.MutableBlockPos pos = bottom.mutable();
            for (int y = bottom.getY(); y <= Math.min(top, column.ceiling()); y++) {
                pos.setY(y);
                if (!canopy(chunk.getBlockState(pos))) continue;
                BlockState state = y <= column.top() ? Column.WATER : y <= column.incoming() ? Column.FALL : Column.AIR;
                // Liquid placement callbacks can request adjacent full chunks while this one is still loading.
                chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE);
                if (state != Column.AIR) {
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(state.getFluidState().getType(),
                            pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
                }
            }
        }
        WATER_COLUMNS.remove(chunk);
    }

    private static boolean canopy(BlockState state) {
        return state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)
                || state.is(Blocks.BAMBOO) || state.is(Blocks.BAMBOO_SAPLING);
    }


    ColossalCloudForestStructure(StructureSettings settings) {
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
        int firstDirection = context.random().nextInt(4);
        for (int ring = 0; ring <= 2; ring++) {
            ColossalCloudForestDesign best = null;
            int score = Integer.MIN_VALUE;
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    int x = chunk.getMiddleBlockX() + dx * 16;
                    int z = chunk.getMiddleBlockZ() + dz * 16;
                    for (int turn = 0; turn < 4; turn++) {
                        Direction down = Direction.from2DDataValue(firstDirection + turn);
                        var axis = new ColossalCloudForestDesign(seed, x, z, down, false, 0, 0);
                        Site site = fit(context, axis);
                        if (site == null || site.score() <= score) continue;
                        score = site.score();
                        best = new ColossalCloudForestDesign(seed, x, z, down, site.mirror(), site.pool(), site.rise());
                    }
                }
            }
            if (best == null || !SiteProbe.grounded(context, best.at(0, -48, best.rise()))) continue;
            var design = best;
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Planned colossal cloud forest veil at {}, {}, {} facing {} (mirrored {}, drop {})",
                        design.x(), design.pool(), design.z(), design.down(), design.mirror(), design.rise());
            }
            return Optional.of(new GenerationStub(design.at(0, -48, design.rise()),
                    builder -> builder.addPiece(new Piece(design))));
        }
        return Optional.empty();
    }

    private record Site(int pool, int rise, boolean mirror, int score) {}

    private static Site fit(GenerationContext context, ColossalCloudForestDesign axis) {
        int head = ground(context, axis, 0, -54);
        int foot = ground(context, axis, 0, 36);
        int sea = context.chunkGenerator().getSeaLevel();
        if (head - foot < 19 || foot < sea - 2 || !jungle(context, axis.at(0, 36, foot))) return null;

        int[] ridge = sample(context, axis, -66, -52, -36);
        int[] valley = sample(context, axis, 24, 39, 54);
        int outlet = ground(context, axis, axis.outletCenter(69), 69);
        int relief = ridge[4] - valley[4];
        if (relief < 23 || ridge[1] < ridge[4] - 23 || ridge[7] > ridge[4] + 25
                || valley[7] > valley[4] + 24 || valley[1] < sea - 6 || outlet < sea - 3
                || Math.abs(outlet - valley[4]) > 19) return null;
        int pool = Math.max(sea - 1, Math.min(valley[4] - 6, outlet + 6));
        int rise = Math.clamp(ridge[4] + 19 - pool, MIN_RISE, MAX_RISE);
        if (pool + rise + CANOPY > context.heightAccessor().getMaxY()
                || pool - FOUNDATION < context.heightAccessor().getMinY()
                || pool + rise > ridge[4] + 34 || ridge[8] > pool + rise + 14
                || !jungle(context, axis.at(0, -52, pool + rise))) return null;

        int left = ground(context, axis, -46, -12);
        int right = ground(context, axis, 46, -12);
        boolean mirror = left > right;
        int score = relief * 3 - (ridge[7] - ridge[1]) - (valley[7] - valley[1])
                - Math.abs(outlet - pool);
        return new Site(pool, rise, mirror, score);
    }

    private static int[] sample(GenerationContext context, ColossalCloudForestDesign axis, int... rows) {
        int[] heights = new int[9];
        int index = 0;
        for (int row : rows) {
            for (int side : new int[]{-43, 0, 43}) {
                heights[index++] = ground(context, axis, side, row);
            }
        }
        Arrays.sort(heights);
        return heights;
    }

    private static boolean jungle(GenerationContext context, BlockPos pos) {
        return WaterfallBiomes.jungle(context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(pos.getX()),
                QuartPos.fromBlock(pos.getY()), QuartPos.fromBlock(pos.getZ())));
    }

    private static int ground(GenerationContext context, ColossalCloudForestDesign axis, int side, int row) {
        BlockPos pos = axis.at(side, row, 0);
        return context.chunkGenerator().getBaseHeight(pos.getX(), pos.getZ(), Heightmap.Types.OCEAN_FLOOR_WG,
                context.heightAccessor(), context.randomState()) - 1;
    }

    static final class Piece extends StructurePiece {
        private final ColossalCloudForestDesign design;

        Piece(ColossalCloudForestDesign design) {
            super(PIECE, 0, BoundingBox.fromCorners(design.at(-HALF_WIDTH, REAR, -FOUNDATION),
                    design.at(HALF_WIDTH, FRONT, design.rise() + CANOPY)));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalCloudForestDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getBooleanOr("mirror", false),
                    tag.getIntOr("pool", 62), tag.getIntOr("rise", MIN_RISE));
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

        private record Tree(int side, int row, int ground, int height, int radius) {}

        private record Plan(ColossalCloudForestDesign.Layout layout, List<Tree> trees) {}

        private volatile Plan plan;

        private Plan getPlan() {
            Plan cached = plan;
            if (cached != null) return cached;
            synchronized (this) {
                if (plan != null) return plan;
                var layout = design.new Layout();
                List<Tree> trees = new ArrayList<>();
                for (int s = -75; s <= 76; s += 13) {
                    for (int a = -77; a <= 66; a += 13) {
                        int side = s + design.roll(s, a, 0, 9) - 4;
                        int row = a + design.roll(s, a, 1, 9) - 4;
                        if (!layout.at(side, row).grove() || design.roll(s, a, 2, 7) == 0) continue;
                        if (row > 27 && Math.abs(side) < 57) continue;
                        int height = 8 + design.roll(s, a, 3, 10);
                        int cap = layout.at(side, row).cap();
                        trees.add(new Tree(side, row, cap, height, height < 13 ? 4 : 6));
                    }
                }
                plan = new Plan(layout, List.copyOf(trees));
                return plan;
            }
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunk, BlockPos pivot) {
            var plan = getPlan();
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new Column(level, design, boundingBox, plan.layout(), x, z, canopy).build(impacts);
                }
            }
            for (Tree tree : plan.trees()) plantTree(level, chunkBox, plan.layout(), tree);
            var access = level.getChunk(chunk.x(), chunk.z());
            WaterfallEffects.addImpacts(access, impacts);
            WaterfallEffects.addFootprint(access, boundingBox);
            canopy.commit(level, access);
        }

        private void plantTree(WorldGenLevel level, BoundingBox chunk, ColossalCloudForestDesign.Layout layout, Tree tree) {
            int crown = tree.ground() + tree.height();
            BlockPos anchor = design.at(tree.side(), tree.row(), crown);
            int radius = tree.radius();
            if (!chunk.intersects(anchor.getX() - radius, anchor.getZ() - radius,
                    anchor.getX() + radius, anchor.getZ() + radius)) return;

            for (int s = -radius; s <= radius; s++) {
                for (int a = -radius; a <= radius; a++) {
                    int side = tree.side() + s;
                    int row = tree.row() + a;
                    var cell = layout.at(side, row);
                    if (cell == null || cell.water() != null || cell.incoming() != Integer.MIN_VALUE) continue;
                    BlockPos pos = design.at(side, row, crown);
                    if (!chunk.isInside(pos)) continue;
                    if (s == 0 && a == 0) {
                        for (int y = tree.ground() + 1; y <= crown + 1; y++) {
                            treeBlock(level, pos.atY(design.pool() + y), Column.LOG);
                        }
                    }
                    for (int y = -2; y <= 3; y++) {
                        int scatter = design.roll(side, row, 20 + y, 7);
                        if (s * s + a * a + (y - 1) * (y - 1) * 3 <= radius * radius + scatter - 4) {
                            treeBlock(level, pos.above(y), Column.LEAVES);
                        }
                    }
                }
            }
        }

        private void treeBlock(WorldGenLevel level, BlockPos pos, BlockState target) {
            if (!boundingBox.isInside(pos)) return;
            BlockState current = level.getBlockState(pos);
            if (current.isAir() || current.is(Blocks.FERN) || current.is(Blocks.SHORT_GRASS)
                    || current.is(Blocks.VINE) || current == Column.LEAVES && target == Column.LOG) {
                level.setBlock(pos, target, Block.UPDATE_CLIENTS);
            }
        }
    }

    private static final class Column {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        private static final BlockState LOG = Blocks.JUNGLE_LOG.defaultBlockState();
        private static final BlockState LEAVES = Blocks.JUNGLE_LEAVES.defaultBlockState()
                .setValue(BlockStateProperties.PERSISTENT, true);

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalCloudForestDesign design;
        private final ColossalCloudForestDesign.Layout layout;
        private final BoundingBox box;
        private final int x;
        private final int z;
        private final int side;
        private final int row;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalCloudForestDesign design, BoundingBox box,
               ColossalCloudForestDesign.Layout layout, int x, int z, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.design = design;
            this.box = box;
            this.layout = layout;
            this.x = x;
            this.z = z;
            side = design.side(x, z);
            row = design.row(x, z);
        }

        void build(List<WaterfallEffects.Impact> impacts) {
            var cell = layout.at(side, row);
            if (cell.strength() == 0) return;
            // The final heightmaps track trees and bamboo already placed during decoration.
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1 - design.pool();
            int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1 - design.pool();
            while (ground > -FOUNDATION && vegetation(ground)) ground--;
            if (cell.water() != null) {
                water(cell, surface, ground, impacts);
                return;
            }

            int cap = ground + (int) Math.round((cell.cap() - ground) * cell.strength());
            if (cap == ground && cell.strength() < 0.70) return;
            int limit = Math.min(cap, box.maxY() - design.pool());
            boolean damp = cell.incoming() != Integer.MIN_VALUE && cap <= cell.incoming() + 2;
            for (int y = Math.max(-FOUNDATION, Math.min(ground, cap) - 4); y <= limit; y++) {
                set(y, rock(y, cap, false, cell.moss(), damp));
            }
            for (int y = cap + 1; y <= Math.min(surface, box.maxY() - design.pool()); y++) set(y, AIR);
            if (cell.strength() >= 0.75) dress(cap, cell.moss(), damp);
        }

        private void water(ColossalCloudForestDesign.Cell cell, int surface, int ground,
                           List<WaterfallEffects.Impact> impacts) {
            var wet = cell.water();
            for (int y = Math.max(-FOUNDATION, Math.min(ground, wet.bed()) - 5); y <= wet.bed(); y++) {
                set(y, rock(y, wet.bed(), true, false, false));
            }
            for (int y = wet.bed() + 1; y <= wet.top(); y++) set(y, WATER);
            for (int y = wet.top() + 1; y <= cell.incoming(); y++) set(y, FALL);
            for (int y = cell.incoming() + 1; y <= Math.min(surface, box.maxY() - design.pool()); y++) set(y, AIR);

            int drop = cell.incoming() - wet.top();
            var upstream = layout.at(side, row - 1);
            if (drop >= 8 && upstream != null && upstream.water() != null && upstream.water().top() == cell.incoming()
                    && Math.floorMod(side + 2, 5) == 0) {
                impacts.add(new WaterfallEffects.Impact(design.at(side, row, wet.top() + 1), 4, drop, design.down()));
            }
        }

        private boolean vegetation(int y) {
            BlockState state = level.getBlockState(pos.set(x, design.pool() + y, z));
            return state.isAir() || canopy(state);
        }

        private BlockState rock(int y, int cap, boolean submerged, boolean moss, boolean damp) {
            int seam = Math.floorDiv(y + Math.floorDiv(side, 10) - Math.floorDiv(row, 13), 4);
            int vein = design.roll(Math.floorDiv(side, 4) + seam, Math.floorDiv(row, 5), 8, 16);
            if (y == cap) {
                if (submerged) return (vein <= 1 ? Blocks.CLAY : vein <= 4 ? Blocks.TUFF : Blocks.ANDESITE)
                        .defaultBlockState();
                if (damp || moss && vein < 8) return Blocks.MOSS_BLOCK.defaultBlockState();
                if (!moss) return (vein < 3 ? Blocks.PODZOL : Blocks.GRASS_BLOCK).defaultBlockState();
                if (vein < 12) return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
            }
            if (y >= cap - 2 && !submerged && !moss) return Blocks.DIRT.defaultBlockState();
            if (moss && y > cap - 6 && vein < 3) return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
            return (vein < 3 ? Blocks.TUFF : vein < 6 ? Blocks.ANDESITE : Blocks.STONE).defaultBlockState();
        }

        private void dress(int cap, boolean moss, boolean damp) {
            int choice = design.roll(side, row, 12, 32);
            BlockState support = level.getBlockState(pos.set(x, design.pool() + cap, z));
            if (support.is(Blocks.MOSS_BLOCK) || support.is(Blocks.GRASS_BLOCK) || support.is(Blocks.PODZOL)) {
                if (choice < (damp ? 9 : 5)) set(cap + 1, Blocks.FERN.defaultBlockState());
                else if (choice < (moss ? 11 : 14)) {
                    set(cap + 1, (moss && support.is(Blocks.MOSS_BLOCK) ? Blocks.MOSS_CARPET : Blocks.SHORT_GRASS)
                            .defaultBlockState());
                } else if (choice == 20 && damp) {
                    set(cap + 1, Blocks.FLOWERING_AZALEA.defaultBlockState());
                }
            }

            if (!moss || choice > 4) return;
            for (Direction direction : HORIZONTAL) {
                int sx = x + direction.getStepX();
                int sz = z + direction.getStepZ();
                var wall = layout.at(design.side(sx, sz), design.row(sx, sz));
                if (wall == null || wall.water() != null || wall.strength() != 1 || wall.cap() < cap + 3) continue;
                BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(direction), true);
                int length = 2 + design.roll(side, row, 16, 5);
                for (int y = wall.cap(); y > Math.max(cap + 1, wall.cap() - length); y--) set(y, vine);
                break;
            }
        }

        private void set(int y, BlockState state) {
            pos.set(x, design.pool() + y, z);
            if (!box.isInside(pos)) return;
            canopy.note(pos, state);
            if (level.getBlockState(pos).equals(state)) return;
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (state == FALL) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }
}
