package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;

/**
 * Colossal sites are chosen from terrain heights alone, which report the top of a floating island or an overhanging
 * ledge as solid ground. This probe samples the terrain noise around a site and rejects it when the ground is hollow.
 */
final class SiteProbe {
    private static final int SPACING = 32;
    /** Depth below the surface that must not open into a large air gap. */
    private static final int DEPTH = 24;
    /** Air this tall under the surface means a floating shelf rather than a passing cave. */
    private static final int GAP = 6;
    /** Natural caves leave a few hollow samples; islands and overhangs leave many. */
    private static final int MAX_HOLLOW = 2;

    private SiteProbe() {}

    static boolean grounded(GenerationContext context, BlockPos site) {
        var biome = context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(site.getX()),
                QuartPos.fromBlock(site.getY()), QuartPos.fromBlock(site.getZ()));
        if (WaterfallBiomes.floating(biome)) return false;
        int hollow = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (hollow(context, site.getX() + dx * SPACING, site.getZ() + dz * SPACING) && ++hollow > MAX_HOLLOW) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hollow(GenerationContext context, int x, int z) {
        var heights = context.heightAccessor();
        NoiseColumn column = context.chunkGenerator().getBaseColumn(x, z, heights, context.randomState());
        var solid = Heightmap.Types.OCEAN_FLOOR_WG.isOpaque();
        int y = heights.getMaxY();
        while (y > heights.getMinY() && !solid.test(column.getBlock(y))) y--;
        int run = 0;
        for (int depth = 1; depth <= DEPTH && y - depth > heights.getMinY(); depth++) {
            run = column.getBlock(y - depth).isAir() ? run + 1 : 0;
            if (run >= GAP) return true;
        }
        return false;
    }
}
