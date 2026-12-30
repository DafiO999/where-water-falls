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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;

/**
 * Steam over the water of {@link HotSprings}, and their geysers, which erupt now and then. All of it is only seen and
 * heard: nothing here moves or hurts anyone. Each chunk remembers which of its water is hot.
 */
final class HotSpringEffects {
    /** The surface of every column of hot water in a chunk. */
    private static final WaterfallPlatform.Attachment<List<Long>> WATER =
            WaterfallPlatform.attachment("hot_water", Codec.LONG.listOf());
    private static final Codec<HotSprings.Geyser> GEYSER = RecordCodecBuilder.create(instance -> instance.group(
            BlockPos.CODEC.fieldOf("vent").forGetter(HotSprings.Geyser::vent),
            Codec.INT.fieldOf("height").forGetter(HotSprings.Geyser::height)).apply(instance, HotSprings.Geyser::new));
    private static final WaterfallPlatform.Attachment<List<HotSprings.Geyser>> GEYSERS =
            WaterfallPlatform.attachment("geysers", GEYSER.listOf());

    /** Glowing rock under the open air, where embers fly. */
    private static final WaterfallPlatform.Attachment<List<Long>> ROCK =
            WaterfallPlatform.attachment("hot_rock", Codec.LONG.listOf());

    /** How far away steam and geysers are shown. */
    private static final int STEAM_DISTANCE = 40;
    private static final int GEYSER_DISTANCE = 72;
    /** Ticks between two calls of {@link #tick}. */
    private static final int INTERVAL = 4;
    /** Wisps of steam a second over each block of hot water. */
    private static final double STEAM = 0.25;
    /** Embers a second over each glowing block, and the most in one chunk. */
    private static final double EMBERS = 0.25;
    private static final double MOST_EMBERS = 4;
    /** The most wisps a second over the water of one chunk. */
    private static final double MOST_STEAM = 14;
    /** How far below its surface water still counts as part of a pool. */
    private static final int DEEP = 6;
    /** Ticks between the first bubbles in a vent and the eruption. */
    private static final int WARNING = 40;

    private HotSpringEffects() {}

    /** Called at start-up, so chunks can be read with what is remembered here. */
    static void register() {}

    static void add(ChunkAccess chunk, List<BlockPos> water, List<HotSprings.Geyser> geysers) {
        List<Long> all = new ArrayList<>(WATER.getOrElse(chunk, List.of()));
        for (BlockPos pos : water) if (!all.contains(pos.asLong())) all.add(pos.asLong());
        WATER.set(chunk, List.copyOf(all));
        if (!geysers.isEmpty()) {
            List<HotSprings.Geyser> vents = new ArrayList<>(GEYSERS.getOrElse(chunk, List.of()));
            for (HotSprings.Geyser geyser : geysers) if (!vents.contains(geyser)) vents.add(geyser);
            GEYSERS.set(chunk, List.copyOf(vents));
        }
        chunk.markUnsaved();
    }

    static void glow(ChunkAccess chunk, List<BlockPos> rock) {
        if (rock.isEmpty()) return;
        List<Long> all = new ArrayList<>(ROCK.getOrElse(chunk, List.of()));
        for (BlockPos pos : rock) if (!all.contains(pos.asLong())) all.add(pos.asLong());
        ROCK.set(chunk, List.copyOf(all));
        chunk.markUnsaved();
    }

    /** Whether a block lies in the water of a hot spring, or right at its surface. */
    static boolean hot(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return false;
        for (long surface : WATER.getOrElse(chunk, List.of())) {
            if (BlockPos.getX(surface) == pos.getX() && BlockPos.getZ(surface) == pos.getZ()
                    && pos.getY() <= BlockPos.getY(surface) + 1 && pos.getY() >= BlockPos.getY(surface) - DEEP) {
                return true;
            }
        }
        return false;
    }

    /** The hot water and the geysers of a chunk, for the debug commands. */
    static List<Long> water(ChunkAccess chunk) {
        return WATER.getOrElse(chunk, List.of());
    }

    static List<HotSprings.Geyser> geysers(ChunkAccess chunk) {
        return GEYSERS.getOrElse(chunk, List.of());
    }

    /** Lets the hot water of a chunk near players steam, and its geysers erupt. */
    static void tick(ServerLevel level, LevelChunk chunk, long time) {
        List<Long> water = WATER.get(chunk);
        if (water == null || water.isEmpty()) return;
        steam(level, water);
        SulfurSpringEffects.tick(level, chunk);
        embers(level, ROCK.getOrElse(chunk, List.of()));
        for (HotSprings.Geyser geyser : GEYSERS.getOrElse(chunk, List.of())) erupt(level, geyser, time);
    }

