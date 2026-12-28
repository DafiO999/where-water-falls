package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.List;
import java.util.Optional;

/**
 * What the waterfalls before 1.0.0 registered, kept so old worlds, commands and datapacks still load. The colossal
 * structures no longer start anywhere, and the pieces old worlds saved place nothing, so a site left unfinished stops
 * at the chunks already generated. The old features place a short watercourse in their theme where they are placed,
 * so {@code /place feature} with an old ID still makes something.
 */
final class LegacyWaterfalls {
    private static final String[] STRUCTURES = {
            "colossal_falls", "colossal_coastal_cliff", "colossal_savanna_terraces", "colossal_sandstone_canyon",
            "colossal_alpine_cascade", "colossal_cloud_forest_veil", "colossal_basalt_amphitheater",
            "colossal_glacier_meltwater", "colossal_limestone_cavern"
    };

    /** How far a course placed by an old feature may run, by the size of the old design. */
    private static final int SMALL = 64;
    private static final int NORMAL = 96;
    private static final int LARGE = 128;
    private static final int GIANT = 160;

    /**
     * Water columns of old cloud forest veils that trees of neighbouring chunks may have grown into; an old world can
     * hold chunks next to one that have not loaded since.
     */
    private static final WaterfallPlatform.Attachment<List<WaterColumn>> WATER_COLUMNS = WaterfallPlatform.attachment(
            "cloud_forest_water_columns", WaterColumn.CODEC.listOf());
    private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");

    private LegacyWaterfalls() {}

