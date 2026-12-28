package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import wherewaterfalls.StillWater.Form;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.List;

/**
 * What lies and grows in and around the water {@link RiverPonds} adds: reeds and grass on tussocks and wet shores, mud and
 * clay under them, sand and gravel in river mouths, and ice where it freezes. All of it comes in groups with open shore
 * between them, as the climate has it.
 */
final class PondLife {
    private static final long SALT = 0x506F6E644C696665L;
    private static final BlockState FIREFLIES = BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace("firefly_bush"))
            .orElse(Blocks.SHORT_GRASS).defaultBlockState();

    private PondLife() {}

    static void decorate(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        for (WatercourseShape shape : shapes) {
            for (StillWater body : shape.ponds.known()) {
                if (!body.touches(x0, z0, x0 + 15, z0 + 15)) continue;
                long course = shape.course.cell().key();
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        Column column = field[dx + 1][dz + 1];
                        int x = x0 + dx;
                        int z = z0 + dz;
                        if (column.course() != course || column.kind() != Kind.WATER && column.kind() != Kind.BANK) continue;
                        byte mark = body.mark(x, z);
                        boolean wet = StillWater.wet(mark);
                        double away = body.away(x, z);
                        if (wet != (column.kind() == Kind.WATER) || column.level() != body.level(x, z) || !wet && away > 6) continue;
                        if (wet) water(level, body, column, mark, away, x, z);
                        else ground(level, body, column, mark, away, x, z);
                    }
                }
            }
        }
    }

    private static boolean freezes(Holder<Biome> biome, WorldGenLevel level, BlockPos pos) {
        return biome.value().coldEnoughToSnow(pos, level.getSeaLevel());
    }

    /** Whether it is warm and wet enough for mud and reeds. */
    private static boolean mild(Holder<Biome> biome) {
        return biome.value().getBaseTemperature() >= 0.45F;
    }

    private static void water(WorldGenLevel level, StillWater body, Column column, byte mark, double in, int x, int z) {
        long seed = level.getSeed() ^ SALT;
        BlockPos surface = new BlockPos(x, column.level(), z);
        BlockState state = level.getBlockState(surface);
        Holder<Biome> biome = level.getBiome(surface);
        if (freezes(biome, level, surface)) {
            // Small still waters freeze over, and lakes along their shore. What keeps the course open is taken away there.
            boolean closed = body.form == Form.POND || body.form == Form.OXBOW
                    || body.form == Form.LAKE && in < 2.4 + 2 * WatercourseBanks.noise(seed, x / 9.0, z / 9.0);
            if (closed && mark != StillWater.RUN && !column.wide() && state.is(Blocks.LIGHT)) {
                set(level, surface, Blocks.WATER.defaultBlockState());
            }
            return;
        }
        if (body.form == Form.MOUTH) {
            floor(level, new BlockPos(x, column.bed(), z), sand(biome, seed, x, z));
            return;
        }
        boolean wild = mild(biome) && biome.value().hasPrecipitation();
        if (mark == StillWater.REEDS || body.form != Form.LAKE && in < 1.8) {
            int patch = WatercourseBeds.patch(seed + 1, 5, x, z);
            Block floor = patch < 24 ? Blocks.CLAY : patch < (wild ? 78 : 40) ? wild ? Blocks.MUD : Blocks.DIRT : null;
            if (floor != null) floor(level, new BlockPos(x, column.bed(), z), floor);
        }
        if (!wild || column.wide() || !state.is(Blocks.WATER) || !state.getFluidState().isSource()) return;
        // A few pads in small groups, and none on most waters.
        BlockPos above = surface.above();
        if (mark != StillWater.RUN && in < 5 && Waterscape.group(seed + 2, 26, 2.8, 3, x, z) && roll(seed + 3, x, z) < 34
                && level.getBlockState(above).isAir()) {
            set(level, above, Blocks.LILY_PAD.defaultBlockState());
        }
    }

    /** What the bars and beds of a mouth are made of. */
    private static Block sand(Holder<Biome> biome, long seed, int x, int z) {
        boolean stony = biome.is(Biomes.STONY_SHORE) || biome.value().getBaseTemperature() < 0.4F && !biome.is(BiomeTags.IS_BEACH);
        int patch = WatercourseBeds.patch(seed + 4, 7, x, z);
        return stony ? patch < 14 ? Blocks.SAND : Blocks.GRAVEL : patch < 10 ? Blocks.GRAVEL : Blocks.SAND;
    }

    private static void floor(WorldGenLevel level, BlockPos pos, Block block) {
        BlockState under = level.getBlockState(pos.below());
        if (!WatercourseFeature.holds(level.getBlockState(pos)) || !WatercourseFeature.holds(under)) return;
        set(level, pos, block.defaultBlockState());
    }

    private static void ground(WorldGenLevel level, StillWater body, Column column, byte mark, double away, int x, int z) {
        long seed = level.getSeed() ^ SALT;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, column.level() + 5, z);
        while (pos.getY() >= column.level() && !WatercourseFeature.holds(level.getBlockState(pos))) {
            // Below water there is nothing to dress.
            if (!level.getFluidState(pos).isEmpty()) return;
            pos.move(0, -1, 0);
        }
        int over = pos.getY() - column.level();
        if (over < 0 || over > 4) return;
        BlockPos top = pos.immutable();
        BlockPos above = top.above();
        BlockState state = level.getBlockState(top);
        Holder<Biome> biome = level.getBiome(top);
        if (body.form == Form.MOUTH) {
            bar(level, column, mark, away, top, biome, seed);
            return;
        }
        if (!level.getBlockState(above).isAir() || !Waterscape.isSoil(state)) return;
        if (freezes(biome, level, above)) return;
        boolean rain = biome.value().hasPrecipitation();
        boolean mild = mild(biome);
        boolean marsh = body.form == Form.MARSH || body.form == Form.OXBOW;
        boolean edge = away < 1.3;
        if (over <= 1 && rain && edge && marsh && WatercourseBeds.patch(seed + 5, 3.4, x, z) < (mild ? 26 : 9)
                && WatercourseFeature.holds(level.getBlockState(top.below()))) {
            set(level, top, (mild ? Blocks.MUD : Blocks.COARSE_DIRT).defaultBlockState());
            state = level.getBlockState(top);
        }
        int roll = roll(seed + 6, x, z);
        // Stands of reeds with open shore between them, close together only in marshes.
        double stand = WatercourseBanks.noise(seed + 7, x / 6.5, z / 6.5) + 0.35 * WatercourseBanks.noise(seed + 8, x / 2.2, z / 2.2);
        if (over == 0 && edge && mild && stand > (marsh ? -0.12 : 0.42) && roll < (marsh ? 72 : 48) && cane(level, top, seed)) return;
        if (!rain && !biome.is(BiomeTags.IS_SAVANNA)) return;
        if (!state.is(Blocks.GRASS_BLOCK) || over > 2) return;
        double green = WatercourseBanks.noise(seed + 9, x / 7.0, z / 7.0) + (marsh ? 0.55 : 0) - 0.08 * away;
        if (green < 0) return;
        // A marsh is overgrown closely, with taller grass in it than around it.
        boolean lush = body.form == Form.MARSH && away < 3;
        if (roll < (lush ? 17 : 5) && mild) tall(level, above, Blocks.TALL_GRASS);
        else if (roll < 7 && !mild) tall(level, above, Blocks.LARGE_FERN);
        else if (roll < (lush ? 20 : 9) && marsh && mild) plant(level, above, FIREFLIES);
        else if (roll < (lush ? 58 : 28)) plant(level, above, (mild ? Blocks.SHORT_GRASS : roll < 18 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState());
    }

    /** Sand or gravel on the bars of a mouth and on the low shore along its arms, with a tuft here and there. */
    private static void bar(WorldGenLevel level, Column column, byte mark, double away, BlockPos top, Holder<Biome> biome, long seed) {
        int x = top.getX();
        int z = top.getZ();
        double wide = 2.2 + 2.4 * WatercourseBanks.noise(seed + 10, x / 8.0, z / 8.0);
        if (mark != StillWater.BAR && (away > wide || top.getY() > column.level() + 1)) return;
        // The middle of a broad bar is overgrown where the land behind it is green.
        boolean green = mark == StillWater.BAR && away > 3.4 + 1.6 * WatercourseBanks.noise(seed + 11, x / 5.0, z / 5.0)
                && biome.value().hasPrecipitation() && !biome.is(BiomeTags.IS_BEACH) && !biome.is(BiomeTags.IS_OCEAN);
        if (!green) {
            Block block = sand(biome, seed, x, z);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, top.getY(), z);
            int from = top.getY();
            while (from > top.getY() - 3 && WatercourseFeature.holds(level.getBlockState(pos.setY(from - 1)))) from--;
            // Something that stays has to lie under loose ground.
            for (int y = from + 1; y <= top.getY(); y++) set(level, pos.setY(y).immutable(), block.defaultBlockState());
            if (from == top.getY()) return;
        }
        BlockPos above = top.above();
        if (!level.getBlockState(above).isAir() || freezes(biome, level, above)) return;
        int roll = roll(seed + 12, x, z);
        boolean stand = WatercourseBanks.noise(seed + 13, x / 5.0, z / 5.0) > 0.34;
        if (stand && mild(biome) && top.getY() == column.level() && roll < 40) cane(level, top, seed);
        else if (green && level.getBlockState(top).is(Blocks.GRASS_BLOCK) && roll < 24) plant(level, above, Blocks.SHORT_GRASS.defaultBlockState());
    }

    private static boolean cane(WorldGenLevel level, BlockPos ground, long seed) {
        BlockState cane = Blocks.SUGAR_CANE.defaultBlockState();
        if (!level.getBlockState(ground.above()).isAir() || !cane.canSurvive(level, ground.above())) return false;
        int height = 1 + roll(seed + 14, ground.getX(), ground.getZ()) % 3;
        for (int k = 1; k <= height && level.getBlockState(ground.above(k)).isAir(); k++) set(level, ground.above(k), cane);
        return true;
    }

    private static void plant(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (level.getBlockState(pos).isAir() && plant.canSurvive(level, pos)) set(level, pos, plant);
    }

    private static void tall(WorldGenLevel level, BlockPos pos, Block plant) {
        BlockState lower = plant.defaultBlockState();
        if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.above()).isAir() || !lower.canSurvive(level, pos)) return;
        set(level, pos, lower);
        set(level, pos.above(), lower.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static int roll(long seed, int x, int z) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % 100);
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }
}
