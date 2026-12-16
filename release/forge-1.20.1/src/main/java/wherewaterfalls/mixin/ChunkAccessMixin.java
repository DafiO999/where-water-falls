package wherewaterfalls.mixin;

import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import wherewaterfalls.WaterfallChunkData;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(ChunkAccess.class)
abstract class ChunkAccessMixin implements WaterfallChunkData {
    @Unique
    private final Map<String, Object> whereWaterFalls$data = new ConcurrentHashMap<>();

    @Override
    public Map<String, Object> whereWaterFalls$data() {
        return whereWaterFalls$data;
    }
}
