package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.loot.LootTable;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * What stands around the chest or barrel of a treasure room. A kind is a handful of rules: which loose rock, plants or things
 * someone left there may lie around it, and where. Which of them do, and how they lie, is drawn anew for every room from the
 * ground it really has, so no two are alike.
 */
final class RoomDressing {
    enum Kind {
        /** On a stand between two lights. Only the rooms at the end of a hidden tunnel have it. */
        SHRINE,
        /** Half buried in gravel or clay, some of which may hide something more. */
        SUNKEN,
        /** On a step of rock, with old pots. */
        LEDGE,
        /** Among rock that came down from the roof. */
        RUBBLE,
        /** Beside a fire that went out long ago. */
        CAMP,
        /** Between what grows in the hall: crystals, moss, ice, spikes or sculk. */
        POCKET,
        /** The great treasure at the end of a long river. */
        HOARD;

        /** Whether the chest stands a block above the ground of its room. */
        boolean raised() {
            return this == SHRINE || this == LEDGE || this == HOARD;
        }
    }

    /**
     * A chest's place in a room.
     *
     * @param chest  where the chest or barrel stands
     * @param facing the side it opens to
     * @param path   the way to it from the water, an x and a z for each point, which nothing may stand on
     */
    record Place(Kind kind, int hall, BlockPos chest, Direction facing, List<double[]> path, ResourceKey<LootTable> loot) {}

    /** A block of a dressing and the ground its column has to have for it. */
    record Piece(BlockPos pos, BlockState state, int floor, boolean wet) {}

    /** The ground of one column beside the chest. */
    private record Spot(int x, int z, int floor, int roof, double far, int walls, boolean shore) {}

    static final ResourceKey<LootTable> TREASURE = table("chests/underground_treasure");
    static final ResourceKey<LootTable> FIND = table("chests/underground_find");
    static final ResourceKey<LootTable> HOARD = table("chests/underground_hoard");
    /** One small thing, in a pot or under gravel. */
    static final ResourceKey<LootTable> TRINKET = table("archaeology/underground_trinket");

    private static final long SALT = 0x4472657373696E67L;
    private static final long LOOT_SALT = 0x4C6F6F74526F6F6DL;
    /** How far from the chest anything lies. */
    private static final int REACH = 4;
    /** Half the width of the way to the chest. */
    private static final double CLEAR = 0.95;
    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final Block CARPET = RiverFlora.named("brown_carpet");

    private final UndergroundRiver river;
    private final Place place;
    private final UndergroundTheme theme;
    private final SplittableRandom random;
    private final UndergroundFinds.Ground ground;
    private final List<Spot> spots = new ArrayList<>();
    private final List<Piece> pieces = new ArrayList<>();

