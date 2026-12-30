package wherewaterfalls;

import net.fabricmc.loader.api.FabricLoader;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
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
    private WaterfallPlatform() {}

    static <T> void register(Registry<T> registry, Identifier id, T entry) {
        Registry.register(registry, id, entry);
    }

    /** Adds a watercourse feature after lakes and before structures, trees and plants. */
    static void addWatercourse(String path) {
        BiomeModifications.addFeature(BiomeSelectors.foundInOverworld(), GenerationStep.Decoration.LOCAL_MODIFICATIONS,
                ResourceKey.create(Registries.PLACED_FEATURE, id(path)));
    }

    static <T> Attachment<T> attachment(String path, Codec<T> codec) {
        return new Attachment<>(AttachmentRegistry.createPersistent(id(path), codec));
    }

    static <T> Attachment<T> attachment(String path) {
        return new Attachment<>(AttachmentRegistry.create(id(path)));
    }

    /** Runs an action when a complete chunk loads: only chunks carrying the attachment, or every chunk for null. */
    static void onChunkLoad(BiConsumer<ServerLevel, LevelChunk> action, Attachment<?> attachment) {
        Map<ServerLevel, Queue<LevelChunk>> pending = new ConcurrentHashMap<>();
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
            if (attachment == null || attachment.get(chunk) != null) {
                pending.computeIfAbsent(level, unused -> new ConcurrentLinkedQueue<>()).add(chunk);
            }
        });
        // A chunk fires its load event before the level hands it out, so it and its neighbours are only all there
        // to check from the end of the tick.
        afterLevelTick(level -> {
            Queue<LevelChunk> chunks = pending.get(level);
            if (chunks == null) return;
            LevelChunk chunk;
            while ((chunk = chunks.poll()) != null) {
                var pos = chunk.getPos();
                if (level.getChunkSource().getChunkNow(pos.x(), pos.z()) == chunk) action.accept(level, chunk);
            }
        });
        ServerLevelEvents.UNLOAD.register((server, level) -> pending.remove(level));
    }

    static void afterLevelTick(Consumer<ServerLevel> action) {
        ServerTickEvents.END_LEVEL_TICK.register(action::accept);
    }

    /** Runs an action when a server is about to stop, while its levels can still be changed. */
    static void beforeStop(Consumer<MinecraftServer> action) {
        ServerLifecycleEvents.SERVER_STOPPING.register(action::accept);
    }

    static void registerCommands(Consumer<CommandDispatcher<CommandSourceStack>> action) {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> action.accept(dispatcher));
    }

    /** Sets up what players and the server tell each other, and hands on what players say. */
    static void registerMessages(BiConsumer<ServerPlayer, SettingsMessage> action) {
        PayloadTypeRegistry.serverboundPlay().register(SettingsMessage.TYPE, SettingsMessage.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SettingsMessage.TYPE, SettingsMessage.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(PuffMessage.TYPE, PuffMessage.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(SettingsMessage.TYPE, (message, context) -> action.accept(context.player(), message));
    }

    /** Tells a player something, unless they play without the mod. */
    static void send(ServerPlayer player, SettingsMessage message) {
        if (ServerPlayNetworking.canSend(player, SettingsMessage.TYPE)) ServerPlayNetworking.send(player, message);
    }

    /** Whether a player's game knows the mod's own particles. */
    static boolean draws(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, PuffMessage.TYPE);
    }

    /** Only for players whose game {@link #draws} them. */
    static void send(ServerPlayer player, PuffMessage message) {
        ServerPlayNetworking.send(player, message);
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

    /** Where the settings files of all mods are. */
    static Path configFolder() {
        return FabricLoader.getInstance().getConfigDir();
    }

    static boolean isLoaded(String mod) {
        return FabricLoader.getInstance().isModLoaded(mod);
    }
}