    /** Small flames and smoke over glowing cracks, and now and then a spark. */
    private static void embers(ServerLevel level, List<Long> rock) {
        if (rock.isEmpty()) return;
        RandomSource random = level.getRandom();
        if (random.nextDouble() >= Math.min(MOST_EMBERS, rock.size() * EMBERS) * INTERVAL / 20) return;
        BlockPos pos = BlockPos.of(rock.get(random.nextInt(rock.size())));
        double x = pos.getX() + random.nextDouble();
        double y = pos.getY() + 1.02;
        double z = pos.getZ() + random.nextDouble();
        if (!near(level, x, y, z, STEAM_DISTANCE) || !level.getBlockState(pos).is(Blocks.MAGMA_BLOCK)
                || !level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()) {
            return;
        }
        int kind = random.nextInt(8);
        send(level, kind == 0 ? ParticleTypes.LAVA : kind < 4 ? ParticleTypes.SMALL_FLAME : ParticleTypes.SMOKE, x, y, z, 0,
                0.012, 0, STEAM_DISTANCE);
        if (kind == 0) Senses.play(level, pos, SoundEvents.LAVA_POP, SoundSource.BLOCKS, 0.2F, 0.8F);
    }

    private static void steam(ServerLevel level, List<Long> water) {
        RandomSource random = level.getRandom();
        double wanted = Math.min(MOST_STEAM, water.size() * STEAM) * INTERVAL / 20;
        int puffs = (int) wanted + (random.nextDouble() < wanted - (int) wanted ? 1 : 0);
        for (int i = 0; i < puffs; i++) {
            BlockPos surface = BlockPos.of(water.get(random.nextInt(water.size())));
            double x = surface.getX() + random.nextDouble();
            double y = surface.getY() + 1.0;
            double z = surface.getZ() + random.nextDouble();
            if (!near(level, x, y, z, STEAM_DISTANCE) || !level.getFluidState(surface).is(FluidTags.WATER)) continue;
            if (!level.getBlockState(surface.above()).getCollisionShape(level, surface.above()).isEmpty()) continue;
            // A wisp of three puffs, which rises about a block and a half before it is gone.
            for (int k = 0; k < 3; k++) {
                steam(level, 3, 1.1, x + 0.5 * (random.nextDouble() - 0.5), y + 0.15 * k, z + 0.5 * (random.nextDouble() - 0.5),
                        0.012 * (random.nextDouble() - 0.5), 0.018 + 0.03 * random.nextDouble(), 0.012 * (random.nextDouble() - 0.5),
                        STEAM_DISTANCE);
            }
            if (random.nextInt(4) != 0) continue;
            // Bubbles rise where magma lies below.
            BlockPos under = surface.below();
            while (level.getBlockState(under).is(Blocks.BUBBLE_COLUMN)) under = under.below();
            if (level.getBlockState(under).is(Blocks.MAGMA_BLOCK)) {
                Senses.show(level, Setting.STEAM, ParticleTypes.BUBBLE_POP, surface.getX() + 0.5, y, surface.getZ() + 0.5, 3, 0.25, 0.02, 0.25, 0.01);
                if (random.nextInt(3) == 0) {
                    Senses.play(level, surface, SoundEvents.BUBBLE_COLUMN_WHIRLPOOL_AMBIENT, SoundSource.BLOCKS, 0.25F, 1.3F);
                }
            }
        }
    }

    /** How long after an eruption a geyser takes to the next, in ticks: each has its own time, from about half a minute. */
    private static int period(long hash) {
        return 640 + (int) ((hash >>> 1) % 800);
    }

    /** What a geyser does at a time: 0 to 1 while it erupts, below 0 while it only bubbles, or NaN while it rests. */
    static double stage(HotSprings.Geyser geyser, long time) {
        long hash = WatercoursePlanner.mix(0x4765797365722121L, geyser.vent().getX(), geyser.vent().getZ());
        int period = period(hash);
        int lasts = 90 + (int) ((hash >>> 20) % 70);
        long at = Math.floorMod(time + (hash >>> 32) % period, (long) period);
        return at < WARNING ? (double) at / WARNING - 1 : at < WARNING + lasts ? (double) (at - WARNING) / lasts : Double.NaN;
    }

