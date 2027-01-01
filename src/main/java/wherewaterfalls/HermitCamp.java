package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.loot.LootTable;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * One camp: first everything is laid out, and only if it fits the land it is built.
 *
 * <p>Places are told by three numbers: how far across the camp, how high over the ground in its middle, whose top block is 0, and
 * how far ahead to the fall. The shelter stands at the back and opens to the front, a fire burns before it, and everything else
 * has its place around those two. Nothing is ever dug away: a floor lies as high as the highest ground under it, on posts or stones.
 */
final class HermitCamp {
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final String[] CLOTH = {"white", "light_gray", "brown", "white"};
    private static final String[] DYED = {"red", "orange", "yellow", "green", "cyan", "blue", "brown"};
    private static final String[] CROPS = {"wheat", "carrots", "potatoes", "beetroots"};
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    /** How much higher the ground under one end of a floor may be than under the other: one of earth, and one of boards on posts. */
    private static final int STEEPEST = 2;
    private static final int STEEPEST_ON_POSTS = 4;
    private static final int FIRE = 3;

    /** What the land is like, which decides how people build there. */
    private enum Land {
        GREEN, COLD, WET, DRY, SAVANNA;

        static Land of(Holder<Biome> biome) {
            if (WaterfallBiomes.jungle(biome) || WaterfallBiomes.swamp(biome) || biome.is(Biomes.MANGROVE_SWAMP)) return WET;
            if (WaterfallBiomes.savanna(biome)) return SAVANNA;
            if (WaterfallBiomes.desert(biome) || WaterfallBiomes.canyon(biome)) return DRY;
            return biome.is(BiomeTags.IS_TAIGA) || biome.value().getBaseTemperature() < 0.3F ? COLD : GREEN;
        }
    }

    /** The shelters there are, and how often each is built in green, cold, wet and dry land and in savannas. */
    private enum Form {
        /** A gabled roof on posts, closed at the back. */
        PORCH(3, 2, 5, 0, 2),
        /** A roof that rises from a low wall at the back to the open front. */
        SHED(3, 2, 3, 1, 3),
        /** A roof down to the floor on both sides. */
        FRAME(2, 3, 1, 0, 0),
        /** Walls of field stones under a roof of turf. */
        TURF(1.5, 3, 0, 0, 0),
        /** Walls of the land's own stone under a flat roof, with cloth stretched before it. */
        SHADE(0, 0, 0, 6, 2),
        /** A round tent on a pole. */
        BELL(1.7, 0.7, 0.5, 3, 3);

        private final double[] share;

        Form(double... share) {
            this.share = share;
        }

        static Form of(Land land, SplittableRandom random) {
            double all = 0;
            for (Form form : values()) all += form.share[land.ordinal()];
            double roll = random.nextDouble() * all;
            for (Form form : values()) if ((roll -= form.share[land.ordinal()]) < 0) return form;
            return SHED;
        }
    }

    private final ServerLevel level;
    private final HermitCamps.Site site;
    private final SplittableRandom random;
    private final Direction front;
    private final Direction side;
    private final Land land;
    private final Form form;
    private final String wood;
    /** The wood of the roof, now and then a darker one than the rest. */
    private final String cover;
    private final BlockState log;
    private final BlockState bare;
    private final String stone;
    private final String oldStone;
    private final String cloth;
    private final String accent;
    private final Map<BlockPos, BlockState> laid = new LinkedHashMap<>();
    private final Map<Long, Integer> heights = new HashMap<>();
    /** Columns something stands on. */
    private final Set<Long> used = new HashSet<>();
    private BlockPos barrel;
    private BlockPos boat;
    /** The floor of the shelter, its edges, and where the way out of it is. */
    private int floor;
    private int left;
    private int right;
    private int back;
    private int door;
    private int[] shore;

    /** @param wanted the name of a shelter, or null for one that suits the land */
    HermitCamp(ServerLevel level, HermitCamps.Site site, SplittableRandom random, String wanted) {
        this.level = level;
        this.site = site;
        this.random = random;
        front = site.front();
        side = random.nextBoolean() ? front.getClockWise() : front.getCounterClockWise();
        var biome = level.getBiome(new BlockPos(site.x(), site.y() + 1, site.z()));
        land = Land.of(biome);
        form = wanted == null ? Form.of(land, random) : Form.valueOf(wanted.toUpperCase(java.util.Locale.ROOT));
        WoodKind kind = WoodKind.of(biome, random);
        log = kind.log();
        wood = kind.name().replace("stripped_", "");
        bare = named("stripped_" + wood + "_log", log.getBlock());
        cover = chance(0.2) ? wood : switch (wood) {
            case "spruce", "acacia", "cherry", "mangrove", "pale_oak" -> "dark_oak";
            default -> "spruce";
        };
        cloth = CLOTH[random.nextInt(CLOTH.length)];
        accent = DYED[random.nextInt(cloth.equals("brown") ? 6 : DYED.length)];
        boolean red = WaterfallBiomes.canyon(biome);
        stone = land == Land.DRY ? red ? "red_sandstone" : "sandstone" : "cobblestone";
        oldStone = land == Land.DRY ? red ? "smooth_red_sandstone" : "smooth_sandstone" : land == Land.SAVANNA ? "granite" : "mossy_cobblestone";
    }

    static List<String> forms() {
        return java.util.Arrays.stream(Form.values()).map(one -> one.name().toLowerCase(java.util.Locale.ROOT)).toList();
    }

    /** What didn't fit, for the log. */
    String trouble = "";

    String form() {
        return form.name().toLowerCase(java.util.Locale.ROOT);
    }

    // --- blocks ---

