package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * How much each player sees and hears of the falls. The server makes all of it, so it is also the server that leaves out
 * what a player doesn't want: the world's settings and the player's own are multiplied. Players without the mod have none.
 */
final class Senses {
    /** How far the game itself sends particles and quiet sounds. */
    private static final double SENT = 32;
    private static final double HEARD = 16;

    /** By connection, as a player who comes back from death is another one to the game. */
    private static final Map<ServerGamePacketListenerImpl, Settings> OWN = Collections.synchronizedMap(new WeakHashMap<>());

    private Senses() {}

    /** Notes what a player chose for themself. */
    static void choose(ServerPlayer player, Settings own) {
        OWN.put(player.connection, own);
    }

    /** What a player gets of something, where 1 is what the mod does by itself. */
    static double share(ServerPlayer player, Setting kind) {
        double share = world(player.level(), kind);
        Settings own = OWN.get(player.connection);
        return own == null || share == 0 ? share : share * own.share(own(kind));
    }

    /** What a world has of something. */
    static double world(ServerLevel level, Setting kind) {
        return WorldSettings.of(level.getServer()).now().share(kind);
    }

    private static Setting own(Setting kind) {
        return switch (kind) {
            case SOUNDS -> Setting.MY_SOUNDS;
            case MIST -> Setting.MY_MIST;
            case FOAM -> Setting.MY_FOAM;
            case STEAM -> Setting.MY_STEAM;
            case DRIPS -> Setting.MY_DRIPS;
            default -> throw new IllegalArgumentException(kind + " is nothing a player chooses");
        };
    }

    /** Whether a player gets one of the particles that a world makes, for those that are placed one by one. */
    static boolean keeps(ServerPlayer player, Setting kind) {
        Settings own = OWN.get(player.connection);
        double share = own == null ? 1 : own.share(own(kind));
        return share >= 1 || player.level().getRandom().nextDouble() < share;
    }

    /** How many of some particles a player gets. What is left over of a whole one comes now and then. */
    static int count(ServerPlayer player, Setting kind, int count) {
        double share = share(player, kind);
        if (share == 1) return count;
        double wanted = count * share;
        return (int) wanted + (player.level().getRandom().nextDouble() < wanted - (int) wanted ? 1 : 0);
    }

    /** Sends particles to one player, as many as they get. */
    static void show(ServerLevel level, ServerPlayer player, Setting kind, ParticleOptions particle, boolean far, double x, double y, double z,
                     int count, double dx, double dy, double dz, double speed) {
        // None stands for a single one that flies the way it is told.
        int sent = count(player, kind, Math.max(1, count));
        for (int i = 0; count == 0 && i < sent; i++) level.sendParticles(player, particle, far, false, x, y, z, 0, dx, dy, dz, speed);
        if (count > 0 && sent > 0) level.sendParticles(player, particle, far, false, x, y, z, sent, dx, dy, dz, speed);
    }

    /** Sends particles to everyone near, as the game does. */
    static void show(ServerLevel level, Setting kind, ParticleOptions particle, double x, double y, double z, int count, double dx, double dy,
                     double dz, double speed) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) <= SENT * SENT) show(level, player, kind, particle, false, x, y, z, count, dx, dy, dz, speed);
        }
    }

    /** Plays a sound to everyone near, as the game does. */
    static void play(ServerLevel level, BlockPos pos, SoundEvent sound, SoundSource source, float volume, float pitch) {
        play(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, sound, source, volume, pitch);
    }

    static void play(ServerLevel level, double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) < Mth.square(HEARD * Math.max(1, volume))) play(player, x, y, z, sound, source, volume, pitch);
        }
    }

    /** Plays a sound to one player, as loud as they want it. */
    static void play(ServerPlayer player, double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch) {
        double share = share(player, Setting.SOUNDS);
        // Above one the volume only says how far a sound is heard, so quieter there means quieter near it as well.
        float wanted = share == 1 ? volume : (float) (Math.min(1, volume) * share);
        if (wanted <= 0.001F) return;
        player.connection.send(new ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source, x, y, z, wanted, pitch,
                player.level().getRandom().nextLong()));
    }
}
