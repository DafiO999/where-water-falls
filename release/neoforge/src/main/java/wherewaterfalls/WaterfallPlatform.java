package wherewaterfalls;

import net.neoforged.fml.ModList;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.serialization.Codec;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.neoforged.neoforge.registries.RegisterEvent;
import wherewaterfalls.effects.PuffMessage;
import wherewaterfalls.settings.SettingsMessage;

import java.nio.file.Path;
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

    static void addWatercourse(String path) {
        // NeoForge loads watercourses from its Overworld biome modifier.
    }

    static <T> Attachment<T> attachment(String path, Codec<T> codec) {
        return new Attachment<>(ATTACHMENTS.register(path,
                () -> AttachmentType.<T>builder(() -> null).serialize(codec.fieldOf("value")).build()));
    }

    static <T> Attachment<T> attachment(String path) {
        return new Attachment<>(ATTACHMENTS.register(path, () -> AttachmentType.<T>builder(() -> null).build()));
    }

    /** Runs an action when a complete chunk loads: only chunks carrying the attachment, or every chunk for null. */
    static void onChunkLoad(BiConsumer<ServerLevel, LevelChunk> action, Attachment<?> attachment) {
        Map<ServerLevel, Queue<LevelChunk>> pending = new ConcurrentHashMap<>();
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level && (ChunkAccess) event.getChunk() instanceof LevelChunk chunk
                    && (attachment == null || attachment.get(chunk) != null)) {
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

    /** Runs an action when a server is about to stop, while its levels can still be changed. */
    static void beforeStop(Consumer<MinecraftServer> action) {
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> action.accept(event.getServer()));
    }

    static void registerCommands(Consumer<CommandDispatcher<CommandSourceStack>> action) {
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> action.accept(event.getDispatcher()));
    }

    /** Sets up what players and the server tell each other, and hands on what players say. */
    static void registerMessages(BiConsumer<ServerPlayer, SettingsMessage> action) {
        // Optional, so that players without the mod can join and players with it can go anywhere.
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar("1").optional().playBidirectional(SettingsMessage.TYPE,
                SettingsMessage.CODEC, (message, context) -> {
                    if (context.player() instanceof ServerPlayer player) action.accept(player, message);
                }));
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar("1").optional().playToClient(PuffMessage.TYPE, PuffMessage.CODEC));
    }

    /** Tells a player something, unless they play without the mod. */
    static void send(ServerPlayer player, SettingsMessage message) {
        if (player.connection.hasChannel(SettingsMessage.TYPE)) PacketDistributor.sendToPlayer(player, message);
    }

    /** Whether a player's game knows the mod's own particles. */
    static boolean draws(ServerPlayer player) {
        return player.connection.hasChannel(PuffMessage.TYPE);
    }

    /** Only for players whose game {@link #draws} them. */
    static void send(ServerPlayer player, PuffMessage message) {
        PacketDistributor.sendToPlayer(player, message);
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

    /** Where the settings files of all mods are. */
    static Path configFolder() {
        return FMLPaths.CONFIGDIR.get();
    }

    static boolean isLoaded(String mod) {
        return ModList.get().isLoaded(mod);
    }
}
