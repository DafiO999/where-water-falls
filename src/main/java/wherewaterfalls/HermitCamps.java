package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.storage.loot.LootTable;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Camps somebody had at a fall and left: a fire, a seat, a bed under a simple roof and a barrel, and by chance a dock, a rack, a
 * bed of crops or a boat. Each is put together anew from the wood and the ground of its place, so none is like another.
 *
 * <p>They are set up once the fall is there and the land around it is loaded, long before a player comes near, and only where
 * nobody has spent any time yet. So they fit the land as it really is, and never appear beside what a player built.
 */
final class HermitCamps {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    private static final long SALT = 0x4865726D697443L;
    /** The share of special falls with a camp. */
    private static final double CHANCE = 0.125;
    private static final int INTERVAL = 40;
    /** How long somebody may have been around already, in ticks. */
    private static final long UNTOUCHED = 20 * 60 * 4;
    /** How far players have to be when one is set up. */
    private static final int AWAY = 28;
    /** How far from the middle of a fall a place is looked for, and how many places are looked at. */
    private static final int LEAST_FROM = 9;
    private static final int MOST_FROM = 58;
    private static final int TRIES = 420;
    /** Half the side of the ground a camp takes. */
    private static final int HALF = 5;
    private static final int CLOSE = 9;
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    /** On the chunk of a fall: that it was decided about. On the chunk of a camp: where it is. */
    private static final WaterfallPlatform.Attachment<Boolean> DECIDED = WaterfallPlatform.attachment("camp_decided", Codec.BOOL);
    private static final WaterfallPlatform.Attachment<String> CAMP = WaterfallPlatform.attachment("camp", Codec.STRING);

    private HermitCamps() {}

    static void register() {
        WaterfallPlatform.afterLevelTick(level -> {
            if (!level.dimension().equals(Level.OVERWORLD)) return;
            for (ServerPlayer player : level.players()) {
                if ((level.getGameTime() + player.getId()) % INTERVAL != 0) continue;
                Discoveries.Surroundings around = Discoveries.around(player);
                if (around == null) continue;
                for (Landmark one : around.landmarks()) if (wanted(level, one) && decide(level, one)) break;
            }
        });
    }

    /** Whether a fall is one of those with a camp, if there is room for it. */
    static boolean wanted(ServerLevel level, Landmark one) {
        double common = WorldSettings.of(level.getServer()).now().common(Setting.CAMPS, Setting.CAMPS_COMMON);
        return new SplittableRandom(one.key(SALT)).nextDouble() < CHANCE * common;
    }

