package wherewaterfalls.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import wherewaterfalls.WaterfallChunkData;

/** Keeps the data recorded during generation when a generated chunk becomes part of the world. */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;"
            + "Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V", at = @At("TAIL"))
    private void whereWaterFalls$copyGenerationData(ServerLevel level, ProtoChunk proto,
            LevelChunk.PostLoadProcessor postLoad, CallbackInfo info) {
        ((WaterfallChunkData) this).whereWaterFalls$data().putAll(((WaterfallChunkData) proto).whereWaterFalls$data());
    }
}
