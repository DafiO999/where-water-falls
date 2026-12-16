package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BiomeTags;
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

import static wherewaterfalls.ColossalCoastalDesign.EAST_SHELF;
import static wherewaterfalls.ColossalCoastalDesign.EAST_SIDE;
import static wherewaterfalls.ColossalCoastalDesign.FRONT;
import static wherewaterfalls.ColossalCoastalDesign.HALF_WIDTH;
import static wherewaterfalls.ColossalCoastalDesign.MAIN_SIDE;
import static wherewaterfalls.ColossalCoastalDesign.REAR;
import static wherewaterfalls.ColossalCoastalDesign.WEST_SIDE;

/** The large version of plate 06. A reservoir on a headland drains into the open ocean. */
final class ColossalCoastalStructure extends Structure {
    static final MapCodec<ColossalCoastalStructure> CODEC = simpleCodec(ColossalCoastalStructure::new);
    static final StructureType<ColossalCoastalStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final int MIN_CREST = 66;
    private static final int MAX_CREST = 86;
    private static final int FOUNDATION = 34;

    ColossalCoastalStructure(StructureSettings settings) {
        super(settings);
    }

    @Override
    public StructureType<?> type() {
        return TYPE;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        ChunkPos chunk = context.chunkPos();
        int sea = context.chunkGenerator().getSeaLevel() - 1;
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
                        ColossalCoastalDesign probe = new ColossalCoastalDesign(seed, x, z, down, sea, 0);
                        int lake = fit(context, probe);
                        if (lake == 0) continue;
                        ColossalCoastalDesign design = new ColossalCoastalDesign(seed, x, z, down, sea, lake);
                        if (!SiteProbe.grounded(context, design.at(0, -34, lake))) continue;
                        if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                            LogUtils.getLogger().info("Planned colossal coastal cliff at {}, {}, {} facing {} (main drop {}, lake {})",
                                    x, sea, z, down, design.mainCrest(), lake);
                        }
                        return Optional.of(new GenerationStub(design.at(0, -34, lake),
                                builder -> builder.addPiece(new Piece(design, context.heightAccessor().getMaxY()))));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static int fit(GenerationContext context, ColossalCoastalDesign d) {
        BlockPos offshore = d.at(0, 51, 0);
        var ocean = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(offshore.getX()),
                QuartPos.fromBlock(offshore.getY()), QuartPos.fromBlock(offshore.getZ()));
        if (!ocean.is(BiomeTags.IS_OCEAN) || ocean.value().coldEnoughToSnow(offshore, d.sea() + 1)
                || ground(context, d, 0, 51) > d.sea() - 4) return 0;

        int inland = ground(context, d, 0, -49) - d.sea();
        if (inland < 35 || inland > 109) return 0;
        for (int s : new int[]{-47, 7, 49}) {
            if (ground(context, d, s, 41) > d.sea() + 1) return 0;
        }

