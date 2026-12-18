package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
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
import java.util.List;
import java.util.Optional;

import static wherewaterfalls.ColossalBasaltDesign.CROWN;
import static wherewaterfalls.ColossalBasaltDesign.FOOT;
import static wherewaterfalls.ColossalBasaltDesign.FRONT;
import static wherewaterfalls.ColossalBasaltDesign.HALF_CURTAIN;
import static wherewaterfalls.ColossalBasaltDesign.REAR;
import static wherewaterfalls.ColossalBasaltDesign.SIDE;

final class ColossalBasaltStructure extends Structure {
    static final MapCodec<ColossalBasaltStructure> CODEC = simpleCodec(ColossalBasaltStructure::new);
    static final StructureType<ColossalBasaltStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final TagKey<Biome> ROCKY_SLOPES = TagKey.create(Registries.BIOME,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "has_structure/colossal_basalt_amphitheater"));
    private static final int MIN_RISE = 82;
    private static final int MAX_RISE = 105;
    private static final int[][] FEEDER_PROBES = {{-27, -49}, {0, -56}, {26, -47}, {0, -13}};
    private static final int[][] BOWL_PROBES = {{-53, 35}, {49, 33}, {-30, 57}, {0, 67}, {32, 57}};
    private static final int[][] NEIGHBORS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    ColossalBasaltStructure(StructureSettings settings) {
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
                        var probe = new ColossalBasaltDesign(seed, x, z, down, 0, 0);
                        var design = fit(context, probe);
                        if (design == null || !SiteProbe.grounded(context, design.at(0, -14, design.rise()))) continue;
                        if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                            LogUtils.getLogger().info("Planned colossal basalt amphitheater at {}, {}, {} facing {} (drop {})",
                                    x, design.pool(), z, down, design.rise());
                        }
                        return Optional.of(new GenerationStub(design.at(0, -14, design.rise()),
                                builder -> builder.addPiece(new Piece(design))));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static ColossalBasaltDesign fit(GenerationContext context, ColossalBasaltDesign d) {
        int sea = context.chunkGenerator().getSeaLevel();
        int toe = ground(context, d.at(0, 66, 0));
        if (toe < sea - 3) return null;
        int head = ground(context, d.at(0, -36, 0));
        if (head - toe < 31 || head - toe > 112) return null;
        int pool = Math.max(sea + 3, toe - 8);
        int rise = Math.clamp(head - pool + 9, MIN_RISE, MAX_RISE);
        if (head < pool + rise - 38 || head > pool + rise + 15
                || pool + rise + CROWN >= context.heightAccessor().getMaxY()
                || pool - FOOT <= context.heightAccessor().getMinY()) return null;

        BlockPos source = d.at(0, -14, pool + rise);
        var biome = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(source.getX()),
                QuartPos.fromBlock(source.getY()), QuartPos.fromBlock(source.getZ()));
        if (!biome.is(ROCKY_SLOPES) || biome.value().coldEnoughToSnow(source, sea)) return null;

        for (int[] p : FEEDER_PROBES) {
            int land = ground(context, d.at(p[0], p[1], 0));
            if (land < pool + rise - 43 || land > pool + rise + 21) return null;
        }
        if (ground(context, d.at(-4, -73, 0)) < pool + rise - 34) return null;
        for (int side : new int[]{-32, 24}) {
            if (ground(context, d.at(side, -62, 0)) < pool + rise - 39) return null;
        }
        for (int[] p : BOWL_PROBES) {
            int land = ground(context, d.at(p[0], p[1], 0));
            if (land < pool - 18 || land > pool + rise + 11) return null;
        }
        int left = ground(context, d.at(-54, 4, 0));
        int right = ground(context, d.at(54, 4, 0));
        if (Math.min(left, right) < pool + 14 || Math.max(left, right) > pool + rise + 22) return null;
        return new ColossalBasaltDesign(d.seed(), d.x(), d.z(), d.down(), pool, rise);
    }

    private static int ground(GenerationContext context, BlockPos pos) {
        return context.chunkGenerator().getBaseHeight(pos.getX(), pos.getZ(), Heightmap.Types.OCEAN_FLOOR_WG,
                context.heightAccessor(), context.randomState()) - 1;
    }

    static final class Piece extends StructurePiece {
        private final ColossalBasaltDesign design;

        Piece(ColossalBasaltDesign design) {
            super(PIECE, 0, BoundingBox.fromCorners(design.at(-SIDE, REAR, -FOOT),
                    design.at(SIDE, FRONT, design.rise() + CROWN)));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalBasaltDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getIntOr("pool", 66),
                    tag.getIntOr("rise", MIN_RISE), tag.getBooleanOr("banked_lake", false));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("seed", design.seed());
            tag.putInt("x", design.x());
            tag.putInt("z", design.z());
            tag.putInt("dir", design.down().get2DDataValue());
            tag.putInt("pool", design.pool());
            tag.putInt("rise", design.rise());
            tag.putBoolean("banked_lake", design.bankedLake());
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunk, BlockPos pivot) {
            List<WaterfallEffects.Impact> impacts = new ArrayList<>(3);
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new TerrainColumn(level, design, x, z, canopy).build(impacts);
                }
            }
            var access = level.getChunk(chunk.x(), chunk.z());
            WaterfallEffects.addImpacts(access, impacts);
            WaterfallEffects.addFootprint(access, boundingBox);
            canopy.commit(level, access);
        }
    }

    private static final class TerrainColumn {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalBasaltDesign d;
        private final int side;
        private final int row;
        private final double wall;
        private final BlockPos.MutableBlockPos cursor;

        TerrainColumn(WorldGenLevel level, ColossalBasaltDesign design, int x, int z, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.d = design;
            side = d.across(x, z);
            row = d.along(x, z);
            wall = d.wallDistance(side, row);
            cursor = new BlockPos.MutableBlockPos(x, d.pool(), z);
        }

        void build(List<WaterfallEffects.Impact> impacts) {
            int lake = d.lakeDepth(side, row);
            int pool = d.poolDepth(side, row, wall);
            boolean curtain = row == 0 && Math.abs(side) <= HALF_CURTAIN;
            boolean apron = apron(side, row);
            boolean lakeBank = lake == 0 && (d.lakeDepth(side - 1, row) > 0 || d.lakeDepth(side + 1, row) > 0
                    || d.lakeDepth(side, row + 1) > 0 || d.lakeDepth(side, row - 1) > 0);
            // Columns beside the plunge pool hold it up to its surface, like the banks of the lake.
            int poolBank = pool > 0 || lake > 0 || curtain ? 0 : neighborPoolDepth();
            double margin = d.margin(side, row);
            double blend = TerrainBlend.falloff(d.seed(), side, row, (35 - wall) / 29.0) * margin;
            double shore = d.lakeShoreDistance(side, row);
            boolean apronBehindLake = row < -16 && shore < 26 && margin > 0;
            boolean dry = lake == 0 && !lakeBank && pool == 0 && poolBank == 0 && !curtain && !apron;
            if (dry && blend == 0 && !apronBehindLake) return;

            int x = cursor.getX();
            int z = cursor.getZ();
            int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - d.pool() - 1;
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - d.pool() - 1;
            var column = d.column(side, row);
            int crown = Math.min(d.rise() + CROWN - 1, d.rim(side, row, column));
            int rim = TerrainBlend.height(ground, crown, blend);
            int bank = TerrainBlend.height(ground, d.talus(side, row, wall), dry ? blend : margin);
            boolean back = row < -15 || wall > 14;
            boolean flank = !back && wall > -23;
            if (apronBehindLake && lake == 0 && !lakeBank && pool == 0) {
                int room = Math.min(SIDE - Math.abs(side), row - REAR);
                int talus = TerrainBlend.shoreApron(d.seed(), side, row, ground, d.rise() + 2, shore, 25, room);
                int cap = Math.max(Math.max(rim, bank), talus);
                blendHillside(ground, surface, cap, Math.max(blend, margin * Math.max(0, 1 - shore / 26)));
                return;
            }
            if (lakeBank && !curtain) rim = Math.max(rim, d.rise() + 1);
            if (poolBank > 0) bank = Math.max(bank, 0);
            if (pool > 0) bank = -pool;
            if (lake > 0) {
                rim = d.rise() - lake;
                bank = rim;
            }

            int highest = Math.max(surface, Math.max(rim, bank));
            if (lake > 0 || curtain) highest = Math.max(highest, d.rise());
            int recessFloor = d.recessFloor(side, row);
            int lowest = Math.min(recessFloor, Math.min(rim, bank));
            if (apron) lowest = Math.min(lowest, 1);
            if (pool > 0) lowest = Math.min(lowest, -pool);
            if (poolBank > 0) lowest = Math.min(lowest, -poolBank);
            int bottom = Math.max(-FOOT, Math.min(ground - 1, lowest - 4));
            boolean green = d.roll(Math.floorDiv(side, 5), Math.floorDiv(row, 4), 11) < 7;
            // Outside the cliff no rock rises above the bank, so the hillside blend keeps natural water there intact.
            if (dry && blend < 0.70 && (back || rim <= bank || !flank)) {
                blendHillside(ground, surface, back ? Math.max(rim, bank) : bank, blend);
                return;
            }
            boolean held = level.getBlockState(cursor.setY(d.pool() + bottom - 1)).isSolidRender();
            for (int y = bottom; y <= Math.min(d.rise() + CROWN, highest + 1); y++) {
                BlockState state;
                if (curtain && y > 0 && y <= d.rise()) {
                    state = FALL;
                } else if (pool > 0 && y > -pool && y <= 0 || lake > 0 && y > rim && y <= d.rise()) {
                    state = WATER;
                } else if (apron && y > 0 || d.behindCurtain(side, row, y, recessFloor)) {
                    state = AIR;
                } else if (lake > 0 && y <= rim) {
                    state = bed(y, rim, column);
                } else if (lake == 0 && !curtain && y <= rim && rock(y, lakeBank, back, flank, column)
                        && (y <= 0 || held || back || lakeBank && y <= d.rise() + 1 || cliffBeside(y))) {
                    // Above the lip the curtain stays open like the channel behind it, or rock would rest on the water.
                    // An overhang with nothing under it must lean on the cliff beside it, or it would hang in the air.
                    boolean ledge = y == rim || !rock(y + 1, lakeBank, back, flank, column);
                    state = ledge && green && y > 4 ? moss(y == rim && back) : basalt(column, y);
                } else if (y <= bank) {
                    state = pool > 0 ? bed(y, bank, column) : talus(y, bank, green);
                } else if (lake == 0 && pool == 0 && green && y == bank + 1 && y > 1
                        && d.roll(side, row, 19) == 0) {
                    state = Blocks.MOSS_CARPET.defaultBlockState();
                } else {
                    state = AIR;
                }
                set(y, state);
                held = state.isSolidRender();
            }
            if (curtain && side % 7 == 0) {
                impacts.add(new WaterfallEffects.Impact(d.at(side, 0, 1), 7, d.rise(), d.down()));
            }
        }

        /**
         * Whether the column lies in the open space in front of the curtain. It reaches past the farthest the cliff
         * top overhangs, so the overhang is trimmed back cleanly instead of leaving a strip hanging over the pool.
         */
        private static boolean apron(int side, int row) {
            return row > 0 && row <= 12 && Math.abs(side) <= HALF_CURTAIN + 1 + row / 2;
        }

        /** Whether a dry column holds rock at this height: the cliff itself, or a lake bank. */
        private boolean rock(int y, boolean lakeBank, boolean back, boolean flank, ColossalBasaltDesign.Column column) {
            if (back || flank && wall >= column.front(y)) return true;
            // A bank only has to hold the lake. Above that it rises with the cliff beside it, never as a lone pillar.
            return lakeBank && (y <= d.rise() + 1 || cliffBeside(y));
        }

        /** The depth of the deepest plunge pool beside this column, or zero. */
        private int neighborPoolDepth() {
            int depth = 0;
            for (int[] step : NEIGHBORS) {
                int s = side + step[0];
                int r = row + step[1];
                depth = Math.max(depth, d.poolDepth(s, r, d.wallDistance(s, r)));
            }
            return depth;
        }

        /** Whether a neighboring column of the cliff face holds rock at this height. */
        private boolean cliffBeside(int y) {
            for (int[] step : NEIGHBORS) {
                int s = side + step[0];
                int r = row + step[1];
                if (d.lakeDepth(s, r) > 0 || r == 0 && Math.abs(s) <= HALF_CURTAIN || apron(s, r)) continue;
                var column = d.column(s, r);
                double w = d.wallDistance(s, r);
                boolean back = r < -15 || w > 14;
                if (y <= Math.min(d.rise() + CROWN - 1, d.rim(s, r, column))
                        && (back || w > -23 && w >= column.front(y))
                        && !d.behindCurtain(s, r, y, d.recessFloor(s, r))) return true;
            }
            return false;
        }

        private void blendHillside(int ground, int surface, int cap, double blend) {
            if (cap == ground) return;
            BlockState oldTop = level.getBlockState(cursor.setY(d.pool() + ground));
            if (!level.getFluidState(cursor.setY(d.pool() + ground + 1)).isEmpty()) return;
            boolean grass = oldTop.is(Blocks.GRASS_BLOCK) || oldTop.is(Blocks.DIRT);
            int bottom = Math.max(-FOOT, Math.min(cap - 2, ground + 1));
            int top = Math.min(d.rise() + CROWN, Math.max(surface, cap));
            for (int y = bottom; y <= top; y++) {
                if (y > cap) {
                    set(y, AIR);
                } else if (grass && y >= cap - 1) {
                    set(y, (y == cap ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState());
                } else if (y > ground || !level.getBlockState(cursor.setY(d.pool() + y)).isSolidRender()) {
                    set(y, blend > 0.35 ? Blocks.TUFF.defaultBlockState() : Blocks.STONE.defaultBlockState());
                }
            }
        }

        private BlockState bed(int y, int bed, ColossalBasaltDesign.Column column) {
            if (y == bed && d.roll(Math.floorDiv(side, 3), Math.floorDiv(row, 4), 5) < 3) {
                return Blocks.TUFF.defaultBlockState();
            }
            return basalt(column, y);
        }

        private BlockState talus(int y, int top, boolean green) {
            if (y == top && y > 0 && green) return moss(y > 12);
            int fragment = d.roll(Math.floorDiv(side, 2), Math.floorDiv(row, 2) + Math.floorDiv(y, 3), 9);
            if (fragment < 2) return Blocks.TUFF.defaultBlockState();
            if (fragment < 4) return Blocks.SMOOTH_BASALT.defaultBlockState();
            if (fragment < 6) return Blocks.BASALT.defaultBlockState();
            return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        }

        private BlockState basalt(ColossalBasaltDesign.Column column, int y) {
            int index = column.index();
            int material = d.roll(index, 38, 10);
            if (Math.abs(y - column.shelf()) <= 2 && d.roll(index, 42, 3) == 0) {
                return Blocks.SMOOTH_BASALT.defaultBlockState();
            }
            return (material < 6 ? Blocks.BASALT : Blocks.POLISHED_BASALT).defaultBlockState();
        }

        private BlockState moss(boolean grass) {
            return (grass && d.roll(Math.floorDiv(side, 5), Math.floorDiv(row, 6), 3) == 0
                    ? Blocks.GRASS_BLOCK : Blocks.MOSS_BLOCK).defaultBlockState();
        }

        private void set(int y, BlockState state) {
            cursor.setY(d.pool() + y);
            canopy.note(cursor, state);
            if (level.getBlockState(cursor).equals(state)) return;
            level.setBlock(cursor, state, Block.UPDATE_CLIENTS);
            if (state == FALL) level.scheduleTick(cursor.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }
}
