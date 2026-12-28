package wherewaterfalls;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.List;

/** Changes the biomes of a finished chunk, which its water takes its colour from. */
final class WaterTint {
    private WaterTint() {}

    static void fill(ServerLevel level, LevelChunk chunk, BiomeResolver biomes) {
        chunk.fillBiomesFromNoise(biomes);
        chunk.markUnsaved();
        // Whoever sees the chunk already is told of it.
        level.getChunkSource().chunkMap.resendBiomesForChunks(List.of(chunk));
    }
}
