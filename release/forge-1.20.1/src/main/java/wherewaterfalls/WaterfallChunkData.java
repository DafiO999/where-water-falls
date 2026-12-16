package wherewaterfalls;

import java.util.Map;

/** Waterfall data a chunk carries from generation into the world, added to every chunk by a mixin. */
public interface WaterfallChunkData {
    Map<String, Object> whereWaterFalls$data();
}
