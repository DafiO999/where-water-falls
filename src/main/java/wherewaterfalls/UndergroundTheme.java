package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.SplittableRandom;

/** What an underground river's caverns are made of and what grows in them. */
enum UndergroundTheme {
    /** Pale layered rock with dripstone. */
    LIMESTONE(new Block[][]{{null, null, Blocks.DRIPSTONE_BLOCK, Blocks.DRIPSTONE_BLOCK, Blocks.CALCITE, null},
            {Blocks.CALCITE, null, Blocks.CALCITE, Blocks.DIORITE, Blocks.CALCITE, Blocks.DRIPSTONE_BLOCK},
            {Blocks.GRANITE, null, Blocks.DRIPSTONE_BLOCK, Blocks.GRANITE, Blocks.DRIPSTONE_BLOCK, Blocks.CALCITE},
            {Blocks.SANDSTONE, Blocks.DRIPSTONE_BLOCK, null, Blocks.SANDSTONE, Blocks.CALCITE, null}},
            new Block[]{Blocks.DRIPSTONE_BLOCK, Blocks.CALCITE, Blocks.CLAY}, 0.1F, 0.12F),
    /** Moss, glow berries and spore blossoms. */
    LUSH(new Block[][]{{Blocks.MOSS_BLOCK, null, Blocks.MOSS_BLOCK, Blocks.MOSSY_COBBLESTONE, null, Blocks.MOSS_BLOCK},
            {Blocks.MOSS_BLOCK, Blocks.ROOTED_DIRT, Blocks.PACKED_MUD, Blocks.MOSS_BLOCK, null, Blocks.ROOTED_DIRT},
            {null, Blocks.ANDESITE, null, Blocks.MOSS_BLOCK, Blocks.MOSSY_COBBLESTONE, null}},
            new Block[]{Blocks.CLAY, Blocks.MOSS_BLOCK, Blocks.CLAY}, 0.07F, 0.14F),
    /** Amethyst and calcite, as in a giant geode. */
    CRYSTAL(new Block[][]{{Blocks.SMOOTH_BASALT, Blocks.CALCITE, Blocks.AMETHYST_BLOCK, Blocks.CALCITE, null,
            Blocks.AMETHYST_BLOCK},
            {Blocks.CALCITE, Blocks.DIORITE, Blocks.CALCITE, Blocks.CALCITE, Blocks.AMETHYST_BLOCK, null},
            {Blocks.SMOOTH_BASALT, Blocks.SMOOTH_BASALT, Blocks.AMETHYST_BLOCK, Blocks.AMETHYST_BLOCK,
                    Blocks.SMOOTH_BASALT, null}}, new Block[]{Blocks.CALCITE, Blocks.AMETHYST_BLOCK, Blocks.SMOOTH_BASALT}, 0.07F,
            0.22F),
    /** Dark slate far below, lit from the water. */
    DEEP(new Block[][]{{Blocks.DEEPSLATE, null, Blocks.TUFF, Blocks.DEEPSLATE, Blocks.SMOOTH_BASALT, Blocks.TUFF},
            {Blocks.BLACKSTONE, Blocks.SMOOTH_BASALT, Blocks.DEEPSLATE, Blocks.BLACKSTONE, Blocks.TUFF,
                    Blocks.BLACKSTONE},
            {Blocks.DEEPSLATE, Blocks.SCULK, Blocks.DEEPSLATE, null, Blocks.DEEPSLATE, Blocks.SCULK},
            {Blocks.TUFF, Blocks.ANDESITE, Blocks.TUFF, Blocks.CALCITE, Blocks.TUFF, null}},
            new Block[]{Blocks.DEEPSLATE, Blocks.TUFF, Blocks.SMOOTH_BASALT}, 0.2F, 0.36F),
    /** Blue and packed ice under the snowfields. */
    ICE(new Block[][]{{Blocks.PACKED_ICE, Blocks.SNOW_BLOCK, Blocks.PACKED_ICE, Blocks.BLUE_ICE, null, Blocks.PACKED_ICE},
            {Blocks.BLUE_ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.PACKED_ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE},
            {Blocks.SNOW_BLOCK, Blocks.SNOW_BLOCK, null, Blocks.PACKED_ICE, Blocks.SNOW_BLOCK, Blocks.CALCITE}},
            new Block[]{Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.PACKED_ICE}, 0.09F, 0.16F),
    /** Black rock around rivers of lava, which alone light it; see {@link LavaFalls}. Never drawn for a river of water. */
    LAVA(new Block[][]{{Blocks.BASALT, Blocks.BLACKSTONE, Blocks.BLACKSTONE, Blocks.BLACKSTONE, Blocks.SMOOTH_BASALT,
            Blocks.DEEPSLATE},
            {Blocks.TUFF, Blocks.DEEPSLATE, Blocks.DEEPSLATE, Blocks.DEEPSLATE, Blocks.BLACKSTONE, Blocks.BLACKSTONE},
            {Blocks.BLACKSTONE, Blocks.SMOOTH_BASALT, Blocks.SMOOTH_BASALT, Blocks.BASALT, Blocks.BASALT, Blocks.BLACKSTONE},
            {Blocks.DEEPSLATE, Blocks.TUFF, Blocks.TUFF, Blocks.SMOOTH_BASALT, Blocks.SMOOTH_BASALT, Blocks.BLACKSTONE}},
            new Block[]{Blocks.BLACKSTONE, Blocks.MAGMA_BLOCK, Blocks.BASALT}, 0, 0),
    /** Sulfur and cinnabar, as in the game's sulfur caves; see {@link SulfurFalls} for where. */
    SULFUR(SulfurFalls.ROCKS, SulfurFalls.BED, 0.12F, 0.1F),
    /** Warm pools in dark rock with pale crust around them; see {@link HotSpringHalls} for where. */
    HOT_SPRING(HotSpringHalls.ROCKS, HotSpringHalls.BED, 0.05F, 0);

