package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.fish.Salmon;
import net.minecraft.world.entity.animal.fish.TropicalFish;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.List;
import java.util.SplittableRandom;

/**
 * Which fish live in a stretch of water. It follows from the water itself, how wide, deep and calm it is and whether it
 * lies in the open, in a cave or at the sea, and from the climate. All of that is read from the finished land, so it holds
 * for land of any age and nothing has to be planned for it.
 *
 * <p>The game has four kinds of fish: cod and pufferfish with one look, salmon in three sizes, and tropical fish with
 * 12 patterns in 16 by 16 colours. Left to itself it draws nine in ten tropical fish from 22 looks. Here every stretch of
 * water has a few fish of its own that come back there, in colours that suit the climate, and any look at all may turn up
 * as a rare stray.
 */
final class WaterFish {
    private static final long PLACE_SALT = 0x466973684865726AL;
    /** The stretch of water that shares its fish is as long as a square of this many blocks, as a power of two. */
    private static final int PLACE = 6;
    /** One school in this many is of any kind that can live here, and not one of the place's own. */
    private static final int GUESTS = 5;
    /** One school of tropical fish in this many is a single stray with a look drawn from all there are. */
    private static final int STRAYS = 12;
    /** Share of a place's tropical fish with one of the looks the game itself gives most of them. */
    private static final double COMMON = 0.35;

    /** How far the water is followed to all sides, in how many directions, and in steps of how many blocks. */
    private static final int REACH = 48;
    private static final int WAYS = 16;
    private static final int STEP = 2;
    /** From how many blocks across, on average, water is a lake or a great lake. */
    private static final double LAKE = 17;
    private static final double GREAT = 52;
    /** From how many blocks across a course is a river, and up to how many blocks across water without a course is a pond. */
    private static final int RIVER = 7;
    /** A marsh is told by the share of the water around that is too shallow to dive in, or by mud and reeds along it. */
    private static final double SHALLOW = 0.45;
    private static final int REEDS = 4;
    /** How far off the sea is looked for from a river's mouth. */
    private static final int SEA = 64;
    /** Of the ends of the ways, how many have to be sulfur, ice or moss to tell a cave by. */
    private static final int SULFUR_ENDS = 2;
    private static final int ICE_ENDS = 4;
    private static final int MOSS_ENDS = 3;

    private WaterFish() {}

    /**
     * How warm the water is, and how much of each kind of fish that brings. From above, pale, gray and blue bodies can't be told
     * from the water and its floor, so few waters have them.
     */
    enum Climate {
        COLD(5, 3, 1.6, 0,
                List.of(DyeColor.RED, DyeColor.PURPLE, DyeColor.BLACK, DyeColor.WHITE),
                List.of(DyeColor.WHITE, DyeColor.GRAY, DyeColor.BLUE, DyeColor.CYAN, DyeColor.BLACK)),
        MILD(3, 2, 5, 0.12,
                List.of(DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.RED, DyeColor.LIME, DyeColor.PINK),
                List.of(DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.WHITE, DyeColor.BLACK, DyeColor.BROWN, DyeColor.GREEN,
                        DyeColor.RED)),
        DRY(1, 2, 5, 0.3,
                List.of(DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.BROWN, DyeColor.RED, DyeColor.WHITE, DyeColor.GRAY),
                List.of(DyeColor.YELLOW, DyeColor.WHITE, DyeColor.RED, DyeColor.BLACK, DyeColor.ORANGE, DyeColor.BLUE,
                        DyeColor.LIME)),
        HOT(0.25, 1, 9, 0.5, List.of(DyeColor.values()), List.of(DyeColor.values())),
        CAVE(2, 1, 4, 0,
                List.of(DyeColor.WHITE, DyeColor.PINK, DyeColor.MAGENTA, DyeColor.PURPLE, DyeColor.ORANGE),
                List.of(DyeColor.WHITE, DyeColor.PINK, DyeColor.PURPLE, DyeColor.LIGHT_BLUE, DyeColor.BLACK, DyeColor.GRAY)),
        MOSS(1, 0.7, 6, 0.1,
                List.of(DyeColor.PINK, DyeColor.MAGENTA, DyeColor.YELLOW, DyeColor.ORANGE, DyeColor.LIME),
                List.of(DyeColor.LIME, DyeColor.PINK, DyeColor.WHITE, DyeColor.YELLOW, DyeColor.MAGENTA, DyeColor.PURPLE)),
        /** The game's own sulfur caves have nothing living in their water, which gives off a sickening gas. */
        SULFUR(0, 0, 0, 0, List.of(), List.of());

