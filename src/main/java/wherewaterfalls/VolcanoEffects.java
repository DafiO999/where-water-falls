package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.settings.Setting;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What is seen and heard of a {@link Volcano}: a thin column of smoke over the crater that shows the way to it from afar,
 * embers and the mutter of lava at its falls, and steam where it met water.
 */
final class VolcanoEffects {
    private static final Codec<Volcano.Smoke> SMOKE = RecordCodecBuilder.create(instance -> instance.group(
            Codec.intRange(0, Volcano.Vent.values().length - 1).fieldOf("vent").forGetter(smoke -> smoke.vent().ordinal()),
            BlockPos.CODEC.fieldOf("pos").forGetter(Volcano.Smoke::pos),
            Codec.INT.fieldOf("wide").forGetter(Volcano.Smoke::wide),
            Codec.INT.fieldOf("high").forGetter(Volcano.Smoke::high)
    ).apply(instance, (vent, pos, wide, high) -> new Volcano.Smoke(Volcano.Vent.values()[vent], pos, wide, high)));
    private static final WaterfallPlatform.Attachment<List<Volcano.Smoke>> SMOKES = WaterfallPlatform.attachment("volcano_smoke", SMOKE.listOf());

    private static final int INTERVAL = 4;
    /** How far away the smoke of a crater, the embers of a fall and steam are shown. */
    private static final int PLUME_SEEN = 320;
    private static final int EMBERS_SEEN = 72;
    private static final int STEAM_SEEN = 64;

    /** Chunks with smoke in them. A volcano is rare, so there are hardly ever any. */
    private static final Map<ServerLevel, Set<Long>> CHUNKS = Collections.synchronizedMap(new WeakHashMap<>());

    private VolcanoEffects() {}

    static void register() {
        WaterfallPlatform.onChunkLoad((level, chunk) -> CHUNKS.computeIfAbsent(level, key -> ConcurrentHashMap.newKeySet())
                .add(ChunkPos.pack(chunk.getPos().x(), chunk.getPos().z())), SMOKES);
        WaterfallPlatform.afterLevelTick(VolcanoEffects::tick);
    }

    static void add(ChunkAccess chunk, List<Volcano.Smoke> smokes) {
        if (smokes.isEmpty()) return;
        SMOKES.set(chunk, List.copyOf(smokes));
        chunk.markUnsaved();
    }

