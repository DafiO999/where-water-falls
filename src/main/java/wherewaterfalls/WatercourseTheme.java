package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.Direction;

/**
 * The look of a stretch of a watercourse, taken from the land it crosses. Each of the mod's nine designs lives on as a
 * theme: it steers which shapes the course's drops take and how deep its gorges are cut, the rock its cuts expose,
 * the bed under its water and how its banks and pools are dressed.
 */
enum WatercourseTheme {
    /** The original colossal falls: horseshoes and curtains, layered stone, green banks and lily-padded pools. */
    TEMPERATE,
    /** Long tiered cascades between tarns, in the mountains' own rock. */
    ALPINE,
    /** Narrow slots and terraced walls of banded terracotta. */
    SANDSTONE,
    /** Tall thin veils over mossy faces. */
    CLOUD_FOREST,
    /** Wide curtains with recesses behind them, between basalt columns. */
    BASALT,
    /** Meltwater running over the cold rock of snowfields, with a floe or two in its pools. */
    GLACIER,
    /** Straight drops over layered sea cliffs. */
    COASTAL,
    /** Calcite and dripstone around a skylight into a cave. */
    CAVERN,
    /** Broad, shallow terraces in red rock. */
    SAVANNA,
    /** Alcoves of layered sandstone around round pools, with sand beaches and green shores. */
    OASIS,
    /** Karst country: lakes behind grown dams, domes and pale ledged cliffs. See {@link TravertineFalls}. */
    TRAVERTINE,
    /** Warm pools between snow and bare stone, which a few courses have beside them. See {@link HotSprings}. */
    HOT_SPRING,
    /** Still pools between pale stones and moss, under blossoming trees. See {@link CherryFalls}. */
    CHERRY;

    private static final long BAND_SALT = 0x42616E6473546865L;

    /** The theme a biome gives the stretch of a course that crosses it. Cold peaks come first, the plainest last. */
    static WatercourseTheme of(Holder<Biome> biome) {
        if (WaterfallBiomes.glacier(biome)) return GLACIER;
        if (WaterfallBiomes.canyon(biome)) return SANDSTONE;
        if (WaterfallBiomes.jungle(biome)) return CLOUD_FOREST;
        if (WaterfallBiomes.savanna(biome)) return SAVANNA;
        if (WaterfallBiomes.mountain(biome)) return ALPINE;
        if (WaterfallBiomes.rockySlope(biome)) return BASALT;
        if (WaterfallBiomes.desert(biome)) return OASIS;
        return TEMPERATE;
    }

    /**
     * How deep a gorge a course of this theme may cut below a fall while gathering the drops after it into one, for
     * a roll from 0 to 1. Deeper gorges make fewer, taller falls.
     */
    int gorge(double roll) {
        return switch (this) {
            case ALPINE -> roll < 0.4 ? 0 : roll < 0.8 ? 6 : 10;
            case SAVANNA -> roll < 0.5 ? 0 : roll < 0.85 ? 6 : 10;
            // Many canyons keep their low, broad falls; the others are cut deep.
            case SANDSTONE -> roll < 0.35 ? 0 : roll < 0.6 ? 6 : roll < 0.8 ? 10 : 14;
            case OASIS -> roll < 0.25 ? 6 : roll < 0.6 ? 10 : 14;
            case BASALT -> roll < 0.15 ? 10 : roll < 0.5 ? 15 : 20;
            case CLOUD_FOREST -> roll < 0.1 ? 0 : roll < 0.4 ? 6 : roll < 0.75 ? 10 : 14;
            default -> roll < 0.15 ? 0 : roll < 0.5 ? 6 : roll < 0.8 ? 10 : 14;
        };
    }

    /** Extra half width of the stream. */
    float widen() {
        return switch (this) {
            case SAVANNA -> 1.0F;
            case BASALT -> 0.5F;
            default -> 0.0F;
        };
    }

    /**
     * How strongly this theme favours each shape of a tall drop, as factors on the base weights of a curtain,
     * horseshoe, fan, veil and slot.
     */
    double[] styleFactors() {
        return switch (this) {
            case TEMPERATE -> new double[]{1, 2, 1, 1, 1};
            case ALPINE -> new double[]{0.5, 0.3, 4, 0.3, 0.6};
            case SANDSTONE -> new double[]{1.6, 0.5, 0.6, 0.6, 3};
            case OASIS -> new double[]{2, 0.5, 0.3, 2.5, 0.6};
            case CLOUD_FOREST -> new double[]{1.6, 0.8, 0.9, 2, 0.5};
            case BASALT -> new double[]{3, 0.5, 0.3, 0.5, 0.5};
            case GLACIER -> new double[]{1.5, 0.7, 1, 0.5, 1};
            case COASTAL -> new double[]{3, 0.5, 0.5, 1, 0.3};
            case CAVERN -> new double[]{1, 1, 1, 1, 1};
            case SAVANNA -> new double[]{1.5, 0.7, 1, 0.5, 0.5};
            case TRAVERTINE -> new double[]{2, 0.4, 0.7, 1, 0.4};
            case HOT_SPRING -> new double[]{1, 0.5, 1, 0.5, 0.8};
            case CHERRY -> new double[]{1, 1, 1, 1, 1};
        };
    }