        private final double[] weights;
        private final List<DyeColor> bodies;
        private final List<DyeColor> marks;

        Climate(double salmon, double cod, double tropical, double puffer, List<DyeColor> bodies, List<DyeColor> marks) {
            weights = new double[]{salmon, cod, tropical, puffer};
            this.bodies = bodies;
            this.marks = marks;
        }
    }

    /** What sort of water it is: how large its schools are, how many kinds share it, and which of them it suits. */
    enum Body {
        BROOK(2, 4, 3, 6, 14, 0.62, 0.36, 1.3, 0.3, 0.7, 0),
        RIVER(3, 6, 3, 9, 24, 0.30, 0.53, 1.3, 0.8, 0.8, 0.3),
        POND(2, 5, 3, 7, 14, 0.45, 0.50, 0.5, 0.6, 1.6, 0.2),
        MARSH(2, 5, 3, 7, 14, 0.60, 0.38, 0.4, 0.5, 1.7, 0.4),
        LAKE(4, 8, 4, 12, 32, 0.20, 0.50, 1, 1, 1.1, 1),
        /** Lakes as wide as a sea in the hills, with several schools about at a time. */
        GREAT(5, 10, 5, 16, 44, 0.14, 0.44, 1, 1.3, 1.2, 1.2),
        MOUTH(3, 6, 4, 9, 24, 0.25, 0.50, 1, 2, 0.8, 4),
        /** A stream through a cave. */
        STREAM(2, 3, 2, 5, 10, 0.50, 0.46, 1.1, 0.5, 1, 0),
        /** The lake of an underground hall. */
        HALL(3, 6, 4, 10, 22, 0.30, 0.52, 1, 1, 1, 0.5),
        /** Shallow water over living coral. */
        LAGOON(3, 7, 7, 14, 36, 1, 0, 0, 0, 1, 0.5);

        /** Fish in one school. */
        final int least;
        final int most;
        /** Kinds of its own a place has at most. */
        final int kinds;
        /** The most fish within a few blocks, and the most of ours around one player. */
        final int room;
        final int around;
        /** Shares of small and middling salmon; the rest are large. */
        private final double small;
        private final double middling;
        private final double[] weights;

        Body(int least, int most, int kinds, int room, int around, double small, double middling, double salmon, double cod,
             double tropical, double puffer) {
            this.least = least;
            this.most = most;
            this.kinds = kinds;
            this.room = room;
            this.around = around;
            this.small = small;
            this.middling = middling;
            weights = new double[]{salmon, cod, tropical, puffer};
        }
    }

    /**
     * A stretch of water.
     *
     * @param narrow  the fewest blocks across, up to twice {@link #REACH}
     * @param across  how many blocks across it is on average
     * @param shallow share of the water around that is only one block deep
     * @param reeds   in how many directions of {@link #WAYS} mud or reeds stand at its shore
     * @param runs    whether it goes on over a step
     */
    record Water(Body body, Climate climate, int narrow, double across, double shallow, int reeds, boolean runs) {}

    /** One sort of fish. The look is that of a tropical fish, or null. */
    record Sort(EntityType<? extends Mob> kind, TropicalFish.Variant look, boolean stray) {
        /** Gives one fish of a school its look; salmon of one school differ in size. */
        void dress(Mob fish, Body body, int deep, RandomSource random) {
            if (look != null) {
                fish.setComponent(DataComponents.TROPICAL_FISH_PATTERN, look.pattern());
                fish.setComponent(DataComponents.TROPICAL_FISH_BASE_COLOR, look.baseColor());
                fish.setComponent(DataComponents.TROPICAL_FISH_PATTERN_COLOR, look.patternColor());
            } else if (kind == EntityTypes.SALMON) {
                double roll = random.nextDouble();
                // Large ones need water to turn in, and mustn't touch the rock beside them.
                fish.setComponent(DataComponents.SALMON_SIZE, roll < body.small ? Salmon.Variant.SMALL
                        : roll < body.small + body.middling || deep < 3 ? Salmon.Variant.MEDIUM : Salmon.Variant.LARGE);
                if (!fish.level().noCollision(fish)) fish.setComponent(DataComponents.SALMON_SIZE, Salmon.Variant.MEDIUM);
            }
        }

