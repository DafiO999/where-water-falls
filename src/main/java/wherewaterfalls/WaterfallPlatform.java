package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.GenerationStep;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class WaterfallPlatform {
    private WaterfallPlatform() {}

    static <T> void register(Registry<T> registry, Identifier id, T entry) {
        Registry.register(registry, id, entry);
    }

    static void addWaterfall(String path) {
        BiomeModifications.addFeature(BiomeSelectors.foundInOverworld(), GenerationStep.Decoration.TOP_LAYER_MODIFICATION,
                ResourceKey.create(Registries.PLACED_FEATURE, id(path)));
    }

    static <T> Attachment<T> attachment(String path, Codec<T> codec) {
        return new Attachment<>(AttachmentRegistry.createPersistent(id(path), codec));
    }

    static <T> Attachment<T> attachment(String path) {
        return new Attachment<>(AttachmentRegistry.create(id(path)));
    }

    static void onChunkLoad(BiConsumer<ServerLevel, LevelChunk> action, Attachment<?> attachment) {
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> action.accept(level, chunk));
    }

    static void afterLevelTick(Consumer<ServerLevel> action) {
        ServerTickEvents.END_LEVEL_TICK.register(action::accept);
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, path);
    }

    record Attachment<T>(AttachmentType<T> type) {
        T get(ChunkAccess chunk) {
            return chunk.getAttached(type);
        }

        T getOrElse(ChunkAccess chunk, T fallback) {
            return chunk.getAttachedOrElse(type, fallback);
        }

        void set(ChunkAccess chunk, T value) {
            chunk.setAttached(type, value);
        }

        void remove(ChunkAccess chunk) {
            chunk.removeAttached(type);
        }
    }
}