    /** Mixes of rock; each hall takes one. */
    private final Block[][] rocks;
    private final Block[] bed;
    /** Share of wall blocks that carry glow lichen. */
    final float lichen;
    /** Share of the lake bed, in patches, where sea pickles glow. */
    final float pickles;

    UndergroundTheme(Block[][] rocks, Block[] bed, float lichen, float pickles) {
        this.rocks = rocks;
        this.bed = bed;
        this.lichen = lichen;
        this.pickles = pickles;
    }

    /**
     * How one hall and the passages beside it wear a theme: which rock, in layers or patches of what size, how the layers
     * lean, fold and break into ledges, and how much hangs, stands and glows in it.
     */
    record Look(UndergroundTheme theme, Block[] rock, boolean layered, double across, double thick, double leanX,
                double leanZ, double fold, int ledge, double hanging, double standing, double glow) {
        /** Cuts a slope into ledges, as rock breaks along its layers; {@code rough} frays their edges. */
        int ledge(int base, int y, double rough) {
            if (ledge < 2 || y - base < ledge) return y;
            return base + Math.floorDiv((int) Math.round(y - base + rough), ledge) * ledge;
        }

        /** The rock of a wall, floor or roof here, or {@code natural} where the look leaves the ground as it is. */
        BlockState rock(long seed, int x, int y, int z, BlockState natural) {
            double height = y;
            if (layered) {
                height += x * leanX + z * leanZ + UndergroundRiver.noise(seed ^ 0x466F6C64L, x / 19.0, 0, z / 19.0) * fold;
            }
            Block block = pick(rock, seed, x / across, height / thick, z / across);
            return block == null ? natural : block.defaultBlockState();
        }
    }

