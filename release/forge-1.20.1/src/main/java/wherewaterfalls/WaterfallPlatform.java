package wherewaterfalls;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.serialization.Codec;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkDataEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.RegisterEvent;
import wherewaterfalls.client.ClientPlatform;
import wherewaterfalls.settings.SettingsChannel;
import wherewaterfalls.effects.PuffChannel;
import wherewaterfalls.effects.PuffMessage;
import wherewaterfalls.settings.SettingsMessage;

import java.nio.file.Path;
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

    static void addWatercourse(String path) {
        // Forge loads these from its biome modifiers.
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
                    && (attachment == null || attachment.get(chunk) != null)) {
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

    /** Runs an action when a server is about to stop, while its levels can still be changed. */
    static void beforeStop(Consumer<MinecraftServer> action) {
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> action.accept(event.getServer()));
    }

    static void registerCommands(Consumer<CommandDispatcher<CommandSourceStack>> action) {
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> action.accept(event.getDispatcher()));
    }

    /** Sets up what players and the server tell each other, and hands on what players say. */
    static void registerMessages(BiConsumer<ServerPlayer, SettingsMessage> action) {
        SettingsChannel.CHANNEL.messageBuilder(SettingsMessage.class, 0).encoder(SettingsMessage::write).decoder(SettingsMessage::read)
                .consumerMainThread((message, context) -> {
                    ServerPlayer player = context.get().getSender();
                    if (player != null) action.accept(player, message);
                    else ClientPlatform.receive(message);
                }).add();
        PuffChannel.CHANNEL.messageBuilder(PuffMessage.class, 0, NetworkDirection.PLAY_TO_CLIENT).encoder(PuffMessage::write).decoder(PuffMessage::read)
                .consumerMainThread((message, context) -> ClientPlatform.receive(message)).add();
    }

    /** Tells a player something, unless they play without the mod. */
    static void send(ServerPlayer player, SettingsMessage message) {
        if (SettingsChannel.CHANNEL.isRemotePresent(player.connection.connection)) {
            SettingsChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
        }
    }

    /** Whether a player's game knows the mod's own particles. */
    static boolean draws(ServerPlayer player) {
        return PuffChannel.CHANNEL.isRemotePresent(player.connection.connection);
    }

    /** Only for players whose game {@link #draws} them. */
    static void send(ServerPlayer player, PuffMessage message) {
        PuffChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
    }

    /** Where the settings files of all mods are. */
    static Path configFolder() {
        return FMLPaths.CONFIGDIR.get();
    }

    static boolean isLoaded(String mod) {
        return ModList.get().isLoaded(mod);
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
