package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkDataEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.RegisterEvent;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class WaterfallPlatform {
    private static final String SAVE_KEY = WhereWaterFalls.MOD_ID + ":attachments";
    private static final Map<String, Codec<?>> PERSISTENT = new ConcurrentHashMap<>();
    private static IEventBus modBus;

    private WaterfallPlatform() {}

    static void initialize(IEventBus bus) {
        modBus = bus;
        MinecraftForge.EVENT_BUS.addListener(WaterfallPlatform::save);
        MinecraftForge.EVENT_BUS.addListener(WaterfallPlatform::load);
    }

    static <T> void register(Registry<T> registry, ResourceLocation id, T entry) {
        modBus.addListener((RegisterEvent event) -> event.register(registry.key(), id, () -> entry));
    }

    static void addWaterfall(String path) {
        // Forge loads the ordered feature list from its Overworld biome modifier.
    }

    static <T> Attachment<T> attachment(String path, Codec<T> codec) {
        PERSISTENT.put(path, codec);
        return new Attachment<>(path);
    }

    static <T> Attachment<T> attachment(String path) {
        return new Attachment<>(path);
    }

    static void onChunkLoad(BiConsumer<ServerLevel, LevelChunk> action, Attachment<?> attachment) {
        Map<ServerLevel, Queue<LevelChunk>> pending = new ConcurrentHashMap<>();
        MinecraftForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level && event.getChunk() instanceof LevelChunk chunk
                    && attachment.get(chunk) != null) {
                pending.computeIfAbsent(level, unused -> new ConcurrentLinkedQueue<>()).add(chunk);
            }
        });
        // Forge fires chunk load before its neighbors are safe to access.
        afterLevelTick(level -> {
            Queue<LevelChunk> chunks = pending.get(level);
            if (chunks == null) return;
            LevelChunk chunk;
            while ((chunk = chunks.poll()) != null) {
                var pos = chunk.getPos();
                if (level.getChunkSource().getChunkNow(pos.x, pos.z) == chunk) {
                    action.accept(level, chunk);
                }
            }
        });
        MinecraftForge.EVENT_BUS.addListener((LevelEvent.Unload event) -> pending.remove(event.getLevel()));
    }

    static void afterLevelTick(Consumer<ServerLevel> action) {
        MinecraftForge.EVENT_BUS.addListener((TickEvent.LevelTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END && event.level instanceof ServerLevel level) action.accept(level);
        });
    }

    private static Map<String, Object> data(ChunkAccess chunk) {
        if (chunk instanceof ImposterProtoChunk imposter) chunk = imposter.getWrapped();
        return ((WaterfallChunkData) chunk).whereWaterFalls$data();
    }

    private static void save(ChunkDataEvent.Save event) {
        CompoundTag saved = new CompoundTag();
        data(event.getChunk()).forEach((path, value) -> {
            Codec<?> codec = PERSISTENT.get(path);
            if (codec != null) encode(codec, value).ifPresent(tag -> saved.put(path, tag));
        });
        if (!saved.isEmpty()) event.getData().put(SAVE_KEY, saved);
    }

    @SuppressWarnings("unchecked")
    private static <T> java.util.Optional<Tag> encode(Codec<T> codec, Object value) {
        return codec.encodeStart(NbtOps.INSTANCE, (T) value).result();
    }

    private static void load(ChunkDataEvent.Load event) {
        if (!event.getData().contains(SAVE_KEY, Tag.TAG_COMPOUND)) return;
        CompoundTag saved = event.getData().getCompound(SAVE_KEY);
        Map<String, Object> data = data(event.getChunk());
        for (String path : saved.getAllKeys()) {
            Codec<?> codec = PERSISTENT.get(path);
            if (codec != null) {
                codec.parse(NbtOps.INSTANCE, saved.get(path)).result().ifPresent(value -> data.put(path, value));
            }
        }
    }

    record Attachment<T>(String path) {
        @SuppressWarnings("unchecked")
        T get(ChunkAccess chunk) {
            return (T) data(chunk).get(path);
        }

        T getOrElse(ChunkAccess chunk, T fallback) {
            T value = get(chunk);
            return value == null ? fallback : value;
        }

        void set(ChunkAccess chunk, T value) {
            if (value == null) remove(chunk);
            else data(chunk).put(path, value);
        }

        void remove(ChunkAccess chunk) {
            data(chunk).remove(path);
        }
    }
}
