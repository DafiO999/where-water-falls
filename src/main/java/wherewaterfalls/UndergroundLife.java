package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;

/**
 * What fills the halls of an underground river besides rock and water: falls that echo and carry far, drips from the
 * roof, mist under the falls, and the animals the game has in such water anyway.
 */
final class UndergroundLife {
    /** Blocks between the places along a gallery where the water inside is heard. */
    private static final int ECHO_SPACING = 14;
    /** Nearest and furthest a fall in a cavern is heard. */
    private static final int LEAST_REACH = 24;
    private static final int MOST_REACH = 72;
    /** Share of its loudness a fall keeps for someone standing under the open sky above it. */
    private static final float THROUGH_ROCK = 0.45F;
    /** How far beyond a hall's lake its drips are still shown. */
    private static final int SIGHT = 32;
    /** How far off the mist under a fall is seen: across the widest hall. */
    private static final int MIST_SIGHT = 80;
    /** Drips are heard this far, in blocks, at full volume. */
    private static final int DRIP_REACH = 16;
    /** Ticks between two attempts to bring an animal into a hall. */
    private static final int SPAWN_INTERVAL = 300;
    /** Nothing appears closer to a player than this. */
    private static final int SPAWN_DISTANCE = 14;

    private static final WaterfallPlatform.Attachment<List<Place>> PLACES = WaterfallPlatform.attachment(
            "underground_places", Place.CODEC.listOf());
    /** Sounds still to come back from the walls. Only the server's own thread uses it. */
    private static final List<Echo> ECHOES = new ArrayList<>();

    private UndergroundLife() {}

    /** Registers what the chunks remember; must run while the game starts. */
    static void register() {
        FallAnimals.register();
    }

