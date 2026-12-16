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
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static wherewaterfalls.ColossalSavannaDesign.FIRST_LANE;
import static wherewaterfalls.ColossalSavannaDesign.FRONT;
import static wherewaterfalls.ColossalSavannaDesign.LAST_LANE;
import static wherewaterfalls.ColossalSavannaDesign.MAX_S;
import static wherewaterfalls.ColossalSavannaDesign.MIN_S;
import static wherewaterfalls.ColossalSavannaDesign.MOUTH;
import static wherewaterfalls.ColossalSavannaDesign.REAR;

/** Plate 08 at structure scale, with a side-draining gorge beneath a series of parallel falls. */
final class ColossalSavannaStructure extends Structure {
    static final MapCodec<ColossalSavannaStructure> CODEC = simpleCodec(ColossalSavannaStructure::new);
    static final StructureType<ColossalSavannaStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final int MIN_RISE = 73;
    private static final int MAX_RISE = 88;
    private static final int FOOT = 23;

    ColossalSavannaStructure(StructureSettings settings) {
        super(settings);
    }

    @Override
    public StructureType<?> type() {
        return TYPE;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        ChunkPos chunk = context.chunkPos();
        int pool = context.chunkGenerator().getSeaLevel() - 1;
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
                        for (boolean mirror : new boolean[]{false, true}) {
                            var probe = new ColossalSavannaDesign(seed, x, z, down, mirror, pool, 0);
                            int rise = fit(context, probe);
                            if (rise == 0) continue;
                            var design = new ColossalSavannaDesign(seed, x, z, down, mirror, pool, rise);
                            if (!SiteProbe.grounded(context, design.at(0, -42, rise))) continue;
                            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                                LogUtils.getLogger().info("Planned colossal savanna terraces at {}, {}, {} facing {} (mirrored {}, total drop {})",
                                        x, pool, z, down, mirror, rise);
                            }
                            return Optional.of(new GenerationStub(design.at(0, -42, rise),
                                    builder -> builder.addPiece(new Piece(design, context.heightAccessor().getMaxY()))));
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static int fit(GenerationContext context, ColossalSavannaDesign d) {
        int pool = d.pool();
        int mouth = d.mouthCenter(MOUTH);
        if (floor(context, d, MOUTH + 2, mouth) >= pool - 1) return 0;

        int head = floor(context, d, 0, -44);
        if (head < pool + 33 || head > pool + 104) return 0;
        BlockPos biome = d.at(0, -42, head - pool);
        var dry = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(biome.getX()), QuartPos.fromBlock(biome.getY()),
                QuartPos.fromBlock(biome.getZ()));
        if (!WaterfallBiomes.savanna(dry) && !WaterfallBiomes.canyon(dry)) return 0;

        int half = d.mouthHalfWidth(MOUTH);
        for (int row = mouth - half; row <= mouth + half; row++) {
            if (floor(context, d, MOUTH + 1, row) >= pool
                    || height(context, d, MOUTH + 1, row, Heightmap.Types.WORLD_SURFACE_WG) != pool) return 0;
        }

        int[] grounds = new int[9];
        int index = 0;
        for (int side : new int[]{-37, 0, 37}) {
            for (int row : new int[]{-61, -44, -27}) {
                grounds[index++] = floor(context, d, side, row) - pool;
            }
        }
        Arrays.sort(grounds);
        int rise = Math.clamp(grounds[4] + 14, MIN_RISE, MAX_RISE);
        if (grounds[1] < rise - 39 || grounds[7] > rise + 29 || grounds[7] - grounds[1] > 50
                || pool + rise + 25 >= context.heightAccessor().getMaxY()) return 0;

        int gorge = floor(context, d, 0, 23) - pool;
        if (grounds[4] - gorge < 15 || gorge < -18) return 0;
        int shoulders = 0;
        for (int side : new int[]{-42, 0, 42}) {
            int wall = floor(context, d, side, 51) - pool;
            if (wall >= 7 && wall < rise + 22) shoulders++;
        }
        return shoulders >= 2 ? rise : 0;
    }