        /** How many come together, given how many there is room for. */
        int school(Body body, int room, RandomSource random) {
            if (kind == EntityTypes.PUFFERFISH || stray) return 1;
            return Math.min(room, body.least + random.nextInt(body.most - body.least + 1));
        }
    }

    // --- which water

    /** Looks at the water around a place at its surface, in the open or in a cave. */
    static Water water(ServerLevel level, BlockPos surface, boolean cave) {
        int[] reach = new int[WAYS];
        int wet = 0;
        int shallow = 0;
        int sulfur = 0;
        int ice = 0;
        int moss = 0;
        int reeds = 0;
        boolean runs = false;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int way = 0; way < WAYS; way++) {
            double stepX = Math.cos(way * 2 * Math.PI / WAYS) * STEP;
            double stepZ = Math.sin(way * 2 * Math.PI / WAYS) * STEP;
            int i = 1;
            for (; i * STEP <= REACH; i++) {
                pos.set(surface.getX() + (int) Math.round(stepX * i), surface.getY(), surface.getZ() + (int) Math.round(stepZ * i));
                if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) break;
                BlockState state = level.getBlockState(pos);
                FluidState fluid = state.getFluidState();
                if (FallAnimals.still(level, pos)) {
                    if (i > 6) continue;
                    wet++;
                    if (!FallAnimals.still(level, pos.move(0, -1, 0))) shallow++;
                    continue;
                }
                // Over a lip the water goes on lower down, and below a fall it comes from above.
                runs |= !fluid.isEmpty() || state.isAir() && !level.getFluidState(pos.move(0, -1, 0)).isEmpty();
                if (!cave) {
                    if (state.is(Blocks.MUD) || level.getBlockState(pos.setY(surface.getY() + 1)).is(Blocks.SUGAR_CANE)) reeds++;
                    break;
                }
                for (int up = 0; up < 4; up++) {
                    BlockState rock = level.getBlockState(pos.setY(surface.getY() + up));
                    if (rock.is(Blocks.TUFF) || !rock.is(SulfurFalls.SULFUR) && !rock.is(SulfurFalls.CINNABAR)) continue;
                    sulfur++;
                    break;
                }
                if (state.is(BlockTags.ICE) || state.is(Blocks.SNOW_BLOCK)) ice++;
                if (state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.MOSSY_COBBLESTONE) || state.is(Blocks.ROOTED_DIRT)
                        || state.is(Blocks.CLAY)) moss++;
                break;
            }
            reach[way] = (i - 1) * STEP;
        }
        int narrow = Integer.MAX_VALUE;
        double across = 0;
        for (int way = 0; way < WAYS / 2; way++) {
            int both = reach[way] + reach[way + WAYS / 2] + 1;
            narrow = Math.min(narrow, both);
            across += both / (WAYS / 2.0);
        }
        double low = wet == 0 ? 1 : (double) shallow / wet;
        Climate climate = !cave ? climate(level, surface) : sulfur >= SULFUR_ENDS ? Climate.SULFUR
                : ice >= ICE_ENDS || cold(level, surface) && ice > 0 ? Climate.COLD
                : moss >= MOSS_ENDS || level.getBiome(surface).is(Biomes.LUSH_CAVES) ? Climate.MOSS : Climate.CAVE;
        Climate sea = cave || surface.getY() > level.getSeaLevel() ? null : sea(level, surface);
        Body body;
        if (cave) body = across < LAKE ? Body.STREAM : Body.HALL;
        else if (sea != null) body = Body.MOUTH;
        else if (across >= GREAT) body = Body.GREAT;
        else if ((low >= SHALLOW || reeds >= REEDS) && across >= RIVER) body = Body.MARSH;
        else if (across >= LAKE && narrow >= RIVER) body = Body.LAKE;
        else if (!runs) body = Body.POND;
        else body = narrow >= RIVER ? Body.RIVER : Body.BROOK;
        if (sea == Climate.HOT && CoralReef.near(level, surface)) body = Body.LAGOON;
        // A river takes its warmth to the sea, but what lives in its mouth comes from there.
        if (sea == Climate.HOT) climate = Climate.HOT;
        return new Water(body, climate, narrow, across, low, reeds, runs);
    }

    static Climate climate(ServerLevel level, BlockPos pos) {
        var biome = level.getBiome(pos);
        if (cold(level, pos)) return Climate.COLD;
        if (WaterfallBiomes.jungle(biome) || biome.is(Biomes.MANGROVE_SWAMP) || biome.is(Biomes.WARM_OCEAN)) return Climate.HOT;
        return WaterfallBiomes.savanna(biome) || WaterfallBiomes.desert(biome) || WaterfallBiomes.canyon(biome)
                ? Climate.DRY : Climate.MILD;
    }

    private static boolean cold(ServerLevel level, BlockPos pos) {
        Biome biome = level.getBiome(pos).value();
        return biome.coldEnoughToSnow(pos, level.getSeaLevel()) || biome.getBaseTemperature() < 0.3F;
    }

    /** Whether the sea lies near: null where not, {@link Climate#HOT} where it is a warm one, else {@link Climate#MILD}. */
    private static Climate sea(ServerLevel level, BlockPos pos) {
        for (int way = 0; way < 8; way++) {
            for (int away = SEA / 2; away <= SEA; away += SEA / 2) {
                int x = pos.getX() + (int) Math.round(Math.cos(way * Math.PI / 4) * away);
                int z = pos.getZ() + (int) Math.round(Math.sin(way * Math.PI / 4) * away);
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) continue;
                var biome = level.getBiome(new BlockPos(x, pos.getY(), z));
                if (biome.is(BiomeTags.IS_OCEAN)) {
                    return biome.is(Biomes.WARM_OCEAN) || biome.is(Biomes.LUKEWARM_OCEAN) ? Climate.HOT : Climate.MILD;
                }
            }
        }
        return null;
    }

    // --- which fish

    /** The fish that come to a place now: mostly one of its own few, now and then any that can live there. */
    static Sort sort(long seed, BlockPos pos, Body body, Climate climate, RandomSource random) {
        SplittableRandom any = new SplittableRandom(random.nextLong());
        if (random.nextInt(GUESTS) == 0) return sort(body, climate, any);
        SplittableRandom place = new SplittableRandom(WatercoursePlanner.mix(seed ^ PLACE_SALT, pos.getX() >> PLACE, pos.getZ() >> PLACE));
        // How many kinds a place has differs too.
        int kinds = body.kinds - place.nextInt(1 + body.kinds / 2);
        for (int i = random.nextInt(kinds); i > 0; i--) place = place.split();
        Sort own = sort(body, climate, place);
        return own.look != null && random.nextInt(STRAYS) == 0 ? stray(any) : own;
    }

    private static Sort sort(Body body, Climate climate, SplittableRandom random) {
        double all = 0;
        for (int i = 0; i < 4; i++) all += body.weights[i] * climate.weights[i];
        double at = random.nextDouble() * all;
        int kind = 0;
        while (kind < 3 && (at -= body.weights[kind] * climate.weights[kind]) >= 0) kind++;
        return switch (kind) {
            case 0 -> new Sort(EntityTypes.SALMON, null, false);
            case 1 -> new Sort(EntityTypes.COD, null, false);
            case 2 -> new Sort(EntityTypes.TROPICAL_FISH, look(climate, random), false);
            default -> new Sort(EntityTypes.PUFFERFISH, null, false);
        };
    }

    /** A look whose colours suit the climate. */
    private static TropicalFish.Variant look(Climate climate, SplittableRandom random) {
        if (random.nextDouble() < COMMON) {
            List<TropicalFish.Variant> fit = TropicalFish.COMMON_VARIANTS.stream()
                    .filter(look -> climate.bodies.contains(look.baseColor()) && climate.marks.contains(look.patternColor())).toList();
            if (!fit.isEmpty()) return pick(fit, random);
        }
        return new TropicalFish.Variant(pick(List.of(TropicalFish.Pattern.values()), random), pick(climate.bodies, random),
                pick(climate.marks, random));
    }

    private static Sort stray(SplittableRandom random) {
        List<DyeColor> colors = List.of(DyeColor.values());
        return new Sort(EntityTypes.TROPICAL_FISH, new TropicalFish.Variant(pick(List.of(TropicalFish.Pattern.values()), random),
                pick(colors, random), pick(colors, random)), true);
    }

    private static <T> T pick(List<T> all, SplittableRandom random) {
        return all.get(random.nextInt(all.size()));
    }
}