    /** How many tiers a fall of this height comes down in where it fans out. */
    int tiers(int drop) {
        if (this == ALPINE) return drop >= 18 ? 4 : drop >= 10 ? 3 : 2;
        return drop >= 14 ? 3 : 2;
    }

    /** How long the pool of a tier is, along the course: in the mountains long enough to be a small tarn. */
    int tierPool() {
        return this == ALPINE ? 5 : 3;
    }

    /** Small drops at most this high become terraces even outside a run of them. */
    int terraceDrop() {
        return this == SAVANNA ? 3 : 0;
    }

    /** Whether a drop of three to five blocks always stays a narrow step rather than widening into a curtain. */
    boolean narrowSmallDrops() {
        return this == ALPINE;
    }

    /** How much higher than the lip the ground beside it must rise for a slot's sheer walls. */
    int slotWalls() {
        return this == SANDSTONE ? 2 : 4;
    }

    /** The smallest drop that can fall as a veil. */
    int veilDrop() {
        return this == CLOUD_FOREST ? 6 : 9;
    }

    /** Whether every tall curtain gets a recess behind it, and its lip can grow wider. */
    boolean broadCurtains() {
        return this == BASALT;
    }

    /** Whether the plunge pools below falls widen into tarns. */
    boolean tarns() {
        return this == ALPINE;
    }

    /** Whether the soil a cut exposes under the top block shows the theme's rock too, as in dry, rocky country. */
    boolean bandsSoil() {
        return this == SANDSTONE || this == SAVANNA || this == BASALT || this == COASTAL || this == CAVERN || this == OASIS;
    }

    /** Whether the banks are lush: lily pads, reeds and ferns by calm pools, moss where the spray reaches. */
    boolean lush() {
        return this == TEMPERATE || this == CLOUD_FOREST || this == COASTAL || this == BASALT
                || this == TRAVERTINE || this == CHERRY;
    }

    /** How a recess behind a fall is dressed, or null to leave it bare. */
    Waterscape.CaveStyle grotto(long hash) {
        return switch (this) {
            case CLOUD_FOREST -> Waterscape.CaveStyle.LUSH;
            case TEMPERATE -> (hash & 7) == 0 ? Waterscape.CaveStyle.LUSH : (hash & 7) < 3 ? Waterscape.CaveStyle.DRIPSTONE : null;
            case GLACIER, SANDSTONE, HOT_SPRING, CHERRY -> null;
            case BASALT, COASTAL, OASIS -> (hash & 1) == 0 ? Waterscape.CaveStyle.LUSH : null;
            default -> Waterscape.CaveStyle.DRIPSTONE;
        };
    }

    /** Whether cuts show the theme's own bands of rock rather than the land's. */
    boolean banded() {
        return this != ALPINE && this != GLACIER && this != HOT_SPRING;
    }

    /** How far the bands of a column lie below their usual height: they rise and dip gently across the land. */
    static int drift(long seed, int x, int z) {
        return (int) Math.floor(3 * WatercourseBanks.noise(seed ^ BAND_SALT, x / 11.0, z / 11.0)
                + 0.8 * WatercourseBanks.noise(seed ^ BAND_SALT, x / 3.0, z / 3.0));
    }

