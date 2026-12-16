package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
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
import java.util.List;
import java.util.Optional;

import static wherewaterfalls.ColossalCavernDesign.BACK;
import static wherewaterfalls.ColossalCavernDesign.FIRST_STREAM;
import static wherewaterfalls.ColossalCavernDesign.FOOT;
import static wherewaterfalls.ColossalCavernDesign.FRONT;
import static wherewaterfalls.ColossalCavernDesign.HALF_WIDTH;
import static wherewaterfalls.ColossalCavernDesign.HEADROOM;
import static wherewaterfalls.ColossalCavernDesign.LAST_STREAM;
import static wherewaterfalls.ColossalCavernDesign.LIP;

/** Plate 07, with a tarn on the roof of a limestone chamber and a curtain through its skylight. */
final class ColossalCavernStructure extends Structure {
    static final MapCodec<ColossalCavernStructure> CODEC = simpleCodec(ColossalCavernStructure::new);
    static final StructureType<ColossalCavernStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;
    private static final int MIN_RISE = 86;
    private static final int MAX_RISE = 98;
    private static final int BANK_BLEND = 8;

    ColossalCavernStructure(StructureSettings settings) {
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
        int turn = context.random().nextInt(4);
        for (int ring = 0; ring <= 1; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    int x = chunk.getMiddleBlockX() + dx * 16;
                    int z = chunk.getMiddleBlockZ() + dz * 16;
                    for (int i = 0; i < 4; i++) {
                        Direction down = Direction.from2DDataValue(turn + i);
                        var probe = new ColossalCavernDesign(seed, x, z, down, 0, 0, true);
                        var design = fit(context, probe);
                        if (design.isEmpty()) continue;
                        var site = design.get();
                        if (!SiteProbe.grounded(context, site.at(8, LIP - 3, site.rise()))) continue;
                        if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                            LogUtils.getLogger().info("Planned colossal limestone cavern at {}, {}, {} facing {} (drop {})",
                                    x, site.pool(), z, down, site.rise());
                        }
                        return Optional.of(new GenerationStub(site.at(8, LIP - 3, site.rise()),
                                builder -> builder.addPiece(new Piece(site))));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<ColossalCavernDesign> fit(GenerationContext context, ColossalCavernDesign probe) {
        int sea = context.chunkGenerator().getSeaLevel();
        int lip = ground(context, probe, 8, LIP - 2);
        if (lip < sea + 13) return Optional.empty();
        int head = ground(context, probe, 5, -66);
        if (head < lip - 13 || head > lip + 25) return Optional.empty();

        int crest = Math.min(lip + 5, (2 * lip + head) / 3);
        int rise = Math.clamp(crest - sea + 72, MIN_RISE, MAX_RISE);
        int pool = crest - rise;
        if (pool - FOOT <= context.heightAccessor().getMinY() + 5
                || crest + HEADROOM >= context.heightAccessor().getMaxY()) return Optional.empty();

        BlockPos rim = probe.at(8, LIP - 2, crest);
        var biome = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(rim.getX()), QuartPos.fromBlock(rim.getY()),
                QuartPos.fromBlock(rim.getZ()));
        if (biome.value().coldEnoughToSnow(rim, sea)) return Optional.empty();

        var site = new ColossalCavernDesign(probe.seed(), probe.x(), probe.z(), probe.down(), pool, rise, probe.erodedShaft());
        for (int s = -24; s <= 32; s += 7) {
            for (int a = -77; a <= -7; a += 7) {
                var reach = site.reach(s, a);
                boolean shaft = site.skylight(s, a);
                if (reach == null && !shaft) continue;
                int height = ground(context, site, s, a);
                int target = reach == null ? crest : pool + reach.top();
                if (height < Math.max(sea + 5, target - 18) || height > target + 26) return Optional.empty();
            }
        }
        for (int s = -72; s <= 72; s += 12) {
            for (int a = -48; a <= 60; a += 12) {
                var cavern = site.chamber(s, a);
                if (cavern == null || site.skylight(s, a)) continue;
                int height = ground(context, site, s, a);
                if (height < Math.max(sea + 3, pool + cavern.roof() + 11)) return Optional.empty();
            }
        }
        return Optional.of(site);
    }

    private static int ground(GenerationContext context, ColossalCavernDesign site, int s, int a) {
        return context.chunkGenerator().getBaseHeight(site.worldX(s, a), site.worldZ(s, a),
                Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState()) - 1;
    }

    static final class Piece extends StructurePiece {
        private final ColossalCavernDesign site;

        Piece(ColossalCavernDesign site) {
            super(PIECE, 0, BoundingBox.fromCorners(site.at(-HALF_WIDTH, BACK, -FOOT),
                    site.at(HALF_WIDTH, FRONT, site.rise() + HEADROOM)));
            this.site = site;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            site = new ColossalCavernDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    Direction.from2DDataValue(tag.getIntOr("dir", 0)), tag.getIntOr("pool", 0),
                    tag.getIntOr("rise", MIN_RISE), tag.getBooleanOr("eroded_shaft", false));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("seed", site.seed());
            tag.putInt("x", site.x());
            tag.putInt("z", site.z());
            tag.putInt("dir", site.down().get2DDataValue());
            tag.putInt("pool", site.pool());
            tag.putInt("rise", site.rise());
            tag.putBoolean("eroded_shaft", site.erodedShaft());
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunk, BlockPos pivot) {
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new Column(level, site, boundingBox, x, z, canopy).build(impacts);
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
        private static final BlockState CAVE_AIR = Blocks.CAVE_AIR.defaultBlockState();
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        private static final BlockState CALCITE = Blocks.CALCITE.defaultBlockState();
        private static final BlockState DRIPSTONE = Blocks.DRIPSTONE_BLOCK.defaultBlockState();
        private static final BlockState MOSS = Blocks.MOSS_BLOCK.defaultBlockState();
        private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalCavernDesign site;
        private final BoundingBox box;
        private final int x;
        private final int z;
        private final int s;
        private final int a;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalCavernDesign site, BoundingBox box, int x, int z, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.site = site;
            this.box = box;
            this.x = x;
            this.z = z;
            s = site.across(x, z);
            a = site.along(x, z);
        }

        void build(List<WaterfallEffects.Impact> impacts) {
            var chamber = site.chamber(s, a);
            int bottom = chamber == null ? 0 : chamber.floor() - 5;
            int lid = chamber == null ? 0 : chamber.roof() + 7;
            boolean shaftRim = false;
            for (Direction side : HORIZONTAL) {
                int ds = side.getStepX();
                int da = side.getStepZ();
                for (int offset = 1; offset <= 2; offset++) {
                    int sideS = s + ds * offset;
                    int sideA = a + da * offset;
                    var neighbor = site.chamber(sideS, sideA);
                    if (neighbor == null) continue;
                    bottom = Math.min(bottom, neighbor.floor() - 5);
                    lid = Math.max(lid, neighbor.roof() + 5);
                    if (offset == 1 && chamber != null) {
                        var opening = site.shaft(sideS, sideA);
                        shaftRim |= opening != null && opening.open(chamber.roof() + 1);
                    }
                }
            }

            var shaft = chamber == null && !site.erodedShaft() ? null : site.shaft(s, a);
            var reach = site.reach(s, a);
            int bankDistance = 1;
            int waterline = nearbyWater(bankDistance);
            if (reach == null) {
                while (waterline == 0 && bankDistance < BANK_BLEND - 1) {
                    waterline = nearbyWater(++bankDistance);
                }
            }
            boolean surfaceEdit = reach != null || waterline > 0;
            if (lid == 0 && !surfaceEdit && shaft == null) return;

            boolean openRim = shaft != null && shaft.open(site.rise());
            if (openRim) canopy.skylight(site.at(s, a, site.rise() + 1));
            boolean lineShaft = site.erodedShaft() && shaft != null;
            boolean fitSurface = !openRim && (shaftRim || surfaceEdit);
            int ground = lineShaft || fitSurface ? terrainHeight() : 0;
            int rockTop = shaftRim || shaft != null ? Math.max(lid, ground - 2) : lid;
            int top = shaft == null ? Math.min(rockTop, site.rise() + HEADROOM) : site.rise() + HEADROOM;
            boolean fall = site.curtain(s, a);
            for (int y = bottom; y <= top && (rockTop > 0 || shaft != null); y++) {
                boolean inShaft = shaft != null && shaft.open(y) && (chamber == null || y > chamber.floor());
                boolean inChamber = chamber != null && y > chamber.floor() && y <= chamber.roof();
                if (inShaft || inChamber) {
                    if (y <= 0) set(y, WATER);
                    else if (fall && y <= site.rise()) set(y, FALL);
                    else set(y, inShaft && (chamber == null || y >= chamber.roof()) ? AIR : CAVE_AIR);
                } else if (y <= rockTop) {
                    set(y, rock(y, chamber != null && chamber.floor() > 0 && y <= chamber.floor()));
                }
            }

            if (surfaceEdit && !openRim) shapeFeeder(reach, waterline, bankDistance, ground);
            if (chamber != null && (shaft == null || !shaft.open(chamber.roof() + 1))) {
                dressChamber(chamber, shaftRim);
            }
            if (site.erodedShaft() && shaft != null && !fall) {
                dressShaft(shaft, chamber == null ? 14 : chamber.roof() + 1);
            }

            if (fall && (s == FIRST_STREAM + 3 || s == 8 || s == LAST_STREAM - 3)) {
                impacts.add(new WaterfallEffects.Impact(site.at(s, a, 1), 7, site.rise(), site.down()));
            }
        }

        private int terrainHeight() {
            int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1 - site.pool();
            for (int y = top; y >= Math.max(-FOOT, top - 22); y--) {
                BlockState old = get(y);
                if (old.isSolidRender() && !old.is(BlockTags.LOGS) && !old.is(BlockTags.LEAVES)) return y;
            }
            return top;
        }

        private int nearbyWater(int distance) {
            int waterline = 0;
            for (Direction side : HORIZONTAL) {
                var reach = site.reach(s + side.getStepX() * distance, a + side.getStepZ() * distance);
                if (reach != null) waterline = Math.max(waterline, reach.top());
            }
            return waterline;
        }

        private void shapeFeeder(ColossalCavernDesign.Reach reach, int waterline, int distance, int ground) {
            int upperLimit = site.rise() + HEADROOM;
            if (reach != null) {
                for (int y = reach.bed() - 5; y <= reach.bed(); y++) {
                    set(y, y == reach.bed() && site.roll(s / 3, a / 3, 9) < 3 ? Blocks.CLAY.defaultBlockState() : rock(y, false));
                }
                int top = Math.max(reach.top(), waterline);
                for (int y = reach.bed() + 1; y <= upperLimit; y++) {
                    set(y, y <= reach.top() ? WATER : y <= top ? FALL : AIR);
                }
                if (a == site.brink(s) - 1) level.scheduleTick(site.at(s, a, reach.top()), Fluids.WATER, 0);
                return;
            }
            int edge = Math.clamp(ground, waterline + 1, waterline + 4);
            double blend = TerrainBlend.falloff(site.seed(), s, a, (BANK_BLEND - distance) / (BANK_BLEND - 1.0));
            int bank = TerrainBlend.height(ground, edge, blend);
            int base = distance == 1 ? Math.min(ground, waterline - 8) : Math.min(ground, bank) - 2;
            if (bank == ground && get(ground).isSolidRender()) {
                for (int y = base; y < ground; y++) {
                    if (!get(y).isSolidRender()) set(y, rock(y, false));
                }
                return;
            }
            for (int y = base; y <= upperLimit; y++) {
                if (y > bank) set(y, AIR);
                else if (y == bank) set(y, site.roll(s, a, 11) < 3 ? MOSS : Blocks.GRASS_BLOCK.defaultBlockState());
                else if (y >= bank - 2) set(y, Blocks.ROOTED_DIRT.defaultBlockState());
                else set(y, rock(y, false));
            }
        }

        private void dressShaft(ColossalCavernDesign.Shaft shaft, int bottom) {
            if (site.roll(s + 73, a - 11, 11) >= 4) return;
            for (int y = site.rise() + 12; y >= bottom; y--) {
                if (!shaft.open(y) || shaft.open(y + 1) || !get(y).isAir() || !get(y + 1).isSolidRender()) continue;
                int clearance = 1;
                int length = 3 + site.roll(s - y, a + y, 10);
                while (clearance < length && y - clearance >= bottom && get(y - clearance).isAir()) {
                    clearance++;
                }
                if (clearance < 3) continue;
                if (site.roll(s, a + 9, 5) < 3) {
                    hangVines(y, clearance);
                } else {
                    Waterscape.hangDripstone((position, state) -> set(position.getY() - site.pool(), state),
                            site.at(s, a, y), Math.min(6, clearance));
                }
                return;
            }
        }

        private void dressChamber(ColossalCavernDesign.Chamber chamber, boolean shaftRim) {
            int clearance = chamber.roof() - Math.max(1, chamber.floor());
            int spire = shaftRim ? 0 : Math.min(clearance - 3, site.spire(s, a));
            int roll = site.roll(s, a, 83);
            if (clearance >= 6) {
                for (int y = chamber.roof(); y > chamber.roof() - spire; y--) {
                    set(y, rock(y, false));
                }
                if (shaftRim && roll < 36) {
                    int length = Math.min(clearance - 2, 7 + site.roll(s + 30, a - 23, 17));
                    hangVines(chamber.roof(), length);
                } else if (spire > 0 || roll < 9) {
                    int length = Math.min(7, clearance - spire - 2);
                    Waterscape.hangDripstone((position, state) -> set(position.getY() - site.pool(), state),
                            site.at(s, a, chamber.roof() - spire), 1 + site.roll(s - 7, a + 26, length));
                } else if (roll < 19) {
                    set(chamber.roof(), lichen(Direction.UP));
                }
            }
            if (chamber.floor() >= 0 && roll < 5) {
                set(chamber.floor() + 1, roll == 0 ? lichen(Direction.DOWN) : Blocks.MOSS_CARPET.defaultBlockState());
            }
            if (chamber.floor() <= -2 && chamber.floor() >= -14 && roll < 9) {
                set(chamber.floor() + 1, Blocks.SEA_PICKLE.defaultBlockState()
                        .setValue(SeaPickleBlock.PICKLES, 1 + site.roll(s, a - 63, 4)));
            }
        }

        private void hangVines(int top, int length) {
            for (int offset = 0; offset < length; offset++) {
                Block vine = offset == length - 1 ? Blocks.CAVE_VINES : Blocks.CAVE_VINES_PLANT;
                set(top - offset, vine.defaultBlockState()
                        .setValue(BlockStateProperties.BERRIES, site.roll(s + offset, a, 11) == 0));
            }
            set(top + 1, MOSS);
        }

        private BlockState rock(int y, boolean shelf) {
            int band = site.band(s, a, y);
            int patch = site.roll(Math.floorDiv(s, 4), Math.floorDiv(a, 5) + Math.floorDiv(y, 7), 16);
            if (shelf && y >= -2) {
                return (patch < 6 ? Blocks.SANDSTONE : patch < 14 ? Blocks.SMOOTH_SANDSTONE : Blocks.DRIPSTONE_BLOCK)
                        .defaultBlockState();
            }
            if (band <= 1 || band == 2 && patch < 10 || band == 9 && patch < 7) return CALCITE;
            if (patch < 3) return Blocks.TUFF.defaultBlockState();
            if (patch < 6) return Blocks.STONE.defaultBlockState();
            return DRIPSTONE;
        }

        private BlockState get(int y) {
            return level.getBlockState(pos.set(x, site.pool() + y, z));
        }

        private void set(int y, BlockState state) {
            pos.set(x, site.pool() + y, z);
            if (y < -FOOT || y > site.rise() + HEADROOM || !box.isInside(pos)) return;
            canopy.note(pos, state);
            if (level.getBlockState(pos).equals(state)) return;
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (state == FALL) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }

        private static BlockState lichen(Direction face) {
            return Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(face), true);
        }
    }
}