    static void register() {
        for (Design design : Design.values()) {
            WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE, id(design.id), design.codec);
        }
        for (String path : STRUCTURES) {
            WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE, id(path), Site.newType());
            WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE, id(path), Piece.newType());
        }
        WaterfallPlatform.register(BuiltInRegistries.PLACEMENT_MODIFIER_TYPE, id("waterfall_spacing"),
                WaterfallSpacing.CODEC);
        WaterfallPlatform.onChunkLoad(LegacyWaterfalls::clearLateVegetation, WATER_COLUMNS);
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, path);
    }

    /** The old feature types, each with the theme its courses now take; null takes the land's. */
    enum Design {
        SPRING("spring_waterfall", null),
        SCULPTED("sculpted_fall", WatercourseTheme.TEMPERATE),
        ALPINE("alpine_cascade", WatercourseTheme.ALPINE),
        SANDSTONE("sandstone_canyon", WatercourseTheme.SANDSTONE),
        CLOUD_FOREST("cloud_forest_veil", WatercourseTheme.CLOUD_FOREST),
        BASALT("basalt_amphitheater", WatercourseTheme.BASALT),
        GLACIER("glacier_meltwater", WatercourseTheme.GLACIER),
        COASTAL("coastal_cliff", WatercourseTheme.COASTAL),
        CAVERN("limestone_cavern", WatercourseTheme.CAVERN),
        SAVANNA("savanna_terraces", WatercourseTheme.SAVANNA);

        final String id;
        final WatercourseTheme theme;
        final MapCodec<Fall> codec;

        Design(String id, WatercourseTheme theme) {
            this.id = id;
            this.theme = theme;
            this.codec = codec(this);
        }

        /** Reads the settings the old features had: a spring's shape, and a sculpted fall's lip and size. */
        private static MapCodec<Fall> codec(Design design) {
            return switch (design.id) {
                case "spring_waterfall" -> Codec.STRING.optionalFieldOf("shape", "large").xmap(
                        shape -> new Fall(design, null, shape.equals("hillside") ? SMALL : LARGE),
                        fall -> fall.length() == SMALL ? "hillside" : "large");
                case "sculpted_fall" -> RecordCodecBuilder.mapCodec(instance -> instance.group(
                        Codec.STRING.optionalFieldOf("lip", "concave").forGetter(fall -> lip(fall.favoured())),
                        Codec.BOOL.optionalFieldOf("giant", false).forGetter(fall -> fall.length() == GIANT)
                ).apply(instance, (lip, giant) -> new Fall(design, style(lip), giant ? GIANT : NORMAL)));
                default -> MapCodec.unit(new Fall(design, null, NORMAL));
            };
        }

        /** The style of fall a sculpted fall's lip now asks for. */
        private static WatercourseShape.Style style(String lip) {
            return switch (lip) {
                case "straight" -> WatercourseShape.Style.CURTAIN;
                case "convex" -> WatercourseShape.Style.FAN;
                default -> WatercourseShape.Style.HORSESHOE;
            };
        }

        private static String lip(WatercourseShape.Style style) {
            return style == WatercourseShape.Style.CURTAIN ? "straight"
                    : style == WatercourseShape.Style.FAN ? "convex" : "concave";
        }
    }

    /**
     * An old feature: it places a short course in its design's theme, starting on high ground near where it is placed.
     * During world generation it places nothing, since courses there are planned.
     */
    record Fall(Design design, WatercourseShape.Style favoured, int length) implements Feature {
        @Override
        public MapCodec<Fall> codec() {
            return design.codec;
        }

        @Override
        public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
            if (!(level instanceof ServerLevel server) || !server.dimension().equals(Level.OVERWORLD)) return false;
            WatercoursePlanner planner = WatercoursePlanner.of(server);
            Optional<WatercourseShape> shape = planner.sketch(origin.getX(), origin.getZ(), length)
                    .map(course -> WatercourseShape.build(course, planner.terrain(), course.nodes().getLast().level(), null,
                            new WatercourseShape.Sketch(design.theme, favoured)));
            if (shape.isEmpty() || !WatercourseFeature.carveNow(server, shape.get())) return false;
            if (LOG_PLACEMENTS) {
                Watercourse course = shape.get().course;
                LOGGER.info("Placed a {} course from {} {} {} to {} {} {}", design.id, course.source().x(),
                        course.source().y(), course.source().z(), course.outlet().x(), course.outlet().y(),
                        course.outlet().z());
            }
            return true;
        }
    }

    /** An old colossal structure. It finds no place to start, so it only stands for the starts old worlds saved. */
    static final class Site extends Structure {
        private final StructureType<Site> type;

        private Site(StructureSettings settings, StructureType<Site> type) {
            super(settings);
            this.type = type;
        }

        /** A structure type of its own for each old structure, as each had. */
        @SuppressWarnings("unchecked")
        static StructureType<Site> newType() {
            StructureType<Site>[] type = new StructureType[1];
            MapCodec<Site> codec = simpleCodec(settings -> new Site(settings, type[0]));
            type[0] = () -> codec;
            return type[0];
        }

        @Override
        public StructureType<?> type() {
            return type;
        }

        @Override
        protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
            return Optional.empty();
        }
    }

    /** A piece of an old colossal structure, loaded from an old world. It places nothing. */
    static final class Piece extends StructurePiece {
        private Piece(StructurePieceType type, CompoundTag tag) {
            super(type, tag);
        }

        static StructurePieceType newType() {
            StructurePieceType[] type = new StructurePieceType[1];
            type[0] = (context, tag) -> new Piece(type[0], tag);
            return type[0];
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
                                RandomSource random, BoundingBox box, ChunkPos chunk, BlockPos pivot) {}
    }

    private record WaterColumn(BlockPos bottom, int top, int incoming, int ceiling) {
        private static final Codec<WaterColumn> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("bottom").forGetter(WaterColumn::bottom),
                Codec.INT.fieldOf("top").forGetter(WaterColumn::top),
                Codec.INT.fieldOf("incoming").forGetter(WaterColumn::incoming),
                Codec.INT.fieldOf("ceiling").forGetter(WaterColumn::ceiling)
        ).apply(instance, WaterColumn::new));
    }

    /** Puts back the water of an old cloud forest veil where trees of neighbouring chunks grew into it. */
    private static void clearLateVegetation(ServerLevel level, LevelChunk chunk) {
        List<WaterColumn> columns = WATER_COLUMNS.get(chunk);
        if (columns == null) return;
        for (WaterColumn column : columns) {
            BlockPos bottom = column.bottom();
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, bottom.getX() & 15, bottom.getZ() & 15);
            BlockPos.MutableBlockPos pos = bottom.mutable();
            for (int y = bottom.getY(); y <= Math.min(top, column.ceiling()); y++) {
                pos.setY(y);
                BlockState old = chunk.getBlockState(pos);
                if (!old.is(BlockTags.LOGS) && !old.is(BlockTags.LEAVES) && !old.is(Blocks.BAMBOO)
                        && !old.is(Blocks.BAMBOO_SAPLING)) {
                    continue;
                }
                BlockState state = y <= column.top() ? Blocks.WATER.defaultBlockState()
                        : y <= column.incoming() ? FALL : Blocks.AIR.defaultBlockState();
                // Liquid placement callbacks can request adjacent full chunks while this one is still loading.
                chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE);
                if (!state.isAir()) {
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(state.getFluidState().getType(),
                            pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
                }
            }
        }
        WATER_COLUMNS.remove(chunk);
    }
}
