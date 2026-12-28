package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * What grows along the water. Every biome has the plants the game itself grows there, and every river takes a few kinds of
 * them for its own: one is lined with cornflowers and lilacs, the next with white tulips. They stand in drifts with open
 * grass between them, closest together at the water and thinning out into what the land has by itself.
 *
 * <p>Plants only ever fill air on ground they can stay on. Each column decides for itself, from the seed and the place, so
 * nothing reaches into another chunk and the order of the chunks changes nothing.
 */
final class RiverFlora {
    private static final long CHOICE_SALT = 0x466C6F7261436F75L;
    private static final long PATCH_SALT = 0x466C6F7261506174L;
    private static final long SHRUB_SALT = 0x466C6F7261536872L;
    private static final long ROLL_SALT = 0x466C6F7261526F6CL;
    private static final long CLIFF_SALT = 0x466C6F7261436C69L;
    /** Columns looked at, and the time it took. */
    static final WatercoursePlanner.Stats STATS = new WatercoursePlanner.Stats();

    /** How far from the water a river's plants reach at the most, and how high above it. */
    private static final double REACH = 8.5;
    private static final int HIGHEST = 16;

    private RiverFlora() {}

    // --- what grows where ---

    /** A kind of plant and how common it is beside the others of its list. */
    private record Plant(Block block, double weight) {}

    /** What only some countries have. */
    private enum Habit {
        /** Vines hang down its cliffs. */
        VINES,
        /** Reeds stand on most low shores. */
        REEDS,
        /** Small dripleaves root in its shallows. */
        DRIPLEAVES,
        BAMBOO, CACTI, PALE_MOSS,
        /** Plants of long ago, one small group in a long way of water. */
        ANCIENT
    }

    /**
     * The plants of one kind of country, by the names the game has for them. Versions that lack one do without it.
     *
     * @param bloom how much of the shore flowers
     * @param green how much grass there is
     * @param woody how often a shrub stands there
     */
    private enum Country {
        PLAINS(1, 1, 0.5, "azure_bluet:3 oxeye_daisy:3 cornflower:3 poppy:2 dandelion:2 red_tulip:2 orange_tulip:2 white_tulip:2 pink_tulip:2",
                "lilac rose_bush peony sunflower", "wildflowers", "short_grass:6 tall_grass:2", "bush:3 firefly_bush", "oak_leaves"),
        SUNFLOWERS(1, 1, 0.4, "azure_bluet:3 oxeye_daisy:3 cornflower:3 poppy:2 dandelion:2 red_tulip orange_tulip white_tulip pink_tulip",
                "sunflower", "wildflowers", "short_grass:6 tall_grass:2", "bush:2 firefly_bush", "oak_leaves"),
        MEADOW(1.3, 1, 0.5, "allium:3 azure_bluet:2 cornflower:2 oxeye_daisy:2 poppy:2 dandelion", "lilac peony", "wildflowers", "short_grass:6 tall_grass:2",
                "bush", "oak_leaves birch_leaves"),
        FOREST(0.8, 1, 1, "lily_of_the_valley:3 poppy:2 dandelion:2", "lilac rose_bush peony", "leaf_litter:3 wildflowers", "short_grass:5 fern:2 tall_grass",
                "bush:4 firefly_bush", "oak_leaves:3 birch_leaves"),
        BIRCHES(0.9, 1, 0.9, "lily_of_the_valley:3 poppy:2 dandelion:2", "lilac rose_bush peony", "wildflowers:3 leaf_litter", "short_grass:5 fern tall_grass",
                "bush:4 firefly_bush", "birch_leaves"),
        FLOWER_FOREST(1.8, 0.8, 0.8, "dandelion poppy allium azure_bluet red_tulip orange_tulip white_tulip pink_tulip oxeye_daisy cornflower lily_of_the_valley",
                "lilac rose_bush peony", "wildflowers", "short_grass:6 tall_grass", "bush firefly_bush", "oak_leaves birch_leaves"),
        DARK_FOREST(0.7, 0.9, 1.1, "lily_of_the_valley:3 poppy dandelion", "lilac rose_bush peony", "leaf_litter", "short_grass:4 fern:2 tall_grass",
                "bush firefly_bush", "dark_oak_leaves"),
        POPLARS(0.6, 1, 1, "", "", "leaf_litter", "short_grass", "red_shrub", "red_poplar_leaves orange_poplar_leaves yellow_poplar_leaves"),
        CHERRIES(1.2, 0.9, 0.8, "", "", "pink_petals", "short_grass:4 tall_grass", "", "cherry_leaves"),
        SWAMP(0.8, 1.1, 0.7, "blue_orchid", "", "", "short_grass:5 tall_grass:2", "firefly_bush:4 dead_bush", "oak_leaves", Habit.VINES, Habit.REEDS),
        MANGROVES(0, 1, 0.8, "", "", "", "short_grass:5 tall_grass", "firefly_bush:3 dead_bush", "mangrove_leaves", Habit.VINES, Habit.REEDS),
        PALE_GARDEN(0.9, 0.7, 0.8, "closed_eyeblossom", "", "pale_moss_carpet", "short_grass:3 tall_grass", "firefly_bush", "pale_oak_leaves", Habit.PALE_MOSS),
        TAIGA(0.25, 0.8, 0.7, "poppy dandelion", "", "", "fern:5 short_grass:2 large_fern:2", "sweet_berry_bush:3 firefly_bush", "spruce_leaves"),
        SNOW(0.12, 0.3, 0.6, "poppy dandelion", "", "", "fern:2 short_grass", "", "spruce_leaves"),
        SNOWY_TAIGA(0.12, 0.5, 0.8, "poppy dandelion", "", "", "fern:4 short_grass large_fern", "sweet_berry_bush", "spruce_leaves"),
        GROVE(0, 0, 0.7, "", "", "", "", "", "spruce_leaves"),
        HILLS(0.4, 0.5, 0.6, "poppy dandelion azure_bluet oxeye_daisy cornflower", "", "", "short_grass:5 fern", "bush", "spruce_leaves:2 oak_leaves"),
        JUNGLE(0.4, 1.2, 0.8, "poppy dandelion", "", "", "short_grass:3 fern:3 large_fern tall_grass", "firefly_bush", "jungle_leaves:2 oak_leaves", Habit.VINES,
                Habit.DRIPLEAVES, Habit.BAMBOO, Habit.ANCIENT),
        SAVANNA(0.5, 1, 0.5, "poppy dandelion", "", "", "short_grass:5 tall_grass:2 short_dry_grass", "firefly_bush bush", "acacia_leaves"),
        DESERT(0, 0.45, 0, "", "", "", "short_dry_grass:3 tall_dry_grass:2 dead_bush:2", "", "", Habit.CACTI),
        BADLANDS(0, 0.6, 0.15, "", "", "", "short_dry_grass:3 tall_dry_grass:2 dead_bush:2 short_grass", "firefly_bush", "oak_leaves", Habit.CACTI),
        MUSHROOMS(1, 0, 0, "red_mushroom brown_mushroom:2", "", "", "", "firefly_bush", ""),
        COAST(0.3, 0.5, 0, "poppy dandelion", "", "", "short_grass", "firefly_bush", ""),
        BARE(0, 0, 0, "", "", "", "", "", "");

