package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.List;

/** Changes the biomes of a finished chunk, which its water takes its colour from. */
final class WaterTint {
    private WaterTint() {}

    interface Paint {
        /** The new biome at a block, or null to leave the one that is there. */
        Holder<Biome> at(int x, int y, int z);
    }

    static void fill(ServerLevel level, LevelChunk chunk, Paint paint) {
        chunk.fillBiomesFromNoise((x, y, z) -> {
            Holder<Biome> painted = paint.at(x << 2, y << 2, z << 2);
            return painted == null ? chunk.getNoiseBiome(x, y, z) : painted;
        });
        chunk.markUnsaved();
        // Whoever sees the chunk already is told of it.
        level.getChunkSource().chunkMap.resendBiomesForChunks(List.of(chunk));
    }
}