    Look look(long key) {
        if (this == SULFUR) return SulfurFalls.look(key);
        SplittableRandom random = new SplittableRandom(WatercoursePlanner.mix(key ^ 0x4C6F6F6BL, ordinal(), 0));
        // Flat, wide patches read as layers of rock; the other themes mostly grow in rounder ones.
        boolean layered = random.nextDouble() < switch (this) {
            case LIMESTONE -> 0.9;
            case DEEP -> 0.65;
            case ICE -> 0.5;
            case LUSH, CRYSTAL -> 0.15;
            case SULFUR -> 0;
            case HOT_SPRING -> 0.3;
            case LAVA -> 0.6;
        };
        double across = layered ? 14 + random.nextDouble() * 20 : 6 + random.nextDouble() * 9;
        double thick = layered ? 1.6 + random.nextDouble() * 3.4 : across * (0.6 + random.nextDouble() * 0.7);
        double lean = random.nextDouble() * random.nextDouble() * 0.7;
        double way = random.nextDouble() * Math.PI * 2;
        return new Look(this, rocks[random.nextInt(rocks.length)], layered, across, thick, Math.cos(way) * lean,
                Math.sin(way) * lean, random.nextDouble() * 9,
                random.nextDouble() < (layered ? 0.85 : 0.35) ? 2 + random.nextInt(5) : 1, 0.4 + random.nextDouble() * 1.5,
                0.4 + random.nextDouble() * 1.5, 0.8 + random.nextDouble() * 0.9);
    }

    /** The same rock for a hall whose falls froze: more stone and less ice, so that the ice of the falls stands out. */
    static Look frozen(Look look) {
        return new Look(look.theme, FROZEN_ROCK, look.layered, look.across * 1.3, look.thick * 1.7, look.leanX, look.leanZ, look.fold, look.ledge, look.hanging,
                look.standing, look.glow);
    }

    private static final Block[] FROZEN_ROCK = {Blocks.CALCITE, null, null, null, Blocks.PACKED_ICE, Blocks.PACKED_ICE};

    BlockState bed(long seed, int x, int y, int z) {
        return pick(bed, seed ^ 0x426564L, x / 4.0, y / 4.0, z / 4.0).defaultBlockState();
    }

    private static Block pick(Block[] blocks, long seed, double x, double y, double z) {
        double noise = UndergroundRiver.noise(seed, x, y, z) * 0.8 + 0.5;
        return blocks[Math.clamp((int) (noise * blocks.length), 0, blocks.length - 1)];
    }

    /** Whether the theme may take a block's place: plain ground, never ore or anything built. */
    static boolean replaceable(BlockState state) {
        return Waterscape.isBandable(state) || state.is(BlockTags.DIRT) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CALCITE) || state.is(Blocks.SANDSTONE) || state.is(BlockTags.TERRACOTTA);
    }

    /**
     * The theme of a hall: {@code wanted}, the one its shape was drawn for, unless the biomes around and above it or
     * its depth call for another.
     */
    static UndergroundTheme choose(SplittableRandom random, UndergroundTheme wanted, Holder<Biome> cave,
                                   Holder<Biome> surface, BlockPos ground, int seaLevel, int y) {
        // A river of lava is one from end to end.
        if (wanted == LAVA) return LAVA;
        double roll = random.nextDouble();
        boolean cold = surface.value().coldEnoughToSnow(ground, seaLevel);
        boolean suits = switch (wanted) {
            case ICE -> cold && y >= -4;
            case DEEP -> y < 4;
            case LUSH -> y >= -20 && !cold;
            case LIMESTONE, CRYSTAL -> true;
            case SULFUR -> true;
            case HOT_SPRING -> true;
            case LAVA -> true;
        };
        if (cave.is(Biomes.LUSH_CAVES)) return LUSH;
        if (cave.is(Biomes.DEEP_DARK)) return DEEP;
        // Dripstone caves lean to limestone, yet a river that crosses them keeps its changes of scene.
        if (cave.is(Biomes.DRIPSTONE_CAVES)) return roll < 0.45 || !suits ? LIMESTONE : wanted;
        if (suits) return wanted;
        if (y < -4) return roll < 0.45 ? DEEP : roll < 0.8 ? CRYSTAL : LIMESTONE;
        if (cold) return roll < 0.75 ? ICE : CRYSTAL;
        if (WaterfallBiomes.jungle(surface)) return roll < 0.8 ? LUSH : LIMESTONE;
        return roll < 0.35 ? LIMESTONE : roll < 0.7 ? LUSH : CRYSTAL;
    }
}
