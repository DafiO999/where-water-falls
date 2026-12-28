package wherewaterfalls;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;

/**
 * The placement filter the waterfalls before 1.0.0 shared. It stays registered so their placed features still load,
 * from this mod or a datapack, but it lets nothing through: the watercourses have taken their place.
 */
final class WaterfallSpacing implements PlacementFilter {
    static final MapCodec<WaterfallSpacing> CODEC = MapCodec.unit(new WaterfallSpacing());

    private WaterfallSpacing() {}

    @Override
    public MapCodec<WaterfallSpacing> codec() {
        return CODEC;
    }

    @Override
    public boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
        return false;
    }
}