        final double bloom, green, woody;
        final List<Plant> flowers, tall, cover, grass, bushes, leaves;
        final java.util.Set<Habit> habits;

        Country(double bloom, double green, double woody, String flowers, String tall, String cover, String grass, String bushes, String leaves, Habit... habits) {
            this.bloom = bloom;
            this.green = green;
            this.woody = woody;
            this.flowers = plants(flowers);
            this.tall = plants(tall);
            this.cover = plants(cover);
            this.grass = plants(grass);
            this.bushes = plants(bushes);
            this.leaves = plants(leaves);
            this.habits = java.util.Set.of(habits);
        }

        boolean has(Habit habit) {
            return habits.contains(habit);
        }
    }

    private static final Map<ResourceKey<Biome>, Country> COUNTRIES = new HashMap<>();

    private static void biomes(Country country, String names) {
        for (String name : names.split(" ")) {
            COUNTRIES.put(ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(name)), country);
        }
    }

    static {
        biomes(Country.PLAINS, "plains river");
        biomes(Country.SUNFLOWERS, "sunflower_plains");
        biomes(Country.MEADOW, "meadow");
        biomes(Country.FOREST, "forest");
        biomes(Country.BIRCHES, "birch_forest old_growth_birch_forest");
        biomes(Country.FLOWER_FOREST, "flower_forest");
        biomes(Country.DARK_FOREST, "dark_forest");
        biomes(Country.POPLARS, "dappled_forest");
        biomes(Country.CHERRIES, "cherry_grove");
        biomes(Country.SWAMP, "swamp");
        biomes(Country.MANGROVES, "mangrove_swamp");
        biomes(Country.PALE_GARDEN, "pale_garden");
        biomes(Country.TAIGA, "taiga old_growth_pine_taiga old_growth_spruce_taiga");
        biomes(Country.SNOWY_TAIGA, "snowy_taiga");
        biomes(Country.SNOW, "snowy_plains ice_spikes frozen_river snowy_beach");
        biomes(Country.GROVE, "grove");
        biomes(Country.BARE, "snowy_slopes jagged_peaks frozen_peaks stony_peaks stony_shore");
        biomes(Country.HILLS, "windswept_hills windswept_gravelly_hills windswept_forest");
        biomes(Country.JUNGLE, "jungle bamboo_jungle sparse_jungle");
        biomes(Country.SAVANNA, "savanna savanna_plateau windswept_savanna");
        biomes(Country.DESERT, "desert");
        biomes(Country.BADLANDS, "badlands eroded_badlands wooded_badlands");
        biomes(Country.MUSHROOMS, "mushroom_fields");
        biomes(Country.COAST, "beach");
    }

    /** The plants of a biome; those of other mods have the plants of the game's own country most like them. */
    private static Country country(Holder<Biome> biome) {
        Country known = biome.unwrapKey().map(COUNTRIES::get).orElse(null);
        if (known != null) return known;
        if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH)) return Country.COAST;
        if (WaterfallBiomes.jungle(biome)) return Country.JUNGLE;
        if (WaterfallBiomes.savanna(biome)) return Country.SAVANNA;
        if (WaterfallBiomes.canyon(biome)) return Country.BADLANDS;
        if (WaterfallBiomes.desert(biome) || !biome.value().hasPrecipitation()) return Country.DESERT;
        float warmth = biome.value().getBaseTemperature();
        if (warmth < 0.15F) return biome.is(BiomeTags.IS_TAIGA) ? Country.SNOWY_TAIGA : Country.SNOW;
        if (biome.is(BiomeTags.IS_TAIGA)) return Country.TAIGA;
        if (biome.is(BiomeTags.IS_FOREST)) return Country.FOREST;
        return warmth < 0.4F ? Country.HILLS : Country.PLAINS;
    }

    /** Reads a list of plants, each with its share after a colon, and leaves out those this version doesn't have. */
    private static List<Plant> plants(String names) {
        List<Plant> found = new ArrayList<>();
        for (String entry : names.isEmpty() ? new String[0] : names.split(" ")) {
            String[] parts = entry.split(":");
            Block block = parts[0].equals("short_grass") ? Blocks.SHORT_GRASS : named(parts[0]);
            if (block != null) found.add(new Plant(block, parts.length > 1 ? Double.parseDouble(parts[1]) : 1));
        }
        return List.copyOf(found);
    }

    /** A block by its name, or null in versions without it. */
    static Block named(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(null);
    }

    // --- what one river has of it ---

    /**
     * The plants one river has in one country.
     *
     * @param size  how wide its drifts of flowers are
     * @param open  how much of the shore between them stays open: the noise a drift begins at
     * @param dense how close the flowers of a drift stand
     * @param reach how far from the water they grow
     * @param tuft  how much grass there is beside what others have
     */
    private record Choice(Country country, Block[] flowers, Block[] tall, Block cover, Block bush, long seed, double size, double open, double dense,
                          double reach, double tuft) {
        static Choice of(long seed, long course, Country country) {
            long key = WatercoursePlanner.mix(seed ^ CHOICE_SALT, (int) (course >> 32), (int) course);
            var random = new SplittableRandom(key + country.ordinal() * 0x9E3779B97F4A7C15L);
            double many = random.nextDouble();
            Block[] flowers = pick(country.flowers, many < 0.25 ? 1 : many < 0.7 ? 2 : 3, random);
            double high = random.nextDouble();
            Block[] tall = pick(country.tall, high < 0.45 ? 0 : high < 0.85 ? 1 : 2, random);
            Block[] cover = pick(country.cover, country.flowers.isEmpty() || random.nextDouble() < 0.6 ? 1 : 0, random);
            Block[] bush = pick(country.bushes, 1, random);
            return new Choice(country, flowers, tall, cover.length == 0 ? null : cover[0], bush.length == 0 ? null : bush[0], random.nextLong(),
                    3.6 + 4.4 * random.nextDouble(), 0.2 + 0.24 * random.nextDouble(), 0.24 + 0.22 * random.nextDouble(),
                    5 + (REACH - 5) * random.nextDouble(), 0.6 + 0.8 * random.nextDouble());
        }

        /** Some different plants of a list, the common ones sooner than the others. */
        private static Block[] pick(List<Plant> plants, int count, SplittableRandom random) {
            List<Plant> left = new ArrayList<>(plants);
            Block[] picked = new Block[Math.min(count, left.size())];
            for (int i = 0; i < picked.length; i++) {
                Plant plant = one(left, random.nextDouble());
                picked[i] = plant.block();
                left.remove(plant);
            }
            return picked;
        }
    }

    /** The plant of a list a number from 0 to 1 stands for. */
    private static Plant one(List<Plant> plants, double roll) {
        double left = 0;
        for (Plant plant : plants) left += plant.weight();
        left *= roll;
        for (Plant plant : plants) if ((left -= plant.weight()) < 0) return plant;
        return plants.getLast();
    }

    // --- planting it ---

    /** Everything that is planted in one chunk. */
    private static final class Garden {
        private final WorldGenLevel level;
        private final List<WatercourseShape> shapes;
        private final Column[][] field;
        private final int x0;
        private final int z0;
        private final long seed;
        private final Country[] countries = new Country[16];
        private final Map<Long, Choice> choices = new HashMap<>();
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        private Garden(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
            this.level = level;
            this.shapes = shapes;
            this.field = field;
            this.x0 = x0;
            this.z0 = z0;
            this.seed = level.getSeed();
        }

        /** The country around a column, looked up once for every four by four blocks. */
        private Country country(int dx, int dz, int y) {
            int at = dx >> 2 << 2 | dz >> 2;
            if (countries[at] == null) {
                countries[at] = RiverFlora.country(level.getBiome(pos.set(x0 + (dx & ~3) + 2, y, z0 + (dz & ~3) + 2)));
            }
            return countries[at];
        }

        private Choice choice(long course, Country country) {
            return choices.computeIfAbsent(course * 31 + country.ordinal(), key -> Choice.of(seed, course, country));
        }

        /** The ground of a column. Leaves over it may belong to trees of a neighbour chunk, which stand there only if that one was made first. */
        private int ground(int x, int z) {
            return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        }

        /** The ground of a column with the shrub that stands on it. */
        private int top(int x, int z) {
            int y = ground(x, z);
            while (kept(level.getBlockState(pos.set(x, y + 1, z)))) y++;
            return y;
        }

        private static boolean kept(BlockState state) {
            return state.getBlock() instanceof LeavesBlock && state.getValue(LeavesBlock.PERSISTENT);
        }

        private void plant() {
            Settings settings = Era.of(level.getLevel()).settings;
            if (!settings.on(Setting.PLANTS)) return;
            boolean land = false;
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    Column column = field[dx + 1][dz + 1];
                    if (column.theme() == WatercourseTheme.HOT_SPRING || !Wanted.at(settings, Setting.PLANTS_AMOUNT, seed, x0 + dx, z0 + dz)
                            || FallTreasures.near(shapes, x0 + dx, z0 + dz)) continue;
                    if (column.kind() == Kind.WATER) {
                        if (column.recessed()) hollow(column, dx, dz);
                        else if (column.level() - column.bed() == 1) shallows(column, dx, dz);
                    } else if (column.kind() == Kind.BANK && column.excess() < REACH && !WatercourseRims.crowned(column) && !HorseshoeLakes.island(column)) {
                        land = true;
                        shore(column, dx, dz);
                    }
                }
            }
            if (!land) return;
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    Column column = field[dx + 1][dz + 1];
                    if (column.kind() == Kind.BANK && column.excess() < 5 && Wanted.at(settings, Setting.PLANTS_AMOUNT, seed, x0 + dx, z0 + dz)) cliff(column, dx, dz);
                }
            }
        }

        /** What stands on the ground beside the water. */
        private void shore(Column column, int dx, int dz) {
            int x = x0 + dx;
            int z = z0 + dz;
            int y = ground(x, z);
            int over = y - column.level();
            if (over < 0 || over > HIGHEST) return;
            Country country = country(dx, dz, y);
            if (country == Country.BARE) return;
            double excess = Math.max(0, column.excess());
            Choice choice = choice(column.course(), country);
            double fade = 1 - excess / choice.reach();
            if (fade <= 0) return;
            long hash = WatercoursePlanner.mix(seed ^ ROLL_SALT, x, z);
            double first = part(hash, 0);
            double second = part(hash, 1);
            double third = part(hash, 2);
            BlockPos above = new BlockPos(x, y + 1, z);
            boolean grove = column.theme() == WatercourseTheme.CHERRY;
            if (!grove && excess >= 1 && country.woody > 0 && shrub(column, country, above, first)) return;
            Block plant = null;
            if (!grove && over == 0 && excess <= 1 && first < 0.5 && country.green > 0
                    && noise(1, x, z, 9) + 0.3 * noise(2, x, z, 3) > (country.has(Habit.REEDS) ? 0.05 : 0.45)) {
                plant = Blocks.SUGAR_CANE;
            } else if (excess > 1.5 && country.has(Habit.BAMBOO) && first < 0.3 && noise(3, x, z, 7) > 0.52) {
                plant = Blocks.BAMBOO;
            } else if (excess > 2 && country.has(Habit.CACTI) && first < 0.035 && noise(3, x, z, 11) > 0.1) {
                plant = Blocks.CACTUS;
            } else if (country.has(Habit.ANCIENT) && first < 0.4 && Waterscape.group(seed ^ PATCH_SALT + 4, 96, 2.4, 6, x, z)) {
                plant = named("pitcher_plant");
            }
            if (plant == null) plant = flower(choice, x, z, excess, fade, first, second, third);
            if (plant == null) plant = grass(choice, x, z, excess, fade, second, third);
            if (plant == null || falls(dx, dz, y + 1)) return;
            if (country.has(Habit.PALE_MOSS) && plant == choice.cover() && first < 0.12 && level.getBlockState(above.below()).is(Blocks.GRASS_BLOCK)) {
                set(above.below(), named("pale_moss_block").defaultBlockState());
            }
            grow(plant, above, hash);
        }

        /** The flower of a drift that covers a place, what covers the ground there, or null in the open. */
        private Block flower(Choice choice, int x, int z, double excess, double fade, double first, double second, double third) {
            Country country = choice.country();
            if (country.bloom == 0) return null;
            double size = choice.size();
            long own = choice.seed();
            double drift = WatercourseBanks.noise(own, x / size, z / size) + 0.3 * WatercourseBanks.noise(own + 1, x / (0.38 * size), z / (0.38 * size));
            double deep = drift - choice.open();
            double share = choice.dense() * Math.min(1.5, country.bloom) * Math.min(1, fade * 1.4);
            if (choice.flowers().length > 0 && deep > 0 && first < share * Math.min(1, 0.35 + 3 * deep)) {
                // Tall flowers stand in the middle of a drift, a step back from the water.
                if (choice.tall().length > 0 && deep > 0.22 && excess > 1.5 && second < 0.3) return choice.tall()[third < 0.5 ? 0 : choice.tall().length - 1];
                Block[] kinds = choice.flowers();
                // One kind to a drift, running into the next where two of them meet, and others further along the river.
                double kind = 0.5 + 0.55 * WatercourseBanks.noise(own + 2, x / (1.7 * size), z / (1.7 * size))
                        + 0.35 * WatercourseBanks.noise(own + 3, x / 70.0, z / 70.0) + 0.16 * (third - 0.5);
                return kinds[Math.clamp((int) (kind * kinds.length), 0, kinds.length - 1)];
            }
            // Petals and litter lie in broad patches of their own.
            if (choice.cover() == null) return null;
            double bed = WatercourseBanks.noise(own + 4, x / 6.5, z / 6.5) + 0.35 * WatercourseBanks.noise(own + 5, x / 2.4, z / 2.4);
            boolean only = choice.flowers().length == 0;
            return bed > (only ? 0.18 : 0.42) && second < (only ? 0.5 : 0.36) * Math.min(1, fade * 1.4) ? choice.cover() : null;
        }

        /** Grass, ferns and bushes between the flowers. */
        private Block grass(Choice choice, int x, int z, double excess, double fade, double second, double third) {
            Country country = choice.country();
            long own = choice.seed();
            // Bushes stand together too, and fireflies only live right by the water.
            if (choice.bush() != null && second < 0.17 && (excess < 3 || choice.bush() != FIREFLIES) && WatercourseBanks.noise(own + 6, x / 4.5, z / 4.5) > 0.42) {
                return choice.bush();
            }
            if (country.grass.isEmpty()) return null;
            double tuft = 0.55 + 0.9 * WatercourseBanks.noise(own + 7, x / 5.0, z / 5.0);
            if (tuft <= 0 || second > 0.85 || second - 0.17 > 0.2 * country.green * choice.tuft() * Math.min(1.2, tuft) * fade || second < 0.17) return null;
            return one(country.grass, third).block();
        }

        /** Whether water falls past a height right beside a column. */
        private boolean falls(int dx, int dz, int y) {
            for (int[] side : WatercourseDecoration.SIDES) {
                int fx = dx + 1 + side[0];
                int fz = dz + 1 + side[1];
                Column beside = field[fx][fz];
                if (beside.kind() == Kind.WATER && y > beside.level() && y <= WatercourseDecoration.fallTop(field, fx, fz)) return true;
            }
            return false;
        }

        /** How far apart shrubs can stand, and how many of a hundred places have one, along the water and at a fall. */
        private static final int SHRUBS_APART = 12;
        private static final int SHRUBS_ALONG = 24;
        private static final int SHRUBS_AT_FALLS = 60;

        /**
         * A column of a low shrub, if one stands here: a round cushion of leaves on the ground, two blocks high around its stem.
         * Every leaf lies on the ground or on another.
         */
        private boolean shrub(Column column, Country country, BlockPos above, double ragged) {
            int x = above.getX();
            int z = above.getZ();
            long hash = WatercoursePlanner.mix(seed ^ SHRUB_SALT, Math.floorDiv(x, SHRUBS_APART), Math.floorDiv(z, SHRUBS_APART)) >>> 1;
            double chance = hash % 100 / country.woody;
            if (chance >= SHRUBS_AT_FALLS || country.leaves.isEmpty()) return false;
            int room = SHRUBS_APART - 4;
            double ax = Math.floorMod(x, SHRUBS_APART) - 2 - (hash >>> 8) % room;
            double az = Math.floorMod(z, SHRUBS_APART) - 2 - (hash >>> 20) % room;
            double wide = 1.25 + 0.9 * part(hash, 1);
            double away = Math.hypot(ax, az);
            if (away + 0.45 * ragged > wide) return false;
            if (chance >= SHRUBS_ALONG && FallGround.near(shapes, column, x, z) < 0.25) return false;
            BlockState ground = level.getBlockState(above.below());
            if (!Waterscape.isSoil(ground) && !WatercourseTheme.bandable(ground) || !level.getBlockState(above).isAir()) return false;
            if (falls(x - x0, z - z0, above.getY())) return false;
            for (Direction side : Direction.Plane.HORIZONTAL) if (level.getBlockState(above.relative(side)).is(Blocks.CACTUS)) return false;
            Block kind = one(country.leaves, part(hash, 2)).block();
            BlockState leaves = leaves(kind);
            boolean high = away < 0.45 * wide && wide > 1.5 && level.getBlockState(above.above()).isAir() && !falls(x - x0, z - z0, above.getY() + 1);
            set(above, high && ax == 0 && az == 0 ? stem(kind) : leaves);
            if (high) set(above.above(), leaves);
            return true;
        }

        /**
         * Dresses the wall beside a low column: leaves of a shrub at its edge lean out over it, and vines or pale moss hang down
         * from there.
         */
        private void cliff(Column column, int dx, int dz) {
            int x = x0 + dx;
            int z = z0 + dz;
            // The mountain forests of the jungle have vines of their own.
            if (column.theme() == WatercourseTheme.CLOUD_FOREST || column.theme() == WatercourseTheme.HOT_SPRING) return;
            double hanging = WatercourseBanks.noise(seed ^ CLIFF_SALT, x / 3.4, z / 3.4);
            if (hanging < 0.1) return;
            int ground = ground(x, z);
            long hash = WatercoursePlanner.mix(seed ^ CLIFF_SALT, x, z) >>> 1;
            for (int s = 0; s < 4; s++) {
                int[] side = WatercourseDecoration.SIDES[(int) (s + hash & 3)];
                // What stands in the chunk beside this one depends on which of them is made first.
                if ((dx + side[0] & ~15) != 0 || (dz + side[1] & ~15) != 0) continue;
                if (field[dx + 1 + side[0]][dz + 1 + side[1]].kind() != Kind.BANK) continue;
                int edge = top(x + side[0], z + side[1]);
                if (edge - ground < 5 || edge - column.level() > 40) continue;
                Country country = country(dx, dz, ground);
                if (country == Country.POPLARS && SHELF != null && hanging > 0.3 && column.excess() < 3) {
                    shelves(x, ground, z, toward(side), Math.min(4, edge - ground - 1), hash);
                    return;
                }
                boolean pale = country.has(Habit.PALE_MOSS);
                BlockState rim = level.getBlockState(pos.set(x + side[0], edge, z + side[1]));
                boolean leans = kept(rim);
                boolean vines = country.has(Habit.VINES) || country.woody >= 0.8 && country.green >= 0.8 && level.getBiome(pos).value().getBaseTemperature() >= 0.55F;
                if (!leans && (!vines || hanging < 0.5) || !level.getBlockState(pos.set(x, edge, z)).isAir()) return;
                int length = 2 + (int) ((hash >>> 8) % 4);
                for (int y = edge; y >= edge - length; y--) if (falls(dx, dz, y)) return;
                if (!leans && !country.has(Habit.VINES) && FallGround.near(shapes, column, x, z) < 0.3) return;
                // The block at the edge itself may still be worn down to a slab.
                int from = edge - 1;
                if (leans) set(new BlockPos(x, edge, z), leaves(rim.getBlock()));
                if (pale && leans) moss(x, from, z, Math.min(length, from - ground - 2));
                else if (vines) vine(x, from, z, toward(side), Math.min(length, from - ground - 2));
                return;
            }
        }

        /** Shelf mushrooms on the damp foot of a wall, which the woods of poplars have on their trunks too. */
        private void shelves(int x, int ground, int z, Direction wall, int high, long hash) {
            for (int k = 1; k <= high; k++) {
                if ((hash >>> 12 + 4 * k & 15) >= 4 || !level.getBlockState(pos.set(x, ground + k, z)).isAir()) continue;
                BlockState shelf = SHELF.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, wall.getOpposite())
                        .setValue(BlockStateProperties.AGE_1, (int) (hash >>> 11) & 1);
                BlockPos at = new BlockPos(x, ground + k, z);
                if (!level.getBlockState(at.relative(wall)).is(net.minecraft.tags.BlockTags.LOGS) && WatercourseFeature.holds(level.getBlockState(at.relative(wall)))
                        && shelf.canSurvive(level, at)) set(at, shelf);
            }
        }

        private void vine(int x, int from, int z, Direction wall, int length) {
            BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(wall), true);
            for (int y = from; y > from - length; y--) {
                if (!level.getBlockState(pos.set(x, y, z)).isAir() || !WatercourseFeature.holds(level.getBlockState(pos.move(wall)))) return;
                set(new BlockPos(x, y, z), vine);
            }
        }

        /** Pale moss that hangs from a block. */
        private void moss(int x, int from, int z, int length) {
            Block moss = named("pale_hanging_moss");
            if (moss == null) return;
            while (length > 0 && !level.getBlockState(pos.set(x, from - length + 1, z)).isAir()) length--;
            for (int k = 0; k < length; k++) {
                BlockPos at = new BlockPos(x, from - k, z);
                BlockState state = moss.defaultBlockState();
                if (moss.getStateDefinition().getProperty("tip") instanceof BooleanProperty tip) state = state.setValue(tip, k == length - 1);
                if (!level.getBlockState(at).isAir() || !state.canSurvive(level, at)) return;
                set(at, state);
            }
        }

        /** In the hollow behind a fall it is dim enough for mushrooms, and in the pale garden moss hangs from its roof. */
        private void hollow(Column column, int dx, int dz) {
            int x = x0 + dx;
            int z = z0 + dz;
            double patch = noise(5, x, z, 3.5);
            if (patch < 0.2) return;
            long hash = WatercoursePlanner.mix(seed ^ ROLL_SALT, x, z);
            int room = column.roof() - column.under();
            if (room >= 3 && part(hash, 0) < 0.4 && country(dx, dz, column.level()).has(Habit.PALE_MOSS)) {
                moss(x, column.roof(), z, 1 + (int) (3 * part(hash, 1)));
            }
            if (column.under() != column.floor() || part(hash, 2) >= 0.22) return;
            grow(patch > 0.5 ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM, new BlockPos(x, column.floor() + 1, z), hash);
        }

        /** Small dripleaves in the shallows of still water. */
        private void shallows(Column column, int dx, int dz) {
            int x = x0 + dx;
            int z = z0 + dz;
            if (!Waterscape.group(seed ^ PATCH_SALT + 6, 40, 3, 2, x, z) || !WatercourseDecoration.calm(field, dx + 1, dz + 1)) return;
            long hash = WatercoursePlanner.mix(seed ^ ROLL_SALT, x, z);
            if (part(hash, 0) > 0.4 || !country(dx, dz, column.level()).has(Habit.DRIPLEAVES)) return;
            BlockPos foot = new BlockPos(x, column.level(), z);
            BlockState lower = Blocks.SMALL_DRIPLEAF.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true)
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.from2DDataValue((int) (hash >>> 7) & 3));
            if (!level.getBlockState(foot).is(Blocks.WATER) || !level.getBlockState(foot.above()).isAir() || !lower.canSurvive(level, foot)) return;
            set(foot, lower);
            set(foot.above(), lower.setValue(BlockStateProperties.WATERLOGGED, false).setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
        }

        /** Sets a plant into the air of a place, where it can stay. */
        private void grow(Block plant, BlockPos at, long hash) {
            if (!level.getBlockState(at).isAir()) return;
            BlockState state = RiverFlora.state(plant, hash);
            if (!state.canSurvive(level, at)) return;
            if (plant instanceof DoublePlantBlock) {
                if (!level.getBlockState(at.above()).isAir()) return;
                set(at, state);
                set(at.above(), state.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
                return;
            }
            set(at, state);
            int high = plant == Blocks.SUGAR_CANE || plant == Blocks.CACTUS ? 1 + (int) (3 * part(hash, 1)) : 1;
            if (plant == Blocks.BAMBOO) {
                RiverFlora.bamboo(level, at, 4 + (int) (6 * part(hash, 1)));
                return;
            }
            BlockPos next = at.above();
            for (int k = 1; k < high && level.getBlockState(next).isAir() && state.canSurvive(level, next); k++, next = next.above()) set(next, state);
            Block flower = plant == Blocks.CACTUS && part(hash, 2) < 0.4 ? named("cactus_flower") : null;
            if (flower != null && level.getBlockState(next).isAir()) set(next, flower.defaultBlockState());
        }

        private double noise(int salt, int x, int z, double size) {
            return WatercourseBanks.noise(seed ^ PATCH_SALT + 16 + salt, x / size, z / size);
        }

        private void set(BlockPos at, BlockState state) {
            level.setBlock(at, state, Block.UPDATE_CLIENTS);
        }
    }

    private static final Block FIREFLIES = named("firefly_bush");
    static final Block SHELF = named("shelf_mushroom");

    /** Plants the shores of the courses in a chunk, once everything else stands there. */
    static void decorate(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        long start = System.nanoTime();
        new Garden(level, shapes, field, x0, z0).plant();
        STATS.add(System.nanoTime() - start);
    }

    /** A plant as it stands in one place: petals and litter lie turned and more or less closely, berries are ripe. */
    static BlockState state(Block plant, long hash) {
        BlockState state = plant.defaultBlockState();
        for (String name : new String[]{"flower_amount", "segment_amount"}) {
            if (plant.getStateDefinition().getProperty(name) instanceof IntegerProperty amount) {
                state = state.setValue(amount, 1 + (int) (4 * part(hash, 1)))
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.from2DDataValue((int) (hash >>> 7) & 3));
            }
        }
        if (plant == Blocks.SWEET_BERRY_BUSH) state = state.setValue(BlockStateProperties.AGE_3, 2 + (int) (2 * part(hash, 1)));
        return state;
    }

    private static Direction toward(int[] side) {
        return side[0] > 0 ? Direction.EAST : side[0] < 0 ? Direction.WEST : side[1] > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /** Leaves that stay without a tree. */
    static BlockState leaves(Block leaves) {
        return leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
    }

    /** The wood in the middle of a shrub. */
    private static BlockState stem(Block leaves) {
        String name = BuiltInRegistries.BLOCK.getKey(leaves).getPath();
        Block log = named(name.contains("poplar") ? "poplar_log" : name.replace("_leaves", "_log"));
        return log == null ? leaves(leaves) : log.defaultBlockState();
    }

    /** A stalk of bamboo that has done growing, as the game's own look. */
    private static void bamboo(WorldGenLevel level, BlockPos foot, int height) {
        int room = 1;
        while (room < height && level.getBlockState(foot.above(room)).isAir()) room++;
        BlockState stalk = Blocks.BAMBOO.defaultBlockState().setValue(BlockStateProperties.AGE_1, 1).setValue(BlockStateProperties.STAGE, 0);
        for (int k = 0; k < room; k++) {
            int left = room - 1 - k;
            BlockState state = stalk.setValue(BlockStateProperties.BAMBOO_LEAVES, left < 2 && room > 3
                    ? net.minecraft.world.level.block.state.properties.BambooLeaves.LARGE : left < 3 ? net.minecraft.world.level.block.state.properties.BambooLeaves.SMALL
                    : net.minecraft.world.level.block.state.properties.BambooLeaves.NONE);
            level.setBlock(foot.above(k), left == 0 ? state.setValue(BlockStateProperties.STAGE, 1) : state, Block.UPDATE_CLIENTS);
        }
    }

    /** One of three numbers from 0 to 1 a hash holds. */
    static double part(long hash, int which) {
        return (hash >>> 1 + 21 * which & 0x1FFFFF) / (double) 0x200000;
    }
}