    private RoomDressing(UndergroundRiver river, Place place) {
        this.river = river;
        this.place = place;
        theme = river.look(place.hall).theme();
        BlockPos chest = place.chest;
        random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, chest.getX(), chest.getZ()));
        ground = new UndergroundFinds.Ground(river, chest.getX(), chest.getZ(), REACH + 2);
        for (int dx = -REACH; dx <= REACH; dx++) {
            for (int dz = -REACH; dz <= REACH; dz++) {
                double far = Math.hypot(dx, dz);
                if (far > REACH + 0.3 || dx == 0 && dz == 0) continue;
                int x = chest.getX() + dx;
                int z = chest.getZ() + dz;
                int floor = ground.floor(x, z);
                Column column = ground.column(x, z);
                if (floor == NONE || floor != column.floor() || Math.abs(floor + 1 - chest.getY()) > 2 || column.low() != NONE) continue;
                int walls = 0;
                boolean shore = false;
                for (int[] side : SIDES) {
                    if (!ground.open(x + side[0], z + side[1])) walls++;
                    shore |= ground.wet(x + side[0], z + side[1]);
                }
                spots.add(new Spot(x, z, floor, column.roof(), far, walls, shore));
            }
        }
    }

    private static ResourceKey<LootTable> table(String name) {
        return ResourceKey.create(Registries.LOOT_TABLE, Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, name));
    }

    /**
     * Draws what a room is like.
     *
     * @param radius how much room there is
     * @param used   the kinds other rooms of the river have already, which come up less often
     * @param shrine how likely a {@link Kind#SHRINE} is compared to the rest
     */
    static Kind draw(UndergroundTheme theme, double radius, List<Kind> used, double shrine, SplittableRandom random) {
        double[] weight = switch (theme) {
            case LIMESTONE -> new double[]{3, 3, 3, 2, 2};
            case LUSH -> new double[]{3, 2, 1, 1.5, 4};
            case CRYSTAL -> new double[]{1, 1.5, 1.5, 0.7, 4};
            case DEEP -> new double[]{2, 3, 3, 1.5, 1.5};
            case ICE -> new double[]{1.5, 1.5, 2, 2.5, 3};
            case SULFUR -> new double[]{2, 2, 2, 1, 2.5};
            case HOT_SPRING -> new double[]{3, 3, 2, 2, 0};
            // Nothing that burns.
            case LAVA -> new double[]{0, 3, 3, 0, 0};
        };
        Kind[] kinds = {Kind.SUNKEN, Kind.LEDGE, Kind.RUBBLE, Kind.CAMP, Kind.POCKET};
        double sum = shrine;
        for (int i = 0; i < kinds.length; i++) {
            if (kinds[i] == Kind.CAMP && radius < 2.3) weight[i] = 0;
            if (used.contains(kinds[i])) weight[i] *= 0.3;
            sum += weight[i];
        }
        double roll = random.nextDouble() * sum;
        for (int i = 0; i < kinds.length; i++) if ((roll -= weight[i]) < 0) return kinds[i];
        return shrine > 0 ? Kind.SHRINE : Kind.LEDGE;
    }

    /**
     * Sets up the part of a room's dressing that lies in the columns of one chunk. What is in the chest follows from the loot
     * table and a seed of its own, so it is the same whichever chunk comes first.
     *
     * @param field the chunk's columns with a ring around them
     * @param again whether the chunk is complete, and only a chest that something else took the place of is put back
     */
    static void lay(UndergroundRiver river, Place place, Column[][] field, int x0, int z0, BlockGetter level,
                    BiConsumer<BlockPos, BlockState> writer, boolean again) {
        BlockPos chest = place.chest;
        if (chest.getX() + REACH < x0 || chest.getX() - REACH > x0 + 15 || chest.getZ() + REACH < z0 || chest.getZ() - REACH > z0 + 15) return;
        UndergroundTheme theme = river.look(place.hall).theme();
        Column column = column(field, chest.getX() - x0, chest.getZ() - z0);
        // The room gives way to a watercourse above like the rest of the river.
        if (column != null && !column.wet() && column.floor() == chest.getY() - 1) {
            BlockState container = container(river, place);
            if (level.getBlockState(chest.above()).isSolidRender()) writer.accept(chest.above(), Blocks.AIR.defaultBlockState());
            if (!again || !level.getBlockState(chest).is(container.getBlock())) {
                footing(level, writer, chest.below(), theme);
                writer.accept(chest, container);
                RandomizableContainer.setBlockEntityLootTable(level, random(river, chest), chest, place.loot);
                if (level instanceof net.minecraft.world.level.WorldGenLevel land) Riches.settle(land.getLevel(), level, chest, place.loot, Setting.HOARDS_RICH);
            }
        }
        if (again) return;
        for (Piece piece : river.dressings.computeIfAbsent(chest, ignored -> new RoomDressing(river, place).pieces())) {
            BlockPos pos = piece.pos;
            column = column(field, pos.getX() - x0, pos.getZ() - z0);
            if (column == null || column.wet() != piece.wet || column.floor() != piece.floor || pos.getY() > column.roof()) continue;
            if (pos.getY() == piece.floor + 1 && !piece.wet) footing(level, writer, pos.below(), theme);
            writer.accept(pos, piece.state);
            if (piece.state.is(Blocks.DECORATED_POT)) {
                RandomizableContainer.setBlockEntityLootTable(level, random(river, pos), pos, TRINKET);
            } else if (level.getBlockEntity(pos) instanceof BrushableBlockEntity buried) {
                buried.setLootTable(TRINKET, random(river, pos).nextLong());
            }
        }
    }

    private static Column column(Column[][] field, int dx, int dz) {
        if (dx < 0 || dx > 15 || dz < 0 || dz > 15) return null;
        Column column = field[dx + 1][dz + 1];
        return column == null || column.solid() ? null : column;
    }

    private static RandomSource random(UndergroundRiver river, BlockPos pos) {
        return RandomSource.create(WatercoursePlanner.mix(river.key ^ LOOT_SALT, pos.getX(), pos.getZ()));
    }

    /** Ground that doesn't fall away under what stands on it. */
    private static void footing(BlockGetter level, BiConsumer<BlockPos, BlockState> writer, BlockPos pos, UndergroundTheme theme) {
        BlockState state = level.getBlockState(pos);
        if (!state.isSolidRender()) writer.accept(pos, UndergroundTreasure.tile(theme).defaultBlockState());
        else if (state.getBlock() instanceof FallingBlock && !level.getBlockState(pos.below()).isSolidRender()) {
            writer.accept(pos.below(), UndergroundTreasure.tile(theme).defaultBlockState());
        }
    }

    static boolean barrel(UndergroundRiver river, Place place) {
        long roll = Math.floorMod(WatercoursePlanner.mix(river.key ^ SALT, place.chest.getZ(), place.chest.getX()), 10L);
        return switch (place.kind) {
            case CAMP -> true;
            case SUNKEN, RUBBLE -> roll < 5;
            case POCKET -> roll < 2;
            default -> false;
        };
    }

    private static BlockState container(UndergroundRiver river, Place place) {
        if (!barrel(river, place)) {
            return Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, place.facing);
        }
        boolean upright = (WatercoursePlanner.mix(river.key ^ SALT, place.chest.getX(), place.chest.getY()) & 1) == 0;
        return Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, upright ? Direction.UP : place.facing);
    }

    // --- what lies in a room

    private List<Piece> pieces() {
        switch (place.kind) {
            case SHRINE -> shrine();
            case SUNKEN -> sunken();
            case LEDGE -> ledge();
            case RUBBLE -> rubble();
            case CAMP -> camp();
            case POCKET -> pocket(4 + random.nextInt(4), 0);
            case HOARD -> hoard();
        }
        return List.copyOf(pieces);
    }

    private void shrine() {
        under(UndergroundTreasure.stand(theme));
        for (Spot spot : spots) {
            if (Math.max(Math.abs(spot.x - place.chest.getX()), Math.abs(spot.z - place.chest.getZ())) <= 1) floor(spot, UndergroundTreasure.tile(theme));
        }
        flank(theme == UndergroundTheme.DEEP || theme == UndergroundTheme.LAVA ? Blocks.SOUL_LANTERN.defaultBlockState() : null);
    }

    /** Puts a light on both sides of the chest: this one, or candles of different numbers. */
    private void flank(BlockState light) {
        Direction side = place.facing.getClockWise();
        for (int turn = -1; turn <= 1; turn += 2) {
            int x = place.chest.getX() + side.getStepX() * turn;
            int z = place.chest.getZ() + side.getStepZ() * turn;
            for (Spot spot : List.copyOf(spots)) if (spot.x == x && spot.z == z) stand(spot, light != null ? light : candle(1 + random.nextInt(3)));
        }
    }

    private void sunken() {
        Block loose = switch (theme) {
            case LUSH -> random.nextInt(3) == 0 ? Blocks.MUD : Blocks.CLAY;
            case ICE -> Blocks.SNOW_BLOCK;
            case LIMESTONE, HOT_SPRING -> random.nextInt(3) == 0 ? Blocks.CLAY : Blocks.GRAVEL;
            default -> Blocks.GRAVEL;
        };
        double wide = 2 + random.nextDouble() * 1.2;
        List<Spot> patch = new ArrayList<>();
        for (Spot spot : List.copyOf(spots)) {
            if (spot.far + noise(spot, 1) > wide) continue;
            // Gravel beside water would be turned to rock to hold it.
            floor(spot, spot.shore && loose == Blocks.GRAVEL ? Blocks.CLAY : loose);
            if (!spot.shore) patch.add(spot);
        }
        for (int left = 2 + random.nextInt(3); left > 0; left--) {
            Spot spot = pick(at -> at.far < 1.6 && free(at));
            if (spot == null) break;
            stand(spot, loose.defaultBlockState());
        }
        Spot heap = pick(at -> at.far >= 1.6 && at.far < wide && at.walls > 0 && free(at));
        if (heap != null) stand(heap, loose.defaultBlockState());
        if (loose == Blocks.GRAVEL) {
            for (int left = 1 + random.nextInt(2); left > 0 && !patch.isEmpty(); left--) {
                Spot spot = patch.remove(random.nextInt(patch.size()));
                if (spots.contains(spot)) floor(spot, Blocks.SUSPICIOUS_GRAVEL);
            }
        }
        pickle();
        if (random.nextInt(3) == 0) pot();
    }

    /** A glow in the pool of the room, if it has one. */
    private void pickle() {
        if (theme == UndergroundTheme.ICE) return;
        BlockPos chest = place.chest;
        for (int i = 0; i < 40; i++) {
            int x = chest.getX() + random.nextInt(2 * REACH + 1) - REACH;
            int z = chest.getZ() + random.nextInt(2 * REACH + 1) - REACH;
            Column column = ground.wet(x, z) ? ground.column(x, z) : null;
            if (column == null || column.water() != column.floor() + 1 || column.spill() != NONE) continue;
            pieces.add(new Piece(new BlockPos(x, column.water(), z), Blocks.SEA_PICKLE.defaultBlockState()
                    .setValue(BlockStateProperties.PICKLES, 1 + random.nextInt(2)).setValue(BlockStateProperties.WATERLOGGED, true), column.floor(), true));
            return;
        }
    }

    private void ledge() {
        for (int left = 1 + random.nextInt(2); left > 0; left--) pot();
        Spot spot = pick(at -> at.far < 2.9 && free(at));
        if (spot != null) stand(spot, theme == UndergroundTheme.LAVA ? Blocks.SOUL_LANTERN.defaultBlockState() : candle(1 + random.nextInt(2)));
    }

    /** A pot by the wall, close to the chest. */
    private void pot() {
        Spot spot = pick(at -> at.far < 3 && at.walls > 0 && free(at));
        if (spot == null) spot = pick(at -> at.far < 3 && free(at));
        if (spot != null) stand(spot, Blocks.DECORATED_POT.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, turn()));
    }

    private void rubble() {
        for (Spot spot : List.copyOf(spots)) {
            if (spot.far < 3.6 && noise(spot, 2) > 0.25 && !spot.shore) floor(spot, broken(spot));
        }
        for (int left = 3 + random.nextInt(3); left > 0; left--) {
            boolean close = random.nextInt(3) > 0;
            Spot spot = pick(at -> free(at) && (close ? at.far < 1.6 : at.walls > 0 && at.far < 3.8));
            if (spot == null) continue;
            Block rock = broken(spot);
            Block slab = RockSlabs.slabOf(rock.defaultBlockState());
            if (random.nextInt(3) == 0 && slab != null) {
                stand(spot, slab.defaultBlockState());
                continue;
            }
            stand(spot, rock.defaultBlockState());
            if (spot.walls > 0 && spot.roof > spot.floor + 2 && random.nextInt(3) == 0) up(spot, 2, (slab != null ? slab : rock).defaultBlockState());
        }
        if (theme == UndergroundTheme.LAVA || theme == UndergroundTheme.ICE) return;
        for (int left = 1 + random.nextInt(2); left > 0; left--) {
            Spot spot = pick(at -> free(at) && at.walls > 0);
            if (spot != null) up(spot, Math.min(3, spot.roof - spot.floor), Blocks.COBWEB.defaultBlockState());
        }
    }

    /** Broken rock of the walls. */
    private Block broken(Spot spot) {
        Block wall = river.look(place.hall).rock(river.key, spot.x, spot.floor + 1, spot.z, Blocks.STONE.defaultBlockState()).getBlock();
        boolean deep = spot.floor < 0;
        return switch (theme) {
            case LUSH -> Blocks.MOSSY_COBBLESTONE;
            case ICE -> random.nextInt(3) == 0 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE;
            case DEEP -> wall == Blocks.TUFF || wall == Blocks.BLACKSTONE ? wall : Blocks.COBBLED_DEEPSLATE;
            case LAVA -> wall == Blocks.DEEPSLATE ? Blocks.COBBLED_DEEPSLATE : Blocks.BLACKSTONE;
            default -> wall == Blocks.STONE || wall == Blocks.AMETHYST_BLOCK ? deep ? Blocks.COBBLED_DEEPSLATE : Blocks.COBBLESTONE : wall;
        };
    }

    private void camp() {
        Spot fire = pick(at -> free(at) && at.far >= 1.4 && at.far < 3.3 && at.walls < 2 && !at.shore);
        if (fire == null) fire = pick(at -> free(at) && at.far < 3.6);
        if (fire == null) return;
        Spot hearth = fire;
        stand(fire, (theme == UndergroundTheme.DEEP ? Blocks.SOUL_CAMPFIRE : Blocks.CAMPFIRE).defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, turn()).setValue(BlockStateProperties.LIT, false));
        for (Spot spot : List.copyOf(spots)) {
            if (!spot.shore && Math.hypot(spot.x - fire.x, spot.z - fire.z) + noise(spot, 3) < 1.6) {
                floor(spot, theme == UndergroundTheme.ICE ? Blocks.GRAVEL : Blocks.COARSE_DIRT);
            }
        }
        Block wood = theme == UndergroundTheme.ICE || theme == UndergroundTheme.DEEP ? Blocks.SPRUCE_LOG
                : theme == UndergroundTheme.LUSH ? Blocks.JUNGLE_LOG : Blocks.OAK_LOG;
        Spot seat = pick(at -> free(at) && at.floor == hearth.floor && near(at, hearth) >= 1 && near(at, hearth) < 2.3);
        if (seat != null) {
            stand(seat, wood.defaultBlockState().setValue(BlockStateProperties.AXIS,
                    Math.abs(seat.x - fire.x) > Math.abs(seat.z - fire.z) ? Direction.Axis.Z : Direction.Axis.X));
        }
        // What is left of a bed, two blocks long.
        if (CARPET != null && random.nextInt(3) > 0) {
            Spot head = pick(at -> free(at) && at.walls > 0 && spots.stream().anyMatch(next -> next.floor == at.floor && free(next) && near(at, next) == 1));
            if (head != null) {
                stand(head, CARPET.defaultBlockState());
                Spot foot = pick(at -> at.floor == head.floor && free(at) && near(at, head) == 1);
                if (foot != null) stand(foot, CARPET.defaultBlockState());
            }
        }
        if (random.nextInt(2) == 0) {
            Spot spot = pick(at -> free(at) && at.far < 2.9);
            if (spot != null) stand(spot, candle(1));
        }
    }

    /** What the hall has growing in it, gathered around the chest from {@code least} blocks away. */
    private void pocket(int count, double least) {
        for (Spot spot : List.copyOf(spots)) {
            if (spot.far < least || spot.far + noise(spot, 4) > 2.9 || spot.shore) continue;
            Block block = switch (theme) {
                case CRYSTAL -> noise(spot, 5) > 0 ? Blocks.AMETHYST_BLOCK : Blocks.CALCITE;
                case LUSH -> Blocks.MOSS_BLOCK;
                case ICE -> noise(spot, 5) > 0.1 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE;
                case DEEP -> Blocks.SCULK;
                case SULFUR -> SulfurFalls.SULFUR;
                case LIMESTONE -> noise(spot, 5) > 0 ? Blocks.DRIPSTONE_BLOCK : Blocks.CALCITE;
                case HOT_SPRING -> Blocks.CALCITE;
                case LAVA -> Blocks.BLACKSTONE;
            };
            floor(spot, block);
        }
        for (int left = count; left > 0; left--) {
            boolean close = random.nextInt(5) < 3;
            Spot spot = pick(at -> free(at) && at.far >= least && (!close || at.far < 1.6));
            if (spot != null) grow(spot);
        }
        if (theme == UndergroundTheme.LUSH) {
            Spot spot = pick(at -> at.roof - at.floor >= 3);
            if (spot != null) {
                up(spot, spot.roof - spot.floor, Blocks.CAVE_VINES.defaultBlockState().setValue(BlockStateProperties.BERRIES, true));
            }
        }
    }

    private void grow(Spot spot) {
        int roll = random.nextInt(6);
        switch (theme) {
            case CRYSTAL -> {
                floor(spot, Blocks.AMETHYST_BLOCK);
                stand(spot, (roll < 3 ? Blocks.AMETHYST_CLUSTER : roll < 5 ? Blocks.LARGE_AMETHYST_BUD : Blocks.MEDIUM_AMETHYST_BUD).defaultBlockState()
                        .setValue(BlockStateProperties.FACING, Direction.UP));
            }
            case LUSH -> {
                floor(spot, Blocks.MOSS_BLOCK);
                stand(spot, (roll < 2 ? Blocks.MOSS_CARPET : roll < 3 ? Blocks.AZALEA : roll < 4 ? Blocks.FLOWERING_AZALEA : Blocks.SHORT_GRASS).defaultBlockState());
            }
            case ICE -> stand(spot, (roll < 2 ? Blocks.PACKED_ICE : roll < 3 ? Blocks.BLUE_ICE : roll < 4 ? Blocks.SNOW_BLOCK : Blocks.SNOW).defaultBlockState());
            case DEEP -> {
                floor(spot, Blocks.SCULK);
                if (roll < 2) stand(spot, Blocks.COBBLED_DEEPSLATE.defaultBlockState());
                else if (roll == 2) stand(spot, Blocks.SOUL_LANTERN.defaultBlockState());
            }
            case SULFUR, LIMESTONE -> {
                floor(spot, theme == UndergroundTheme.SULFUR ? SulfurFalls.SULFUR : Blocks.DRIPSTONE_BLOCK);
                stand(spot, theme == UndergroundTheme.SULFUR ? SulfurFalls.point()
                        : Blocks.POINTED_DRIPSTONE.defaultBlockState().setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.UP));
            }
            case HOT_SPRING, LAVA -> stand(spot, broken(spot).defaultBlockState());
        }
    }

    private void hoard() {
        under(UndergroundTreasure.stand(theme));
        for (Spot spot : List.copyOf(spots)) if (spot.far + noise(spot, 6) * 0.6 < 1.7) floor(spot, UndergroundTreasure.tile(theme));
        flank(theme == UndergroundTheme.DEEP || theme == UndergroundTheme.LAVA ? Blocks.SOUL_LANTERN.defaultBlockState()
                : theme == UndergroundTheme.ICE ? null : Blocks.LANTERN.defaultBlockState());
        for (int left = 1 + random.nextInt(2); left > 0; left--) pot();
        pocket(4 + random.nextInt(3), 1.9);
        pickle();
    }

    // --- helpers

    /** The block the chest stands on. */
    private void under(Block block) {
        BlockPos pos = place.chest.below();
        pieces.add(new Piece(pos, block.defaultBlockState(), pos.getY(), false));
    }

    private void floor(Spot spot, Block block) {
        pieces.add(new Piece(new BlockPos(spot.x, spot.floor, spot.z), block.defaultBlockState(), spot.floor, false));
    }

    /** Puts something on the ground, where nothing else goes after that. */
    private void stand(Spot spot, BlockState state) {
        up(spot, 1, state);
    }

    private void up(Spot spot, int height, BlockState state) {
        pieces.add(new Piece(new BlockPos(spot.x, spot.floor + height, spot.z), state, spot.floor, false));
        spots.remove(spot);
    }

    /** Any one of the places that would do, or null. */
    private Spot pick(Predicate<Spot> suits) {
        List<Spot> found = spots.stream().filter(suits).sorted(Comparator.comparingInt(Spot::x).thenComparingInt(Spot::z)).toList();
        return found.isEmpty() ? null : found.get(random.nextInt(found.size()));
    }

    private static double near(Spot a, Spot b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }

    /** Whether a place lies off the way to the chest and not right before it. */
    private boolean free(Spot spot) {
        if (spot.x == place.chest.getX() + place.facing.getStepX() && spot.z == place.chest.getZ() + place.facing.getStepZ()) return false;
        for (int i = 0; i + 1 < place.path.size(); i++) {
            double[] a = place.path.get(i);
            double[] b = place.path.get(i + 1);
            if (UndergroundTreasure.beside(a[0], a[1], b[0], b[1], spot.x + 0.5, spot.z + 0.5) < CLEAR) return false;
        }
        return true;
    }

    private double noise(Spot spot, int salt) {
        return UndergroundRiver.noise(river.key ^ SALT + salt, spot.x / 2.3, spot.floor, spot.z / 2.3);
    }

    private Direction turn() {
        return Direction.from2DDataValue(random.nextInt(4));
    }

    private static BlockState candle(int count) {
        return Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, count).setValue(BlockStateProperties.LIT, true);
    }
}