    private static int floor(GenerationContext context, ColossalSavannaDesign d, int s, int a) {
        return height(context, d, s, a, Heightmap.Types.OCEAN_FLOOR_WG);
    }

    private static int height(GenerationContext context, ColossalSavannaDesign d, int s, int a, Heightmap.Types type) {
        BlockPos pos = d.at(s, a, 0);
        return context.chunkGenerator().getBaseHeight(pos.getX(), pos.getZ(), type,
                context.heightAccessor(), context.randomState()) - 1;
    }

    static final class Piece extends StructurePiece {
        private final ColossalSavannaDesign design;

        Piece(ColossalSavannaDesign design, int maxY) {
            super(PIECE, 0, BoundingBox.fromCorners(design.at(MIN_S, REAR, -FOOT),
                    design.at(MAX_S, FRONT, Math.min(maxY - design.pool(), design.rise() + 25))));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalSavannaDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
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

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunk, BlockPos pivot) {
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new Column(level, design, boundingBox, x, z, impacts, canopy).build();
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
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        private static final Block ORANGE = Blocks.DYED_TERRACOTTA.orange();
        private static final List<Block> BANDS = List.of(Blocks.RED_SANDSTONE, ORANGE, Blocks.TERRACOTTA,
                Blocks.TERRACOTTA, Blocks.DYED_TERRACOTTA.brown(), ORANGE, Blocks.RED_SANDSTONE, Blocks.SANDSTONE);

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalSavannaDesign d;
        private final BoundingBox box;
        private final int x;
        private final int z;
        private final int s;
        private final int a;
        private final List<WaterfallEffects.Impact> impacts;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalSavannaDesign design, BoundingBox box, int x, int z,
               List<WaterfallEffects.Impact> impacts, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.d = design;
            this.box = box;
            this.x = x;
            this.z = z;
            this.s = d.across(x, z);
            this.a = d.along(x, z);
            this.impacts = impacts;
        }

        void build() {
            var reach = d.water(s, a);
            int adjacent = d.neighboringWater(s, a, -1);
            double blend = d.blend(s, a);
            if (reach == null && adjacent < 0 && (blend == 0 || a > d.oppositeWall(s) + 17)) return;

            int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1 - d.pool();
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 - d.pool();
            if (reach != null) {
                river(reach, adjacent, ground, surface);
                return;
            }
            int island = d.island(s, a);
            int rock = d.boulder(s, a);
            if (island == 0 && rock == 0 && adjacent < 0 && ground < 0) return;
            int cap = landHeight(ground, adjacent, island, rock, blend);
            if (cap == ground && adjacent < 0 && island == 0 && rock == 0) return;
            int bottom = adjacent >= 0 || island > 0 || rock > 0
                    ? Math.min(-12, ground - 1) : Math.min(ground - 1, cap - 4);
            int seam = d.band(s, a, 0);
            boolean turf = cap > 4 && adjacent < 0 && rock == 0
                    && (island == 0 || a < d.upperLip(s) - 4) && d.roll(s / 3, a / 3, 11) < 9;
            for (int y = Math.max(bottom, -FOOT); y <= Math.min(Math.max(cap, surface) + 1, box.maxY() - d.pool()); y++) {
                if (y > cap) {
                    set(y, AIR);
                } else if (y == cap && turf) {
                    set(y, Blocks.GRASS_BLOCK.defaultBlockState());
                } else if (y >= cap - 2 && turf) {
                    set(y, Blocks.COARSE_DIRT.defaultBlockState());
                } else if (adjacent >= 0 || island > 0 || rock > 0 || y >= Math.min(ground, cap) - 4 || !get(y).isSolidRender()) {
                    set(y, stone(y, seam, rock > 0));
                }
            }
            if (turf && d.roll(s, a, 13) < 4 && get(cap + 1).isAir()) {
                set(cap + 1, (d.roll(s, a, 7) < 4 ? Blocks.SHORT_GRASS : Blocks.SHORT_DRY_GRASS).defaultBlockState());
            }
        }