    /** Sets up the camp of a fall once everything around it is there, and tells whether it did. */
    private static boolean decide(ServerLevel level, Landmark one) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(one.x >> 4, one.z >> 4);
        if (chunk == null || DECIDED.get(chunk) != null || one.state(level) != Landmark.State.THERE) return false;
        BlockPos middle = one.at(level);
        int reach = MOST_FROM + HALF + 4;
        for (int cx = middle.getX() - reach >> 4; cx <= middle.getX() + reach >> 4; cx++) {
            for (int cz = middle.getZ() - reach >> 4; cz <= middle.getZ() + reach >> 4; cz++) {
                LevelChunk near = level.getChunkSource().getChunkNow(cx, cz);
                if (near == null) return false;
                if (near.getInhabitedTime() > UNTOUCHED) {
                    DECIDED.set(chunk, true);
                    return false;
                }
            }
        }
        DECIDED.set(chunk, true);
        BlockPos camp = make(level, middle, one.key(SALT + 1), false);
        if (LOG_PLACEMENTS) LOGGER.info("Camp at {} {} {}: {}", one.kind.id(), middle.getX(), middle.getZ(), camp == null ? "no room" : camp.toShortString());
        return true;
    }

    /** The camp a player stands in, or null. */
    static BlockPos at(ServerLevel level, ServerPlayer player) {
        int px = player.getBlockX();
        int pz = player.getBlockZ();
        for (int cx = px - CLOSE >> 4; cx <= px + CLOSE >> 4; cx++) {
            for (int cz = pz - CLOSE >> 4; cz <= pz + CLOSE >> 4; cz++) {
                BlockPos camp = in(level, cx, cz);
                if (camp != null && camp.closerThan(player.blockPosition(), CLOSE)) return camp;
            }
        }
        return null;
    }

    private static BlockPos in(ServerLevel level, int cx, int cz) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        String noted = chunk == null ? null : CAMP.get(chunk);
        if (noted == null) return null;
        String[] at = noted.split(" ");
        return new BlockPos(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2]));
    }

    // --- finding a place ---

    /** Sets up a camp near a place, and tells where, or null if there is no room. */
    static BlockPos make(ServerLevel level, BlockPos middle, long seed, boolean anyway) {
        var random = new SplittableRandom(seed);
        List<Site> sites = new ArrayList<>();
        for (int i = 0; i < TRIES; i++) {
            double turn = random.nextDouble() * 2 * Math.PI;
            double away = LEAST_FROM + (MOST_FROM - LEAST_FROM) * Math.sqrt(random.nextDouble());
            Site site = Site.at(level, middle, middle.getX() + (int) Math.round(Math.cos(turn) * away), middle.getZ() + (int) Math.round(Math.sin(turn) * away), random);
            if (site != null && (anyway || clear(level, site))) sites.add(site);
        }
        sites.sort(java.util.Comparator.comparingDouble(site -> -site.worth));
        for (Site site : sites.subList(0, Math.min(8, sites.size()))) {
            for (int turn = 0; turn < 3; turn++) {
                Camp camp = new Camp(level, site, random.split());
                if (!camp.plan()) continue;
                camp.build();
                BlockPos at = new BlockPos(site.x, site.y + 1, site.z);
                CAMP.set(level.getChunkAt(at), at.getX() + " " + at.getY() + " " + at.getZ());
                return at;
            }
        }
        return null;
    }

    /** Whether no player is near enough to see it come into being, and no building stands there. */
    private static boolean clear(ServerLevel level, Site site) {
        for (ServerPlayer player : level.players()) if (Math.hypot(player.getX() - site.x, player.getZ() - site.z) < AWAY) return false;
        for (int[] off : new int[][]{{0, 0}, {-HALF, -HALF}, {HALF, -HALF}, {-HALF, HALF}, {HALF, HALF}}) {
            BlockPos pos = new BlockPos(site.x + off[0], site.y + 1, site.z + off[1]);
            for (var structure : level.structureManager().getAllStructuresAt(pos).keySet()) {
                if (level.structureManager().getStructureAt(pos, structure) != StructureStart.INVALID_START) return false;
            }
        }
        return true;
    }

    /** The highest solid block of a column. */
    private static int ground(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
    }

    /** Ground something can be put on: soil, sand or rock with nothing but plants on it, under no water. */
    private static boolean bare(ServerLevel level, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty() || !state.isCollisionShapeFullBlock(level, pos) || state.is(BlockTags.LOGS) || state.is(BlockTags.ICE)
                || state.is(Blocks.MAGMA_BLOCK)) return false;
        for (int up = 1; up <= 4; up++) {
            BlockState above = level.getBlockState(pos.above(up));
            if (!above.getFluidState().isEmpty() || !above.isAir() && !above.canBeReplaced() && !above.is(BlockTags.FLOWERS) && !above.is(BlockTags.SAPLINGS)) return false;
        }
        return true;
    }

    /**
     * A piece of level ground.
     *
     * @param front the side that looks at the fall
     */
    private record Site(int x, int y, int z, Direction front, double worth) {
        static Site at(ServerLevel level, BlockPos middle, int x, int z, SplittableRandom random) {
            int y = ground(level, x, z);
            int uneven = 0;
            for (int dx = -HALF; dx <= HALF; dx++) {
                for (int dz = -HALF; dz <= HALF; dz++) {
                    int off = Math.abs(ground(level, x + dx, z + dz) - y);
                    boolean inner = Math.max(Math.abs(dx), Math.abs(dz)) <= 3;
                    if (off > (inner ? 1 : 3)) {
                        if (inner) return null;
                        uneven += 2;
                    }
                    uneven += off;
                    if (inner && !bare(level, x + dx, ground(level, x + dx, z + dz), z + dz)) return null;
                }
            }
            if (uneven > 60) return null;
            // Water close by, but not so close that it splashes.
            int water = 24;
            for (int i = 0; i < 16; i++) {
                double turn = i * Math.PI / 8;
                for (int away = HALF; away < water; away++) {
                    int wx = x + (int) Math.round(Math.cos(turn) * away);
                    int wz = z + (int) Math.round(Math.sin(turn) * away);
                    int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz) - 1;
                    if (Math.abs(top - y) <= 4 && level.getFluidState(new BlockPos(wx, top, wz)).is(FluidTags.WATER)) water = away;
                }
            }
            double from = Math.hypot(middle.getX() - x, middle.getZ() - z);
            double worth = -0.06 * uneven - 0.11 * Math.abs(water - 7) - 0.03 * Math.abs(from - 24) + 0.8 * random.nextDouble();
            Direction front = Math.abs(middle.getX() - x) > Math.abs(middle.getZ() - z) ? middle.getX() > x ? Direction.EAST : Direction.WEST
                    : middle.getZ() > z ? Direction.SOUTH : Direction.NORTH;
            return new Site(x, y, z, front, worth);
        }
    }

    // --- putting it together ---

    /** A block of a version or a mod by its name, or another where there is none. */
    private static BlockState block(String name, Block otherwise) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(otherwise).defaultBlockState();
    }

    private static final String[] CLOTH = {"white", "light_gray", "brown", "gray", "green", "cyan", "yellow", "red"};
    private static final String[] CROPS = {"wheat", "carrots", "potatoes", "beetroots"};

    /** One camp: first everything is laid out, and only if it fits it is built. Across runs along its back, ahead to the fall. */
    private static final class Camp {
        private final ServerLevel level;
        private final Site site;
        private final SplittableRandom random;
        private final Direction front;
        private final Direction side;
        private final String wood;
        private final BlockState log;
        private final Map<BlockPos, BlockState> laid = new LinkedHashMap<>();
        /** Columns whose ground was made level, with its new height. */
        private final Map<Long, Integer> levelled = new LinkedHashMap<>();
        private final java.util.Set<Long> used = new java.util.HashSet<>();
        private BlockPos barrel;
        private BlockPos boat;
        private BlockPos fire;

        Camp(ServerLevel level, Site site, SplittableRandom random) {
            this.level = level;
            this.site = site;
            this.random = random;
            front = site.front;
            side = random.nextBoolean() ? front.getClockWise() : front.getCounterClockWise();
            WoodKind kind = WoodKind.of(level.getBiome(new BlockPos(site.x, site.y + 1, site.z)), random);
            log = kind.log();
            wood = kind.name().replace("stripped_", "");
        }

        private boolean chance(double share) {
            return random.nextDouble() < share;
        }

        private int x(int across, int ahead) {
            return site.x + across * side.getStepX() + ahead * front.getStepX();
        }

        private int z(int across, int ahead) {
            return site.z + across * side.getStepZ() + ahead * front.getStepZ();
        }

        private BlockState made(String part, Block otherwise) {
            return block(wood + "_" + part, otherwise);
        }

        private void put(int across, int up, int ahead, BlockState state) {
            laid.put(new BlockPos(x(across, ahead), site.y + 1 + up, z(across, ahead)), state);
        }

        /** Takes columns for something, all on one level, or tells that they don't suit. */
        private boolean take(int across, int ahead, int wide, int deep, boolean even) {
            List<int[]> columns = new ArrayList<>();
            for (int a = across; a < across + wide; a++) {
                for (int b = ahead; b < ahead + deep; b++) {
                    int x = x(a, b);
                    int z = z(a, b);
                    int y = ground(level, x, z);
                    if (Math.abs(y - site.y) > (even ? 1 : 0) || used.contains(key(x, z)) || !bare(level, x, y, z)) return false;
                    columns.add(new int[]{x, z});
                }
            }
            for (int[] at : columns) {
                used.add(key(at[0], at[1]));
                if (ground(level, at[0], at[1]) != site.y) levelled.put(key(at[0], at[1]), site.y);
            }
            return true;
        }

        private static long key(int x, int z) {
            return WatercourseTerrain.key(x, z);
        }

        boolean plan() {
            if (!shelter()) return false;
            if (!fire()) return false;
            if (!seat()) return false;
            if (barrel == null && !box()) return false;
            // What else there is differs from camp to camp.
            List<Runnable> more = new ArrayList<>(List.of(this::dock, this::rack, this::garden, this::bench, this::pile));
            int wanted = 1 + random.nextInt(3);
            while (!more.isEmpty() && wanted > 0) {
                int before = laid.size();
                more.remove(random.nextInt(more.size())).run();
                if (laid.size() > before) wanted--;
            }
            return true;
        }

        // --- the roof ---

        private boolean shelter() {
            // The open side looks ahead; the fire burns before it.
            int wide = 3 + random.nextInt(3);
            int deep = 3;
            int across = -wide / 2 + random.nextInt(-1, 2);
            int ahead = -4;
            return switch (random.nextInt(3)) {
                case 0 -> leanTo(across, ahead, wide, deep);
                case 1 -> tent(across, ahead, deep + random.nextInt(2));
                default -> awning(across, ahead, Math.max(4, wide), deep);
            };
        }

        /** A roof of slabs that comes down to a low wall at the back. */
        private boolean leanTo(int across, int ahead, int wide, int deep) {
            if (!take(across, ahead, wide, deep, true)) return false;
            BlockState slab = made("slab", Blocks.OAK_SLAB);
            BlockState post = chance(0.6) ? made("fence", Blocks.OAK_FENCE) : log;
            BlockState wall = chance(0.5) ? log.setValue(BlockStateProperties.AXIS, side.getAxis()) : made("planks", Blocks.OAK_PLANKS);
            int gap = chance(0.4) ? random.nextInt(wide) : -1;
            for (int a = across; a < across + wide; a++) {
                put(a, 0, ahead, wall);
                put(a, 1, ahead, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
                put(a, 1, ahead + 1, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP));
                // A slab of an old roof is gone.
                if (a - across != gap || a == across || a == across + wide - 1) put(a, 2, ahead + 2, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
            }
            for (int a : new int[]{across, across + wide - 1}) for (int up = 0; up < 2; up++) put(a, up, ahead + 2, post);
            int end = chance(0.5) ? across : across + wide - 1;
            if (chance(0.5)) put(end, 0, ahead + 1, wall);
            else end = -99;
            // The bed lies along the back.
            int from = across + (end == across ? 1 : 0);
            int to = across + wide - 1 - (end == across + wide - 1 ? 1 : 0);
            if (to - from < 1) return false;
            boolean left = chance(0.5);
            int foot = left ? from : to - 1;
            bed(foot, ahead + 1, chance(0.5));
            if (to - from >= 2) barrel(left ? to : from, ahead + 1);
            return true;
        }

        /** Cloth over a pole, open at both ends. */
        private boolean tent(int across, int ahead, int deep) {
            if (!take(across, ahead, 5, deep, true)) return false;
            BlockState cloth = block(CLOTH[random.nextInt(CLOTH.length)] + "_wool", Blocks.OAK_PLANKS);
            BlockState patch = chance(0.5) ? block(CLOTH[random.nextInt(CLOTH.length)] + "_wool", Blocks.OAK_PLANKS) : cloth;
            BlockState post = made("fence", Blocks.OAK_FENCE);
            for (int b = ahead; b < ahead + deep; b++) {
                for (int a : new int[]{0, 4}) put(across + a, 0, b, chance(0.12) ? patch : cloth);
                for (int a : new int[]{1, 3}) put(across + a, 1, b, chance(0.12) ? patch : cloth);
                put(across + 2, 2, b, cloth);
            }
            // The poles stand where they leave the way in free.
            put(across + 2, 0, ahead, post);
            put(across + 2, 1, ahead, post);
            if (chance(0.5)) put(across + 2, 1, ahead + deep - 1, block("lantern", Blocks.LANTERN).setValue(BlockStateProperties.HANGING, true));
            int lie = across + (chance(0.5) ? 1 : 3);
            bedAhead(lie, ahead + deep - 3);
            barrel(lie == across + 1 ? across + 3 : across + 1, ahead + random.nextInt(deep));
            return true;
        }

        /** Cloth or boards on four posts of uneven height. */
        private boolean awning(int across, int ahead, int wide, int deep) {
            if (!take(across, ahead, wide, deep, true)) return false;
            boolean boards = chance(0.5);
            // Cloth lies on thin boards, so that it stays as thin as cloth.
            BlockState roof = boards ? made("slab", Blocks.OAK_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM)
                    : made("trapdoor", Blocks.OAK_TRAPDOOR).setValue(BlockStateProperties.HORIZONTAL_FACING, front);
            String color = CLOTH[random.nextInt(CLOTH.length)];
            String patch = chance(0.5) ? CLOTH[random.nextInt(CLOTH.length)] : color;
            BlockState post = chance(0.3) ? log : made("fence", Blocks.OAK_FENCE);
            for (int a : new int[]{across, across + wide - 1}) {
                for (int b : new int[]{ahead, ahead + deep - 1}) {
                    put(a, 0, b, post);
                    put(a, 1, b, post);
                }
            }
            for (int a = across; a < across + wide; a++) {
                for (int b = ahead; b < ahead + deep; b++) {
                    boolean corner = (a == across || a == across + wide - 1) && (b == ahead || b == ahead + deep - 1);
                    if (!corner && chance(boards ? 0.1 : 0.05)) continue;
                    if (boards) put(a, 2, b, roof);
                    else {
                        put(a, 2, b, roof.setValue(BlockStateProperties.HALF, Half.TOP));
                        put(a, 3, b, block((chance(0.1) ? patch : color) + "_carpet", Blocks.AIR));
                    }
                }
            }
            // Something against the wind on one side.
            BlockState screen = chance(0.5) ? made("fence", Blocks.OAK_FENCE) : made("trapdoor", Blocks.OAK_TRAPDOOR)
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, front).setValue(BlockStateProperties.OPEN, true);
            if (chance(0.7)) for (int a = across + 1; a < across + wide - 1; a++) put(a, 0, ahead, screen);
            boolean left = chance(0.5);
            bed(left ? across + 1 : across + wide - 3, ahead + 1, chance(0.5));
            barrel(left ? across + wide - 1 : across, ahead + 1);
            return true;
        }

        // --- what stands under it ---

        private BlockState cover() {
            return block(CLOTH[random.nextInt(CLOTH.length)] + "_bed", Blocks.OAK_PLANKS);
        }

        /** A bed along the back, over two columns. */
        private void bed(int across, int ahead, boolean turned) {
            Direction head = turned ? side.getOpposite() : side;
            BlockState cover = cover().setValue(BlockStateProperties.HORIZONTAL_FACING, head);
            put(turned ? across + 1 : across, 0, ahead, cover.setValue(BlockStateProperties.BED_PART, BedPart.FOOT));
            put(turned ? across : across + 1, 0, ahead, cover.setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        }

        /** A bed with its foot to the front. */
        private void bedAhead(int across, int ahead) {
            BlockState cover = cover().setValue(BlockStateProperties.HORIZONTAL_FACING, front.getOpposite());
            put(across, 0, ahead + 1, cover.setValue(BlockStateProperties.BED_PART, BedPart.FOOT));
            put(across, 0, ahead, cover.setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        }

        private void barrel(int across, int ahead) {
            barrel = new BlockPos(x(across, ahead), site.y + 1, z(across, ahead));
            laid.put(barrel, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, chance(0.6) ? Direction.UP : front));
        }

        /** The barrel beside the roof, where there was no room under it. */
        private boolean box() {
            for (int i = 0; i < 20; i++) {
                int a = random.nextInt(-4, 5);
                int b = random.nextInt(-4, 1);
                if (!take(a, b, 1, 1, false)) continue;
                barrel(a, b);
                return true;
            }
            return false;
        }

        // --- what stands around it ---

        private boolean fire() {
            for (int i = 0; i < 12; i++) {
                int a = random.nextInt(-1, 2);
                int b = random.nextInt(1, 3);
                if (!take(a, b, 1, 1, true)) continue;
                fire = new BlockPos(a, 0, b);
                put(a, 0, b, Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, false)
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, random.nextBoolean() ? front : side));
                return true;
            }
            return false;
        }

        /** A log or a few steps to sit on, by the fire. */
        private boolean seat() {
            int a = fire.getX();
            int b = fire.getZ();
            int kind = random.nextInt(3);
            for (int i = 0; i < 12; i++) {
                int way = random.nextInt(3);
                int shift = random.nextInt(2);
                boolean ahead = way == 0;
                int sa = ahead ? a - shift : a + (way == 1 ? 2 : -2);
                int sb = ahead ? b + 2 : b - shift;
                if (!take(sa, sb, ahead ? 2 : 1, ahead ? 1 : 2, true)) continue;
                Direction out = ahead ? front : way == 1 ? side : side.getOpposite();
                for (int k = 0; k < 2; k++) {
                    BlockState state = kind == 0 ? made("stairs", Blocks.OAK_STAIRS).setValue(BlockStateProperties.HORIZONTAL_FACING, out).setValue(BlockStateProperties.HALF, Half.BOTTOM)
                            : (kind == 1 ? log : block("stripped_" + wood + "_log", log.getBlock())).setValue(BlockStateProperties.AXIS, ahead ? side.getAxis() : front.getAxis());
                    put(ahead ? sa + k : sa, 0, ahead ? sb : sb + k, state);
                }
                return true;
            }
            return false;
        }

        /** A few boards out over the water, and now and then a boat beside them. */
        private void dock() {
            BlockState board = made("slab", Blocks.OAK_SLAB).setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP);
            BlockState post = made("fence", Blocks.OAK_FENCE);
            int first = random.nextInt(4);
            for (int reach = 5; reach <= 16; reach++) {
                for (int i = 0; i < 12; i++) {
                    Direction way = Direction.Plane.HORIZONTAL.stream().toList().get(first + i & 3);
                    Direction beside = way.getClockWise();
                    int shift = (i >> 2) * 4 - 4;
                    int x = site.x + way.getStepX() * reach + beside.getStepX() * shift;
                    int z = site.z + way.getStepZ() * reach + beside.getStepZ() * shift;
                    int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                    if (!still(x, top, z) || still(x - way.getStepX(), top, z - way.getStepZ())) continue;
                    int shore = ground(level, x - way.getStepX(), z - way.getStepZ());
                    if (shore < top || shore > top + 1 || !bare(level, x - way.getStepX(), shore, z - way.getStepZ())) continue;
                    int length = 0;
                    while (length < 5 && still(x + way.getStepX() * length, top, z + way.getStepZ() * length)
                            && level.getBlockState(new BlockPos(x + way.getStepX() * length, top + 1, z + way.getStepZ() * length)).isAir()) length++;
                    if (length < 3) continue;
                    length = 2 + random.nextInt(length - 1);
                    boolean broad = chance(0.4);
                    for (int k = 0; k < length; k++) {
                        for (int s = 0; s <= (broad ? 1 : 0); s++) {
                            int bx = x + way.getStepX() * k + beside.getStepX() * s;
                            int bz = z + way.getStepZ() * k + beside.getStepZ() * s;
                            if (!still(bx, top, bz)) continue;
                            // The boards lie level with the water, which stays in their blocks.
                            laid.put(new BlockPos(bx, top, bz), board.setValue(BlockStateProperties.WATERLOGGED, true));
                            if (k == length - 1 && s == 0) for (int down = 1; down <= 6 && still(bx, top - down, bz); down++) {
                                laid.put(new BlockPos(bx, top - down, bz), post.setValue(BlockStateProperties.WATERLOGGED, true));
                            }
                        }
                    }
                    if (chance(0.5)) {
                        int bx = x + way.getStepX() * (length - 1) - beside.getStepX() * 2;
                        int bz = z + way.getStepZ() * (length - 1) - beside.getStepZ() * 2;
                        boolean free = true;
                        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) free &= still(bx + dx, top, bz + dz) && !laid.containsKey(new BlockPos(bx + dx, top, bz + dz));
                        if (free) boat = new BlockPos(bx, top + 1, bz);
                    }
                    return;
                }
            }
        }

        /** Whether a block is water that stands still. */
        private boolean still(int x, int y, int z) {
            var fluid = level.getFluidState(new BlockPos(x, y, z));
            return fluid.is(FluidTags.WATER) && fluid.isSource() && level.getBlockState(new BlockPos(x, y, z)).is(Blocks.WATER);
        }

        /** Two posts with a pole between them, and something that hangs there to dry. */
        private void rack() {
            BlockState post = made("fence", Blocks.OAK_FENCE);
            BlockState hung = made("trapdoor", Blocks.OAK_TRAPDOOR).setValue(BlockStateProperties.OPEN, true).setValue(BlockStateProperties.HALF, Half.TOP);
            for (int i = 0; i < 16; i++) {
                boolean along = chance(0.5);
                int length = 3 + random.nextInt(2);
                int a = random.nextInt(-5, 5);
                int b = random.nextInt(-3, 5);
                if (!take(a, b, along ? length : 1, along ? 1 : length, true)) continue;
                for (int k = 0; k < length; k++) {
                    int ka = along ? a + k : a;
                    int kb = along ? b : b + k;
                    put(ka, 1, kb, post);
                    if (k == 0 || k == length - 1) put(ka, 0, kb, post);
                    else if (chance(0.7)) put(ka, 0, kb, hung.setValue(BlockStateProperties.HORIZONTAL_FACING, along ? front : side));
                }
                return;
            }
        }

        /** A small bed of crops around a hole with water, partly gone to seed. */
        private void garden() {
            BlockPos here = new BlockPos(site.x, site.y + 1, site.z);
            if (level.getBiome(here).value().coldEnoughToSnow(here, level.getSeaLevel())) return;
            for (int i = 0; i < 20; i++) {
                int a = random.nextInt(-6, 5);
                int b = random.nextInt(-4, 4);
                int deep = 2 + random.nextInt(2);
                boolean soil = true;
                for (int da = 0; da < 3; da++) for (int db = 0; db < deep; db++) soil &= level.getBlockState(new BlockPos(x(a + da, b + db), site.y, z(a + da, b + db))).is(BlockTags.DIRT);
                int wa = a + 1;
                int wb = b + random.nextInt(deep);
                // The water must not run off, neither aside nor down.
                for (Direction way : Direction.values()) {
                    BlockPos next = new BlockPos(x(wa, wb), site.y, z(wa, wb)).relative(way);
                    if (way != Direction.UP) soil &= level.getBlockState(next).isCollisionShapeFullBlock(level, next);
                }
                if (!soil || !take(a, b, 3, deep, false)) continue;
                BlockState field = Blocks.FARMLAND.defaultBlockState().setValue(BlockStateProperties.MOISTURE, 7);
                String crop = CROPS[random.nextInt(CROPS.length)];
                String other = chance(0.4) ? CROPS[random.nextInt(CROPS.length)] : crop;
                for (int da = 0; da < 3; da++) {
                    for (int db = 0; db < deep; db++) {
                        if (a + da == wa && b + db == wb) {
                            put(a + da, -1, b + db, Blocks.WATER.defaultBlockState());
                            continue;
                        }
                        put(a + da, -1, b + db, field);
                        if (!chance(0.75)) continue;
                        BlockState plant = block(db == 0 ? other : crop, Blocks.WHEAT);
                        put(a + da, 0, b + db, plant.hasProperty(BlockStateProperties.AGE_7) ? plant.setValue(BlockStateProperties.AGE_7, random.nextInt(2, 8))
                                : plant.setValue(BlockStateProperties.AGE_3, random.nextInt(1, 4)));
                    }
                }
                return;
            }
        }

        /** Something to work at. */
        private void bench() {
            BlockState[] all = {Blocks.CRAFTING_TABLE.defaultBlockState(), Blocks.COMPOSTER.defaultBlockState(), Blocks.CAULDRON.defaultBlockState(),
                    Blocks.SMOKER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, front)};
            int wanted = 1 + random.nextInt(2);
            int from = random.nextInt(all.length);
            for (int i = 0; i < 20 && wanted > 0; i++) {
                int a = random.nextInt(-4, 5);
                int b = random.nextInt(-4, 2);
                if (!take(a, b, 1, 1, true)) continue;
                put(a, 0, b, all[(from + wanted) % all.length]);
                if (wanted == 1 && chance(0.4)) put(a, 1, b, chance(0.5) ? Blocks.FLOWER_POT.defaultBlockState() : block("lantern", Blocks.LANTERN));
                wanted--;
            }
        }

        /** Firewood that was never burned. */
        private void pile() {
            for (int i = 0; i < 20; i++) {
                boolean along = chance(0.5);
                int a = random.nextInt(-5, 5);
                int b = random.nextInt(-4, 3);
                int length = 2 + random.nextInt(2);
                if (!take(a, b, along ? length : 1, along ? 1 : length, true)) continue;
                // The logs lie side by side, so their ends show.
                BlockState piece = log.setValue(BlockStateProperties.AXIS, along ? front.getAxis() : side.getAxis());
                for (int k = 0; k < length; k++) {
                    put(along ? a + k : a, 0, along ? b : b + k, piece);
                    if (k < length - 1 && chance(0.6)) put(along ? a + k : a, 1, along ? b : b + k, piece);
                }
                return;
            }
        }

        // --- building it ---

        void build() {
            for (var column : levelled.entrySet()) {
                int x = (int) (column.getKey() >> 32);
                int z = (int) (long) column.getKey();
                int now = ground(level, x, z);
                BlockState top = level.getBlockState(new BlockPos(x, now, z));
                if (now > site.y) {
                    for (int y = now; y > site.y; y--) level.setBlock(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState(), QUIET);
                    clear(x, now, z);
                    level.setBlock(new BlockPos(x, site.y, z), top, QUIET);
                } else {
                    BlockState below = top.is(BlockTags.DIRT) ? Blocks.DIRT.defaultBlockState() : top;
                    level.setBlock(new BlockPos(x, now, z), below, QUIET);
                    for (int y = now + 1; y <= site.y; y++) level.setBlock(new BlockPos(x, y, z), y == site.y ? top : below, QUIET);
                }
            }
            for (long column : used) clear((int) (column >> 32), site.y, (int) column);
            for (var one : laid.entrySet()) level.setBlock(one.getKey(), one.getValue(), QUIET);
            // Only now all neighbours are there, for fences to reach out to.
            for (BlockPos at : laid.keySet()) {
                BlockState state = level.getBlockState(at);
                if (state.is(BlockTags.FENCES) || state.is(BlockTags.STAIRS)) level.setBlock(at, Block.updateFromNeighbourShapes(state, level, at), QUIET);
                if (!state.getFluidState().isEmpty()) level.scheduleTick(at, state.getFluidState().getType(), 1);
            }
            worn();
            ResourceKey<LootTable> table = ResourceKey.create(Registries.LOOT_TABLE, Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "chests/hermit_camp"));
            RandomizableContainer.setBlockEntityLootTable(level, RandomSource.create(random.nextLong()), barrel, table);
            Riches.settle(level, level, barrel, table, Setting.OPEN_TREASURE_RICH);
            if (boat != null) launch();
        }

        /** Takes plants and snow off a column. */
        private void clear(int x, int y, int z) {
            for (int up = 2; up >= 1; up--) {
                BlockPos at = new BlockPos(x, y + up, z);
                if (!level.getBlockState(at).isAir()) level.setBlock(at, Blocks.AIR.defaultBlockState(), QUIET);
            }
        }

        /** Somebody walked here every day: the grass around the fire is gone in places. */
        private void worn() {
            long noise = random.nextLong();
            for (int a = -5; a <= 5; a++) {
                for (int b = -4; b <= 5; b++) {
                    int x = x(a, b);
                    int z = z(a, b);
                    double from = Math.hypot(a - fire.getX(), b - fire.getZ());
                    if (from + 2.2 * WatercourseBanks.noise(noise, a / 2.0, b / 2.0) > 2.6) continue;
                    BlockPos at = new BlockPos(x, ground(level, x, z), z);
                    if (used.contains(key(x, z))) at = new BlockPos(x, site.y, z);
                    if (!level.getBlockState(at).is(Blocks.GRASS_BLOCK) || laid.containsKey(at)) continue;
                    if (!used.contains(key(x, z)) && level.getBlockState(at.above()).canBeReplaced()) clear(x, at.getY(), z);
                    level.setBlock(at, (chance(0.65) ? Blocks.COARSE_DIRT : Blocks.DIRT).defaultBlockState(), QUIET);
                }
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
}
