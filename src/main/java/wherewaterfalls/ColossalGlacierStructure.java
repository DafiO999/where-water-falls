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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static wherewaterfalls.ColossalGlacierDesign.BACK;
import static wherewaterfalls.ColossalGlacierDesign.CROWN;
import static wherewaterfalls.ColossalGlacierDesign.FOOT;
import static wherewaterfalls.ColossalGlacierDesign.FRONT;
import static wherewaterfalls.ColossalGlacierDesign.HALF_CURTAIN;
import static wherewaterfalls.ColossalGlacierDesign.LAST_RIFFLE;
import static wherewaterfalls.ColossalGlacierDesign.MAX_SIDE;
import static wherewaterfalls.ColossalGlacierDesign.MIN_SIDE;
import static wherewaterfalls.ColossalGlacierDesign.OUTLET;
import static wherewaterfalls.ColossalGlacierDesign.smooth;

final class ColossalGlacierStructure extends Structure {
    static final MapCodec<ColossalGlacierStructure> CODEC = simpleCodec(ColossalGlacierStructure::new);
    static final StructureType<ColossalGlacierStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;

    private static final int MIN_RISE = 49;
    private static final int MAX_RISE = 75;

    ColossalGlacierStructure(StructureSettings settings) {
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
        boolean mirror = context.random().nextBoolean();
        Map<Long, Integer> heights = new HashMap<>();
        ColossalGlacierDesign best = null;
        int bestCost = Integer.MAX_VALUE;

        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int x = chunk.getMiddleBlockX() + dx * 16;
                int z = chunk.getMiddleBlockZ() + dz * 16;
                for (int turn = 0; turn < 4; turn++) {
                    Direction down = Direction.from2DDataValue(direction + turn);
                    for (boolean flip : new boolean[]{mirror, !mirror}) {
                        var axis = new ColossalGlacierDesign(seed, x, z, down, flip, 0, 0);
                        int tail = ground(context, heights, axis.at(axis.riverCenter(LAST_RIFFLE), 72, 0));
                        int foot = ground(context, heights, axis.at(OUTLET, -10, 0));
                        int head = ground(context, heights, axis.at(OUTLET, -49, 0));
                        if (tail > foot + 4 || foot < context.chunkGenerator().getSeaLevel() + 22
                                || foot + 30 > head || head > foot + MAX_RISE + 24) continue;
                        int pool = Math.clamp(foot - 3, tail + 14, tail + 30);
                        int rise = Math.clamp(head - pool - 4, MIN_RISE, MAX_RISE);
                        if (pool - FOOT < context.heightAccessor().getMinY()
                                || pool + rise + CROWN >= context.heightAccessor().getMaxY()) continue;
                        var design = new ColossalGlacierDesign(seed, x, z, down, flip, pool, rise);
                        int cost = fit(context, heights, design, head);
                        if (cost < bestCost) {
                            best = design;
                            bestCost = cost;
                        }
                    }
                }
            }
        }
        if (best == null) return Optional.empty();

        ColossalGlacierDesign design = best;
        BlockPos feeder = design.at(OUTLET, -49, design.rise());
        if (!SiteProbe.grounded(context, feeder)) return Optional.empty();
        if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
            BlockPos brink = design.at(OUTLET, design.lip(OUTLET), design.rise());
            LogUtils.getLogger().info("Planned colossal glacier at {}, {}, {} facing {} (mirrored {}, drop {}, brink {})",
                    design.x(), design.pool(), design.z(), design.down(), design.mirror(), design.rise(), brink.toShortString());
        }
        return Optional.of(new GenerationStub(feeder, builder -> builder.addPiece(new Piece(design))));
    }

    private static int fit(GenerationContext context, Map<Long, Integer> heights, ColossalGlacierDesign d, int head) {
        BlockPos feeder = d.at(OUTLET, -49, d.rise());
        var biome = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(feeder.getX()), QuartPos.fromBlock(feeder.getY()),
                QuartPos.fromBlock(feeder.getZ()));
        if (!WaterfallBiomes.glacier(biome) || !biome.value().coldEnoughToSnow(feeder, context.chunkGenerator().getSeaLevel())) return Integer.MAX_VALUE;

        int cost = Math.abs(head - d.pool() - d.rise() - 4) * 4;
        for (int row : new int[]{-12, 8, 26, 45, 63, 77}) {
            int surface = d.pool() + d.riverLevel(row);
            for (int offset : new int[]{-12, 0, 12}) {
                int land = ground(context, heights, d.at(d.riverCenter(row) + offset, row, 0));
                int cut = land - surface;
                if (cut < -17 || cut > 27) return Integer.MAX_VALUE;
                cost += cut < 0 ? -3 * cut : cut;
            }
        }
        for (int side : new int[]{-63, -39, -10, 20, 51}) {
            int atShelf = ground(context, heights, d.at(side, -34, 0));
            int crown = d.glacierTop(side, -34, atShelf - d.pool()) + d.pool();
            if (atShelf > crown + 30 || atShelf < d.pool() + 6) return Integer.MAX_VALUE;
            cost += Math.abs(atShelf - crown);
        }
        return cost;
    }

    private static int ground(GenerationContext context, Map<Long, Integer> heights, BlockPos pos) {
        long column = pos.atY(0).asLong();
        return heights.computeIfAbsent(column, ignored -> context.chunkGenerator().getBaseHeight(pos.getX(), pos.getZ(),
                Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState()) - 1);
    }

    static final class Piece extends StructurePiece {
        private final ColossalGlacierDesign design;

        Piece(ColossalGlacierDesign design) {
            super(PIECE, 0, BoundingBox.fromCorners(design.at(MIN_SIDE, BACK, -FOOT),
                    design.at(MAX_SIDE, FRONT, design.rise() + CROWN)));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalGlacierDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getBooleanOr("mirror", false),
                    tag.getIntOr("pool", 110), tag.getIntOr("rise", MIN_RISE));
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
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new Column(level, design, x, z, impacts, canopy).build();
                }
            }
            var access = level.getChunk(chunk.x(), chunk.z());
            WaterfallEffects.addImpacts(access, impacts);
            WaterfallEffects.addFootprint(access, boundingBox);
            canopy.commit(level, access);
        }
    }

    private static final class Column {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState SOURCE = Blocks.WATER.defaultBlockState();
        private static final BlockState RIFFLE = SpringWaterfallFeature.flowingWater(7);
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        private static final BlockState PACKED = Blocks.PACKED_ICE.defaultBlockState();
        private static final BlockState BLUE = Blocks.BLUE_ICE.defaultBlockState();
        private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState();
        private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalGlacierDesign d;
        private final int x;
        private final int z;
        private final int side;
        private final int row;
        private final int ground;
        private final int surface;
        private final List<WaterfallEffects.Impact> impacts;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalGlacierDesign design, int x, int z, List<WaterfallEffects.Impact> impacts, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.d = design;
            this.x = x;
            this.z = z;
            this.side = d.side(x, z);
            this.row = d.row(x, z);
            this.ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1 - d.pool();
            this.surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 - d.pool();
            this.impacts = impacts;
        }

        void build() {
            var reach = d.water(side, row);
            int feederBank = Integer.MIN_VALUE;
            int riverBank = Integer.MIN_VALUE;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                var near = d.water(side + direction.getStepX(), row + direction.getStepZ());
                if (near == null) continue;
                if (near.feeder()) feederBank = near.surface();
                else riverBank = Math.max(riverBank, near.surface());
            }
            if (reach != null) {
                if (reach.feeder()) feeder(reach);
                else water(reach, Math.max(feederBank, riverBank));
                return;
            }
            land(feederBank, riverBank);
        }

        private void feeder(ColossalGlacierDesign.Reach reach) {
            int top = Math.max(reach.surface() + 5, d.glacierTop(side, row, ground));
            int lip = d.lip(side);
            boolean behindFall = Math.abs(side - OUTLET) <= HALF_CURTAIN && row >= lip - 9;
            int seal = behindFall ? Math.max(-FOOT, Math.min(ground - 1, -4))
                    : Math.max(-FOOT, Math.min(ground - 1, reach.bed() - 4));
            for (int y = seal; y <= Math.min(d.rise() + CROWN, Math.max(surface, top) + 1); y++) {
                if (y <= reach.bed()) {
                    if (behindFall && y >= 0) {
                        set(y, curtainBacking(y, lip));
                    } else {
                        set(y, y >= reach.bed() - 3 ? PACKED : foundation(y));
                    }
                } else if (y <= reach.surface()) {
                    set(y, SOURCE);
                } else if (y <= top) {
                    set(y, ice(y, top, y == reach.surface() + 1));
                } else {
                    set(y, AIR);
                }
            }
        }

        private BlockState curtainBacking(int y, int lip) {
            // Keep a solid toe and lip, with a shallow recess behind the middle of the sheet.
            double height = Math.clamp((y - 7) / (double) (d.rise() - 16), 0, 1);
            int recess = (int) Math.round(Math.sin(Math.PI * height) * (2.7 + 0.9 * Math.sin(side * 0.31)));
            if (row >= lip - recess) return AIR;
            if (Math.floorMod(d.band(side, row, y), 4) == 1
                    || (height < 0.58 && Math.floorMod(d.band(side, row, y), 4) == 2)) return BLUE;
            return PACKED;
        }

        private void water(ColossalGlacierDesign.Reach reach, int upstream) {
            int incoming = Math.max(reach.surface(), upstream);
            int bed = reach.bed();
            int seal = Math.max(-FOOT, Math.min(ground - 1, bed - 5));
            for (int y = seal; y <= Math.min(d.rise() + CROWN, Math.max(surface, incoming) + 1); y++) {
                if (y <= bed) {
                    set(y, y == bed ? moraine() : foundation(y));
                } else if (y < reach.surface() || (reach.tarn() && row >= 74 && y == reach.surface())) {
                    set(y, SOURCE);
                } else if (y < incoming) {
                    set(y, FALL);
                } else if (y == incoming) {
                    set(y, RIFFLE);
                } else {
                    set(y, AIR);
                }
            }
            int drop = incoming - reach.surface();
            if (drop > 20 && side >= OUTLET - HALF_CURTAIN && side <= OUTLET + HALF_CURTAIN
                    && Math.floorMod(side - OUTLET, 7) == 0 && row == d.lip(side)) {
                impacts.add(new WaterfallEffects.Impact(d.at(side, row, reach.surface() + 1), 7, drop, d.down()));
            }
        }

        private void land(int feederBank, int riverBank) {
            boolean shelf = d.shelf(side, row);
            int tongue = d.tongue(side, row);
            int stones = d.erratic(side, row);
            int bar = d.bar(side, row);
            int riverHeight = d.riverLevel(row);
            int lateral = Math.abs(side - d.riverCenter(row));
            double bankBlend = TerrainBlend.rounded(d.seed(), side, row, (42 - lateral) / 22.0,
                    Math.min((FRONT - row) / 17.0, (row + 26) / 11.0));

            if (!shelf && tongue == Integer.MIN_VALUE && feederBank == Integer.MIN_VALUE
                    && riverBank == Integer.MIN_VALUE && stones == 0 && bar == 0 && bankBlend == 0) return;

            int moraine = riverHeight + 3 + Math.max(0, lateral - 16) / 3
                    + d.roll(Math.floorDiv(side, 4), Math.floorDiv(row, 4), 4);
            int apron = d.riverLevel(row) + 4 + d.roll(Math.floorDiv(side, 7), Math.floorDiv(row, 7), 5);
            int floor = (int) Math.round(ground + bankBlend * (moraine - ground));
            if (shelf) {
                double toeBlend = smooth((row + 55) / 16.0) * d.edgeBlend(side, row);
                floor = (int) Math.round(floor + toeBlend * (apron - floor));
            }
            if (stones > 0 || bar > 0) floor = riverHeight + Math.max(stones, bar);
            if (riverBank != Integer.MIN_VALUE) floor = Math.max(floor, riverBank + 1);

            int top = shelf ? d.glacierTop(side, row, ground) : floor;
            if (feederBank != Integer.MIN_VALUE) {
                top = Math.max(top, feederBank + 5);
                shelf = true;
            }
            int cap = Math.max(Math.max(top, floor), tongue);
            if (cap == ground && floor == ground && tongue == Integer.MIN_VALUE && feederBank == Integer.MIN_VALUE
                    && riverBank == Integer.MIN_VALUE && stones == 0 && bar == 0 && d.edgeBlend(side, row) < 0.5) return;
            int seal = Math.max(-FOOT, Math.min(ground - 1, floor - 4));
            for (int y = seal; y <= Math.min(d.rise() + CROWN, Math.max(surface, cap) + 1); y++) {
                if (y <= floor) {
                    set(y, y == floor && stones == 0 ? moraine() : foundation(y));
                    continue;
                }
                boolean hasShelf = shelf && y <= top
                        && (feederBank != Integer.MIN_VALUE || row <= d.iceFace(side, y, top));
                if (hasShelf || y <= tongue) {
                    boolean undercut = y < top * 0.66 && row >= d.iceFace(side, y, top) - 2;
                    set(y, ice(y, hasShelf ? top : tongue, undercut));
                } else {
                    set(y, AIR);
                }
            }
        }

        private BlockState ice(int y, int top, boolean undercut) {
            int band = d.band(side, row, y);
            int grit = d.roll(Math.floorDiv(side, 3) + band, Math.floorDiv(row, 4), 19);
            if (y >= top - 1 && grit < 13) return SNOW;
            if (y == top && grit < 17) return foundation(y);
            if (undercut || Math.floorMod(band, 4) == 1 || (y < top * 0.62 && Math.floorMod(band, 4) == 2)) {
                return BLUE;
            }
            return PACKED;
        }

        private BlockState moraine() {
            int mix = d.roll(Math.floorDiv(side, 2), Math.floorDiv(row, 2), 15);
            if (mix < 8) return GRAVEL;
            if (mix == 8 && row > -12) return SNOW;
            return foundation(0);
        }

        private BlockState foundation(int y) {
            int mix = d.roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3) + Math.floorDiv(y, 3), 14);
            if (mix < 6) return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
            if (mix < 10) return Blocks.TUFF.defaultBlockState();
            return Blocks.ANDESITE.defaultBlockState();
        }

        private void set(int y, BlockState state) {
            pos.set(x, d.pool() + y, z);
            if (level.getBlockState(pos).equals(state)) return;
            canopy.note(pos, state);
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (state == FALL || state == RIFFLE) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }
}
