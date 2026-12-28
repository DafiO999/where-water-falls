package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.settings.Setting;

import java.util.List;

/** Lets the pools of sulfur springs boil in places. It is only seen and heard; their steam is that of all hot springs. */
final class SulfurSpringEffects {
    /** The surface of every column of water that boils in a chunk. */
    private static final WaterfallPlatform.Attachment<List<Long>> BOILS =
            WaterfallPlatform.attachment("sulfur_boils", Codec.LONG.listOf());
    private static final int DISTANCE = 32;
    /** Ticks between two calls of {@link #tick}. */
    private static final int INTERVAL = 4;
    /** Bubbles a second over each of them, and the most in one chunk. */
    private static final double BUBBLES = 0.5;
    private static final double MOST = 12;

    private SulfurSpringEffects() {}

    /** Called at start-up, so chunks can be read with what is remembered here. */
    static void register() {}

    static void add(ChunkAccess chunk, List<Long> boils) {
        if (boils.isEmpty()) return;
        BOILS.set(chunk, List.copyOf(boils));
        chunk.markUnsaved();
    }

    static void tick(ServerLevel level, LevelChunk chunk) {
        List<Long> boils = BOILS.get(chunk);
        if (boils == null || boils.isEmpty()) return;
        RandomSource random = level.getRandom();
        double wanted = Math.min(MOST, boils.size() * BUBBLES) * INTERVAL / 20;
        int count = (int) wanted + (random.nextDouble() < wanted - (int) wanted ? 1 : 0);
        for (int i = 0; i < count; i++) {
            BlockPos surface = BlockPos.of(boils.get(random.nextInt(boils.size())));
            if (!near(level, surface) || !level.getFluidState(surface).is(FluidTags.WATER) || !level.getBlockState(surface.above()).isAir()) continue;
            Senses.show(level, Setting.STEAM, ParticleTypes.BUBBLE_POP, surface.getX() + 0.5, surface.getY() + 0.95, surface.getZ() + 0.5, 4, 0.28, 0.02, 0.28, 0.01);
            if (random.nextInt(9) == 0) Senses.play(level, surface, SoundEvents.BUBBLE_COLUMN_BUBBLE_POP, SoundSource.BLOCKS, 0.5F, 0.6F);
        }
    }

    private static boolean near(ServerLevel level, BlockPos pos) {
        for (ServerPlayer player : level.players()) if (player.blockPosition().closerThan(pos, DISTANCE)) return true;
        return false;
    }
}
