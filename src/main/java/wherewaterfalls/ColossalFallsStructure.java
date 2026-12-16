package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SpeleothemThickness;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.slf4j.Logger;
import wherewaterfalls.ColossalDesign.Kind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static wherewaterfalls.SpringWaterfallFeature.flowingWater;

/**
 * A very rare, Niagara-sized waterfall built as a structure: a huge upper lake drains over a horseshoe brink and a
 * straight side curtain separated by a wooded island, into a deep basin and a long gorge that runs out into existing
 * water. The site is chosen once from the terrain noise, then every chunk builds its share of the same design.
 */
final class ColossalFallsStructure extends Structure {
    static final MapCodec<ColossalFallsStructure> CODEC = simpleCodec(ColossalFallsStructure::new);
    static final StructureType<ColossalFallsStructure> TYPE = () -> CODEC;
    static final StructurePieceType PIECE = Piece::new;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    private static final int MIN_DROP = 22;
    private static final int MAX_DROP = 46;

    ColossalFallsStructure(StructureSettings settings) {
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
        ChunkGenerator generator = context.chunkGenerator();
        int poolY = generator.getSeaLevel() - 1;
        // Try brink positions on a grid around the chunk; the whole landform must stay within the eight-chunk
        // reach of a structure start.
        for (int ring = 0; ring <= 2; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    int x = chunk.getMiddleBlockX() + dx * 12;
                    int z = chunk.getMiddleBlockZ() + dz * 12;
                    for (int turn = 0; turn < 4; turn++) {
                        int direction = (firstDirection + turn) % 4;
                        ColossalDesign shape = new ColossalDesign(seed, x, z, direction, 0, poolY, -1);
                        int gorge = gorgeLength(context, shape);
                        if (gorge < 0) {
                            continue;
                        }
                        shape = new ColossalDesign(seed, x, z, direction, 0, poolY, gorge);
                        Integer rimY = siteRim(context, shape);
                        if (rimY == null) {
                            continue;
                        }
                        ColossalDesign design = new ColossalDesign(seed, x, z, direction, rimY, poolY, gorge);
                        if (!SiteProbe.grounded(context, new BlockPos(x, rimY, z))) {
                            continue;
                        }
                        if (LOG_PLACEMENTS) {
                            LOGGER.info("Planned colossal waterfall at {}, {}, {}: horseshoe {} blocks across, side "
                                            + "falls {} blocks, {} blocks high, gorge {} blocks, facing {}", x, rimY, z,
                                    2 * design.r + 1, design.sideWidth, design.drop(), gorge, design.forward);
                        }
                        return Optional.of(new GenerationStub(new BlockPos(x, rimY, z),
                                builder -> builder.addPiece(new Piece(design, context.heightAccessor().getMaxY()))));
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** Distance from the horseshoe tips to the first existing water downstream, or -1 if none is close enough. */
    private static int gorgeLength(GenerationContext context, ColossalDesign shape) {
        int sea = context.chunkGenerator().getSeaLevel();
        for (int length = 26; length <= 50; length += 4) {
            int a = shape.r + 2 + length;
            int wet = 0;
            for (int s = -4; s <= 4; s += 4) {
                if (floor(context, shape, s, a) < sea - 1) {
                    wet++;
                } else if (s == -4) {
                    break;
                }
            }
            if (wet >= 2) {
                return length + 6;
            }
        }
        return -1;
    }

    /**
     * Samples the terrain noise to find the lake level, or null if the ground does not suit a colossal fall: the lake
     * must sit on fairly even high ground, and the far end of the gorge must reach a river, lake or the sea.
     */
    private static Integer siteRim(GenerationContext context, ColossalDesign shape) {
        ChunkGenerator generator = context.chunkGenerator();
        int sea = generator.getSeaLevel();
        List<Integer> lake = new ArrayList<>();
        int dips = 0;
        for (int a = (int) (shape.lakeCenterA - shape.lakeRadiusA * 0.8); a <= 0; a += 7) {
            for (int s = (int) (shape.lakeCenterS - shape.lakeRadiusS * 0.8);
                 s <= shape.lakeCenterS + shape.lakeRadiusS * 0.8; s += 8) {
                if (shape.ellipse(s, a) > 0.8) {
                    continue;
                }
                int ground = floor(context, shape, s, a);
                if (ground < sea) {
                    dips++;
                    continue;
                }
                lake.add(ground);
            }
        }
        if (lake.size() < 6 || dips * 6 > lake.size()) {
            return null;
        }
        int[] heights = lake.stream().mapToInt(Integer::intValue).sorted().toArray();
        int median = heights[heights.length / 2];
        int low = heights[heights.length / 10];
        int high = heights[heights.length * 9 / 10];
        int rimY = median - 1;
        int drop = rimY - (sea - 1);
        if (drop < MIN_DROP || drop > MAX_DROP || high - low > 22 || low < rimY - 10) {
            return null;
        }
        // The cliff top beside the falls must be about as high as the lake, and the gorge must not run under a
        // mountain.
        for (int s : new int[]{-shape.r - 6, shape.sideEnd() + 6}) {
            int ground = floor(context, shape, s, shape.r / 2);
            if (ground < rimY - 10 || ground > rimY + 16) {
                return null;
            }
        }
        for (int a = shape.r + 6; a < shape.gorgeEnd - 10; a += 10) {
            if (floor(context, shape, 0, a) > rimY + 12) {
                return null;
            }
        }
        return rimY;
    }

    private static int floor(GenerationContext context, ColossalDesign shape, int s, int a) {
        return context.chunkGenerator().getBaseHeight(shape.worldX(s, a), shape.worldZ(s, a),
                Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState()) - 1;
    }

    // ==================================================================================================================

    static final class Piece extends StructurePiece {
        private final ColossalDesign design;

        Piece(ColossalDesign design, int maxY) {
            super(PIECE, 0, box(design, maxY));
            this.design = design;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE, tag);
            design = new ColossalDesign(tag.getLongOr("seed", 0), tag.getIntOr("x", 0), tag.getIntOr("z", 0),
                    tag.getIntOr("dir", 0), tag.getIntOr("rim", 100), tag.getIntOr("pool", 62),
                    tag.getIntOr("gorge", 46));
        }

        private static BoundingBox box(ColossalDesign design, int maxY) {
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
            for (int s : new int[]{design.sMin, design.sMax}) {
                for (int a : new int[]{design.aMin, design.aMax}) {
                    minX = Math.min(minX, design.worldX(s, a));
                    maxX = Math.max(maxX, design.worldX(s, a));
                    minZ = Math.min(minZ, design.worldZ(s, a));
                    maxZ = Math.max(maxZ, design.worldZ(s, a));
                }
            }
            return new BoundingBox(minX, design.poolY - 16, minZ, maxX, Math.min(maxY, design.rimY + 64), maxZ);
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("seed", design.seed);
            tag.putInt("x", design.originX);
            tag.putInt("z", design.originZ);
            tag.putInt("dir", design.forward.get2DDataValue());
            tag.putInt("rim", design.rimY);
            tag.putInt("pool", design.poolY);
            tag.putInt("gorge", design.gorgeEnd - design.r - 2);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox chunkBox, ChunkPos chunkPos, BlockPos pivot) {
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            var canopy = new WaterfallCanopy.Recorder();
            for (int x = Math.max(chunkBox.minX(), boundingBox.minX()); x <= Math.min(chunkBox.maxX(), boundingBox.maxX()); x++) {
                for (int z = Math.max(chunkBox.minZ(), boundingBox.minZ()); z <= Math.min(chunkBox.maxZ(), boundingBox.maxZ()); z++) {
                    new Column(level, design, chunkBox, x, z, impacts, canopy).build();
                }
            }
            WaterfallEffects.addImpacts(level.getChunk(chunkPos.x(), chunkPos.z()), impacts);
            var access = level.getChunk(chunkPos.x(), chunkPos.z());
            WaterfallEffects.addFootprint(access, boundingBox);
            canopy.commit(level, access);
        }
    }

    // ==================================================================================================================

    /** Builds one column of the landform from the design and the natural ground already there. */
    private static final class Column {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState WATER = Blocks.WATER.defaultBlockState();
        private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();

        private final WorldGenLevel level;
        private final WaterfallCanopy.Recorder canopy;
        private final ColossalDesign d;
        private final BoundingBox chunkBox;
        private final int x;
        private final int z;
        private final int s;
        private final int a;
        private final List<WaterfallEffects.Impact> impacts;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        Column(WorldGenLevel level, ColossalDesign design, BoundingBox chunkBox, int x, int z,
               List<WaterfallEffects.Impact> impacts, WaterfallCanopy.Recorder canopy) {
            this.level = level;
            this.canopy = canopy;
            this.d = design;
            this.chunkBox = chunkBox;
            this.x = x;
            this.z = z;
            int[] local = design.local(x, z);
            this.s = local[0];
            this.a = local[1];
            this.impacts = impacts;
        }

        private void set(int y, BlockState state) {
            pos.set(x, y, z);
            if (chunkBox.isInside(pos) && y > level.getMinY() && y < level.getMaxY()) {
                canopy.note(pos, state);
                level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            }
        }

        private BlockState get(int y) {
            return level.getBlockState(pos.set(x, y, z));
        }

        void build() {
            Kind kind = d.kind(s, a);
            if (kind == Kind.OUTSIDE) {
                return;
            }
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
            int ground = surface;
            boolean naturalWater = false;
            while (ground > level.getMinY() + 1) {
                BlockState state = get(ground);
                if (!state.getFluidState().isEmpty()) {
                    naturalWater = true;
                } else if (SculptedFallFeature.isGround(state)) {
                    break;
                }
                ground--;
            }
            switch (kind) {
                case UPPER -> upper(ground);
                case LOW -> low(surface);
                case RIB -> solidColumn(d.rimY + 1, d.poolY - 12, surface, true);
                case ISLAND -> land(d.rimY + 2 + (int) Math.round(d.noise(s * 0.2, a * 0.2) * 2),
                        d.distanceTo(s, a, Kind.LOW, 2) <= 2 ? d.poolY - 12 : d.rimY - 8, surface);
                case ISLET -> land(d.rimY + 1 + (int) Math.round(d.noise(s * 0.3, a * 0.3)), d.rimY - 8, surface);
                case PLATEAU -> plateau(ground, surface, naturalWater);
                default -> { }
            }
        }

        // ------------------------------------------------------------------ upper lake

        private void upper(int ground) {
            int toLow = d.distanceTo(s, a, Kind.LOW, 4);
            boolean lip = d.touches(s, a, Kind.LOW);
            int depth;
            if (lip) {
                depth = 1;
            } else if (toLow <= 3) {
                depth = 2;
            } else if (d.inLake(s, a)) {
                depth = Math.clamp(2 + Math.round(5 * (1 - d.ellipse(s, a)) + (d.noise(s * 0.3, a * 0.3) - 0.5) * 2),
                        2, 7);
            } else {
                depth = 3;
            }
            int bed = d.rimY - depth;
            clearAbove(d.rimY, d.rimY + 40);
            for (int y = bed + 1; y <= d.rimY; y++) {
                set(y, WATER);
            }
            boolean cave = !lip && toLow >= 2 && toLow <= 4 && Math.abs(s) <= Math.max(4, d.r * 0.35)
                    && a < d.brink(s) && d.drop() >= 16;
            boolean recess = lip && d.drop() >= 12;
            // Where the lake reaches over a dip, the rock beneath it is built up from the natural ground.
            int bottom = lip || cave ? d.poolY - 12 : Math.min(bed - 5, ground);
            for (int y = bottom; y <= bed; y++) {
                boolean open = (recess && y >= d.poolY + 1 && y <= d.rimY - 3)
                        || (cave && y >= d.poolY + 1 && y <= d.poolY + 5);
                if (open) {
                    set(y, AIR);
                    continue;
                }
                if (y == bed) {
                    set(y, lip ? Blocks.STONE.defaultBlockState() : lakeBed(y));
                } else if ((recess || cave) && y == d.poolY) {
                    set(y, d.random(x, y, z) < 0.5 ? Blocks.MOSS_BLOCK.defaultBlockState()
                            : Blocks.GRAVEL.defaultBlockState());
                } else {
                    set(y, rock(y));
                }
            }
            if (cave) {
                dressCave();
            }
            if (recess) {
                // Spray-soaked rock and lichen in the hollow behind the curtain.
                for (int y = d.poolY + 1; y <= d.rimY - 3; y++) {
                    if (d.random(x, y, z + 7) < 0.06) {
                        set(y, Blocks.GLOW_LICHEN.defaultBlockState()
                                .setValue(MultifaceBlock.getFaceProperty(Direction.DOWN), true));
                    }
                }
            }
            if (!lip && depth >= 2 && toLow > 6 && d.random(x, 1, z) < 0.3) {
                set(bed + 1, Blocks.SEAGRASS.defaultBlockState());
            }
            if (!lip && toLow > 8 && d.random(x, 2, z) < 0.06) {
                set(d.rimY + 1, Blocks.LILY_PAD.defaultBlockState());
            }
        }

        private void dressCave() {
            int ceiling = d.poolY + 5;
            double roll = d.random(x, ceiling, z);
            if (roll < 0.22) {
                int length = 1 + (int) (d.random(x, 3, z) * 3);
                for (int k = 0; k < length; k++) {
                    SpeleothemThickness thickness = k == length - 1 ? SpeleothemThickness.TIP
                            : k == 0 && length >= 3 ? SpeleothemThickness.BASE : SpeleothemThickness.FRUSTUM;
                    BlockState state = Blocks.POINTED_DRIPSTONE.defaultBlockState();
                    if (state.hasProperty(BlockStateProperties.VERTICAL_DIRECTION)) {
                        state = state.setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN);
                    }
                    if (state.hasProperty(BlockStateProperties.SPELEOTHEM_THICKNESS)) {
                        state = state.setValue(BlockStateProperties.SPELEOTHEM_THICKNESS, thickness);
                    }
                    set(ceiling - k, state);
                }
                set(ceiling + 1, Blocks.DRIPSTONE_BLOCK.defaultBlockState());
            } else if (roll < 0.45) {
                set(ceiling, Blocks.GLOW_LICHEN.defaultBlockState()
                        .setValue(MultifaceBlock.getFaceProperty(Direction.UP), true));
            }
        }

        // ------------------------------------------------------------------ basin and gorge

        private void low(int surface) {
            int toUpper = d.distanceTo(s, a, Kind.UPPER, 6);
            boolean curtain = d.touches(s, a, Kind.UPPER);
            double margin = Math.min(s + d.gorgeLeft(a), d.gorgeRight(a) - s);
            int depth;
            int top;
            boolean talus = false;
            if (toUpper <= 3) {
                depth = 10;
            } else if (a <= d.r + 6) {
                depth = 7;
            } else {
                depth = 2 + (int) Math.min(5, margin / 2);
            }
            top = d.poolY - depth;
            boolean sideTalus = s >= d.sideStart() && s <= d.sideEnd() && a >= d.sideFront(s) + 2 && a <= d.sideFront(s) + 8;
            if (sideTalus && !curtain) {
                // The broken rock piled at the foot of the side falls.
                top = d.poolY - 1 + (int) Math.round(d.noise(s * 0.6, a * 0.6) * 5);
                talus = true;
            } else if (!curtain && toUpper > 2) {
                // Rock fallen from the island prow and the gorge walls piles up at their feet.
                int toIsland = d.distanceTo(s, a, Kind.ISLAND, 4);
                int toWall = d.distanceTo(s, a, Kind.PLATEAU, 2);
                if (toIsland <= 4) {
                    top = d.poolY - 1 + (int) Math.round((4.5 - toIsland) * 1.4 + d.noise(s * 0.6, a * 0.6) * 2);
                    talus = true;
                } else if (toWall <= 1 || (margin <= 1.5 && a > d.r + 4)) {
                    top = d.poolY - 1 + (int) Math.round(d.noise(s * 0.5, a * 0.5) * 3);
                    talus = true;
                }
            }
            clearAbove(Math.max(top, d.poolY), Math.max(surface, d.rimY + 2) + 4);
            for (int y = top + 1; y <= d.poolY; y++) {
                set(y, WATER);
            }
            for (int y = d.poolY - 16; y <= top; y++) {
                if (y == top) {
                    set(y, talus ? boulder(y) : basinBed(y));
                } else {
                    set(y, rock(y));
                }
            }
            if (curtain) {
                set(d.rimY, flowingWater(7));
                for (int y = d.rimY - 1; y > d.poolY; y--) {
                    set(y, FALLING);
                }
                if (d.random(x, 0, z) < 0.16) {
                    impacts.add(new WaterfallEffects.Impact(new BlockPos(x, d.poolY + 1, z), 3,
                            Math.min(64, d.drop()), d.forward));
                }
                return;
            }
            if (talus && top >= d.poolY && d.random(x, top + 1, z) < 0.25) {
                set(top + 1, Blocks.MOSS_CARPET.defaultBlockState());
            }
            if (!talus && depth >= 2 && toUpper > 4 && d.random(x, 1, z) < 0.25) {
                set(top + 1, Blocks.SEAGRASS.defaultBlockState());
            }
            hangVines();
            shelves();
        }

        /**
         * Harder layers stand out from the wall as narrow shelves, some with moss, so the cliffs read as layered
         * rock rather than flat planes. Columns beside a curtain stay clear.
         */
        private void shelves() {
            if (!nextTo(Kind.PLATEAU) && !nextTo(Kind.ISLAND)) {
                return;
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                int[] next = d.local(x + direction.getStepX(), z + direction.getStepZ());
                if (d.kind(next[0], next[1]) == Kind.LOW && d.touches(next[0], next[1], Kind.UPPER)) {
                    return;
                }
            }
            int ceiling = a <= d.r + 2 ? d.rimY - 3 : d.poolY + 8;
            for (int y = d.poolY + 3; y <= ceiling; y++) {
                int band = d.band(y);
                if ((band == 0 || band == 3) && d.noise((x - z) * 0.35 + y * 0.13, y * 0.5 + 17) > 0.62
                        && get(y).isAir()) {
                    set(y, rock(y));
                    if (get(y + 1).isAir() && d.random(x, y, z + 11) < 0.3) {
                        set(y + 1, Blocks.MOSS_CARPET.defaultBlockState());
                    }
                }
            }
        }

        private boolean nextTo(Kind kind) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                int[] next = d.local(x + direction.getStepX(), z + direction.getStepZ());
                if (d.kind(next[0], next[1]) == kind) {
                    return true;
                }
            }
            return false;
        }

