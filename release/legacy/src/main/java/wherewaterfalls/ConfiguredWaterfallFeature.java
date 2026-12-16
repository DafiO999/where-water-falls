package wherewaterfalls;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;

final class ConfiguredWaterfallFeature<C extends FeatureConfiguration> extends Feature<C> {
    private final Placement<C> placement;

    ConfiguredWaterfallFeature(MapCodec<C> codec, Placement<C> placement) {
        super(codec.codec());
        this.placement = placement;
    }

    public boolean place(FeaturePlaceContext<C> context) {
        return placement.place(context.config(), context.level(), context.chunkGenerator(),
                context.random(), context.origin());
    }

    interface Placement<C> {
        boolean place(C config, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin);
    }
}