        int[] ground = new int[9];
        int index = 0;
        for (int s : new int[]{-23, 0, 23}) {
            for (int a : new int[]{-67, -49, -31}) {
                ground[index++] = ground(context, d, s, a) - d.sea();
            }
        }
        Arrays.sort(ground);
        int crest = Math.clamp(ground[4] + 10, MIN_CREST, MAX_CREST);
        int lake = crest + 7;
        if (ground[1] < lake - 36 || ground[7] > lake + 21 || ground[7] - ground[1] > 42
                || d.sea() + lake + 27 >= context.heightAccessor().getMaxY()) return 0;
        int shoulder = Math.max(ground(context, d, -47, -28), ground(context, d, 49, -25)) - d.sea();
        if (shoulder < lake - 32) return 0;
        return lake;
    }

    private static int ground(GenerationContext context, ColossalCoastalDesign design, int s, int a) {
        return context.chunkGenerator().getBaseHeight(design.worldX(s, a), design.worldZ(s, a),
                Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState()) - 1;
    }

    static final class Piece extends StructurePiece {
        private final ColossalCoastalDesign design;

        Piece(ColossalCoastalDesign design, int maxY) {
            super(PIECE, 0, box(design, maxY));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalCoastalDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getIntOr("sea", 62), tag.getIntOr("lake", 77));
        }

        private static BoundingBox box(ColossalCoastalDesign design, int maxY) {
            BlockPos a = design.at(-HALF_WIDTH, REAR, -FOUNDATION);
            BlockPos b = design.at(HALF_WIDTH, FRONT, Math.min(maxY - design.sea(), design.lake() + 27));
            return BoundingBox.fromCorners(a, b);
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("seed", design.seed());
            tag.putInt("x", design.x());
            tag.putInt("z", design.z());
            tag.putInt("dir", design.down().get2DDataValue());
            tag.putInt("sea", design.sea());
            tag.putInt("lake", design.lake());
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
        private static final List<Block> STRATA = List.of(Blocks.STONE, Blocks.ANDESITE, Blocks.STONE, Blocks.TUFF,
                Blocks.COBBLED_DEEPSLATE, Blocks.ANDESITE, Blocks.STONE, Blocks.CALCITE, Blocks.TUFF);

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalCoastalDesign design;
        private final BoundingBox box;
        private final int x;
        private final int z;
        private final int s;
        private final int a;
        private final List<WaterfallEffects.Impact> impacts;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalCoastalDesign design, BoundingBox box, int x, int z,
               List<WaterfallEffects.Impact> impacts, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.design = design;
            this.box = box;
            this.x = x;
            this.z = z;
            this.s = design.across(x, z);
            this.a = design.along(x, z);
            this.impacts = impacts;
        }

        void build() {
            int rim = design.rim(s);
            int stack = design.seaRock(s, a);
            double blend = design.strength(s, a);
            if (blend == 0 || a > rim + 20 && stack == 0) return;

            var reach = design.water(s, a);
            int nearWater = design.wetNeighbor(s, a);
            int fall = design.fallingTop(s, a);
            int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1 - design.sea();
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 - design.sea();
            boolean cliff = Math.abs(a - rim) <= 19;
            boolean inland = a <= rim;
            if (!cliff && stack == 0 && reach == null && nearWater == 0
                    && (top > ground + 8 || ground < 4)) return;

            if (reach == null && nearWater == 0 && fall == 0 && stack == 0 && (blend < 0.68 || a > rim + 10)) {
                blendHeadland(ground, top, rim, blend);
                return;
            }
            int cap = blendedHeight(ground, design.upperGround(s, a), blend);
            if (design.islets(s, a)) cap = design.lake() + 2 + design.roll(s / 2, a / 2, 3);
            // Set the banks from both reaches, even across chunk boundaries.
            if (inland && reach == null) cap = bankHeight(cap, nearWater);
            int retained = blendedHeight(Math.max(0, ground), 0, blend);
            int topToBuild = inland ? cap : Math.max(stack, retained);
            if (a > rim && cliff) topToBuild = Math.max(topToBuild, 15);
            if (reach != null) topToBuild = Math.max(topToBuild, Math.max(reach.top(), nearWater));
            topToBuild = Math.max(topToBuild, fall);
            int lower = cliff || stack > 0 ? Math.min(ground - 1, -11)
                    : Math.min(ground - 1, reach == null ? cap - 3 : reach.bed() - 6);
            for (int y = Math.max(box.minY() - design.sea(), lower);
                 y <= Math.min(box.maxY() - design.sea(), Math.max(top, topToBuild) + 1); y++) {
                BlockState target = block(y, rim, ground, cap, retained, stack, nearWater, fall, reach, cliff);
                if (target != null) set(y, target);
            }
            if (reach != null && reach.top() < nearWater) {
                addImpact(reach.top(), nearWater - reach.top(), rim);
            } else if (fall > 0) {
                addImpact(0, fall, rim);
            } else if (inland && reach == null && cap > 2 && design.roll(s + 2, a - 7, 11) < 3
                    && get(cap + 1).isAir() && get(cap).is(Blocks.GRASS_BLOCK)) {
                set(cap + 1, (design.roll(s, a, 7) < 3 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState());
            }
        }

        private void blendHeadland(int ground, int surface, int rim, double weight) {
            if (ground < 0) return;
            int shaped = design.upperGround(s, a);
            if (a > rim) {
                shaped = Math.min(shaped, Math.max(0, 14 - (a - rim)));
                weight *= TerrainBlend.falloff(design.seed(), s, a, (rim + 20 - a) / 12.0);
            }
            int cap = TerrainBlend.height(ground, shaped, weight);
            if (cap == ground) return;
            BlockState oldTop = get(ground);
            boolean soil = oldTop.is(Blocks.GRASS_BLOCK) || oldTop.is(Blocks.DIRT);
            for (int y = Math.min(ground + 1, cap - 1); y <= Math.max(surface, cap); y++) {
                if (y > cap) {
                    set(y, AIR);
                } else if (soil && y >= cap - 1) {
                    set(y, (y == cap ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState());
                } else if (y > ground) {
                    set(y, rock(y));
                }
            }
        }

        private BlockState block(int y, int rim, int ground, int cap, int retained, int stack,
                                 int nearWater, int fall, ColossalCoastalDesign.Reach reach, boolean cliff) {
            if (fall > 0) {
                if (y <= 0) return y >= -8 ? WATER : null;
                return y <= fall ? FALL : AIR;
            }
            if (reach != null && y > reach.bed()) {
                if (y <= reach.top()) return WATER;
                return y <= nearWater ? FALL : AIR;
            }

            int face = design.rockFace(s, y);
            boolean buttress = reach != null && (y >= reach.bed() - 5 || a > rim && design.eastLane(s));
            boolean bank = a <= rim && reach == null && nearWater > 0 && y <= nearWater;
            boolean offshoreRock = stack > 0 && y <= stack;
            if (offshoreRock || buttress || bank || y <= cap && a <= face) {
                if (reach == null && a <= rim && y >= cap - 2 && a <= face
                        && (y == cap || a < face - 1)) {
                    return (y == cap ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState();
                }
                boolean exposed = offshoreRock || a >= face - 4;
                if (reach != null && y == reach.bed() && design.roll(s / 3, a / 3, 5) == 0) {
                    return Blocks.CLAY.defaultBlockState();
                }
                if (!exposed && !buttress && !bank && y < ground - 3
                        && SculptedFallFeature.isGround(get(y)) && !SculptedFallFeature.isSoft(get(y))) {
                    return null;
                }
                if (y >= 1 && y <= 9 && (offshoreRock && y == stack || a > design.rockFace(s, y + 1))
                        && design.roll(s / 2 + y, a / 2, 8) < 4) {
                    // Mossy cobble keeps jungle bushes from growing into the falling sheet.
                    return (design.nearOutfall(s, 5) ? Blocks.MOSSY_COBBLESTONE : Blocks.MOSS_BLOCK).defaultBlockState();
                }
                return rock(y);
            }
            if (y <= 0) {
                return cliff && a > rim && y >= -9 && y <= ground && retained == 0 ? WATER : null;
            }
            return a > rim && y <= retained ? null : AIR;
        }

        private BlockState rock(int y) {
            int band = design.band(s, y);
            int variation = design.roll(Math.floorDiv(s, 7), Math.floorDiv(a, 5) + band, 17);
            if (variation < 2 && y < design.lake() - 3) return Blocks.ANDESITE.defaultBlockState();
            if (variation == 2 && y < 10) return Blocks.COBBLESTONE.defaultBlockState();
            return STRATA.get(Math.floorMod(band, STRATA.size())).defaultBlockState();
        }

        private int bankHeight(int cap, int nearWater) {
            if (nearWater > 0) return Math.clamp(cap, nearWater + 1, nearWater + 4);
            // Feather the retaining banks into the headland over several blocks.
            for (int distance = 2; distance <= 4; distance++) {
                int water = 0;
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    var neighbor = design.water(s + distance * direction.getStepX(), a + distance * direction.getStepZ());
                    if (neighbor != null) water = Math.max(water, neighbor.top());
                }
                if (water > 0) return Math.min(cap, water + 3 + distance * 2);
            }
            return cap;
        }

        private void addImpact(int landing, int drop, int rim) {
            if (drop < 8) return;
            boolean main = Math.abs(s - MAIN_SIDE) % 6 == 0 && Math.abs(s - MAIN_SIDE) <= 6 && a == rim + 1;
            boolean west = s == WEST_SIDE && a == rim + 1;
            boolean east = Math.abs(s - EAST_SIDE) <= 3 && Math.abs(s - EAST_SIDE) % 3 == 0
                    && (a == rim + 1 || a == design.eastEdge(s) + 1);
            if (main || west || east) {
                impacts.add(new WaterfallEffects.Impact(design.at(s, a, landing + 1), 6, drop, design.down()));
            }
        }

        private BlockState get(int y) {
            return level.getBlockState(pos.set(x, design.sea() + y, z));
        }

        private void set(int y, BlockState state) {
            pos.set(x, design.sea() + y, z);
            if (!box.isInside(pos) || !level.isInsideBuildHeight(pos)) return;
            canopy.note(pos, state);
            if (level.getBlockState(pos).equals(state)) return;
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (state == FALL) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }

        private static int blendedHeight(int natural, int shaped, double weight) {
            return (int) Math.round(natural + (shaped - natural) * weight);
        }
    }
}