        /** Vines trail down the gorge walls near the falls, where the cliff tops are part of the design. */
        private void hangVines() {
            if (a > d.r + 10) {
                return;
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                int ns = s, na = a;
                int[] next = d.local(x + direction.getStepX(), z + direction.getStepZ());
                ns = next[0];
                na = next[1];
                Kind kind = d.kind(ns, na);
                if ((kind != Kind.PLATEAU && kind != Kind.ISLAND) || d.random(x, direction.ordinal(), z) > 0.22) {
                    continue;
                }
                int length = 3 + (int) (d.random(x, 9, z) * 8);
                BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(direction), true);
                for (int k = 0; k < length; k++) {
                    int y = d.rimY - k;
                    if (y <= d.poolY + 1) {
                        break;
                    }
                    set(y, vine);
                }
            }
        }

        // ------------------------------------------------------------------ land

        private void plateau(int ground, int surface, boolean naturalWater) {
            int toUpper = d.distanceTo(s, a, Kind.UPPER, 6);
            int toLow = d.distanceTo(s, a, Kind.LOW, 6);
            if (naturalWater && ((a > d.r + 10 && toUpper > 6) || (toUpper > 5 && toLow > 5))) {
                return; // Leave natural rivers, lakes and the sea around the landform as they are.
            }
            int top;
            int bottom;
            boolean shore = toUpper == 1;
            if (toUpper <= 5) {
                top = d.rimY + (shore ? 0 : 1) + (toUpper >= 3 ? (int) Math.round(d.noise(s * 0.25, a * 0.25)) : 0);
                bottom = toUpper <= 2 ? d.rimY - 8 : top - 5;
                if (toLow <= 2) {
                    bottom = d.poolY - 12;
                }
            } else if (toLow <= 5) {
                top = d.wallTop(a, ground);
                bottom = toLow <= 2 ? d.poolY - 12 : top - 5;
            } else {
                int far = d.farDistance(s, a, 22);
                double blend = TerrainBlend.falloff(d.seed, s, a, (22 - far) / 17.0);
                int base = a > d.r + 2 ? d.wallTop(a, ground) : d.rimY + 1;
                top = TerrainBlend.height(ground, base, blend);
                bottom = Math.min(top, ground) - 4;
                if (top == ground) {
                    return;
                }
            }
            land(top, bottom, surface);
            BlockPos above = new BlockPos(x, top + 1, z);
            if (shore && d.random(x, 5, z) < 0.22 && !d.touches(s, a, Kind.LOW)) {
                int height = 1 + (int) (d.random(x, 6, z) * 3);
                for (int k = 0; k < height; k++) {
                    set(top + 1 + k, Blocks.SUGAR_CANE.defaultBlockState());
                }
            } else if (toLow <= 2 && a <= d.r + 8 && d.random(x, 7, z) < 0.35) {
                set(top, Blocks.MOSS_BLOCK.defaultBlockState());
                if (d.random(x, 8, z) < 0.4) {
                    set(above.getY(), Blocks.MOSS_CARPET.defaultBlockState());
                }
            }
        }

        /** Solid ground up to a height with a soil cap; cliff faces toward the water become layered rock. */
        private void land(int top, int bottom, int surface) {
            clearAbove(top, Math.max(surface, top) + 4);
            // Anything beside the basin is rock right down below its floor, so no natural cave can drain it.
            if (d.distanceTo(s, a, Kind.LOW, 2) <= 2) {
                bottom = Math.min(bottom, d.poolY - 12);
            }
            // Away from the lake, the softer layers of a cliff face weather back into notches and overhangs.
            boolean erodible = !nextTo(Kind.UPPER) && !nextTo(Kind.ISLET);
            for (int y = bottom; y <= top; y++) {
                BlockState current = get(y);
                boolean face = exposed(y);
                double shelf = TerrainBlend.bedding(d.seed, s, a, y);
                if (face && erodible && y > d.poolY + 2 && y < top - 2 && (d.band(y) == 1 || d.band(y) == 2)
                        && d.noise((x + z) * 0.3 + y * 0.11, y * 0.4) + 0.48 * shelf > 0.48) {
                    set(y, AIR);
                    continue;
                }
                BlockState state;
                if (y == top && !face) {
                    state = Blocks.GRASS_BLOCK.defaultBlockState();
                } else if (y > top - 3 && !face) {
                    state = Blocks.DIRT.defaultBlockState();
                } else if (face) {
                    state = spray(y) ? moss(y) : rock(y);
                } else if (SculptedFallFeature.isGround(current) && !SculptedFallFeature.isSoft(current)) {
                    continue; // Keep the natural rock and ores inside the hill.
                } else {
                    state = rock(y);
                }
                set(y, state);
            }
        }

        private void solidColumn(int top, int bottom, int surface, boolean rock) {
            clearAbove(top, Math.max(surface, top) + 4);
            for (int y = bottom; y <= top; y++) {
                set(y, y >= top - 1 ? Blocks.STONE.defaultBlockState() : spray(y) ? moss(y) : rock(y));
            }
        }

        /** Whether this block faces open air or water in the basin, gorge or behind a curtain. */
        private boolean exposed(int y) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                int[] next = d.local(x + direction.getStepX(), z + direction.getStepZ());
                Kind kind = d.kind(next[0], next[1]);
                if (kind == Kind.LOW && y > d.poolY - 6) {
                    return true;
                }
                if (kind == Kind.UPPER && d.touches(next[0], next[1], Kind.LOW) && y <= d.rimY - 3 && y > d.poolY) {
                    return true;
                }
            }
            return false;
        }

        private boolean spray(int y) {
            return y <= d.poolY + d.drop() * 0.6 && a <= d.r + 10 && d.random(x, y, z) < 0.45;
        }

        private void clearAbove(int from, int to) {
            for (int y = from + 1; y <= to; y++) {
                BlockState state = get(y);
                if (!state.isAir()) {
                    set(y, AIR);
                }
            }
        }

        // ------------------------------------------------------------------ materials

        private BlockState rock(int y) {
            return switch (d.band(y)) {
                case 1 -> Blocks.ANDESITE.defaultBlockState();
                case 2 -> Blocks.TUFF.defaultBlockState();
                case 3 -> Blocks.CALCITE.defaultBlockState();
                default -> Blocks.STONE.defaultBlockState();
            };
        }

        private BlockState moss(int y) {
            return d.random(x, y, z + 3) < 0.6 ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                    : Blocks.MOSS_BLOCK.defaultBlockState();
        }

        private BlockState lakeBed(int y) {
            double roll = d.random(x, y, z);
            return roll < 0.4 ? Blocks.GRAVEL.defaultBlockState() : roll < 0.65 ? Blocks.SAND.defaultBlockState()
                    : roll < 0.85 ? Blocks.CLAY.defaultBlockState() : Blocks.MUD.defaultBlockState();
        }

        private BlockState basinBed(int y) {
            double roll = d.random(x, y, z);
            return roll < 0.5 ? Blocks.GRAVEL.defaultBlockState() : roll < 0.75 ? rock(y)
                    : Blocks.CLAY.defaultBlockState();
        }

        private BlockState boulder(int y) {
            double roll = d.random(x, y, z);
            return roll < 0.4 ? Blocks.MOSSY_COBBLESTONE.defaultBlockState() : roll < 0.7
                    ? Blocks.COBBLESTONE.defaultBlockState() : roll < 0.85 ? Blocks.ANDESITE.defaultBlockState()
                    : Blocks.GRAVEL.defaultBlockState();
        }
    }
}
