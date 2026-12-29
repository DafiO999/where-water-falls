package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dresses a carved watercourse in its theme: banded rock in its cuts, moss where the spray of a fall
 * reaches, plants and boulders on its banks, lily pads and reeds by calm pools, and dripstone or a
 * lush grotto in the recess behind a fall. Rock only ever replaces rock and plants only fill air, so the water stays
 * as contained as it was carved, and every choice comes from the position and the world seed, so a course looks the
 * same whatever order its chunks generate in.
 */
final class WatercourseDecoration {
    private static final long ACCENT_SALT = 0x416363656E745761L;
    private static final long DRIFT_SALT = 0x4472696674536E6FL;
    private static final long RUBBLE_SALT = 0x527562626C655761L;
    private static final long SPRAY_SALT = 0x5370726179576174L;
    private static final long POND_SALT = 0x506F6E6457617465L;
    private static final long GROTTO_SALT = 0x47726F74746F5761L;
    static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Banks this close to the water get accents on top. */
    private static final double ACCENT_REACH = 3;
    /** Banks this close to the water get fallen rock where they stand steep. */
    private static final double RUBBLE_REACH = 4;
    /** Drifts of snow lie on glacier banks this close to the water. */
    private static final double DRIFT_REACH = 5;
    /** How deep the soil of a bank reaches below its top block before a cut shows rock. */
    private static final int SOIL = 2;
    /** How far below the lowest water nearby a cut is dressed in the theme's rock. */
    private static final int BAND_DEPTH = 3;

    private WatercourseDecoration() {}

    /**
     * Dresses one carved column of the chunk: the rock of its cut, which is the theme's at the falls and the water's edge
     * and the land's own everywhere else, and moss where it faces a fall.
     *
     * @param top  the highest block the column can still have after carving
     * @param near how close the column is to a fall, see {@link FallGround#near}
     */
    static void dress(WorldGenLevel level, Column[][] field, int fx, int fz, BlockPos.MutableBlockPos pos, int top,
                      double near) {
        Column column = field[fx][fz];
        WatercourseTheme theme = column.theme();
        if (DesertFalls.dresses(theme)) return;
        long seed = level.getSeed();
        int x = pos.getX();
        int z = pos.getZ();
        if (IceFalls.wears(theme)) {
            IceFalls.dress(level, field, fx, fz, pos, top, near);
        } else if (theme.banded()) {
            // From a little below the deepest water beside it, so the walls of a deep pool are banded too.
            int low = column.kind() == Kind.WATER ? column.lowestWater() : column.level();
            for (int[] side : SIDES) {
                Column neighbour = field[fx + side[0]][fz + side[1]];
                if (neighbour.kind() == Kind.WATER) low = Math.min(low, neighbour.lowestWater());
            }
            int foot = BasaltFalls.foot(field, fx, fz);
            if (theme == WatercourseTheme.CLOUD_FOREST) low = Math.min(low, JungleFalls.foot(field, fx, fz));
            if (PunchbowlFalls.rocky(column)) low = Math.min(low, (int) column.foot());
            low = Math.min(low, foot) - BAND_DEPTH;
            int high = column.kind() == Kind.WATER ? column.bed() - 1 : Math.max(top, column.level() + 2);
            // The top block of a bank keeps its grass or sand; in dry country the soil under it shows the bands, and
            // elsewhere the soil deeper down, so a high face is rock rather than a wall of dirt.
            int surface = high;
            while (surface > low && level.getBlockState(pos.setY(surface)).isAir()) surface--;
            int drift = WatercourseTheme.drift(seed, x, z);
            boolean bare = near > 0 && !HorseshoeLakes.island(column) && JungleFalls.bare(seed, field, fx, fz, x, z);
            TemperateLook look = theme == WatercourseTheme.TEMPERATE ? TemperateLook.of(seed, column.course()) : null;
            SavannaGround.Look savanna = theme == WatercourseTheme.SAVANNA ? SavannaGround.look(seed, column.course()) : null;
            TravertineFalls.Look karst = TravertineFalls.dresses(theme) ? TravertineFalls.look(seed, column.course()) : null;
            // Further from the water every bank keeps its soil, as the hills around do. Where the theme shows, only the top
            // block of a bank stays earth, so its rock lines the water.
            int soil = column.kind() == Kind.BANK ? surface - (PunchbowlFalls.rocky(column) ? 0 : SOIL) : low;
            int rocky = column.kind() == Kind.BANK ? surface : low;
            BasaltFalls.Rock wall = BasaltFalls.rock(column, x, z, foot, seed);
            boolean loose = BasaltFalls.bare(field, fx, fz);
            for (int y = low; y <= high; y++) {
                BlockState state = level.getBlockState(pos.setY(y));
                boolean shown = FallGround.shows(near, seed, x, y, z);
                // Gray stone would look out of place in a cut through dry red land.
                boolean red = savanna != null && column.kind() == Kind.BANK;
                if (WatercourseTheme.bandable(state) ? shown || red : y < (shown ? rocky : soil) && (state.is(BlockTags.DIRT)
                        || loose && state.getBlock() instanceof FallingBlock)) {
                    BlockState rock = !shown && !red ? natural(state)
                            : theme == WatercourseTheme.CLOUD_FOREST ? JungleFalls.wall(seed, column, bare, x, y, z, state)
                            : look != null ? look.rock(seed, x, y, z, drift)
                            : savanna != null ? savanna.rock(x, y, z)
                            : karst != null ? TravertineFalls.rock(karst, seed, x, y, z)
                            : wall != null ? wall.at(y) : theme.band(seed, y + drift);
                    level.setBlock(pos, rock, Block.UPDATE_CLIENTS);
                }
            }
        }
        if (near > 0 && column.kind() == Kind.BANK && lush(level, theme, pos.set(x, column.level() + 1, z))) {
            spray(level, field, fx, fz, pos, theme, seed);
        }
    }