        private int landHeight(int ground, int adjacent, int island, int rock, double blend) {
            if (island > 0 || rock > 0) return Math.max(adjacent, Math.max(island, rock));
            int rim = d.rim(s);
            int cap = ground;
            if (a < rim + 8) {
                double shoulder = Math.clamp((rim + 8 - a) / 21.0, 0, 1);
                shoulder *= shoulder * (3 - 2 * shoulder);
                cap = (int) Math.round(ground + (d.plateau(s, a) - ground) * blend * shoulder);
            } else if (a > d.oppositeWall(s)) {
                // This bank rises toward the untouched hillside rather than making a level retaining wall.
                int distance = a - d.oppositeWall(s);
                double ledges = 3.1 * TerrainBlend.bedding(d.seed(), s, a, distance * 2);
                int wall = (int) Math.round(4 + distance * 2.6 + ledges + d.roll(s / 3, a / 3, 4));
                double toe = TerrainBlend.falloff(d.seed(), s, a, (17 - distance) / 12.0);
                cap = TerrainBlend.height(ground, Math.min(wall, ground + 7), toe);
            }
            if (adjacent >= 0) return Math.clamp(cap, adjacent + 1, adjacent + (adjacent == 0 ? 8 : 5));
            for (int distance = 2; distance <= 7; distance++) {
                int near = -1;
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    var water = d.water(s + distance * direction.getStepX(), a + distance * direction.getStepZ());
                    if (water != null) near = Math.max(near, water.top());
                }
                if (near < 0) continue;
                int ramp = near + 3 + 3 * distance;
                cap = Math.min(cap, ramp);
                break;
            }
            if (s > LAST_LANE + 6 && a >= rim + 8) {
                return (int) Math.round(ground + (cap - ground) * blend);
            }
            return cap;
        }

        private void river(ColossalSavannaDesign.Reach reach, int adjacent, int ground, int surface) {
            int incoming = Math.max(adjacent, reach.top());
            int bed = reach.bed();
            int seal = Math.max(-FOOT, Math.min(ground - 1, bed - 5));
            int seam = d.band(s, a, 0);
            for (int y = seal; y <= Math.min(box.maxY() - d.pool(), Math.max(surface, incoming) + 1); y++) {
                if (y <= bed) {
                    if (y == bed && reach.top() == 0 && d.roll(s / 2, a / 3, 7) < 3) {
                        set(y, Blocks.TUFF.defaultBlockState());
                    } else if (y == bed && reach.top() == d.rise() && d.roll(s / 3, a / 3, 7) < 2) {
                        set(y, Blocks.CLAY.defaultBlockState());
                    } else if (y >= bed - 5 || !get(y).isSolidRender()) {
                        set(y, stone(y, seam, false));
                    }
                } else if (y <= reach.top()) {
                    set(y, WATER);
                } else if (y <= incoming) {
                    set(y, FALL);
                } else {
                    set(y, AIR);
                }
            }
            int drop = incoming - reach.top();
            if (drop >= 6 && s >= FIRST_LANE && s <= LAST_LANE
                    && Math.floorMod(s + 48, 7) == 0
                    && (a == d.upperLip(s) || a == d.rim(s) || a == d.lowerLip(s))) {
                impacts.add(new WaterfallEffects.Impact(d.at(s, a, reach.top() + 1), 6, drop, d.down()));
            }
        }

        private BlockState stone(int y, int seam, boolean boulder) {
            int group = d.band(s, a, y);
            int fraction = d.roll(Math.floorDiv(s, 6) + group, Math.floorDiv(a, 7) + seam, 13);
            if (boulder) {
                return (fraction < 5 ? Blocks.COBBLESTONE : fraction < 9 ? Blocks.TUFF : Blocks.RED_SANDSTONE)
                        .defaultBlockState();
            }
            if (fraction == 0) return Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState();
            return BANDS.get(Math.floorMod(group, BANDS.size())).defaultBlockState();
        }

        private BlockState get(int y) {
            return level.getBlockState(pos.set(x, d.pool() + y, z));
        }

        private void set(int y, BlockState state) {
            pos.set(x, d.pool() + y, z);
            if (!box.isInside(pos) || !level.isInsideBuildHeight(pos)) return;
            canopy.note(pos, state);
            if (level.getBlockState(pos).equals(state)) return;
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (state == FALL) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }
}
