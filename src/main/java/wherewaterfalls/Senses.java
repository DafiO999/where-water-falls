package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import wherewaterfalls.effects.Amounts;
import wherewaterfalls.effects.Puff;
import wherewaterfalls.effects.PuffMessage;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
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

    /** What players are shown at the end of this tick. */
    private static final Map<ServerPlayer, List<Puff>> PUFFS = new HashMap<>();

    private Senses() {}

    /** Has to come after everything that shows something, so that it is sent in the same tick. */
    static void register() {
        WaterfallPlatform.afterLevelTick(level -> {
            for (ServerPlayer player : level.players()) {
                List<Puff> puffs = PUFFS.remove(player);
                boolean tells = (level.getGameTime() + player.getId()) % Amounts.EVERY == 0;
                if (puffs == null && !tells || !draws(player)) continue;
                WaterfallPlatform.send(player, new PuffMessage(puffs == null ? List.of() : puffs,
                        tells ? new Amounts((float) share(player, Setting.FOAM), (float) share(player, Setting.MIST)) : null));
            }
            PUFFS.clear();
        });
    }

    /** Whether a player's game has the mod's own particles. Everyone else gets those of the game. */
    static boolean draws(ServerPlayer player) {
        return WaterfallPlatform.draws(player);
    }

    /** Shows a player one of the mod's own particles. */
    static void puff(ServerPlayer player, Puff.Kind kind, double x, double y, double z, double dx, double dy, double dz, double size) {
        List<Puff> puffs = PUFFS.computeIfAbsent(player, unused -> new ArrayList<>());
        if (puffs.size() < PuffMessage.MOST) puffs.add(new Puff(kind, x, y, z, (float) dx, (float) dy, (float) dz, (float) size));
    }

    /** Shows one puff of steam to one player: every so many of the game's clouds are one of the mod's own, which is larger. */
    static void steam(ServerLevel level, ServerPlayer player, double x, double y, double z, double dx, double dy, double dz, double size, int clouds) {
        if (!draws(player)) show(level, player, Setting.STEAM, ParticleTypes.CLOUD, true, x, y, z, 0, dx, dy, dz, 1);
        else if (level.getRandom().nextInt(clouds) == 0 && count(player, Setting.STEAM, 1) > 0) puff(player, Puff.Kind.STEAM, x, y, z, dx, dy, dz, size);
    }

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