    private static void erupt(ServerLevel level, HotSprings.Geyser geyser, long time) {
        double stage = stage(geyser, time);
        if (Double.isNaN(stage)) return;
        BlockPos vent = geyser.vent();
        double x = vent.getX() + 0.5;
        double y = vent.getY() + 1.0;
        double z = vent.getZ() + 0.5;
        if (!near(level, x, y, z, GEYSER_DISTANCE) || !level.getFluidState(vent).is(FluidTags.WATER)
                || !level.getBlockState(vent.above()).getCollisionShape(level, vent.above()).isEmpty()) {
            return;
        }
        RandomSource random = level.getRandom();
        if (stage < 0) {
            Senses.show(level, Setting.STEAM, ParticleTypes.BUBBLE_POP, x, y, z, 5, 0.3, 0.05, 0.3, 0.02);
            Senses.show(level, Setting.STEAM, ParticleTypes.SPLASH, x, y, z, 5, 0.25, 0.05, 0.25, 0.05);
            if (random.nextInt(3) == 0) {
                Senses.play(level, vent, SoundEvents.BUBBLE_COLUMN_UPWARDS_AMBIENT, SoundSource.BLOCKS, 0.8F, 0.7F);
            }
            return;
        }
        // It shoots up at once and dies down slowly, in pulses.
        double strength = Math.min(1, stage * 12) * Math.min(1, (1 - stage) * 2.2) * (0.85 + 0.15 * Math.sin(time * 0.35));
        double height = Math.max(1, open(level, vent, geyser.height()) * strength);
        for (int i = 0; i < 9; i++) {
            double lean = 0.022 * height / 8;
            steam(level, 2, 0.8 + 0.08 * height, x + 0.3 * (random.nextDouble() - 0.5), y + random.nextDouble() * 0.4,
                    z + 0.3 * (random.nextDouble() - 0.5), lean * (random.nextDouble() - 0.5) * 2,
                    height * (0.03 + 0.024 * random.nextDouble()), lean * (random.nextDouble() - 0.5) * 2, GEYSER_DISTANCE);
        }
        for (int i = 0; i < 10; i++) {
            double up = height * Math.sqrt(random.nextDouble()) * 0.9;
            double wide = 0.25 + 0.09 * up;
            send(level, i % 2 == 0 ? ParticleTypes.FALLING_WATER : ParticleTypes.SPLASH, x + wide * (random.nextDouble() - 0.5) * 2,
                    y + up, z + wide * (random.nextDouble() - 0.5) * 2, 0, 0.1, 0, GEYSER_DISTANCE);
        }
        Senses.show(level, Setting.STEAM, ParticleTypes.SPLASH, x, y, z, 12, 0.7, 0.05, 0.7, 0.1);
        if (stage < 0.06) Senses.play(level, vent, SoundEvents.GENERIC_SPLASH, SoundSource.BLOCKS, 0.9F, 0.6F);
        if (random.nextInt(3) == 0) {
            Senses.play(level, vent, SoundEvents.BUBBLE_COLUMN_UPWARDS_INSIDE, SoundSource.BLOCKS, (float) (0.5 + 0.7 * strength), 0.7F);
        }
        if (random.nextInt(4) == 0) {
            Senses.play(level, vent, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, (float) (0.25 * strength), 0.5F);
        }
    }

    /** How high water can shoot up here before it meets rock. */
    private static double open(ServerLevel level, BlockPos vent, int height) {
        BlockPos.MutableBlockPos pos = vent.mutable();
        for (int up = 1; up <= height; up++) {
            if (level.getBlockState(pos.setY(vent.getY() + up)).isSolidRender()) return up - 1.0;
        }
        return height;
    }

    private static boolean near(ServerLevel level, double x, double y, double z, int distance) {
        for (ServerPlayer player : level.players()) if (player.distanceToSqr(x, y, z) <= distance * distance) return true;
        return false;
    }

    /** A puff of steam for everyone near; see {@link Senses#steam}. */
    private static void steam(ServerLevel level, int clouds, double size, double x, double y, double z, double dx, double dy, double dz, int distance) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) <= distance * distance) Senses.steam(level, player, x, y, z, dx, dy, dz, size, clouds);
        }
    }

    /** One particle with a speed of its own, for everyone near. */
    private static void send(ServerLevel level, ParticleOptions particle, double x, double y, double z, double dx, double dy,
                             double dz, int distance) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, y, z) > distance * distance) continue;
            Senses.show(level, player, Setting.STEAM, particle, true, x, y, z, 0, dx, dy, dz, 1);
        }
    }
}