    /**
     * A hall, or a place in a gallery where its water is heard.
     *
     * @param pos    the middle of the hall's lake, one block above the water, or the place in the gallery
     * @param reach  how far the lake reaches at least
     * @param height the height of the hall, or 0 for a place in a gallery
     * @param falls  how loud the water that falls there is, from 0 to 1
     * @param lava   whether it is lava
     */
    record Place(BlockPos pos, int reach, int height, float falls, boolean lava) {
        private static final Codec<Place> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("pos").forGetter(Place::pos),
                Codec.INT.fieldOf("reach").forGetter(Place::reach),
                Codec.INT.fieldOf("height").forGetter(Place::height),
                Codec.floatRange(0, 1).fieldOf("falls").forGetter(Place::falls),
                Codec.BOOL.optionalFieldOf("lava", false).forGetter(Place::lava)
        ).apply(instance, Place::new));
    }

    /** The halls and gallery places noted in a chunk. */
    static List<Place> places(LevelChunk chunk) {
        return PLACES.getOrElse(chunk, List.of());
    }

    private record Echo(ServerLevel level, long time, double x, double y, double z, SoundEvent sound, float volume,
                        float pitch) {}

    /** Notes the halls and gallery places of a river that lie in a chunk. */
    static void remember(ChunkAccess chunk, UndergroundRiver river) {
        ChunkPos at = chunk.getPos();
        List<Place> found = new ArrayList<>();
        float[] falls = new float[river.halls.size()];
        for (UndergroundRiver.Drop drop : river.drops) {
            if (drop.hall() < 0) continue;
            falls[drop.hall()] = Math.max(falls[drop.hall()], Math.clamp(0.25F + drop.height() / 45F, 0, 1));
        }
        for (UndergroundRiver.Spring spring : river.springs) {
            for (int i = 0; i < falls.length; i++) {
                UndergroundRiver.Hall hall = river.halls.get(i);
                if (spring.pool() == hall.pool() && Math.hypot(spring.x() - hall.x(), spring.z() - hall.z())
                        < hall.rim().reach()) {
                    falls[i] = Math.max(falls[i], 0.35F);
                }
            }
        }
        if (river.inflow != null) falls[0] = Math.max(falls[0], 0.6F);
        for (int i = 0; i < falls.length; i++) {
            UndergroundRiver.Hall hall = river.halls.get(i);
            BlockPos middle = BlockPos.containing(hall.x(), hall.pool() + 1, hall.z());
            if (!holds(at, middle)) continue;
            double reach = Double.MAX_VALUE;
            for (int k = 0; k < 16; k++) reach = Math.min(reach, hall.lakeAt(k * Math.PI / 8));
            found.add(new Place(middle, Math.max(3, (int) reach), hall.top() - hall.pool(), falls[i], river.lava()));
        }
        for (UndergroundRiver.Way way : river.ways) {
            float loud = falls[way.hall()];
            if (loud == 0) continue;
            // From just inside the mouth, where it must be heard, back to the hall.
            for (int i = way.size() - 4; i > ECHO_SPACING / 2; i -= ECHO_SPACING) {
                BlockPos pos = BlockPos.containing(way.x()[i], way.floor()[i] + 2, way.z()[i]);
                // Fainter and fainter on the way out, but never quite gone before the mouth.
                float left = 1 - 0.75F * i / way.size();
                if (holds(at, pos)) found.add(new Place(pos, 0, 0, loud * left, river.lava()));
            }
        }
        // Two rivers can lie in a chunk, one far above the other.
        for (Place place : PLACES.getOrElse(chunk, List.of())) if (found.stream().noneMatch(one -> one.pos.equals(place.pos))) found.add(place);
        if (!found.isEmpty()) PLACES.set(chunk, List.copyOf(found));
    }

    private static boolean holds(ChunkPos chunk, BlockPos pos) {
        return pos.getX() >> 4 == chunk.x() && pos.getZ() >> 4 == chunk.z();
    }

    /** Plays the sounds that have come back from the walls by now. */
    static void echo(ServerLevel level, long time) {
        if (ECHOES.isEmpty()) return;
        List<Echo> due = ECHOES.stream().filter(echo -> echo.level == level && echo.time <= time).toList();
        // A level that is gone never asks for its own.
        ECHOES.removeIf(echo -> echo.level != level || echo.time <= time);
        for (Echo echo : due) play(level, echo.sound, echo.x, echo.y, echo.z, echo.volume, echo.pitch);
    }

    /** Lets the halls and galleries noted in a chunk sound, drip and fill with animals for the players near them. */
    static void tick(ServerLevel level, LevelChunk chunk, long time) {
        for (Place place : PLACES.getOrElse(chunk, List.of())) {
            RandomSource random = level.getRandom();
            if (place.height == 0) {
                if (Math.floorMod(time / 4 + place.pos.hashCode(), 11) == 0) {
                    if (place.lava) LavaFalls.murmur(level, place);
                    else play(level, SoundEvents.WATER_AMBIENT, place.pos.getX() + 0.5, place.pos.getY(),
                            place.pos.getZ() + 0.5, 0.15F + 0.55F * place.falls, 0.5F + 0.25F * place.falls);
                }
                continue;
            }
            List<ServerPlayer> near = near(level, place);
            if (near.isEmpty()) continue;
            if (place.lava) {
                LavaFalls.smoulder(level, place, near, random);
                continue;
            }
            if (random.nextInt(2) == 0) drip(level, place, near, random);
            FallAnimals.hall(level, place, time);
            if (Math.floorMod(time + place.pos.hashCode(), SPAWN_INTERVAL) < 4) settle(level, place, random);
        }
    }

    private static List<ServerPlayer> near(ServerLevel level, Place place) {
        double reach = place.reach + SIGHT;
        List<ServerPlayer> near = new ArrayList<>();
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - place.pos.getX();
            double dz = player.getZ() - place.pos.getZ();
            double up = player.getY() - place.pos.getY();
            if (dx * dx + dz * dz < reach * reach && up > -12 && up < place.height + 12) near.add(player);
        }
        return near;
    }

    /** A random place over the lake of a hall, or null where rock or something else stands in it. */
    static BlockPos overLake(ServerLevel level, Place place, RandomSource random) {
        double angle = random.nextDouble() * Math.PI * 2;
        double away = Math.sqrt(random.nextDouble()) * place.reach;
        BlockPos pos = BlockPos.containing(place.pos.getX() + 0.5 + Math.cos(angle) * away, place.pos.getY(),
                place.pos.getZ() + 0.5 + Math.sin(angle) * away);
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
                && level.getBlockState(pos).isAir() && level.getFluidState(pos.below()).is(FluidTags.WATER) ? pos : null;
    }

    /** A drop falls from the roof into the lake; what the roof is made of decides what else comes with it. */
    private static void drip(ServerLevel level, Place place, List<ServerPlayer> near, RandomSource random) {
        BlockPos water = overLake(level, place, random);
        if (water == null) return;
        BlockPos.MutableBlockPos roof = water.mutable();
        int most = water.getY() + place.height + 12;
        while (roof.getY() < most && level.getBlockState(roof).isAir()) roof.move(0, 1, 0);
        BlockState rock = level.getBlockState(roof);
        // Not from the sky over a skylight, nor out of a fall.
        if (rock.isAir() || !rock.getFluidState().isEmpty()) return;
        double x = water.getX() + 0.5;
        double z = water.getZ() + 0.5;
        double top = roof.getY() - 0.1;
        if (rock.is(BlockTags.ICE) || rock.is(Blocks.SNOW_BLOCK)) {
            show(level, near, Setting.DRIPS, ParticleTypes.SNOWFLAKE, x, top - 1, z, 3, 1.5, 0.5, 0);
            if (random.nextInt(2) == 0) return;
        } else if (rock.is(Blocks.MOSS_BLOCK) || rock.is(Blocks.CAVE_VINES) || rock.is(Blocks.SPORE_BLOSSOM)) {
            show(level, near, Setting.DRIPS, ParticleTypes.SPORE_BLOSSOM_AIR, x, (top + water.getY()) / 2, z, 4, 3,
                    place.height / 5.0, 0);
        }
        show(level, near, Setting.DRIPS, ParticleTypes.FALLING_DRIPSTONE_WATER, x, top, z, 1, 0, 0, 0);
        if (random.nextInt(3) != 0) return;
        boolean chimes = (rock.is(Blocks.AMETHYST_BLOCK) || rock.is(Blocks.AMETHYST_CLUSTER)) && random.nextInt(3) == 0;
        SoundEvent sound = chimes ? SoundEvents.AMETHYST_BLOCK_CHIME : SoundEvents.POINTED_DRIPSTONE_DRIP_WATER;
        float volume = chimes ? 0.6F : DRIP_REACH / 16F;
        // The higher the hall, the deeper it rings.
        float pitch = 0.75F + random.nextFloat() * 0.45F - Math.min(0.2F, place.height * 0.004F);
        play(level, sound, x, water.getY(), z, volume, pitch);
        answer(level, sound, x, water.getY() + place.height * 0.4, z, volume, pitch, place.height);
    }

    /** Lets a sound come back from the walls, weaker each time; low rooms swallow it. */
    private static void answer(ServerLevel level, SoundEvent sound, double x, double y, double z, float volume,
                               float pitch, int height) {
        long time = level.getGameTime();
        int late = height > 30 ? 12 : 8;
        if (height >= 9) ECHOES.add(new Echo(level, time + late, x, y, z, sound, volume * 0.45F, pitch * 0.96F));
        if (height >= 18) ECHOES.add(new Echo(level, time + 2L * late, x, y, z, sound, volume * 0.2F, pitch * 0.92F));
    }

    /**
     * Brings in a glow squid where the game would have them, now and then and only a few. By itself it hardly does: the
     * lakes are small and the light in them keeps glow squid away. {@link FallAnimals} has the fish and axolotls.
     */
    private static void settle(ServerLevel level, Place place, RandomSource random) {
        if (!level.getGameRules().get(GameRules.SPAWN_MOBS) || !WorldSettings.of(level.getServer()).now().on(Setting.GLOW_SQUID)) return;
        for (int i = 0; i < 6; i++) {
            BlockPos surface = overLake(level, place, random);
            if (surface == null || HotSpringEffects.hot(level, surface)) continue;
            BlockPos.MutableBlockPos pos = surface.mutable().move(0, -1, 0);
            boolean bottom = random.nextBoolean();
            while (level.getFluidState(pos.below()).is(FluidTags.WATER) && (bottom || random.nextInt(3) != 0)) {
                pos.move(0, -1, 0);
            }
            boolean seen = false;
            for (ServerPlayer player : level.players()) {
                seen |= player.distanceToSqr(pos.getX(), pos.getY(), pos.getZ()) < SPAWN_DISTANCE * SPAWN_DISTANCE;
            }
            if (seen) continue;
            EntityType<?> type = level.getChunkSource().getGenerator().getMobsAt(level, level.structureManager(),
                    MobCategory.UNDERGROUND_WATER_CREATURE, pos).getRandom(random).map(entry -> entry.type()).orElse(null);
            if (type == null || !SpawnPlacements.isSpawnPositionOk(type, level, pos) || !belongs(type, level, pos, random)) {
                continue;
            }
            AABB hall = new AABB(place.pos).inflate(place.reach + 8, 12, place.reach + 8);
            if (level.getEntities(type, hall, animal -> animal.isAlive()).size() >= Math.min(5, 1 + place.reach / 5)) {
                continue;
            }
            if (type.spawn(level, pos.immutable(), EntitySpawnReason.NATURAL) != null) return;
        }
    }

    /** The game's own rule for where an animal appears, but the glow of a hall's lake doesn't keep glow squid out. */
    private static boolean belongs(EntityType<?> type, ServerLevel level, BlockPos pos, RandomSource random) {
        if (type == EntityTypes.GLOW_SQUID) return pos.getY() <= level.getSeaLevel() - 33;
        return SpawnPlacements.checkSpawnRules(type, level, EntitySpawnReason.NATURAL, pos, random);
    }

    /** Plays a fall inside a cavern: louder and deeper than one in the open, with an echo from the far wall. */
    static void roar(ServerLevel level, WaterfallEffects.Impact impact, long time) {
        int reach = Math.clamp(20 + impact.height() / 2 + impact.width() * 4, LEAST_REACH, MOST_REACH);
        float pitch = Math.clamp(0.92F - impact.height() * 0.006F, 0.55F, 0.9F);
        BlockPos base = impact.base();
        float volume = reach / 16F;
        int step = Math.floorMod(time / 4 + base.hashCode(), 11);
        if (step == 0) {
            play(level, SoundEvents.WATER_AMBIENT, base.getX() + 0.5, base.getY(), base.getZ() + 0.5, volume, pitch);
        } else if (step == (impact.cavern() > 30 ? 4 : 3) && impact.cavern() >= 9) {
            double away = Math.min(30, impact.cavern());
            play(level, SoundEvents.WATER_AMBIENT, base.getX() + 0.5 + impact.direction().getStepX() * away,
                    base.getY() + impact.cavern() * 0.4, base.getZ() + 0.5 + impact.direction().getStepZ() * away,
                    volume * 0.5F, pitch * 0.92F);
        }
    }

    /** A low bank of mist where a fall lands, rolling out over the lake: thin under a trickle, dense under a great fall. */
    static void mist(ServerLevel level, WaterfallEffects.Impact impact) {
        BlockPos base = impact.base();
        int puffs = Math.min(16, 1 + impact.width() + impact.height() / 6);
        double wide = 0.4 + impact.width() * 0.3;
        double out = Math.min(2.5, 0.8 + impact.height() * 0.04);
        boolean acrossX = impact.direction().getStepX() == 0;
        // A slender fall from the roof has no side to it: its mist rises all around.
        double ahead = impact.width() > 3 ? out : 0;
        double x = base.getX() + 0.5 + impact.direction().getStepX() * ahead;
        double y = base.getY() + 0.5;
        double z = base.getZ() + 0.5 + impact.direction().getStepZ() * ahead;
        for (ServerPlayer player : level.players()) {
            if (Senses.draws(player) || player.distanceToSqr(x, y, z) > MIST_SIGHT * MIST_SIGHT) continue;
            Senses.show(level, player, Setting.MIST, ParticleTypes.CLOUD, true, x, y, z, puffs, acrossX ? wide : out,
                    0.2 + impact.height() * 0.012, acrossX ? out : wide, 0.03);
        }
    }

    /** Whether anyone could hear a fall this far off, before its water is looked at. */
    static boolean heard(ServerLevel level, BlockPos pos) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(pos.getX(), pos.getY(), pos.getZ()) < MOST_REACH * MOST_REACH) return true;
        }
        return false;
    }

    /** Plays a sound to everyone in reach, muffled for those on the land above. */
    static void play(ServerLevel level, SoundEvent sound, double x, double y, double z, float volume, float pitch) {
        for (ServerPlayer player : level.players()) {
            double distance = player.distanceToSqr(x, y, z);
            if (distance > Mth.square(16 * Math.max(1, volume))) continue;
            float left = volume;
            if (player.getY() > y + 6 && level.canSeeSky(player.blockPosition())) {
                left *= THROUGH_ROCK;
                if (distance > Mth.square(16 * Math.max(1, left))) continue;
            }
            Senses.play(player, x, y, z, sound, SoundSource.AMBIENT, left, pitch);
        }
    }

    static void show(ServerLevel level, List<ServerPlayer> players, Setting kind, ParticleOptions particle, double x, double y,
                             double z, int count, double wide, double high, double speed) {
        for (ServerPlayer player : players) {
            Senses.show(level, player, kind, particle, true, x, y, z, count, wide, high, wide, speed);
        }
    }
}