    /** A block by its name, or another in versions without it. */
    private static BlockState named(String name, Block otherwise) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(otherwise).defaultBlockState();
    }

    private boolean chance(double share) {
        return random.nextDouble() < share;
    }

    private BlockState made(String part, Block otherwise) {
        return named(wood + "_" + part, otherwise);
    }

    private BlockState planks() {
        return made("planks", Blocks.OAK_PLANKS);
    }

    private BlockState fence() {
        return made("fence", Blocks.OAK_FENCE);
    }

    private BlockState trapdoor(Direction facing, boolean open, Half half) {
        return made("trapdoor", Blocks.OAK_TRAPDOOR).setValue(BlockStateProperties.HORIZONTAL_FACING, facing).setValue(BlockStateProperties.OPEN, open)
                .setValue(BlockStateProperties.HALF, half);
    }

    private static BlockState stairs(BlockState stairs, Direction up) {
        return stairs.setValue(BlockStateProperties.HORIZONTAL_FACING, up).setValue(BlockStateProperties.HALF, Half.BOTTOM);
    }

    private static BlockState lying(BlockState log, Direction way) {
        return log.setValue(BlockStateProperties.AXIS, way.getAxis());
    }

    private BlockState rubble() {
        return named(chance(0.35) ? oldStone : stone, Blocks.COBBLESTONE);
    }

    private static BlockState lantern(boolean hanging) {
        return Blocks.LANTERN.defaultBlockState().setValue(BlockStateProperties.HANGING, hanging);
    }

    /** What stands on a table or a barrel. */
    private BlockState trinket() {
        return switch (random.nextInt(4)) {
            case 0 -> lantern(false);
            case 1 -> named("potted_" + (land == Land.DRY ? "cactus" : land == Land.COLD ? "fern" : chance(0.5) ? "poppy" : "azure_bluet"), Blocks.FLOWER_POT);
            default -> named((chance(0.5) ? cloth + "_" : "") + "candle", Blocks.CANDLE).setValue(BlockStateProperties.CANDLES, random.nextInt(1, 4));
        };
    }

    // --- places ---

    private int x(int across, int ahead) {
        return site.x() + across * side.getStepX() + ahead * front.getStepX();
    }

    private int z(int across, int ahead) {
        return site.z() + across * side.getStepZ() + ahead * front.getStepZ();
    }

    private BlockPos at(int across, int up, int ahead) {
        return new BlockPos(x(across, ahead), site.y() + up, z(across, ahead));
    }

    private long column(int across, int ahead) {
        return WatercourseTerrain.key(x(across, ahead), z(across, ahead));
    }

    private int ground(int across, int ahead) {
        return heights.computeIfAbsent(column(across, ahead), key -> HermitCamps.ground(level, x(across, ahead), z(across, ahead)) - site.y());
    }

    private void put(int across, int up, int ahead, BlockState state) {
        laid.put(at(across, up, ahead), state);
    }

    private boolean empty(int across, int up, int ahead) {
        return !laid.containsKey(at(across, up, ahead));
    }

    private void use(int across, int ahead) {
        used.add(column(across, ahead));
    }

    private boolean free(int across, int ahead) {
        return !used.contains(column(across, ahead)) && HermitCamps.bare(level, x(across, ahead), site.y() + ground(across, ahead), z(across, ahead));
    }

    /** Takes columns on one level for something, or tells that they don't suit. */
    private boolean take(int across, int ahead, int wide, int deep) {
        int height = ground(across, ahead);
        if (Math.abs(height) > 4) return false;
        for (int a = across; a < across + wide; a++) {
            for (int b = ahead; b < ahead + deep; b++) if (!free(a, b) || ground(a, b) != height || !empty(a, height + 1, b)) return false;
        }
        for (int a = across; a < across + wide; a++) for (int b = ahead; b < ahead + deep; b++) use(a, b);
        return true;
    }

    // --- the plan ---

    boolean plan() {
        boolean stands = switch (form) {
            case PORCH -> porch();
            case SHED -> shed();
            case FRAME -> frame();
            case TURF -> turf();
            case SHADE -> shade();
            case BELL -> bell();
        };
        if (!stands || barrel == null) return trouble("floor");
        for (BlockPos one : laid.keySet()) if (!allows(one)) return trouble("in the way: " + level.getBlockState(one).getBlock());
        steps();
        for (int a = left; a <= right; a++) use(a, door + 1);
        if (!hearth()) return trouble("hearth");
        dock();
        boolean leftFirst = chance(0.5);
        firewood(leftFirst);
        workshop(!leftFirst);
        // What else there is differs from camp to camp.
        List<Runnable> more = new ArrayList<>(List.of(this::rack, this::garden, this::outlook));
        int wanted = 1 + random.nextInt(3);
        while (!more.isEmpty() && wanted > 0) {
            int before = laid.size();
            more.remove(random.nextInt(more.size())).run();
            if (laid.size() > before) wanted--;
        }
        lamp();
        bushes();
        return true;
    }

    private boolean trouble(String what) {
        trouble = form() + " " + what;
        return false;
    }

    /** Whether the land leaves a place to a building: it is air or plants, or the ground its floor lies in. */
    private boolean allows(BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.is(BlockTags.LEAVES) || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS) || state.is(Blocks.SWEET_BERRY_BUSH)) return state.getFluidState().isEmpty();
        if (!state.getFluidState().isEmpty()) return false;
        return state.canBeReplaced() || pos.getY() <= HermitCamps.ground(level, pos.getX(), pos.getZ()) && used.contains(WatercourseTerrain.key(pos.getX(), pos.getZ()));
    }

    private boolean snowy() {
        BlockPos here = at(0, 1, 0);
        return level.getBiome(here).value().coldEnoughToSnow(here, level.getSeaLevel());
    }

    // --- floors ---

    /** Lays a floor of boards or of earth, at least so much over the highest ground below it. */
    private boolean floor(int a0, int a1, int b0, int b1, boolean boards, int raised) {
        int low = 99;
        int high = -99;
        for (int a = a0; a <= a1; a++) {
            for (int b = b0; b <= b1; b++) {
                int y = ground(a, b);
                if (!HermitCamps.firm(level, x(a, b), site.y() + y, z(a, b))) return false;
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        if (high - low > (boards ? STEEPEST_ON_POSTS : STEEPEST)) return false;
        // On a slope a floor stands on posts, on nearly level ground on stones.
        boolean posts = raised > 0 || high - low > STEEPEST;
        floor = high + raised;
        left = a0;
        right = a1;
        back = b0;
        door = b1;
        for (int a = a0; a <= a1; a++) {
            for (int b = b0; b <= b1; b++) {
                use(a, b);
                int y = ground(a, b);
                boolean edge = a == a0 || a == a1 || b == b0 || b == b1;
                boolean post = (a == a0 || a == a1) && (b == b0 || b == b1 || b == (b0 + b1) / 2);
                for (int up = y + 1; up < floor; up++) {
                    if (post) put(a, up, b, posts ? log : rubble());
                    else if (!posts) put(a, up, b, edge ? rubble() : Blocks.DIRT.defaultBlockState());
                }
                if (boards) put(a, floor, b, planks());
                else if (y < floor) put(a, floor, b, edge ? rubble() : earth());
                else if (chance(0.6) && level.getBlockState(at(a, y, b)).is(BlockTags.DIRT)) put(a, floor, b, earth());
            }
        }
        return true;
    }

    private BlockState earth() {
        if (land == Land.DRY) return named(oldStone, Blocks.SANDSTONE);
        return (chance(0.6) ? Blocks.COARSE_DIRT : Blocks.PACKED_MUD).defaultBlockState();
    }

    /** How much higher than it has to be a floor of boards lies: wherever the ground is wet it stands on posts. */
    private int raised() {
        return land == Land.WET ? 1 + random.nextInt(2) : chance(0.45) ? 1 : 0;
    }

    /** Steps down from the door to the ground. */
    private void steps() {
        int middle = (left + right) / 2;
        boolean wide = chance(0.6);
        for (int a = middle; a <= middle + (wide ? 1 : 0); a++) {
            for (int down = 0; down < 5; down++) {
                int b = door + 1 + down;
                int up = floor - down;
                if (ground(a, b) >= up || !allows(at(a, up, b))) break;
                put(a, up, b, stairs(form == Form.TURF || land == Land.DRY ? named(stone + "_stairs", Blocks.COBBLESTONE_STAIRS) : made("stairs", Blocks.OAK_STAIRS), front.getOpposite()));
                for (int y = ground(a, b) + 1; y < up; y++) put(a, y, b, rubble());
                use(a, b);
            }
        }
    }

    // --- roofs ---

    /** A roof's height over its eaves, so many blocks up its slope. */
    private static int rise(int in, boolean steep) {
        return steep ? in : in / 2;
    }

    /** One piece of a roof that rises towards a side, or its ridge where that is null. */
    private void tile(int across, int up, int ahead, int in, boolean steep, Direction to) {
        // Somebody mended it with what wood there was.
        String from = chance(0.06) ? wood : cover;
        BlockState slab = named(from + "_slab", Blocks.OAK_SLAB);
        if (!steep) {
            put(across, up, ahead, slab.setValue(BlockStateProperties.SLAB_TYPE, in % 2 == 0 ? SlabType.BOTTOM : SlabType.TOP));
            if (in % 2 == 1 && snowy()) put(across, up + 1, ahead, Blocks.SNOW.defaultBlockState());
            else if (in % 2 == 1 && land != Land.DRY && land != Land.SAVANNA && chance(0.1)) put(across, up + 1, ahead, Blocks.MOSS_CARPET.defaultBlockState());
        }
        else if (to == null) put(across, up, ahead, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
        else put(across, up, ahead, stairs(named(from + "_stairs", Blocks.OAK_STAIRS), to));
    }

    /**
     * A gabled roof.
     *
     * @param ahead whether the ridge runs to the front, or else along the back
     * @param from  where the eaves begin, across the ridge
     * @param start where the roof begins, along the ridge
     */
    private void gable(boolean ahead, int from, int to, int start, int end, int eaves, boolean steep) {
        Direction up = ahead ? side : front;
        for (int i = 0; from + i <= to - i; i++) {
            boolean ridge = from + i == to - i;
            for (int v = start; v <= end; v++) {
                for (int s = 0; s < (ridge ? 1 : 2); s++) {
                    int u = s == 0 ? from + i : to - i;
                    // A piece of an old roof is gone.
                    if (!ridge && i > 0 && v > start && v < end && chance(0.015)) continue;
                    tile(ahead ? u : v, eaves + rise(i, steep), ahead ? v : u, i, steep, ridge ? null : s == 0 ? up : up.getOpposite());
                }
            }
        }
    }

    /** A column of wall up to the roof. */
    private void wall(int across, int ahead, int to, Direction out) {
        for (int up = floor + 1; up <= to; up++) {
            boolean foot = up == floor + 1;
            put(across, up, ahead, foot ? footing : up == floor + 3 && to > floor + 3 ? lying(bare, out.getClockWise()) : filling);
        }
    }

    private BlockState footing;
    private BlockState filling;

    /** Decides what the walls of this camp are made of. */
    private void masonry(Direction along) {
        filling = chance(0.6) ? planks() : lying(bare, along);
        footing = chance(0.5) ? named(oldStone, Blocks.COBBLESTONE) : lying(log, along);
    }

    private void post(int across, int ahead, int to, BlockState state) {
        for (int up = floor + 1; up <= to; up++) put(across, up, ahead, state);
    }

    /** An opening in a wall, with its shutter open outside or bars in it. */
    private void window(int across, int ahead, Direction out) {
        int up = floor + 2;
        put(across, up, ahead, chance(0.5) ? fence() : AIR);
        BlockPos outside = at(across, up, ahead).relative(out);
        if (laid.containsKey(outside) || !allows(outside)) return;
        // An awning of a shutter that is propped open at its upper edge.
        laid.put(outside, trapdoor(out, false, Half.TOP));
    }

    // --- shelters ---

    private boolean porch() {
        int wide = 5 + (chance(0.35) ? 1 : 0) + (chance(0.15) ? 1 : 0);
        int deep = 4 + random.nextInt(2);
        int a0 = -wide / 2;
        int a1 = a0 + wide - 1;
        int b0 = -deep;
        if (!floor(a0, a1, b0, -1, true, raised())) return false;
        boolean ahead = chance(0.6);
        boolean steep = wide < 7 || chance(0.5);
        // Eaves over the way in have to be higher than those at the sides.
        int eaves = floor + (ahead ? 3 : 4);
        gable(ahead, ahead ? a0 - 1 : b0 - 1, ahead ? a1 + 1 : 0, ahead ? b0 - 1 : a0 - 1, ahead ? 0 : a1 + 1, eaves, steep);
        masonry(side);
        int ridge = ahead ? wide + 2 : deep + 2;
        for (int a = a0; a <= a1; a++) {
            int in = ahead ? Math.min(a - a0 + 1, a1 + 1 - a) : 1;
            if (a != a0 && a != a1) wall(a, b0, eaves + rise(in, steep) - 1, front.getOpposite());
            // A beam across the front, and boards over it where the gable looks ahead.
            int top = eaves + rise(in, steep) - 1;
            if (a == a0 || a == a1) continue;
            put(a, ahead ? floor + 3 : top, -1, lying(log, side));
            for (int up = floor + 4; ahead && up <= top; up++) put(a, up, -1, a == a0 + (wide - 1) / 2 && wide % 2 == 1 ? bare : planks());
        }
        sides(a0, a1, b0, ahead, steep, eaves, 1 + random.nextInt(deep - 2));
        int postTop = eaves + rise(1, steep) - 1;
        for (int a : new int[]{a0, a1}) {
            post(a, b0, postTop, log);
            post(a, -1, postTop, log);
            if (chance(0.6) && empty(a, floor + 1, -2)) put(a, floor + 1, -2, fence());
        }
        window((a0 + a1) / 2, b0, front.getOpposite());
        // A light hangs from the ridge.
        int height = eaves + rise((ridge - 1) / 2, steep) - 1;
        hang(ahead ? (a0 + a1 + 1) / 2 : 0, height, ahead ? -2 : b0 + (deep - 1) / 2, floor + 3);
        furnish(a0 + 1, a1 - 1, b0 + 1, -1);
        return true;
    }

    /** The side walls, so many blocks deep from the back. */
    private void sides(int a0, int a1, int b0, boolean ahead, boolean steep, int eaves, int deep) {
        for (int a : new int[]{a0, a1}) {
            Direction out = a == a0 ? side.getOpposite() : side;
            BlockState old = filling;
            if (filling.hasProperty(BlockStateProperties.AXIS)) filling = lying(filling, front);
            for (int b = b0 + 1; b <= -2; b++) {
                int in = ahead ? 1 : Math.min(b - b0 + 1, -b);
                int top = eaves + rise(in, steep) - 1;
                if (b <= b0 + deep) wall(a, b, top, out);
                // Over the open part the gable is closed all the same.
                else for (int up = floor + 3; up <= top; up++) put(a, up, b, up == floor + 3 ? lying(bare, front) : planks());
            }
            filling = old;
            if (deep >= 2 && chance(0.6)) window(a, b0 + 1 + random.nextInt(deep), out);
        }
    }

    /** A lantern on a chain from a height down to another. */
    private void hang(int across, int from, int ahead, int to) {
        // Nothing hangs where a piece of the roof is gone.
        if (!empty(across, from, ahead) || empty(across, from + 1, ahead) || from < to) return;
        BlockState chain = named("iron_chain", BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace("chain")).orElse(Blocks.OAK_FENCE));
        for (int up = from; up > to; up--) put(across, up, ahead, chain);
        put(across, to, ahead, lantern(true));
    }

    private boolean shed() {
        int wide = 5 + random.nextInt(3);
        int deep = 4;
        int a0 = -wide / 2;
        int a1 = a0 + wide - 1;
        int b0 = -deep;
        if (!floor(a0, a1, b0, -1, chance(0.75) || land == Land.WET, land == Land.WET ? 1 + random.nextInt(2) : chance(0.3) ? 1 : 0)) return false;
        int eaves = floor + 3;
        for (int b = b0 - 1; b <= 0; b++) {
            int in = b - b0 + 1;
            for (int a = a0 - 1; a <= a1 + 1; a++) {
                if (b > b0 && b < 0 && a >= a0 && a <= a1 && chance(0.03)) continue;
                tile(a, eaves + rise(in, false), b, in, false, front);
            }
        }
        masonry(side);
        for (int a = a0 + 1; a < a1; a++) {
            wall(a, b0, eaves - 1, front.getOpposite());
            put(a, eaves + rise(deep, false) - 1, -1, lying(log, side));
        }
        // One side is closed further than the other.
        int first = 1 + random.nextInt(3);
        for (int a : new int[]{a0, a1}) {
            int closed = a == a0 ? first : 3 - first;
            BlockState old = filling;
            if (filling.hasProperty(BlockStateProperties.AXIS)) filling = lying(filling, front);
            for (int b = b0 + 1; b <= -2; b++) {
                int top = eaves + rise(b - b0 + 1, false) - 1;
                if (b <= b0 + closed) wall(a, b, top, a == a0 ? side.getOpposite() : side);
                else if (chance(0.7)) put(a, floor + 1, b, fence());
            }
            filling = old;
            post(a, b0, eaves - 1, log);
            post(a, -1, eaves + rise(deep, false) - 1, log);
            // Braces under the beam.
            put(a == a0 ? a + 1 : a - 1, eaves + rise(deep, false) - 2, -1, made("stairs", Blocks.OAK_STAIRS)
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, a == a0 ? side.getOpposite() : side).setValue(BlockStateProperties.HALF, Half.TOP));
        }
        window(a0 + 1 + random.nextInt(wide - 2), b0, front.getOpposite());
        hang(a0 + 2 + random.nextInt(wide - 4), eaves + rise(2, false) - 1, b0 + 1, floor + 3);
        furnish(a0 + 1, a1 - 1, b0 + 1, -1);
        return true;
    }

    private boolean frame() {
        int wide = 7 + random.nextInt(2);
        int deep = 4 + random.nextInt(2);
        int a0 = -wide / 2;
        int a1 = a0 + wide - 1;
        int b0 = -deep;
        if (!floor(a0, a1, b0, -1, true, chance(0.5) ? 1 : 0)) return false;
        masonry(side);
        footing = filling;
        gable(true, a0, a1, b0, -1, floor + 1, true);
        int top = (wide - 1) / 2;
        for (int a = a0 + 1; a < a1; a++) {
            int in = Math.min(a - a0, a1 - a);
            wall(a, b0, floor + in, front.getOpposite());
            // The roof reaches out further the higher it is.
            if (in >= top - 1) tile(a, floor + 1 + in, 0, in, true, a - a0 == a1 - a ? null : a - a0 < a1 - a ? side : side.getOpposite());
        }
        for (int a = a0 + top; a <= a1 - top; a++) {
            for (int b = b0 + 1; b <= 0; b++) put(a, floor + top, b, lying(log, front));
            put(a, floor + top, b0, lying(log, front));
        }
        // The rafters at the front are thicker.
        for (int a : new int[]{a0 + 1, a1 - 1}) put(a, floor + 1, -1, log);
        for (int a : new int[]{a0 + 2, a1 - 2}) put(a, floor + 2, -1, trapdoor(front, true, Half.TOP));
        window(a0 + (chance(0.5) ? top : wide - 1 - top), b0, front.getOpposite());
        furnish(a0 + 1, a1 - 1, b0 + 1, -2);
        return true;
    }

    private boolean turf() {
        int wide = 6 + random.nextInt(2);
        int deep = 4 + random.nextInt(2);
        int a0 = -wide / 2;
        int a1 = a0 + wide - 1;
        int b0 = -deep;
        if (!floor(a0, a1, b0, -1, chance(0.4), 0)) return false;
        for (int a = a0; a <= a1; a++) {
            for (int b = b0; b <= -2; b++) {
                boolean high = b > b0;
                if (a == a0 || a == a1 || b == b0) for (int up = floor + 1; up <= floor + (high ? 3 : 2); up++) put(a, up, b, rubble());
                int top = floor + (high ? 4 : 3);
                put(a, top, b, (chance(0.2) ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK).defaultBlockState());
                double roll = random.nextDouble();
                if (snowy()) put(a, top + 1, b, Blocks.SNOW.defaultBlockState());
                else if (roll < 0.3) put(a, top + 1, b, named("short_grass", Blocks.FERN));
                else if (roll < 0.38) put(a, top + 1, b, named(chance(0.5) ? "oxeye_daisy" : "dandelion", Blocks.FERN));
                else if (roll < 0.45) put(a, top + 1, b, Blocks.MOSS_CARPET.defaultBlockState());
            }
            put(a, floor + 3, -1, lying(log, side));
            put(a, floor + 4, -1, named(cover + "_slab", Blocks.OAK_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
            // The eaves keep the rain off the front.
            put(a, floor + 3, 0, named(cover + "_slab", Blocks.OAK_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP));
        }
        for (int a : new int[]{a0, a1}) post(a, -1, floor + 2, log);
        // The front is closed beside the door.
        int inner = chance(0.5) ? a0 + 1 : a1 - 1;
        put(inner, floor + 1, -1, rubble());
        put(inner, floor + 2, -1, fence());
        if (wide == 7) {
            put(a0 + a1 - inner, floor + 1, -1, rubble());
            if (chance(0.5)) put(a0 + a1 - inner, floor + 2, -1, fence());
        }
        for (int b = b0 + 1; b <= -2; b++) put((a0 + a1) / 2, floor + 3, b, lying(log, front));
        put((a0 + a1) / 2, floor + 2, b0, chance(0.5) ? fence() : AIR);
        furnish(a0 + 1, a1 - 1, b0 + 1, -2);
        return true;
    }

    private boolean shade() {
        int wide = 5 + random.nextInt(3);
        int deep = 3 + random.nextInt(2);
        int a0 = -wide / 2;
        int a1 = a0 + wide - 1;
        int b1 = -3;
        int b0 = b1 - deep + 1;
        if (!floor(a0, a1, b0, -1, false, 0)) return false;
        for (int a = a0; a <= a1; a++) {
            for (int b = b0; b <= b1; b++) {
                if (a == a0 || a == a1 || b == b0) for (int up = floor + 1; up <= floor + 3; up++) put(a, up, b, rubble());
                // Beams that carry the roof, and show at the front.
                else put(a, floor + 3, b, (a - a0) % 2 == 0 ? lying(log, front) : AIR);
                put(a, floor + 4, b, named(stone + "_slab", Blocks.SANDSTONE_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
            }
            if (a > a0 && a < a1 && (a - a0) % 2 == 1) put(a, floor + 3, b1, lying(log, side));
        }
        for (int a : new int[]{a0, a1}) {
            for (int b : new int[]{b0, b1}) put(a, floor + 4, b, rubble());
            for (int b : new int[]{b0, b1}) if (chance(0.7)) put(a, floor + 5, b, named(stone + "_slab", Blocks.SANDSTONE_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
        }
        window((a0 + a1) / 2, b0, front.getOpposite());
        // Cloth in stripes, on thin boards so that it stays as thin as cloth.
        for (int a = a0; a <= a1; a++) {
            for (int b = -2; b <= -1; b++) {
                boolean corner = b == -1 && (a == a0 || a == a1);
                if (corner) post(a, b, floor + 2, fence());
                else put(a, floor + 2, b, trapdoor(front, false, Half.TOP));
                put(a, floor + 3, b, named(((a - a0) % 2 == 0 ? cloth : accent) + "_carpet", Blocks.AIR));
            }
        }
        furnish(a0 + 1, a1 - 1, b0 + 1, b1);
        return true;
    }

    private boolean bell() {
        int middle = -4;
        if (!floor(-3, 3, middle - 3, middle + 3, false, 0)) return false;
        String stripe = chance(0.8) ? accent : cloth;
        boolean ribs = chance(0.6);
        for (int a = -3; a <= 3; a++) {
            for (int b = -3; b <= 3; b++) {
                int far = Math.max(Math.abs(a), Math.abs(b));
                int sum = Math.abs(a) + Math.abs(b);
                BlockState piece = named(((ribs ? Math.min(Math.abs(a), Math.abs(b)) == 0 : far == 2) ? stripe : cloth) + "_wool", Blocks.OAK_PLANKS);
                boolean way = a == 0 && b > 0;
                if (far == 3 && sum <= 4 || far == 2 && sum == 4) {
                    if (!way) put(a, floor + 1, middle + b, piece);
                }
                if (far == 2 && sum <= 4 && !way) put(a, floor + 2, middle + b, piece);
                if (far == 1) put(a, floor + 3, middle + b, piece);
            }
        }
        for (int up = floor + 1; up <= floor + 5; up++) put(0, up, middle, up == floor + 4 ? named(stripe + "_wool", Blocks.OAK_PLANKS) : fence());
        // Boards on both sides of the way in hold the cloth open.
        for (int a : new int[]{-1, 1}) put(a, floor + 2, middle + 3, trapdoor(front, true, Half.TOP));
        int lie = chance(0.5) ? 2 : -2;
        bed(lie, middle - 1, true);
        barrel(-lie, middle - 1);
        put(-lie, floor + 1, middle, chance(0.5) ? Blocks.CRAFTING_TABLE.defaultBlockState() : Blocks.DECORATED_POT.defaultBlockState());
        for (int[] spot : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {1, 1}, {-1, 1}, {0, -1}, {1, -1}, {-1, -1}}) {
            if (chance(0.55)) put(spot[0], floor + 1, middle + spot[1], carpet());
        }
        put(0, floor + 1, middle - 2, trinket());
        return true;
    }

    // --- what stands inside ---

    private BlockState carpet() {
        return named((chance(0.7) ? accent : cloth) + "_carpet", Blocks.AIR);
    }

    /** A bed with its head to the back, or to one side where it lies along the back. */
    private void bed(int across, int ahead, boolean deep) {
        BlockState bed = named(accent + "_bed", Blocks.OAK_PLANKS).setValue(BlockStateProperties.HORIZONTAL_FACING, deep ? front.getOpposite() : side.getOpposite());
        put(across, floor + 1, ahead, bed.setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        put(deep ? across : across + 1, floor + 1, deep ? ahead + 1 : ahead, bed.setValue(BlockStateProperties.BED_PART, BedPart.FOOT));
    }

    private void barrel(int across, int ahead) {
        barrel = at(across, floor + 1, ahead);
        laid.put(barrel, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, chance(0.6) ? Direction.UP : front));
    }

    /** Fills a room: a bed in a corner, a barrel beside it, something to work at on the other side and a rug between them. */
    private void furnish(int a0, int a1, int b0, int b1) {
        boolean mirrored = chance(0.5);
        int near = mirrored ? a1 : a0;
        int in = mirrored ? -1 : 1;
        int other = mirrored ? a0 : a1;
        boolean low = form == Form.FRAME;
        boolean deep = low || a1 - a0 < 3 || b1 - b0 >= 2 && chance(0.6);
        int beside;
        if (deep) {
            bed(near, b0, true);
            beside = near + in;
        } else {
            bed(Math.min(near, near + in), b0, false);
            beside = near + 2 * in;
        }
        barrel(beside, b0);
        if (empty(beside, floor + 2, b0)) put(beside, floor + 2, b0, trinket());
        BlockState[] work = {Blocks.CRAFTING_TABLE.defaultBlockState(), Blocks.CARTOGRAPHY_TABLE.defaultBlockState(), Blocks.FLETCHING_TABLE.defaultBlockState(),
                Blocks.LOOM.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, front),
                Blocks.BOOKSHELF.defaultBlockState(), Blocks.DECORATED_POT.defaultBlockState()};
        int from = random.nextInt(work.length);
        int row = 0;
        for (int b = b0; b <= b1 - 1 && row < 2; b++) {
            if (!empty(other, floor + 1, b)) continue;
            BlockState piece = work[(from + row) % work.length];
            put(other, floor + 1, b, piece);
            if (!low && !piece.is(Blocks.DECORATED_POT) && chance(0.5) && empty(other, floor + 2, b)) put(other, floor + 2, b, trinket());
            row++;
        }
        // A rug, not quite even.
        for (int a = a0; a <= a1; a++) {
            for (int b = b0 + 1; b <= b1 - 1; b++) if (empty(a, floor + 1, b) && chance(0.75)) put(a, floor + 1, b, carpet());
        }
    }

    // --- what stands around it ---

    /** The fire in a ring of stones, and seats around it. */
    private boolean hearth() {
        for (int i = 0; i < 14; i++) {
            int a = random.nextInt(-1, 2);
            int b = FIRE + (i > 6 ? random.nextInt(3) : 0);
            int y = ground(a, b);
            if (!take(a, b, 1, 1)) continue;
            put(a, y + 1, b, Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, false).setValue(BlockStateProperties.HORIZONTAL_FACING, random.nextBoolean() ? front : side));
            put(a, y, b, rubble());
            int seats = 0;
            List<Integer> ways = new ArrayList<>(List.of(0, 1, 2));
            while (!ways.isEmpty() && seats < 2 + (chance(0.35) ? 1 : 0)) if (seat(a, b, ways.remove(random.nextInt(ways.size())))) seats++;
            if (seats == 0) return false;
            boolean spit = chance(0.6) && ground(a - 1, b) == y && ground(a + 1, b) == y && free(a - 1, b) && free(a + 1, b) && empty(a, y + 2, b);
            for (int da = -1; da <= 1; da++) {
                for (int db = -1; db <= 1; db++) {
                    if (da == 0 && db == 0 || !free(a + da, b + db) || Math.abs(ground(a + da, b + db) - y) > 1) continue;
                    use(a + da, b + db);
                    int here = ground(a + da, b + db);
                    put(a + da, here, b + db, chance(0.4) ? Blocks.GRAVEL.defaultBlockState() : chance(0.5) ? rubble() : earth());
                    if (spit && db == 0) for (int up = 1; up <= 2; up++) put(a + da, here + up, b, fence());
                    // Loose stones around the embers.
                    else if (here == y && chance(0.35)) put(a + da, y + 1, b + db, Blocks.STONE_BUTTON.defaultBlockState()
                            .setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR).setValue(BlockStateProperties.HORIZONTAL_FACING, chance(0.5) ? front : side));
                }
            }
            if (spit) put(a, y + 2, b, fence());
            return true;
        }
        return false;
    }

    /** A seat by the fire, beyond it or on one of its sides: a log, a stump or a chair with arms. */
    private boolean seat(int a, int b, int way) {
        boolean beyond = way == 0;
        Direction out = beyond ? front : way == 1 ? side : side.getOpposite();
        int kind = random.nextInt(4);
        int sa = beyond ? a : a + (way == 1 ? 3 : -3);
        int sb = beyond ? b + 3 : b;
        Direction along = beyond ? side : front;
        if (kind < 2) {
            int length = 2 + random.nextInt(2);
            int from = -random.nextInt(length);
            int fa = beyond ? sa + from : sa;
            int fb = beyond ? sb : sb + from;
            if (!take(fa, fb, beyond ? length : 1, beyond ? 1 : length)) return false;
            int y = ground(fa, fb) + 1;
            for (int k = 0; k < length; k++) put(beyond ? fa + k : fa, y, beyond ? fb : fb + k, lying(kind == 0 ? log : bare, along));
            return true;
        }
        if (kind == 2) {
            if (!take(sa, sb, 1, 1)) return false;
            put(sa, ground(sa, sb) + 1, sb, chance(0.5) ? bare : log);
            return true;
        }
        int fa = beyond ? sa - 1 : sa;
        int fb = beyond ? sb : sb - 1;
        if (!take(fa, fb, beyond ? 3 : 1, beyond ? 1 : 3)) return false;
        int y = ground(sa, sb) + 1;
        put(sa, y, sb, stairs(made("stairs", Blocks.OAK_STAIRS), out));
        put(fa, y, fb, trapdoor(along.getOpposite(), true, Half.BOTTOM));
        put(beyond ? sa + 1 : sa, y, beyond ? sb : sb + 1, trapdoor(along, true, Half.BOTTOM));
        return true;
    }

    /** Split wood stacked against a wall, or what stands by the other one: a rain barrel and things to work at. */
    private void firewood(boolean first) {
        int a = first ? left - 1 : right + 1;
        int length = 2 + random.nextInt(2);
        int from = back + (chance(0.5) ? 1 : 0);
        for (int b = from; b < from + length; b++) {
            if (!take(a, b, 1, 1)) continue;
            int y = ground(a, b) + 1;
            put(a, y, b, lying(log, side));
            if (empty(a, y + 1, b) && b < from + length - 1 + random.nextInt(2)) put(a, y + 1, b, chance(0.3) && empty(a, y + 2, b)
                    ? named(cover + "_slab", Blocks.OAK_SLAB) : lying(log, side));
        }
    }

    private void workshop(boolean first) {
        int a = first ? left - 1 : right + 1;
        List<BlockState> all = new ArrayList<>(List.of(named("water_cauldron", Blocks.CAULDRON), Blocks.COMPOSTER.defaultBlockState(), Blocks.BARREL.defaultBlockState()
                .setValue(BlockStateProperties.FACING, Direction.UP), Blocks.SMOKER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, first ? side.getOpposite() : side),
                Blocks.HAY_BLOCK.defaultBlockState(), Blocks.DECORATED_POT.defaultBlockState()));
        int wanted = 1 + random.nextInt(3);
        for (int b = back + random.nextInt(2); b <= door && wanted > 0; b++) {
            if (!take(a, b, 1, 1)) continue;
            BlockState piece = all.remove(random.nextInt(all.size()));
            if (piece.hasProperty(BlockStateProperties.LEVEL_CAULDRON)) piece = piece.setValue(BlockStateProperties.LEVEL_CAULDRON, random.nextInt(1, 4));
            // Only one barrel holds something; the others would promise too much.
            if (piece.is(Blocks.BARREL)) piece = bare;
            int y = ground(a, b) + 1;
            put(a, y, b, piece);
            if ((piece.hasProperty(BlockStateProperties.AXIS) || piece.is(Blocks.SMOKER)) && empty(a, y + 1, b) && chance(0.4)) put(a, y + 1, b, trinket());
            wanted--;
        }
    }

    /** A landing stage out over the water on posts, and now and then a boat beside it. */
    private void dock() {
        int first = random.nextInt(4);
        for (int reach = 5; reach <= 17; reach++) {
            for (int i = 0; i < 20; i++) {
                Direction way = Direction.Plane.HORIZONTAL.stream().toList().get(first + i & 3);
                Direction beside = way.getClockWise();
                int shift = (i >> 2) * 3 - 6;
                int x = site.x() + way.getStepX() * reach + beside.getStepX() * shift;
                int z = site.z() + way.getStepZ() * reach + beside.getStepZ() * shift;
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                int bx = x - way.getStepX();
                int bz = z - way.getStepZ();
                if (!still(x, top, z) || still(bx, top, bz)) continue;
                int land = HermitCamps.ground(level, bx, bz);
                if (land < top || land > top + 1 || used.contains(WatercourseTerrain.key(bx, bz)) || !HermitCamps.bare(level, bx, land, bz)) continue;
                int length = 0;
                while (length < 7 && still(x + way.getStepX() * length, top, z + way.getStepZ() * length)
                        && level.getBlockState(new BlockPos(x + way.getStepX() * length, top + 1, z + way.getStepZ() * length)).isAir()) length++;
                if (length < 3) continue;
                // No stage in a puddle.
                int wet = 0;
                for (int k = 0; k < 6; k++) for (int s = -3; s <= 4; s++) if (still(x + way.getStepX() * k + beside.getStepX() * s, top, z + way.getStepZ() * k + beside.getStepZ() * s)) wet++;
                if (wet < 30) continue;
                length = Math.min(length, 3 + random.nextInt(4));
                stage(x, top, z, way, beside, length);
                shore = new int[]{bx, bz};
                return;
            }
        }
    }

    private void stage(int x, int top, int z, Direction way, Direction beside, int length) {
        BlockState board = made("slab", Blocks.OAK_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP).setValue(BlockStateProperties.WATERLOGGED, true);
        int lamp = random.nextInt(2);
        for (int k = 0; k < length; k++) {
            for (int s = 0; s < 2; s++) {
                int bx = x + way.getStepX() * k + beside.getStepX() * s;
                int bz = z + way.getStepZ() * k + beside.getStepZ() * s;
                if (!still(bx, top, bz)) continue;
                boolean post = k == length - 1 || k % 3 == 1;
                // A board is gone here and there. The others lie level with the water, which stays in their blocks.
                if (!post && k > 0 && chance(0.08)) continue;
                BlockPos at = new BlockPos(bx, top, bz);
                laid.put(at, post ? log : board);
                used.add(WatercourseTerrain.key(bx, bz));
                if (!post) continue;
                for (int down = 1; down <= 7 && still(bx, top - down, bz); down++) laid.put(at.below(down), fence().setValue(BlockStateProperties.WATERLOGGED, true));
                if (k < length - 1) continue;
                laid.put(at.above(), fence());
                if (s == lamp) laid.put(at.above(2), lantern(false));
            }
        }
        if (!chance(0.6)) return;
        int bx = x + way.getStepX() * (length - 1) - beside.getStepX() * 2;
        int bz = z + way.getStepZ() * (length - 1) - beside.getStepZ() * 2;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (!still(bx + dx, top, bz + dz) || laid.containsKey(new BlockPos(bx + dx, top, bz + dz))) return;
        boat = new BlockPos(bx, top + 1, bz);
    }

    /** Whether a block is water that stands still. */
    private boolean still(int x, int y, int z) {
        var fluid = level.getFluidState(new BlockPos(x, y, z));
        return fluid.is(FluidTags.WATER) && fluid.isSource() && level.getBlockState(new BlockPos(x, y, z)).is(Blocks.WATER);
    }

    /** Two posts with a pole between them, and something that hangs there to dry. */
    private void rack() {
        for (int i = 0; i < 24; i++) {
            boolean along = chance(0.5);
            int length = 3 + random.nextInt(2);
            int a = random.nextInt(-7, 6);
            int b = random.nextInt(-3, 7);
            if (!take(a, b, along ? length : 1, along ? 1 : length)) continue;
            int y = ground(a, b) + 1;
            for (int k = 0; k < length; k++) {
                int ka = along ? a + k : a;
                int kb = along ? b : b + k;
                boolean end = k == 0 || k == length - 1;
                if (end) put(ka, y, kb, fence());
                put(ka, y + 1, kb, fence());
                if (!end && chance(0.8)) put(ka, y, kb, named(cover + "_trapdoor", Blocks.OAK_TRAPDOOR).setValue(BlockStateProperties.HORIZONTAL_FACING, along ? front : side)
                        .setValue(BlockStateProperties.OPEN, true).setValue(BlockStateProperties.HALF, Half.TOP));
            }
            return;
        }
    }

    /** A bed of crops around a hole with water, partly gone to seed, behind what is left of a fence, with a scarecrow. */
    private void garden() {
        if (land == Land.DRY || snowy()) return;
        for (int i = 0; i < 40; i++) {
            int a = random.nextInt(-9, 7);
            int b = random.nextInt(-6, 7);
            int deep = 3 + random.nextInt(2);
            int y = ground(a, b);
            boolean soil = true;
            for (int da = 0; da < 3; da++) for (int db = 0; db < deep; db++) soil &= level.getBlockState(at(a + da, y, b + db)).is(BlockTags.DIRT);
            int wa = a + 1;
            int wb = b + 1 + random.nextInt(deep - 2);
            // The water must not run off, neither aside nor down.
            for (Direction way : Direction.values()) {
                BlockPos next = at(wa, y, wb).relative(way);
                if (way != Direction.UP) soil &= level.getBlockState(next).isCollisionShapeFullBlock(level, next);
            }
            if (!soil || !take(a, b, 3, deep)) continue;
            String crop = CROPS[random.nextInt(CROPS.length)];
            String other = chance(0.5) ? CROPS[random.nextInt(CROPS.length)] : crop;
            int crow = chance(0.6) ? b + deep - 1 : -99;
            for (int da = 0; da < 3; da++) {
                for (int db = 0; db < deep; db++) {
                    if (a + da == wa && b + db == wb) {
                        put(wa, y, wb, Blocks.WATER.defaultBlockState());
                        put(wa, y + 1, wb, trapdoor(front, false, Half.BOTTOM));
                        continue;
                    }
                    if (da == 1 && b + db == crow) {
                        put(a + da, y + 1, crow, fence());
                        put(a + da, y + 2, crow, Blocks.HAY_BLOCK.defaultBlockState());
                        put(a + da, y + 3, crow, Blocks.CARVED_PUMPKIN.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, chance(0.5) ? front : side));
                        continue;
                    }
                    put(a + da, y, b + db, Blocks.FARMLAND.defaultBlockState().setValue(BlockStateProperties.MOISTURE, 7));
                    if (!chance(0.8)) continue;
                    BlockState plant = named(da == 0 ? other : crop, Blocks.WHEAT);
                    put(a + da, y + 1, b + db, plant.hasProperty(BlockStateProperties.AGE_7) ? plant.setValue(BlockStateProperties.AGE_7, random.nextInt(2, 8))
                            : plant.setValue(BlockStateProperties.AGE_3, random.nextInt(1, 4)));
                }
            }
            for (int da = -1; da <= 3; da++) {
                for (int db = -1; db <= deep; db++) {
                    boolean rim = da == -1 || da == 3 || db == -1 || db == deep;
                    if (!rim || chance(0.3) || !take(a + da, b + db, 1, 1)) continue;
                    put(a + da, ground(a + da, b + db) + 1, b + db, fence());
                }
            }
            return;
        }
    }

    /** A bench that looks at the fall. */
    private void outlook() {
        for (int i = 0; i < 20; i++) {
            int a = random.nextInt(-5, 5);
            int b = random.nextInt(7, 11);
            int length = 2 + random.nextInt(2);
            if (!take(a, b, length + 2, 1)) continue;
            int y = ground(a, b) + 1;
            for (int k = 1; k <= length; k++) put(a + k, y, b, stairs(made("stairs", Blocks.OAK_STAIRS), front.getOpposite()));
            put(a, y, b, trapdoor(side.getOpposite(), true, Half.BOTTOM));
            put(a + length + 1, y, b, chance(0.5) ? trapdoor(side, true, Half.BOTTOM) : bare);
            if (!laid.get(at(a + length + 1, y, b)).hasProperty(BlockStateProperties.OPEN)) put(a + length + 1, y + 1, b, trinket());
            return;
        }
    }

    /** A post with a lantern by the way. */
    private void lamp() {
        if (chance(0.25)) return;
        for (int i = 0; i < 24; i++) {
            int a = random.nextInt(-5, 6);
            int b = random.nextInt(0, 7);
            int arm = a < 0 ? 1 : -1;
            int y = ground(a, b);
            if (!free(a, b) || !free(a + arm, b) || ground(a + arm, b) > y || !take(a, b, 1, 1)) continue;
            use(a + arm, b);
            put(a, y + 1, b, named(stone + "_wall", Blocks.COBBLESTONE_WALL));
            put(a, y + 2, b, fence());
            put(a, y + 3, b, fence());
            put(a + arm, y + 3, b, fence());
            put(a + arm, y + 2, b, lantern(true));
            return;
        }
    }

    /** Bushes and flowers that came back along the walls. */
    private void bushes() {
        BlockState leaves = made("leaves", Blocks.OAK_LEAVES);
        if (leaves.hasProperty(BlockStateProperties.PERSISTENT)) leaves = leaves.setValue(BlockStateProperties.PERSISTENT, true);
        for (int a = left - 1; a <= right + 1; a++) {
            for (int b = back - 1; b <= door; b++) {
                boolean rim = a == left - 1 || a == right + 1 || b == back - 1;
                if (!rim || !chance(0.4) || !free(a, b)) continue;
                int y = ground(a, b);
                boolean soil = level.getBlockState(at(a, y, b)).is(BlockTags.DIRT);
                if (!empty(a, y + 1, b) || !soil && land != Land.DRY) continue;
                use(a, b);
                if (land == Land.DRY) {
                    if (level.getBlockState(at(a, y, b)).is(BlockTags.SAND) && chance(0.4)) put(a, y + 1, b, Blocks.DEAD_BUSH.defaultBlockState());
                } else if (chance(0.45)) put(a, y + 1, b, leaves);
                else put(a, y + 1, b, land == Land.COLD || chance(0.5) ? Blocks.FERN.defaultBlockState() : named(chance(0.5) ? "oxeye_daisy" : "azure_bluet", Blocks.FERN));
            }
        }
    }

    // --- building it ---

    void build() {
        for (long column : used) clear((int) (column >> 32), (int) column);
        for (BlockPos at : laid.keySet()) clear(at.getX(), at.getZ());
        for (var one : laid.entrySet()) level.setBlock(one.getKey(), one.getValue(), QUIET);
        // Only now all neighbours are there, for fences to reach out to.
        for (BlockPos at : laid.keySet()) {
            BlockState state = level.getBlockState(at);
            if (state.is(BlockTags.FENCES) || state.is(BlockTags.STAIRS) || state.is(BlockTags.WALLS)) level.setBlock(at, Block.updateFromNeighbourShapes(state, level, at), QUIET);
            if (!state.getFluidState().isEmpty()) level.scheduleTick(at, state.getFluidState().getType(), 1);
        }
        // It comes back everywhere but under the roof and by the fire.
        for (var one : snow.entrySet()) {
            BlockPos at = one.getKey();
            boolean open = level.getHeight(Heightmap.Types.MOTION_BLOCKING, at.getX(), at.getZ()) <= at.getY();
            if (open && level.getBlockState(at).isAir() && !at.closerThan(at(0, 1, FIRE), 2.5) && one.getValue().canSurvive(level, at)) level.setBlock(at, one.getValue(), QUIET);
        }
        worn();
        way();
        if (HermitCamps.LOG_PLACEMENTS) for (BlockPos at : laid.keySet()) {
            BlockState state = level.getBlockState(at);
            if (!state.canSurvive(level, at)) HermitCamps.LOGGER.info("{} would not last at {} in a {} camp", state, at.toShortString(), form());
        }
        ResourceKey<LootTable> table = ResourceKey.create(Registries.LOOT_TABLE, Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "chests/hermit_camp"));
        RandomizableContainer.setBlockEntityLootTable(level, RandomSource.create(random.nextLong()), barrel, table);
        Riches.settle(level, level, barrel, table, Setting.OPEN_TREASURE_RICH);
        if (boat != null) launch();
    }

    private final Set<Long> cleared = new HashSet<>();
    /** Snow that lay where something was put. */
    private final Map<BlockPos, BlockState> snow = new LinkedHashMap<>();

    /** Takes plants and snow off a column. */
    private void clear(int x, int z) {
        if (!cleared.add(WatercourseTerrain.key(x, z))) return;
        int ground = HermitCamps.ground(level, x, z);
        for (int up = 2; up >= 1; up--) {
            BlockPos at = new BlockPos(x, ground + up, z);
            BlockState state = level.getBlockState(at);
            if (state.isAir() || state.is(BlockTags.LEAVES) || !state.getFluidState().isEmpty()) continue;
            if (state.is(Blocks.SNOW)) snow.put(at, state);
            level.setBlock(at, AIR, QUIET);
        }
    }

    /** What a way through the grass is made of. Sunken path blocks would look black one by one. */
    private Block trodden() {
        return chance(0.45) ? Blocks.PACKED_MUD : chance(0.75) ? Blocks.COARSE_DIRT : Blocks.GRAVEL;
    }

    /** Turns a piece of grass into trodden ground, if nothing stands there. */
    private void tread(int a, int b, Block to) {
        BlockPos at = at(a, ground(a, b), b);
        if (used.contains(column(a, b)) || laid.containsKey(at) || !level.getBlockState(at).is(Blocks.GRASS_BLOCK) && !level.getBlockState(at).is(Blocks.PODZOL)) return;
        BlockState above = level.getBlockState(at.above());
        if (!above.isAir() && !above.canBeReplaced() && !above.is(BlockTags.FLOWERS)) return;
        clear(at.getX(), at.getZ());
        level.setBlock(at, to.defaultBlockState(), QUIET);
    }

    /** Somebody walked here every day: the grass around the fire is gone in places. */
    private void worn() {
        long noise = random.nextLong();
        for (int a = -6; a <= 6; a++) {
            for (int b = -2; b <= 8; b++) {
                double from = Math.hypot(a, (b - FIRE) * 0.9) + 2.6 * WatercourseBanks.noise(noise, a / 2.2, b / 2.2);
                if (from < 3.1) tread(a, b, chance(0.7) ? Blocks.COARSE_DIRT : chance(0.5) ? Blocks.PACKED_MUD : Blocks.ROOTED_DIRT);
            }
        }
    }

    /** The way from the fire down to the water. */
    private void way() {
        if (shore == null) return;
        double dx = shore[0] - site.x();
        double dz = shore[1] - site.z();
        double toAcross = dx * side.getStepX() + dz * side.getStepZ();
        double toAhead = dx * front.getStepX() + dz * front.getStepZ();
        long noise = random.nextLong();
        int steps = (int) (2 * Math.hypot(toAcross, toAhead - FIRE)) + 1;
        double bend = 2.5 * (random.nextDouble() - 0.5);
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double off = Math.sin(t * Math.PI) * (bend + WatercourseBanks.noise(noise, t * 3, 0.5));
            double length = Math.max(1, Math.hypot(toAcross, toAhead - FIRE));
            double a = t * toAcross - off * (toAhead - FIRE) / length;
            double b = FIRE + t * (toAhead - FIRE) + off * toAcross / length;
            tread((int) Math.round(a), (int) Math.round(b), trodden());
            if (chance(0.45)) tread((int) Math.round(a) + 1, (int) Math.round(b), trodden());
        }
    }

    private void launch() {
        var types = BuiltInRegistries.ENTITY_TYPE;
        var type = types.getOptional(Identifier.withDefaultNamespace(wood + "_boat")).or(() -> types.getOptional(Identifier.withDefaultNamespace("oak_boat")))
                .or(() -> types.getOptional(Identifier.withDefaultNamespace("boat"))).orElse(null);
        var made = type == null ? null : type.create(level, EntitySpawnReason.NATURAL);
        if (made == null) return;
        made.snapTo(boat.getX() + 0.5, boat.getY() - 0.1, boat.getZ() + 0.5, random.nextInt(360), 0);
        level.addFreshEntity(made);
    }
}