    private static void tick(ServerLevel level) {
        Set<Long> chunks = CHUNKS.get(level);
        if (chunks == null || chunks.isEmpty() || level.getGameTime() % INTERVAL != 0 || level.players().isEmpty() || !level.dimension().equals(Level.OVERWORLD)) return;
        for (long key : chunks) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
            if (chunk == null) {
                chunks.remove(key);
                continue;
            }
            for (Volcano.Smoke smoke : SMOKES.getOrElse(chunk, List.of())) {
                switch (smoke.vent()) {
                    case CRATER -> crater(level, smoke);
                    case FALL -> fall(level, smoke);
                    case STEAM -> steam(level, smoke);
                }
            }
        }
    }

    private static boolean lava(ServerLevel level, BlockPos pos) {
        return LoadedChunks.holds(level, pos) && level.getFluidState(pos).is(FluidTags.LAVA);
    }

    /** Smoke that rises slowly from somewhere on the lake and drifts off, with a spark now and then and a deep rumble. */
    private static void crater(ServerLevel level, Volcano.Smoke smoke) {
        RandomSource random = level.getRandom();
        BlockPos middle = smoke.pos();
        double angle = random.nextDouble() * Math.PI * 2;
        double away = Math.sqrt(random.nextDouble()) * smoke.wide() * 0.7;
        double x = middle.getX() + 0.5 + Math.cos(angle) * away;
        double z = middle.getZ() + 0.5 + Math.sin(angle) * away;
        if (lava(level, BlockPos.containing(x, middle.getY() - 1, z))) {
            if (random.nextInt(2) == 0) {
                send(level, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, x, middle.getY() + 0.5, z, 0.006, 0.07, PLUME_SEEN);
            }
            if (random.nextInt(9) == 0) {
                send(level, ParticleTypes.LAVA, x, middle.getY() + 0.1, z, 0, 0, EMBERS_SEEN);
                play(level, SoundEvents.LAVA_POP, x, middle.getY(), z, 0.7F, 0.6F + random.nextFloat() * 0.3F);
            }
        }
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, middle.getY(), z) > 60 * 60) continue;
            Senses.show(level, player, Setting.MIST, ParticleTypes.ASH, false, player.getX(), player.getY() + 4, player.getZ(), 4, 10, 4, 10, 0);
        }
        long time = level.getGameTime() / INTERVAL + middle.hashCode();
        if (Math.floorMod(time, 29) == 0) play(level, SoundEvents.LAVA_AMBIENT, x, middle.getY(), z, 2.2F, 0.5F + random.nextFloat() * 0.1F);
        if (random.nextInt(900) == 0) play(level, SoundEvents.LIGHTNING_BOLT_THUNDER, x, middle.getY() - 10, z, 2.4F, 0.5F);
    }

    /** Smoke and embers where a fall lands. */
    private static void fall(ServerLevel level, Volcano.Smoke smoke) {
        RandomSource random = level.getRandom();
        BlockPos base = smoke.pos();
        if (!lava(level, base)) return;
        double spread = Math.min(4, 0.5 + smoke.wide() * 0.25);
        double x = base.getX() + 0.5 + (random.nextDouble() - 0.5) * 2 * spread;
        double z = base.getZ() + 0.5 + (random.nextDouble() - 0.5) * 2 * spread;
        if (random.nextInt(3) == 0) send(level, ParticleTypes.LARGE_SMOKE, x, base.getY() + 0.8, z, 0.01, 0.05, EMBERS_SEEN);
        if (random.nextInt(Math.max(4, 16 - smoke.high() / 2)) == 0) send(level, ParticleTypes.LAVA, x, base.getY() + 0.3, z, 0, 0, EMBERS_SEEN);
        long time = level.getGameTime() / INTERVAL + base.hashCode();
        int step = (int) Math.floorMod(time, 23L);
        float volume = Math.clamp(0.7F + smoke.high() * 0.05F, 0.7F, 1.8F);
        if (step == 0) play(level, SoundEvents.LAVA_AMBIENT, x, base.getY(), z, volume, 0.55F + random.nextFloat() * 0.12F);
        else if (step == 11 && smoke.high() >= 6) play(level, SoundEvents.FIRE_AMBIENT, x, base.getY(), z, volume * 0.4F, 0.5F);
    }

    /** Steam over water that is still hot. */
    private static void steam(ServerLevel level, Volcano.Smoke smoke) {
        RandomSource random = level.getRandom();
        if (random.nextInt(3) != 0) return;
        BlockPos pos = smoke.pos();
        double x = pos.getX() + 0.5 + (random.nextDouble() - 0.5) * 4;
        double z = pos.getZ() + 0.5 + (random.nextDouble() - 0.5) * 4;
        BlockPos under = BlockPos.containing(x, pos.getY() - 1, z);
        if (!LoadedChunks.holds(level, under) || !level.getFluidState(under).is(FluidTags.WATER)) return;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, pos.getY(), z) > STEAM_SEEN * STEAM_SEEN) continue;
            Senses.show(level, player, Setting.STEAM, ParticleTypes.CLOUD, true, x, pos.getY() + 0.1, z, 0, 0.012 * (random.nextDouble() - 0.5),
                    0.03 + 0.03 * random.nextDouble(), 0.012 * (random.nextDouble() - 0.5), 1);
        }
        if (random.nextInt(40) == 0) play(level, SoundEvents.LAVA_EXTINGUISH, x, pos.getY(), z, 0.25F, 0.7F + random.nextFloat() * 0.3F);
    }

    /** One particle that rises, for everyone near. */
    private static void send(ServerLevel level, ParticleOptions particle, double x, double y, double z, double drift, double rise, int distance) {
        RandomSource random = level.getRandom();
        double dx = drift * (random.nextDouble() - 0.5) * 2;
        double dz = drift * (random.nextDouble() - 0.5) * 2;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) <= (double) distance * distance) Senses.show(level, player, Setting.MIST, particle, true, x, y, z, 0, dx, rise, dz, 1);
        }
    }

    private static void play(ServerLevel level, net.minecraft.sounds.SoundEvent sound, double x, double y, double z, float volume, float pitch) {
        Senses.play(level, x, y, z, sound, SoundSource.AMBIENT, volume, pitch);
    }
}
