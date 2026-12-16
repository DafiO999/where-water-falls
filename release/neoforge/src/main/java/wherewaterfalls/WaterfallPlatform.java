package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class WaterfallPlatform {
    private static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, WhereWaterFalls.MOD_ID);
    private static IEventBus modBus;

    private WaterfallPlatform() {}

    static void initialize(IEventBus bus) {
        modBus = bus;
        ATTACHMENTS.register(bus);
    }

    static <T> void register(Registry<T> registry, Identifier id, T entry) {
        modBus.addListener((RegisterEvent event) -> event.register(registry.key(), id, () -> entry));
    }

    static void addWaterfall(String path) {
        // NeoForge loads the ordered feature list from its Overworld biome modifier.
    }

    static <T> Attachment<T> attachment(String path, Codec<T> codec) {
        return new Attachment<>(ATTACHMENTS.register(path,
                () -> AttachmentType.<T>builder(() -> null).serialize(codec.fieldOf("value")).build()));
    }

    static <T> Attachment<T> attachment(String path) {
        return new Attachment<>(ATTACHMENTS.register(path, () -> AttachmentType.<T>builder(() -> null).build()));
    }

    static void onChunkLoad(BiConsumer<ServerLevel, LevelChunk> action, Attachment<?> attachment) {
        Map<ServerLevel, Queue<LevelChunk>> pending = new ConcurrentHashMap<>();
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level && (ChunkAccess) event.getChunk() instanceof LevelChunk chunk
                    && attachment.get(chunk) != null) {
                pending.computeIfAbsent(level, unused -> new ConcurrentLinkedQueue<>()).add(chunk);
            }
        });
        // NeoForge fires chunk load before its neighbors are safe to access.
        afterLevelTick(level -> {
            Queue<LevelChunk> chunks = pending.get(level);
            if (chunks == null) return;
            LevelChunk chunk;
            while ((chunk = chunks.poll()) != null) {
                var pos = chunk.getPos();
                if (level.getChunkSource().getChunkNow(pos.x(), pos.z()) == chunk) {
                    action.accept(level, chunk);
                }
            }
        });
        NeoForge.EVENT_BUS.addListener((LevelEvent.Unload event) -> pending.remove(event.getLevel()));
    }

    static void afterLevelTick(Consumer<ServerLevel> action) {
        NeoForge.EVENT_BUS.addListener((LevelTickEvent.Post event) -> {
            if (event.getLevel() instanceof ServerLevel level) action.accept(level);
        });
    }

    record Attachment<T>(Supplier<AttachmentType<T>> type) {
        T get(ChunkAccess chunk) {
            return chunk.getExistingData(type).orElse(null);
        }

        T getOrElse(ChunkAccess chunk, T fallback) {
            T value = get(chunk);
            return value == null ? fallback : value;
        }

        void set(ChunkAccess chunk, T value) {
            chunk.setData(type, value);
        }

        void remove(ChunkAccess chunk) {
            chunk.removeData(type);
        }
    }
}