    /**
     * The rock a cut shows at a height, moved by the column's {@link #drift}, in bands that cross the course; null
     * where the theme keeps the land's own rock.
     */
    BlockState band(long seed, int y) {
        int layer = Math.floorDiv(y, 2);
        long roll = WatercoursePlanner.mix(seed ^ BAND_SALT ^ ordinal(), layer, 0) >>> 1;
        int pick = (int) (roll % 100);
        return switch (this) {
            // The rock the land itself shows, so a cut looks like any other hillside there.
            case TEMPERATE, CLOUD_FOREST -> pick < 70 ? Blocks.STONE.defaultBlockState() : Blocks.ANDESITE.defaultBlockState();
            case SANDSTONE -> pick < 22 ? Blocks.TERRACOTTA.defaultBlockState()
                    : pick < 40 ? Blocks.DYED_TERRACOTTA.orange().defaultBlockState()
                    : pick < 54 ? Blocks.DYED_TERRACOTTA.yellow().defaultBlockState()
                    : pick < 68 ? Blocks.DYED_TERRACOTTA.red().defaultBlockState()
                    : pick < 78 ? Blocks.DYED_TERRACOTTA.brown().defaultBlockState()
                    : pick < 88 ? Blocks.DYED_TERRACOTTA.white().defaultBlockState()
                    : pick < 94 ? Blocks.DYED_TERRACOTTA.lightGray().defaultBlockState()
                    : Blocks.RED_SANDSTONE.defaultBlockState();
            case BASALT -> pick < 70 ? Blocks.BASALT.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y)
                    : pick < 85 ? Blocks.SMOOTH_BASALT.defaultBlockState() : Blocks.TUFF.defaultBlockState();
            case COASTAL -> pick < 50 ? Blocks.STONE.defaultBlockState() : pick < 80 ? Blocks.ANDESITE.defaultBlockState()
                    : Blocks.TUFF.defaultBlockState();
            case CAVERN -> pick < 40 ? Blocks.CALCITE.defaultBlockState() : pick < 70 ? Blocks.STONE.defaultBlockState()
                    : Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case SAVANNA -> pick < 35 ? Blocks.TERRACOTTA.defaultBlockState()
                    : pick < 60 ? Blocks.DYED_TERRACOTTA.orange().defaultBlockState()
                    : pick < 85 ? Blocks.RED_SANDSTONE.defaultBlockState()
                    : Blocks.DYED_TERRACOTTA.brown().defaultBlockState();
            // DesertFalls lays the layers of its own courses.
            case OASIS -> Blocks.SANDSTONE.defaultBlockState();
            case TRAVERTINE -> Blocks.CALCITE.defaultBlockState();
            case CHERRY -> CherryGround.band(pick);
            case ALPINE, GLACIER, HOT_SPRING -> null;
        };
    }

    private static final long FACE_SALT = 0x466163655468656DL;

    /**
     * The rock a fall breaks over: the bands of the cut beside it, and moss in patches where the land is wet.
     */
    BlockState face(long seed, int x, int y, int z, BlockState natural, boolean moss) {
        if (this == CLOUD_FOREST) return JungleFalls.face(seed, x, y, z, natural, moss);
        double patch = patch(seed, x, y, z);
        if (moss && patch > 0.38) {
            return patch > 0.55 ? Blocks.MOSS_BLOCK.defaultBlockState() : Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        }
        return banded() ? band(seed, y + drift(seed, x, z)) : natural;
    }

    /** Where moss lies on the rock of a fall, from -1 to 1. */
    static double patch(long seed, int x, int y, int z) {
        return WatercourseBanks.noise(seed ^ FACE_SALT, x / 2.4, y / 2.8, z / 2.4);
    }

    /** Rock that has fallen from the theme's walls, for a roll from 0 to 99. */
    BlockState boulder(int roll) {
        return switch (this) {
            case CLOUD_FOREST -> JungleFalls.boulder(roll);
            case TEMPERATE -> roll < 45 ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                    : roll < 75 ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.STONE.defaultBlockState();
            case ALPINE, GLACIER -> IceFalls.boulder(this, roll);
            case COASTAL -> roll < 50 ? Blocks.STONE.defaultBlockState()
                    : roll < 80 ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.ANDESITE.defaultBlockState();
            case OASIS -> Blocks.SANDSTONE.defaultBlockState();
            case SANDSTONE -> roll < 60 ? Blocks.TERRACOTTA.defaultBlockState()
                    : Blocks.RED_SANDSTONE.defaultBlockState();
            case SAVANNA -> roll < 55 ? Blocks.GRANITE.defaultBlockState() : Blocks.TERRACOTTA.defaultBlockState();
            case BASALT -> roll < 60 ? Blocks.SMOOTH_BASALT.defaultBlockState() : Blocks.TUFF.defaultBlockState();
            case CAVERN -> roll < 50 ? Blocks.CALCITE.defaultBlockState() : Blocks.STONE.defaultBlockState();
            case TRAVERTINE -> TravertineFalls.boulder(roll);
            case CHERRY -> CherryGround.stone(roll);
            case HOT_SPRING -> roll < 60 ? Blocks.TUFF.defaultBlockState() : Blocks.STONE.defaultBlockState();
        };
    }

    /** Whether a cut may show this block as the theme's rock instead: plain stone, never soil, ore or built blocks. */
    static boolean bandable(BlockState state) {
        return Waterscape.isBandable(state);
    }
}