    /** The rock of the land where a cut shows it: what is there, or what lies under loose ground and soil. */
    static BlockState natural(BlockState state) {
        if (state.is(Blocks.RED_SAND)) return Blocks.RED_SANDSTONE.defaultBlockState();
        if (state.is(Blocks.SAND)) return Blocks.SANDSTONE.defaultBlockState();
        return WatercourseTheme.bandable(state) || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.CALCITE) ? state : Blocks.STONE.defaultBlockState();
    }

    /** Snow blown into drifts a block or two high along glacier water. */
    private static boolean drift(WorldGenLevel level, Column column, int x, int z, long seed,
                                 BlockPos.MutableBlockPos pos) {
        double deep = WatercourseBanks.noise(seed ^ DRIFT_SALT, x / 4.2, z / 4.2)
                + 0.3 * WatercourseBanks.noise(seed ^ DRIFT_SALT, x / 1.9, z / 1.9);
        if (deep < 0.25) return false;
        int y = column.level() + 8;
        while (y >= column.level() && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        if (y < column.level() || !WatercourseFeature.holds(level.getBlockState(pos.set(x, y, z)))) return false;
        // Snow only drifts where it stays.
        if (!level.getBiome(pos).value().coldEnoughToSnow(pos, level.getSeaLevel())) return false;
        int height = deep > 0.6 && column.excess() > 1 && column.excess() < DRIFT_REACH - 1.5 ? 2 : 1;
        for (int k = 1; k <= height && level.getBlockState(pos.set(x, y + k, z)).isAir(); k++) {
            set(level, pos.immutable(), Blocks.SNOW_BLOCK.defaultBlockState());
        }
        return true;
    }

    /**
     * Whether a lush theme really is lush here: it rains, without snow. Deserts and snowy country crossed by a
     * temperate course stay bare.
     */
    static boolean lush(WorldGenLevel level, WatercourseTheme theme, BlockPos pos) {
        if (!theme.lush()) return false;
        var biome = level.getBiome(pos).value();
        return biome.hasPrecipitation() && !biome.coldEnoughToSnow(pos, level.getSeaLevel());
    }

    /** Moss and mossy rock on a bank where it faces the falling water of a neighbouring column. */
    private static void spray(WorldGenLevel level, Column[][] field, int fx, int fz, BlockPos.MutableBlockPos pos,
                              WatercourseTheme theme, long seed) {
        int share = theme == WatercourseTheme.CLOUD_FOREST ? 45 : BasaltFalls.owns(theme) ? 12 : 25;
        for (int[] side : SIDES) {
            Column neighbour = field[fx + side[0]][fz + side[1]];
            if (neighbour.kind() != Kind.WATER) continue;
            int fallTop = fallTop(field, fx + side[0], fz + side[1]);
            if (fallTop < neighbour.level() + 3) continue;
            for (int y = neighbour.level() + 1; y <= fallTop; y++) {
                BlockState state = level.getBlockState(pos.setY(y));
                if (!WatercourseFeature.holds(state) || state.getBlock() instanceof FallingBlock) continue;
                if (theme == WatercourseTheme.TRAVERTINE) {
                    TravertineFalls.Look look = TravertineFalls.look(seed, field[fx][fz].course());
                    if (TravertineFalls.drips(look, seed, pos.getX(), y, pos.getZ())) {
                        level.setBlock(pos, Blocks.MOSS_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                    continue;
                }
                int roll = WatercourseBeds.patch(seed ^ SPRAY_SALT, 3.2, pos.getX(), y, pos.getZ());
                if (roll >= share) continue;
                level.setBlock(pos, roll < share / 3 || BasaltFalls.owns(theme) ? Blocks.MOSS_BLOCK.defaultBlockState()
                        : Blocks.MOSSY_COBBLESTONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    /** The top of the falling water in a wet column: the highest water beside it, or its own surface. */
    static int fallTop(Column[][] field, int fx, int fz) {
        int top = field[fx][fz].spill(field[fx][fz].level());
        for (int[] side : SIDES) {
            int nx = fx + side[0];
            int nz = fz + side[1];
            if (nx < 0 || nz < 0 || nx >= field.length || nz >= field.length) continue;
            if (field[nx][nz].wet()) top = Math.max(top, field[nx][nz].level());
        }
        return top;
    }

    /** Dresses the chunk's calm pools, the recesses behind its falls and the tops of its banks. */
    static void decorate(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        long seed = level.getSeed();
        int minX = x0;
        int minZ = z0;
        Waterscape.Editor editor = new Waterscape.Editor() {
            @Override
            public BlockState get(BlockPos pos) {
                return level.getBlockState(pos);
            }

            @Override
            public void set(BlockPos pos, BlockState state) {
                level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            }

            @Override
            public boolean editable(BlockPos pos) {
                return pos.getX() >= minX && pos.getX() < minX + 16 && pos.getZ() >= minZ && pos.getZ() < minZ + 16;
            }
        };
        List<BlockPos> lushPools = new ArrayList<>();
        List<BlockPos> calmWater = new ArrayList<>();
        Map<Long, List<BlockPos>> grottoes = new LinkedHashMap<>();
        Map<Long, WatercourseTheme> grottoThemes = new LinkedHashMap<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                int x = x0 + dx;
                int z = z0 + dz;
                if (GreatSources.owns(column)) {
                    if (column.kind() == Kind.BANK && column.sheer() == 0) beach(level, column, x, z, pos);
                    GreatSources.grow(level, column, x, z, pos);
                    if (column.kind() == Kind.WATER && calm(field, dx + 1, dz + 1)) IceFalls.floe(level, column, x, z, pos);
                    continue;
                }
                if (DesertFalls.dresses(column.theme())) {
                    DesertFalls.grow(level, column, x, z, FallGround.near(shapes, column, x, z));
                    if (column.kind() == Kind.BANK) continue;
                }
                // Dressed by HotSprings.
                if (column.theme() == WatercourseTheme.HOT_SPRING) continue;
                if (column.theme() == WatercourseTheme.CHERRY && column.kind() == Kind.BANK) {
                    CherryGround.grow(level, shapes, field, dx + 1, dz + 1, x, z);
                    continue;
                }
                switch (column.kind()) {
                    case WATER -> {
                        if (column.recessed()) {
                            List<BlockPos> air = grottoes.computeIfAbsent(column.course(), key -> new ArrayList<>());
                            grottoThemes.putIfAbsent(column.course(), column.theme());
                            for (int y = column.under() + 1; y <= column.roof(); y++) {
                                if (level.getBlockState(pos.set(x, y, z)).isAir()) air.add(new BlockPos(x, y, z));
                            }
                        } else if (calm(field, dx + 1, dz + 1)) {
                            if (IceFalls.floe(level, column, x, z, pos)) continue;
                            BlockPos surface = new BlockPos(x, column.level(), z);
                            if (!level.getBlockState(surface).is(Blocks.WATER)) continue;
                            WatercourseTheme theme = column.theme();
                            if (theme == WatercourseTheme.CLOUD_FOREST && JungleFalls.shallows(level, column, surface, seed)) continue;
                            // The pools in cherry groves stay clear.
                            if (theme == WatercourseTheme.CHERRY) continue;
                            if (column.wide() && lush(level, theme, surface)) lushPools.add(surface);
                            else calmWater.add(surface);
                        }
                    }
                    case OUTLET -> BasaltFalls.boulder(level, column, x, z, pos);
                    case BANK -> {
                        if (HorseshoeLakes.island(column)) {
                            // Its plants and trees are the land's own.
                            if (column.sheer() == 0) beach(level, column, x, z, pos);
                            continue;
                        }
                        // Whatever grows on the land grows on it too.
                        if (SpiralFalls.ground(column)) continue;
                        double near = FallGround.near(shapes, column, x, z);
                        if (BasaltFalls.wall(column)) {
                            BasaltFalls.top(level, column, x, z, pos, near);
                            continue;
                        }
                        if (ColossalFalls.wall(column) && ColossalFalls.bare(column)) continue;
                        if (CliffRivers.wall(column)) {
                            CliffRivers.strew(level, column, x, z, pos);
                            continue;
                        }
                        if (column.theme() == WatercourseTheme.TRAVERTINE) {
                            TravertineFalls.green(level, column, x, z, seed, pos, near);
                            continue;
                        }
                        if (near > 0 && column.excess() <= RUBBLE_REACH && rubble(level, column, x, z, seed, pos)) continue;
                        if (column.theme() == WatercourseTheme.GLACIER && column.excess() <= DRIFT_REACH
                                && drift(level, column, x, z, seed, pos)) {
                            continue;
                        }
                        boolean crowned = WatercourseRims.crowned(column);
                        if (!crowned) beach(level, column, x, z, pos);
                        if (column.sheer() < 0.5 && column.excess() <= ACCENT_REACH && !crowned) {
                            accent(level, column, x, z, seed, pos, near);
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        for (int i = 0; i < 256; i++) {
            Column column = field[(i >> 4) + 1][(i & 15) + 1];
            if (column.theme() == WatercourseTheme.CLOUD_FOREST && column.kind() != Kind.OUTLET) {
                JungleFalls.vines(level, field, (i >> 4) + 1, (i & 15) + 1, x0 + (i >> 4), z0 + (i & 15), seed);
            }
        }
        PunchbowlFalls.grow(level, shapes, field, x0, z0);
        hangAroundShafts(level, field, x0, z0, seed, editor);
        RandomSource random = RandomSource.create(WatercoursePlanner.mix(seed ^ POND_SALT, x0, z0));
        if (!lushPools.isEmpty()) Waterscape.dressPond(editor, random, lushPools, surface -> true, true, seed);
        for (BlockPos surface : calmWater) Waterscape.plantSeagrass(editor, random, surface, seed);
        var frozen = FrozenRivers.among(WatercoursePlanner.of(level.getLevel()), shapes);
        grottoes.forEach((Long course, List<BlockPos> air) -> {
            if (grottoThemes.get(course) == WatercourseTheme.CLOUD_FOREST) {
                if (!air.isEmpty()) JungleFalls.grotto(level, air, seed);
                return;
            }
            Waterscape.CaveStyle style = grottoThemes.get(course).grotto(WatercoursePlanner.mix(seed ^ GROTTO_SALT,
                    (int) (course >> 32), course.intValue()));
            style = KeyholeFalls.grotto(grottoThemes.get(course), style, course);
            // Nothing green grows behind ice.
            if (style == Waterscape.CaveStyle.LUSH && frozen.containsKey((long) course)) return;
            if (style != null && !air.isEmpty()) Waterscape.dressCave(editor, random, air, style);
        });
        IceFalls.thaw(level, field, x0, z0);
    }

    /** How far around a sinkhole's shaft the roof of the cave below gets stalactites. */
    private static final int SHAFT_REACH = 2;
    /** How far below a pool's bed the roof of a cave is looked for. */
    private static final int CAVE_SEARCH = 64;

    /**
     * Hangs dripstone and glow lichen from the roof of the cave around where a sinkhole's shaft opens into it, so the
     * fall drops through a limestone skylight.
     */
    private static void hangAroundShafts(WorldGenLevel level, Column[][] field, int x0, int z0, long seed,
                                         Waterscape.Editor editor) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() != Kind.WATER || column.theme() != WatercourseTheme.CAVERN || column.recessed()
                        || !nearShaft(field, dx + 1, dz + 1)) {
                    continue;
                }
                int x = x0 + dx;
                int z = z0 + dz;
                int y = column.bed() - 1;
                int lowest = column.bed() - CAVE_SEARCH;
                while (y > lowest && !level.getBlockState(pos.set(x, y, z)).isAir()) y--;
                // Only from solid roof over open cave, never into the shaft's water.
                if (y <= lowest || !WatercourseFeature.holds(level.getBlockState(pos.set(x, y + 1, z)))) continue;
                int clearance = 0;
                while (clearance < 6 && level.getBlockState(pos.set(x, y - clearance, z)).isAir()) clearance++;
                int roll = roll(seed ^ GROTTO_SALT, x, z);
                if (clearance >= 3 && roll < 40) {
                    Waterscape.hangDripstone(editor::set, new BlockPos(x, y, z), Math.min(clearance - 2, 1 + roll % 3));
                } else if (roll < 55) {
                    editor.set(new BlockPos(x, y, z), Blocks.GLOW_LICHEN.defaultBlockState()
                            .setValue(MultifaceBlock.getFaceProperty(Direction.UP), true));
                }
            }
        }
    }

    /** Whether a shaft, a water column far below the water around it, lies within reach of a column. */
    private static boolean nearShaft(Column[][] field, int fx, int fz) {
        for (int dx = -SHAFT_REACH; dx <= SHAFT_REACH; dx++) {
            for (int dz = -SHAFT_REACH; dz <= SHAFT_REACH; dz++) {
                int sx = fx + dx;
                int sz = fz + dz;
                if (sx < 1 || sz < 1 || sx > 16 || sz > 16) continue;
                Column shaft = field[sx][sz];
                if (shaft.kind() == Kind.WATER && fallTop(field, sx, sz) > shaft.level() + 8 && shaft != field[fx][fz]) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether a water column lies in still water: every wet column around it stands at its own level. */
    static boolean calm(Column[][] field, int fx, int fz) {
        int level = field[fx][fz].level();
        if (field[fx][fz].shaft()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Column neighbour = field[fx + dx][fz + dz];
                if (neighbour.wet() && neighbour.level() != level) return false;
            }
        }
        return true;
    }

    /** Lets the bed run up onto the bank where that lies about level with the water. */
    private static void beach(WorldGenLevel level, Column column, int x, int z, BlockPos.MutableBlockPos pos) {
        if (column.sheer() >= 0.5) return;
        int y = column.level() + 1;
        while (y > column.level() - 2 && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        WatercourseBeds.beach(level, new BlockPos(x, y, z), column.theme(), column.excess());
    }

    /** Fallen rock at the foot of the walls beside a fall and along a slot, in heaps two or three blocks across. */
    private static boolean rubble(WorldGenLevel level, Column column, int x, int z, long seed,
                                  BlockPos.MutableBlockPos pos) {
        double up = column.foot() - column.level();
        if (up < 0.4 && column.sheer() == 0 || up > 5) return false;
        double heap = WatercourseBanks.noise(seed ^ RUBBLE_SALT, x / 2.6, z / 2.6);
        if (heap < 0.38) return false;
        // It lies at the water's edge, not up on the ledges of the cliff.
        int y = column.level() + 3;
        while (y >= column.level() && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        if (y < column.level() || y > column.level() + 2) return false;
        if (!WatercourseFeature.holds(level.getBlockState(pos.set(x, y, z)))) return false;
        int height = heap > 0.64 ? 2 : 1;
        for (int k = 1; k <= height && level.getBlockState(pos.set(x, y + k, z)).isAir(); k++) {
            set(level, pos.immutable(), WatercourseBeds.fallen(level, pos,
                    column.theme().boulder(WatercourseBeds.patch(seed ^ RUBBLE_SALT, 5, x, z))));
        }
        return true;
    }

    /** A plant, a boulder or a patch of other ground on top of a bank near the water, as the theme has it. */
    private static void accent(WorldGenLevel level, Column column, int x, int z, long seed,
                               BlockPos.MutableBlockPos pos, double near) {
        int y = column.level() + 12;
        while (y >= column.level() && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        if (y < column.level()) return;
        BlockState top = level.getBlockState(pos.set(x, y, z));
        if (!WatercourseFeature.holds(top) || !level.getBlockState(pos.set(x, y + 1, z)).isAir()) return;
        BlockPos ground = new BlockPos(x, y, z);
        BlockPos above = ground.above();
        boolean firm = WatercourseFeature.holds(level.getBlockState(ground.below()))
                && !(level.getBlockState(ground.below()).getBlock() instanceof FallingBlock);
        boolean grass = top.is(Blocks.GRASS_BLOCK);
        boolean soil = Waterscape.isSoil(top);
        int roll = roll(seed ^ ACCENT_SALT, x, z);
        // Patches of other ground and boulders come in groups rather than as scattered single blocks.
        int patch = WatercourseBeds.patch(seed ^ ACCENT_SALT, 5, x, z);
        boolean boulder = WatercourseBeds.boulders(seed, x, z);
        boolean boulderSide = patch < 50;
        boolean lush = lush(level, column.theme(), above);
        switch (column.theme()) {
            case TEMPERATE -> {
                if (grass && roll < 3) set(level, above, Blocks.FERN.defaultBlockState());
                else if (boulder) set(level, above, WatercourseBeds.fallen(level, above, lush
                        ? Blocks.MOSSY_COBBLESTONE.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState()));
            }
            case ALPINE -> {
                IceFalls.alpine(level, column, ground, top, firm);
            }
            case GLACIER -> {
                if (patch < 22 && (soil || WatercourseTheme.bandable(top) || top.is(Blocks.GRAVEL))) {
                    set(level, ground, Blocks.SNOW_BLOCK.defaultBlockState());
                } else if (patch < 29 && firm && soil) {
                    set(level, ground, Blocks.GRAVEL.defaultBlockState());
                }
            }
            case SANDSTONE, OASIS -> {
                // DesertFalls dresses these.
            }
            case SAVANNA -> {
                if (cane(level, column, ground, top, roll)) return;
                SavannaGround.accent(level, ground, top, roll, patch, boulder,
                        near > 0 ? SavannaGround.look(seed, column.course()).rock(x, y, z) : Blocks.STONE.defaultBlockState());
            }
            case CLOUD_FOREST -> {
                if (lush) JungleFalls.plant(level, column, ground, top, seed);
            }
            case BASALT -> {
                if (boulder) set(level, above, boulderSide ? Blocks.SMOOTH_BASALT.defaultBlockState()
                        : Blocks.TUFF.defaultBlockState());
                else if (roll < 3 && grass) set(level, above, Blocks.FERN.defaultBlockState());
            }
            case COASTAL -> {
                if (near > 0 && lush && patch < 9 && WatercourseTheme.bandable(top)) {
                    set(level, ground, Blocks.MOSS_BLOCK.defaultBlockState());
                }
            }
            case TRAVERTINE -> {
                // Dressed by TravertineFalls.
            }
            case CHERRY -> {
                // Dressed by CherryGround.
            }
            case CAVERN -> {
                // A pale limestone rim right at the water's edge, in bare rock; meadows keep their grass.
                if (near > 0 && column.excess() <= 1.5 && patch < 70 && WatercourseTheme.bandable(top)) {
                    set(level, ground, Blocks.CALCITE.defaultBlockState());
                }
            }
        }
    }

    /** How many of a hundred places at the water's edge have sugar cane, besides what the game itself grows there. */
    static final int CANE = 2;

    /** Sugar cane on sand or soil right at the water's edge, as along rivers in dry country. */
    private static boolean cane(WorldGenLevel level, Column column, BlockPos ground, BlockState top, int roll) {
        if (roll >= CANE || ground.getY() != column.level() || column.excess() > 1
                || !(top.is(BlockTags.SAND) || Waterscape.isSoil(top))) {
            return false;
        }
        boolean watered = false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            watered |= level.getBlockState(ground.relative(side)).getFluidState().is(FluidTags.WATER);
        }
        if (!watered) return false;
        int height = 1 + roll % 3;
        for (int k = 1; k <= height && level.getBlockState(ground.above(k)).isAir(); k++) {
            set(level, ground.above(k), Blocks.SUGAR_CANE.defaultBlockState());
        }
        return true;
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }

    /** A number from 0 to 99 for a position. */
    private static int roll(long seed, int x, int z) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % 100);
    }
}
