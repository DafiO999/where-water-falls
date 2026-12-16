package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.List;

final class WaterfallEffects {
    private static final int PARTICLE_INTERVAL = 4;
    private static final int EFFECT_DISTANCE = 32;
    private static final int TALL_FALL_DISTANCE = 80;
    private static final int CHUNK_RADIUS = 5;
    private static final WaterfallPlatform.Attachment<List<Impact>> IMPACTS = WaterfallPlatform.attachment(
            "waterfall_impacts", Impact.CODEC.listOf());

    // Generation-time record of what each fall reshaped, so later falls in the same chunk leave it intact.
    private static final WaterfallPlatform.Attachment<List<BoundingBox>> FOOTPRINTS = WaterfallPlatform.attachment(
            "waterfall_footprints");

    private WaterfallEffects() {}

    static List<BoundingBox> footprints(ChunkAccess chunk) {
        return FOOTPRINTS.getOrElse(chunk, List.of());
    }

    static boolean overlapsFootprint(ChunkAccess chunk, BoundingBox box) {
        return footprints(chunk).stream().anyMatch(other -> other.inflatedBy(1).intersects(box));
    }

    static void addFootprint(ChunkAccess chunk, BoundingBox box) {
        List<BoundingBox> updated = new ArrayList<>(footprints(chunk));
        updated.add(box);
        FOOTPRINTS.set(chunk, List.copyOf(updated));
    }

    static void register() {
        WaterfallPlatform.afterLevelTick(WaterfallEffects::tick);
    }

    static void addImpacts(ChunkAccess chunk, List<Impact> impacts) {
        if (impacts.isEmpty()) {
            return;
        }
        List<Impact> updated = new ArrayList<>(IMPACTS.getOrElse(chunk, List.of()));
        for (Impact impact : impacts) {
            if (!updated.contains(impact)) {
                updated.add(impact);
            }
        }
        IMPACTS.set(chunk, List.copyOf(updated));
        chunk.markUnsaved();
    }

    private static void tick(ServerLevel level) {
        long time = level.getGameTime();
        if (time % PARTICLE_INTERVAL != 0 || !level.dimension().equals(Level.OVERWORLD)
                || level.players().isEmpty()) {
            return;
        }

        LongOpenHashSet visited = new LongOpenHashSet();
        for (ServerPlayer player : level.players()) {
            ChunkPos center = player.chunkPosition();
            for (int x = center.x() - CHUNK_RADIUS; x <= center.x() + CHUNK_RADIUS; x++) {
                for (int z = center.z() - CHUNK_RADIUS; z <= center.z() + CHUNK_RADIUS; z++) {
                    if (!visited.add(ChunkPos.pack(x, z))) {
                        continue;
                    }
                    LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                    if (chunk != null) {
                        for (Impact impact : IMPACTS.getOrElse(chunk, List.of())) {
                            emit(level, impact, time);
                        }
                    }
                }
            }
        }
    }

    private static void emit(ServerLevel level, Impact impact, long time) {
        BlockPos base = impact.base();
        double x = base.getX() + 0.5;
        double y = base.getY() + 0.12;
        double z = base.getZ() + 0.5;
        boolean tall = impact.height() > 64;
        int distance = tall ? TALL_FALL_DISTANCE : EFFECT_DISTANCE;
        if (level.players().stream().noneMatch(player -> player.distanceToSqr(x, y, z)
                <= distance * distance) || !isFallingWater(level, base)
                || !isFallingWater(level, base.above())) {
            return;
        }

        double spread = 0.32 + (impact.width() - 1) * 0.24;
        boolean acrossX = impact.direction().getAxis() == Direction.Axis.Z;
        double spreadX = acrossX ? spread : 0.36;
        double spreadZ = acrossX ? 0.36 : spread;
        int splashCount = Math.min(22, 2 + impact.width() * 2 + impact.height() / 8);
        level.sendParticles(ParticleTypes.SPLASH, x, y, z, splashCount, spreadX, 0.14, spreadZ, 0.14);
        if (tall) {
            for (ServerPlayer player : level.players()) {
                if (player.distanceToSqr(x, y, z) <= TALL_FALL_DISTANCE * TALL_FALL_DISTANCE) {
                    level.sendParticles(player, ParticleTypes.CLOUD, true, false, x, y + 1.5, z, 11,
                            spreadX + 0.9, 1.2, spreadZ + 0.9, 0.065);
                }
            }
        } else if (impact.height() >= 8) {
            int mistCount = Math.min(5, 1 + impact.width() / 3 + impact.height() / 28);
            level.sendParticles(ParticleTypes.CLOUD, x, y + 0.32, z, mistCount,
                    spreadX + 0.2, 0.18, spreadZ + 0.2, 0.025);
        }
        if (Math.floorMod(time / PARTICLE_INTERVAL + base.hashCode(), 11) == 0) {
            float volume = Math.min(0.85F, 0.16F + impact.width() * 0.06F + impact.height() * 0.012F);
            float pitch = impact.height() >= 12 ? 0.8F : 1.0F;
            level.playSound(null, x, y, z, SoundEvents.WATER_AMBIENT, SoundSource.AMBIENT, volume, pitch);
        }
    }

    private static boolean isFallingWater(ServerLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        return fluid.is(FluidTags.WATER) && fluid.getValue(FlowingFluid.FALLING);
    }

    record Impact(BlockPos base, int width, int height, Direction direction) {
        private static final Codec<Impact> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("base").forGetter(Impact::base),
                Codec.intRange(1, 13).fieldOf("width").forGetter(Impact::width),
                Codec.intRange(3, 192).fieldOf("height").forGetter(Impact::height),
                Direction.CODEC.fieldOf("direction").forGetter(Impact::direction)
        ).apply(instance, Impact::new));
    }
}
