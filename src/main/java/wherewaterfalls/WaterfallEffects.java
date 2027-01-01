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
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;

final class WaterfallEffects {
    private static final int PARTICLE_INTERVAL = 4;
    private static final int EFFECT_DISTANCE = 32;
    private static final int TALL_FALL_DISTANCE = 80;
    private static final int CHUNK_RADIUS = 5;
    private static final WaterfallPlatform.Attachment<List<Impact>> IMPACTS = WaterfallPlatform.attachment(
            "waterfall_impacts", Impact.CODEC.listOf());

    private WaterfallEffects() {}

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

    /** Where water lands in a chunk, as noted when the falls were made. */
    static List<Impact> impacts(ChunkAccess chunk) {
        return IMPACTS.getOrElse(chunk, List.of());
    }

    private static void tick(ServerLevel level) {
        long time = level.getGameTime();
        if (time % PARTICLE_INTERVAL != 0 || !level.dimension().equals(Level.OVERWORLD)
                || level.players().isEmpty()) {
            return;
        }

        UndergroundLife.echo(level, time);
        LongOpenHashSet visited = new LongOpenHashSet();
        List<Impact> falls = new ArrayList<>();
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
                            if (isFallingWater(level, impact.base()) && isFallingWater(level, impact.base().above())) {
                                falls.add(impact);
                            }
                        }
                        FallAnimals.outside(level, IMPACTS.getOrElse(chunk, List.of()), time);
                        UndergroundLife.tick(level, chunk, time);
                        HotSpringEffects.tick(level, chunk, time);
                    }
                }
            }
        }
        FallAnimals.along(level, time);
        if (falls.isEmpty()) return;
        for (ServerPlayer player : level.players()) {
            if (!Senses.draws(player)) flow(level, player, falls);
        }
    }

    private static void emit(ServerLevel level, Impact impact, long time) {
        if (impact.cavern() > 0 && LavaFalls.burn(level, impact, time)) return;
        BlockPos base = impact.base();
        double x = base.getX() + 0.5;
        double y = base.getY() + 0.12;
        double z = base.getZ() + 0.5;
        // Water falling in a cavern is heard much further than it is seen.
        if (impact.cavern() > 0 && UndergroundLife.heard(level, base) && isFallingWater(level, base)) {
            UndergroundLife.roar(level, impact, time);
            if (impact.height() >= 8) UndergroundLife.mist(level, impact);
        }
        boolean tall = impact.height() > 64;
        int distance = tall || impact.plume() > 0 ? TALL_FALL_DISTANCE : EFFECT_DISTANCE;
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
        // Games with the mod's own particles make them at all falling water by themselves.
        for (ServerPlayer player : level.players()) {
            if (Senses.draws(player) || player.distanceToSqr(x, y, z) > EFFECT_DISTANCE * EFFECT_DISTANCE) continue;
            Senses.show(level, player, Setting.FOAM, ParticleTypes.SPLASH, false, x, y, z, splashCount, spreadX, 0.14, spreadZ, 0.14);
        }
        if (impact.height() >= 8 && impact.cavern() == 0) mist(level, impact, distance);
        if (impact.cavern() == 0 && Math.floorMod(time / PARTICLE_INTERVAL + base.hashCode(), 11) == 0) {
            float volume = Math.min(0.85F, 0.16F + impact.width() * 0.06F + impact.height() * 0.012F);
            float pitch = impact.height() >= 12 ? 0.8F : 1.0F;
            Senses.play(level, x, y, z, SoundEvents.WATER_AMBIENT, SoundSource.AMBIENT, volume, pitch);
        }
    }

    /** How many blocks of a long lip each of the places along it stands for, where spray rises all along. */
    private static final int ROW = 4;
    /** The highest mist stands over the pool, and how much of a fall's height it reaches up to that. */
    private static final double MIST_HIGH = 3.5;
    private static final double MIST_SHARE = 0.12;
    /** The most puffs a second for each block of a lip, and in all from one place. */
    private static final double DENSEST = 1.6;
    private static final double MOST_PUFFS = 14;
    /** How far out from the falling water mist lies, on average over a low and a high fall. */
    private static final double MIST_OUT = 2.5;
    /** How much of its speed a puff loses each tick, so how far it drifts is known. */
    private static final double MIST_DRAG = 0.04;

    /** How high above its pool the mist of a fall reaches: about a block under a low fall, a few under a great one. */
    static double mistHeight(int height) {
        return Math.min(MIST_HIGH, 0.5 + height * MIST_SHARE);
    }

    /** How many puffs of mist rise from an impact each second. */
    static double mistRate(Impact impact) {
        // Along a chasm places stand closer together than each is wide, and must not count the same water twice.
        int blocks = impact.plume() > 0 ? Math.min(ROW, impact.width()) : impact.width();
        return Math.min(MOST_PUFFS, blocks * Math.min(DENSEST, 0.4 + impact.height() * 0.03));
    }

    /**
     * Mist at the foot of a fall. Every puff is placed by itself, along the water that lands there and over water only,
     * so none of it can stand in the air above the fall, over the land beside it or in the rock behind it.
     */
    private static void mist(ServerLevel level, Impact impact, int distance) {
        RandomSource random = level.getRandom();
        double wanted = mistRate(impact) * Senses.world(level, Setting.MIST) * PARTICLE_INTERVAL / 20;
        int puffs = (int) wanted + (random.nextDouble() < wanted - (int) wanted ? 1 : 0);
        BlockPos base = impact.base();
        Direction out = impact.direction();
        Direction side = out.getClockWise();
        double high = mistHeight(impact.height());
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < puffs; i++) {
            double along = (random.nextDouble() - 0.5) * impact.width();
            double away = random.nextDouble() * Math.min(MIST_OUT, 0.8 + impact.height() * 0.06);
            double x = base.getX() + 0.5 + side.getStepX() * along + out.getStepX() * away;
            double z = base.getZ() + 0.5 + side.getStepZ() * along + out.getStepZ() * away;
            // Dense at the water and thinner above. A puff goes on rising for a while, which counts as height too.
            double rise = 0.005 + 0.015 * random.nextDouble();
            double up = Math.max(0, high - 0.2 - rise / MIST_DRAG) * random.nextDouble() * random.nextDouble();
            double y = base.getY() + 0.2 + up;
            pos.set((int) Math.floor(x), base.getY() - 1, (int) Math.floor(z));
            if (!LoadedChunks.holds(level, pos) || !level.getFluidState(pos).is(FluidTags.WATER)) continue;
            if (level.getBlockState(pos.setY((int) Math.floor(y))).isSolidRender()) continue;
            double drift = 0.03 * (random.nextDouble() - 0.5);
            double forth = 0.02 * random.nextDouble();
            for (ServerPlayer player : level.players()) {
                if (Senses.draws(player) || player.distanceToSqr(x, y, z) > distance * distance || !Senses.keeps(player, Setting.MIST)) continue;
                level.sendParticles(player, ParticleTypes.CLOUD, true, false, x, y, z, 0,
                        side.getStepX() * drift + out.getStepX() * forth, rise,
                        side.getStepZ() * drift + out.getStepZ() * forth, 1);
            }
        }
    }

    /** How far away foam is seen running down a fall. */
    private static final double FLOW_DISTANCE = 64;
    /** The most puffs of foam a second from one place, and for one player from all the falls around. */
    private static final double FLOW_PLACE = 40;
    private static final double FLOW_ALL = 200;
    /** The fastest foam falls, in blocks a tick. */
    private static final double FLOW_FAST = 0.6;
    /** How many puffs run down one behind the other, and how far apart, so they are seen as a streak and not as snow. */
    private static final int STREAK = 3;
    private static final double STREAK_GAP = 0.6;
    /** How often another place is tried where a streak found no open water. */
    private static final int FLOW_TRIES = 3;
    /** How far in front of the middle of a fall, or behind it, its water is looked for. */
    private static final int FLOW_REACH = 3;

    /** How many puffs of foam run down a fall each second. */
    static double flowRate(Impact impact) {
        int blocks = impact.plume() > 0 ? Math.min(ROW, impact.width()) : impact.width();
        return Math.min(FLOW_PLACE, blocks * Math.min(4, impact.height() * 0.3));
    }

    /**
     * How fast a puff has to set out to run down the water and be gone at the pool or ledge below. The game slows it
     * evenly, so it covers its speed over that drag and no more.
     */
    static double flowSpeed(double drop) {
        return Math.min(FLOW_FAST, drop * MIST_DRAG * 1.1);
    }

    /**
     * Foam that runs down the falls around a player with their water, and gathers towards the foot. Whatever the number
     * of falls, no more is sent than {@link #FLOW_ALL}; they share it, and nearer ones get more.
     */
    private static void flow(ServerLevel level, ServerPlayer player, List<Impact> falls) {
        double wants = Senses.share(player, Setting.FOAM);
        if (wants == 0) return;
        double[] rates = new double[falls.size()];
        double all = 0;
        for (int i = 0; i < rates.length; i++) {
            Impact impact = falls.get(i);
            BlockPos base = impact.base();
            double y = Math.clamp(player.getY(), base.getY(), base.getY() + impact.height());
            double away = Math.sqrt(player.distanceToSqr(base.getX() + 0.5, y, base.getZ() + 0.5));
            if (away > FLOW_DISTANCE) continue;
            rates[i] = flowRate(impact) * Math.min(1, 1.3 - away / FLOW_DISTANCE);
            all += rates[i];
        }
        if (all == 0) return;
        double share = Math.min(1, FLOW_ALL / all) * wants * PARTICLE_INTERVAL / 20;
        RandomSource random = level.getRandom();
        for (int i = 0; i < rates.length; i++) {
            double wanted = rates[i] * share / STREAK;
            int streaks = (int) wanted + (random.nextDouble() < wanted - (int) wanted ? 1 : 0);
            for (int k = 0; k < streaks; k++) {
                for (int tries = 0; tries < FLOW_TRIES && !foam(level, player, falls.get(i), random); tries++);
            }
        }
    }

    /** Sends one streak down the face of a fall. False where there is no open water at the place it falls on. */
    private static boolean foam(ServerLevel level, ServerPlayer player, Impact impact, RandomSource random) {
        BlockPos base = impact.base();
        Direction out = impact.direction();
        Direction side = out.getClockWise();
        double along = (random.nextDouble() - 0.5) * impact.width();
        // Most sets out high up. As all of it runs down, it is still the foot where it gathers.
        double above = 0.5 + (impact.height() - 0.5) * Math.sqrt(random.nextDouble());
        int x = (int) Math.floor(base.getX() + 0.5 + side.getStepX() * along);
        int y = (int) Math.floor(base.getY() + above);
        int z = (int) Math.floor(base.getZ() + 0.5 + side.getStepZ() * along);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // A lip is curved and rock stands in it, so the front of the water is found anew for each streak.
        boolean open = false;
        for (int step = FLOW_REACH + 1; step >= -FLOW_REACH; step--) {
            pos.set(x + out.getStepX() * step, y, z + out.getStepZ() * step);
            if (!LoadedChunks.holds(level, pos)) return false;
            if (!isFallingWater(level, pos)) {
                open = open(level, pos);
                continue;
            }
            if (!open) return false;
            double drop = above - (int) above;
            for (pos.move(out); drop < above && open(level, pos.move(Direction.DOWN)); drop++);
            pos.set(x + out.getStepX() * step, y, z + out.getStepZ() * step);
            double front = 0.6 + 0.15 * random.nextDouble();
            double across = random.nextDouble() - 0.5;
            for (int k = 0; k < STREAK && k * STREAK_GAP <= drop; k++) {
                level.sendParticles(player, ParticleTypes.CLOUD, true, false,
                        pos.getX() + 0.5 + out.getStepX() * front + side.getStepX() * across,
                        base.getY() + above - k * STREAK_GAP,
                        pos.getZ() + 0.5 + out.getStepZ() * front + side.getStepZ() * across, 0,
                        0, -flowSpeed(drop - k * STREAK_GAP), 0, 1);
            }
            return true;
        }
        return false;
    }

    private static boolean open(ServerLevel level, BlockPos pos) {
        return LoadedChunks.holds(level, pos) && level.getFluidState(pos).isEmpty() && !level.getBlockState(pos).isSolidRender();
    }

    static boolean isFallingWater(ServerLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        return fluid.is(FluidTags.WATER) && fluid.getValue(FlowingFluid.FALLING);
    }

    /**
     * Where a fall lands.
     *
     * @param cavern how high the hall around it is, or 0 in the open
     * @param plume  above 0 where it is one of a row of places along the lip of a chasm. Earlier versions raised its mist
     *               that high; how high mist stands now comes from the height of the fall alone.
     */
    record Impact(BlockPos base, int width, int height, Direction direction, int cavern, int plume) {
        /** Keeps to what can be saved. A number outside of it would lose what is saved with its chunk, and on NeoForge the chunk itself. */
        Impact {
            width = Math.clamp(width, 1, 13);
            height = Math.clamp(height, 3, 192);
            cavern = Math.clamp(cavern, 0, 384);
            plume = Math.clamp(plume, 0, 384);
        }

        Impact(BlockPos base, int width, int height, Direction direction, int cavern) {
            this(base, width, height, direction, cavern, 0);
        }

        Impact(BlockPos base, int width, int height, Direction direction) {
            this(base, width, height, direction, 0);
        }

        private static final Codec<Impact> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("base").forGetter(Impact::base),
                Codec.intRange(1, 13).fieldOf("width").forGetter(Impact::width),
                Codec.intRange(3, 192).fieldOf("height").forGetter(Impact::height),
                Direction.CODEC.fieldOf("direction").forGetter(Impact::direction),
                Codec.intRange(0, 384).optionalFieldOf("cavern", 0).forGetter(Impact::cavern),
                Codec.intRange(0, 384).optionalFieldOf("plume", 0).forGetter(Impact::plume)
        ).apply(instance, Impact::new));
    }
}
