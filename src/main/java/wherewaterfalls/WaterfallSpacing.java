package wherewaterfalls;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.AbstractSpreadingStructurePlacement.FrequencyReductionMethod;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;

import java.util.Optional;

/** Shared, seed-based spacing for all naturally placed waterfall features. */
final class WaterfallSpacing implements PlacementFilter {
    static final MapCodec<WaterfallSpacing> CODEC = MapCodec.unit(new WaterfallSpacing());
    private static final RandomSpreadStructurePlacement FEATURE_SITES =
            new RandomSpreadStructurePlacement(Vec3i.ZERO, FrequencyReductionMethod.DEFAULT, 0.5F,
                    1761421409, Optional.empty(), 6, 4, RandomSpreadType.LINEAR);
    private static final ResourceKey<StructureSet> COLOSSAL_SITES = ResourceKey.create(Registries.STRUCTURE_SET,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "colossal_waterfalls"));
    private static final WaterfallPlatform.Attachment<Boolean> CLAIMED = WaterfallPlatform.attachment(
            "waterfall_feature_site");
    // Feature generation already has structure starts available this far from its center.
    private static final int COLOSSAL_CLEARANCE = 8;

    private WaterfallSpacing() {}

    /** Records a successful placement so the remaining features leave this candidate alone. */
    static boolean claim(WorldGenLevel level, ChunkPos chunk) {
        CLAIMED.set(level.getChunk(chunk.x(), chunk.z()), true);
        return true;
    }

    @Override
    public MapCodec<WaterfallSpacing> codec() {
        return CODEC;
    }

    @Override
    public boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
        WorldGenLevel level = context.getLevel();
        ChunkPos chunk = ChunkPos.containing(pos);
        var state = level.getLevel().getChunkSource().getGeneratorState();
        if (!FEATURE_SITES.isStructureChunk(state, chunk.x(), chunk.z())) return false;
        var access = level.getChunk(chunk.x(), chunk.z());
        if (CLAIMED.getOrElse(access, false) || !WaterfallEffects.footprints(access).isEmpty()) return false;
        int x = chunk.getMiddleBlockX();
        int z = chunk.getMiddleBlockZ();
        BlockPos surface = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z), z);
        if (WaterfallBiomes.floating(level.getBiome(surface))) return false;
        return !reservesColossalSpace(level, chunk, level.getSeed());
    }

    private static boolean reservesColossalSpace(WorldGenLevel level, ChunkPos chunk, long seed) {
        if (!(level instanceof WorldGenRegion region) || !level.getLevel().structureManager().shouldGenerateStructures()) {
            return false;
        }
        var colossal = level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(COLOSSAL_SITES);
        if (!(colossal.value().placement() instanceof RandomSpreadStructurePlacement spread)) return false;

        // Grid points with no valid colossal structure should leave the nearby terrain available.
        int spacing = spread.spacing();
        int firstX = Math.floorDiv(chunk.x() - COLOSSAL_CLEARANCE, spacing);
        int lastX = Math.floorDiv(chunk.x() + COLOSSAL_CLEARANCE, spacing);
        int firstZ = Math.floorDiv(chunk.z() - COLOSSAL_CLEARANCE, spacing);
        int lastZ = Math.floorDiv(chunk.z() + COLOSSAL_CLEARANCE, spacing);
        for (int x = firstX; x <= lastX; x++) {
            for (int z = firstZ; z <= lastZ; z++) {
                ChunkPos candidate = spread.getPotentialStructureChunk(seed, x * spacing, z * spacing);
                if (chunk.getChessboardDistance(candidate) > COLOSSAL_CLEARANCE) continue;
                var starts = region.getChunk(candidate.x(), candidate.z(), ChunkStatus.STRUCTURE_STARTS, false);
                if (starts == null) continue;
                for (var entry : colossal.value().structures()) {
                    var start = starts.getStartForStructure(entry.structure().value());
                    if (start != null && start.isValid()) return true;
                }
            }
        }
        return false;
    }
}
