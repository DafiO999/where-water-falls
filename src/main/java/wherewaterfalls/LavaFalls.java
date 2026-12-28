package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Rivers of lava far below: where they run, the dark rock, spikes and basalt columns around them, what keeps water and
 * anything that burns away from them, and their smoke, ash and rumble.
 *
 * <p>They are planned and carved like every other underground river, and only in cells that hold none, so they never
 * move or change one of water. A river is lava from its spring to its last lake or not at all.
 */
final class LavaFalls {
    static final BlockState STILL = Blocks.LAVA.defaultBlockState();
    static final BlockState FALLING = Fluids.FLOWING_LAVA.getFlowing(8, true).createLegacyBlock();
    /** What each block it runs takes from the strength of flowing lava in the Overworld; water loses 1. */
    static final int DROP_OFF = 2;
    /** How far the game looks for a way down for flowing lava in the Overworld. */
    static final int SLOPE = 2;
    static final BlockState SPILL = STILL.setValue(LiquidBlock.LEVEL, DROP_OFF);

    /** Share of the cells without a river of water where one of lava is looked for. */
    private static final double CHANCE = 0.3;
    /** Drawings tried; many fail, since trial chambers, water and some cave biomes are kept clear of. */
    static final int TRIES = 110;
    /** The highest a river of lava may rise, and the room above that its halls and side streams may take. */
    static final int HIGHEST = 0;
    static final int HEADROOM = 26;
    /** How far from a river of lava no water may lie, sideways and above. */
    private static final int APART = 9;
    private static final int ABOVE = 12;
    /** How far apart the columns are that are read for water. */
    private static final int SPACING = 8;
    /** How far beyond the river's chunks springs of water are closed. */
    private static final int WARD = 24;
    /** Fire can catch on what lies within this many blocks of lava. */
    private static final int CATCHES = 4;
    private static final int NONE = Integer.MIN_VALUE;

    private static final long CELL_SALT = 0x4C61766146616C6CL;
    private static final long ROCK_SALT = 0x436861724C617661L;
    private static final long SPIKE_SALT = 0x5370696B654C6176L;

    private LavaFalls() {}

    // --- where they run

    /** Whether a cell that holds no river of water may hold one of lava. */
    static boolean wanted(long seed, double common, int cellX, int cellZ) {
        return random(seed, cellX, cellZ).nextDouble() < CHANCE * common;
    }

    static SplittableRandom random(long seed, int cellX, int cellZ) {
        return new SplittableRandom(WatercoursePlanner.mix(seed ^ CELL_SALT, cellX, cellZ));
    }

    /** Whether nothing that grows or gathers in the caves of a biome is at odds with lava. */
    private static boolean suits(Holder<Biome> cave) {
        // The pools and plants of these come after the caverns and would end up in the lava.
        return !cave.is(Biomes.LUSH_CAVES) && !cave.is(Biomes.DRIPSTONE_CAVES) && !cave.is(Biomes.DEEP_DARK)
                && cave.unwrapKey().map(key -> !key.toString().contains("sulfur")).orElse(true);
    }

    /** Whether the land around a river is free of water, read column by column. */
    static boolean dry(UndergroundRiver river, WatercourseTerrain terrain, WatercourseTerrain.World world) {
        for (UndergroundRiver.Hall hall : river.halls) {
            if (!suits(terrain.biome(block(hall.x()), hall.pool() + 4, block(hall.z())))) return false;
        }
        for (int x = river.minX - APART; x <= river.maxX + APART; x += SPACING) {
            for (int z = river.minZ - APART; z <= river.maxZ + APART; z += SPACING) {
                int low = Integer.MAX_VALUE;
                int high = NONE;
                for (UndergroundRiver.Hall hall : river.halls) {
                    if (!near(x, z, hall.x(), hall.z(), hall.rim().reach() + APART)) continue;
                    low = Math.min(low, hall.pool() - 5);
                    high = Math.max(high, hall.top() + ABOVE);
                }
                for (int i = 0; i < river.points.size(); i += 3) {
                    if (!near(x, z, river.points.x[i], river.points.z[i], river.points.wall[i] + APART)) continue;
                    low = Math.min(low, river.points.level[i] - 5);
                    high = Math.max(high, river.points.level[i] + river.points.roof[i] + ABOVE);
                }
                if (high == NONE) continue;
                if (!suits(terrain.biome(x, (low + high) / 2, z))) return false;
                NoiseColumn column = world.generator().getBaseColumn(x, z, world.heights(), world.random());
                for (int y = low; y <= high; y += 2) {
                    BlockState state = column.getBlock(y);
                    if (state != null && state.getFluidState().is(FluidTags.WATER)) return false;
                }
            }
        }
        return true;
    }

    // --- rock

    /** How close each column of a chunk lies to the lava, by the plan, so it doesn't stop at the chunk's edge. */
    static final class Heat {
        private static final int REACH = 4;
        private final double[] away = new double[256];
        private final int[] level = new int[256];

        Heat(UndergroundRiver river, int x0, int z0) {
            UndergroundFeature.Column[][] plan = UndergroundFeature.planned(river, x0 - REACH, z0 - REACH, 16 + 2 * REACH);
            for (int i = 0; i < 256; i++) {
                away[i] = REACH + 1;
                level[i] = NONE;
                for (int dx = -REACH; dx <= REACH; dx++) {
                    for (int dz = -REACH; dz <= REACH; dz++) {
                        UndergroundFeature.Column column = plan[(i >> 4) + dx + REACH][(i & 15) + dz + REACH];
                        double distance = Math.hypot(dx, dz);
                        if (column == null || !column.wet() || distance > REACH) continue;
                        // Beside a fall the wall is hot all the way up.
                        if (distance < away[i] - 1.5) level[i] = column.water();
                        else if (distance < away[i] + 1.5) level[i] = Math.max(level[i], column.water());
                        away[i] = Math.min(away[i], distance);
                    }
                }
            }
        }

        /** From 0 out of reach of the lava to 1 right in it. */
        double at(int dx, int y, int dz) {
            int i = dx << 4 | dz;
            return level[i] == NONE ? 0 : Math.max(0, 1 - Math.hypot(away[i], Math.max(0, y - level[i])) / (REACH + 1));
        }
    }

    /**
     * The rock of a wall, floor or roof: what the hall's look makes of it, with glowing cracks and crusts close to the
     * lava and, in some halls, a little obsidian.
     */
    static BlockState rock(UndergroundRiver river, UndergroundTheme.Look look, double heat, int x, int y, int z,
                           BlockState natural) {
        BlockState rock = look.rock(river.key, x, y, z, natural);
        if (heat <= 0) return rock;
        long seed = river.key ^ ROCK_SALT;
        double broad = UndergroundRiver.noise(seed, x / 13.0, y / 13.0, z / 13.0);
        double crack = Math.abs(UndergroundRiver.noise(seed + 1, x / 6.5, y / 5.0, z / 6.5));
        if (broad > -0.25 && crack < 0.1 * heat - 0.015) return Blocks.MAGMA_BLOCK.defaultBlockState();
        double crust = UndergroundRiver.noise(seed + 2, x / 4.0, y / 4.0, z / 4.0);
        if (heat > 0.7 && crust > 0.34) return Blocks.MAGMA_BLOCK.defaultBlockState();
        if (trait(look, 1) < 0.4 && heat > 0.25 && crust < -0.5) {
            boolean weeps = UndergroundRiver.noise(seed + 3, x / 2.5, y / 2.5, z / 2.5) > 0.3;
            return (weeps ? Blocks.CRYING_OBSIDIAN : Blocks.OBSIDIAN).defaultBlockState();
        }
        return rock;
    }

    /** The rock that carries the river over caves: as dark as the rest, however high it stands. */
    static BlockState carrier(BlockState stone) {
        return stone.is(Blocks.STONE) ? Blocks.DEEPSLATE.defaultBlockState() : stone;
    }

    /** A number from 0 to 1 that belongs to a hall's look, for what one hall has and the next has not. */
    private static double trait(UndergroundTheme.Look look, int which) {
        return (WatercoursePlanner.mix(Double.doubleToLongBits(look.fold()) ^ ROCK_SALT, which, 7) >>> 11) * 0x1.0p-53;
    }

    /** How high a rock in a lake of lava stands at a place {@code beyond} blocks outside it: a crag rather than an island. */
    static double crag(UndergroundRiver.Rock stone, double beyond) {
        double in = Math.min(1, -beyond / stone.radius());
        return 1 + (stone.height() * 1.6 + 2.5) * Math.pow(in, 1.3);
    }

    /** Where blocks are read and written. */
    interface Blocky {
        BlockState get(int x, int y, int z);
    }

    interface Writer {
        void set(int x, int y, int z, BlockState state);
    }

    /**
     * Lets spikes and basalt columns stand on the ground of a column and spikes hang from its roof. Only air changes, and
     * nothing is put over the way in.
     *
     * @param calm whether no lava falls close by
     * @param free whether the ground here is off the way in
     */
    static void grow(UndergroundRiver river, UndergroundFeature.Column column, int x, int z, boolean calm, boolean free,
                     Blocky blocks, Writer writer) {
        if (column.spill() != NONE || column.spring() != NONE) return;
        int bottom = column.wet() ? column.water() : column.floor();
        int height = (column.low() == NONE ? column.roof() : column.low() - 1) - bottom;
        if (height < 5) return;
        long seed = river.key ^ SPIKE_SALT;
        UndergroundTheme.Look look = column.look();
        double patch = UndergroundRiver.noise(seed, x / 10.0, 0, z / 10.0);
        boolean slate = trait(look, 2) < 0.35;
        BlockState stone = (slate ? Blocks.DEEPSLATE : trait(look, 2) < 0.75 ? Blocks.BLACKSTONE : Blocks.BASALT).defaultBlockState();
        BlockState tip = (slate ? Blocks.COBBLED_DEEPSLATE_WALL : Blocks.BLACKSTONE_WALL).defaultBlockState();

        int hanging = 0;
        if (column.low() == NONE && column.roof() < column.natural() && holds(blocks, x, column.roof() + 1, z)) {
            double longest = calm ? Math.min(16, 3 + height * 0.42) : Math.min(4, height * 0.2);
            Spike spike = spike(seed + 1, x, z, 7, Math.min(0.9, 0.6 * look.hanging() + patch * 0.4), longest);
            hanging = Math.min(spike.height(), height - 4);
            for (int k = 0; k < hanging; k++) {
                if (!blocks.get(x, column.roof() - k, z).isAir()) break;
                writer.set(x, column.roof() - k, z, k > 0 && k == hanging - 1 && spike.top() ? tip : stone);
            }
        }
        if (column.wet() || !free || !calm || column.floor() >= column.natural() || !holds(blocks, x, column.floor(), z)) {
            return;
        }
        int room = height - Math.max(0, hanging) - 3;
        int columns = trait(look, 3) < 0.6 ? pipes(seed + 2, x, z, look.standing()) : 0;
        if (columns > 0) {
            for (int k = 1; k <= Math.min(columns, room); k++) {
                if (!blocks.get(x, column.floor() + k, z).isAir()) break;
                writer.set(x, column.floor() + k, z, Blocks.BASALT.defaultBlockState());
            }
            return;
        }
        Spike spike = spike(seed + 3, x, z, 6, Math.min(0.7, 0.3 * look.standing() - patch * 0.4), Math.min(9, 2 + height * 0.25));
        int standing = Math.min(spike.height(), room);
        for (int k = 1; k <= standing; k++) {
            if (!blocks.get(x, column.floor() + k, z).isAir()) break;
            writer.set(x, column.floor() + k, z, k > 1 && k == standing && spike.top() ? tip : stone);
        }
    }

    private static boolean holds(Blocky blocks, int x, int y, int z) {
        return blocks.get(x, y, z).isSolidRender();
    }

    /**
     * A spike's share of a column.
     *
     * @param top whether this is its middle, where its tip is
     */
    private record Spike(int height, boolean top) {}

    /** The tallest of the spikes around a place, each somewhere in a square of its own. */
    private static Spike spike(long seed, int x, int z, int spacing, double share, double tall) {
        int most = 0;
        boolean top = false;
        for (int gx = Math.floorDiv(x, spacing) - 1; gx <= Math.floorDiv(x, spacing) + 1; gx++) {
            for (int gz = Math.floorDiv(z, spacing) - 1; gz <= Math.floorDiv(z, spacing) + 1; gz++) {
                long roll = WatercoursePlanner.mix(seed, gx, gz);
                if (part(roll, 0) >= share) continue;
                int px = gx * spacing + (int) (part(roll, 1) * spacing);
                int pz = gz * spacing + (int) (part(roll, 2) * spacing);
                double size = part(roll, 3);
                double radius = 0.9 + 1.9 * size;
                double away = Math.hypot(x - px, z - pz);
                if (away >= radius) continue;
                double height = tall * (0.3 + 0.7 * size) * (0.7 + 0.3 * part(roll, 4)) * Math.pow(1 - away / radius, 1.35);
                if (Math.round(height) <= most) continue;
                most = (int) Math.round(height);
                top = away == 0;
            }
        }
        return new Spike(most, top);
    }

    /** The height of the basalt columns at a place, or 0 between their groups. Each column is a few blocks thick. */
    private static int pipes(long seed, int x, int z, double standing) {
        double group = UndergroundRiver.noise(seed, x / 12.0, 0, z / 12.0) - 0.34 + 0.12 * standing;
        if (group <= 0) return 0;
        int spacing = 3;
        long nearest = 0;
        double least = Double.MAX_VALUE;
        for (int gx = Math.floorDiv(x, spacing) - 1; gx <= Math.floorDiv(x, spacing) + 1; gx++) {
            for (int gz = Math.floorDiv(z, spacing) - 1; gz <= Math.floorDiv(z, spacing) + 1; gz++) {
                long roll = WatercoursePlanner.mix(seed + 1, gx, gz);
                double away = Math.hypot(x + 0.5 - (gx + part(roll, 0)) * spacing, z + 0.5 - (gz + part(roll, 1)) * spacing);
                if (away >= least) continue;
                least = away;
                nearest = roll;
            }
        }
        return (int) Math.round(group * 15 * (0.45 + 0.85 * part(nearest, 2)));
    }

    /** One of several numbers from 0 to 1 out of a roll. */
    private static double part(long roll, int which) {
        return (roll >>> 12 * which & 4095) / 4096.0;
    }

    /** Flowing lava of a fall's relief. */
    static BlockState flow(FallRelief.Face face, int y) {
        int amount = face.amount(y);
        return amount == 8 ? FALLING : STILL.setValue(LiquidBlock.LEVEL, 8 - amount);
    }

    // --- what may not come near

    /** Whether a chunk without any of the river lies close enough for a spring in it to run into the lava. */
    static boolean wards(UndergroundRiver river, int x0, int z0) {
        return river.lava() && river.intersects(x0 - WARD, z0 - WARD, x0 + 15 + WARD, z0 + 15 + WARD);
    }

    /**
     * Closes lone springs, of water and of lava, in a complete chunk at or beside a river, and takes away what could burn
     * around the lava: lichen, roots, and the wood of a mineshaft that crosses a hall. The bright granite and diorite that
     * come into the walls after the halls are cut turn as dark as the rest.
     *
     * @param field the river's columns in the chunk, or null where it has none
     */
    static int tend(ServerLevel level, LevelChunk chunk, UndergroundRiver river, UndergroundFeature.Column[][] field) {
        int low = Integer.MAX_VALUE;
        int high = NONE;
        for (int at : river.points.level) low = Math.min(low, at);
        for (UndergroundRiver.Hall hall : river.halls) high = Math.max(high, hall.top());
        List<BlockPos> springs = new ArrayList<>();
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            int bottom = level.getMinY() + (i << 4);
            // Water from higher up runs a long way down through caves.
            if (bottom + 15 < low - 8 || bottom > high + 48 || !sections[i].maybeHas(state -> !state.getFluidState().isEmpty())) continue;
            for (int k = 0; k < 4096; k++) {
                var fluid = sections[i].getFluidState(k & 15, k >> 8, k >> 4 & 15);
                if (!fluid.isSource()) continue;
                BlockPos pos = new BlockPos(chunk.getPos().getMinBlockX() + (k & 15), bottom + (k >> 8),
                        chunk.getPos().getMinBlockZ() + (k >> 4 & 15));
                UndergroundFeature.Column column = field == null ? null : field[(k & 15) + 1][(k >> 4 & 15) + 1];
                if (column != null && (column.outside() || column.still(pos.getY()))) continue;
                // The water in the thin edge of a fall can't run anywhere.
                if (LipSlabs.wet(level.getBlockState(pos)) && !level.getFluidState(pos.above()).isEmpty()) continue;
                boolean alone = true;
                for (Direction side : Direction.values()) {
                    var beside = level.getFluidState(pos.relative(side));
                    alone &= beside.isEmpty() || !beside.isSource()
                            || beside.is(FluidTags.LAVA) != fluid.is(FluidTags.LAVA);
                }
                if (alone) springs.add(pos);
            }
        }
        for (BlockPos pos : springs) {
            BlockState state = chunk.getBlockState(pos);
            chunk.setBlockState(pos, state.hasProperty(BlockStateProperties.WATERLOGGED)
                    ? state.setValue(BlockStateProperties.WATERLOGGED, false) : fill(pos), Block.UPDATE_SKIP_ON_PLACE);
        }
        int cleared = field == null ? 0 : clear(level, chunk, river, field);
        settle(level, chunk, field, low - CATCHES, high + CATCHES);
        return springs.size() + cleared + fireproof(level, chunk, low - CATCHES, high + CATCHES);
    }

    /** Lets lava that ran out before the walls were closed look for its source again, so it dries up. */
    private static void settle(ServerLevel level, LevelChunk chunk, UndergroundFeature.Column[][] field, int low, int high) {
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            int bottom = level.getMinY() + (i << 4);
            if (bottom + 15 < low || bottom > high || !sections[i].maybeHas(state -> state.is(Blocks.LAVA))) continue;
            for (int k = 0; k < 4096; k++) {
                var fluid = sections[i].getFluidState(k & 15, k >> 8, k >> 4 & 15);
                if (!fluid.is(FluidTags.LAVA) || fluid.isSource()) continue;
                UndergroundFeature.Column column = field == null ? null : field[(k & 15) + 1][(k >> 4 & 15) + 1];
                if (column != null && column.falling(bottom + (k >> 8))) continue;
                level.scheduleTick(new BlockPos(chunk.getPos().getMinBlockX() + (k & 15), bottom + (k >> 8),
                        chunk.getPos().getMinBlockZ() + (k >> 4 & 15)), Fluids.FLOWING_LAVA, 30);
            }
        }
    }

    /** Clears a chunk's halls of plants, of bright rock in their walls and of lava that ran out of a fall. */
    private static int clear(ServerLevel level, LevelChunk chunk, UndergroundRiver river, UndergroundFeature.Column[][] field) {
        int cleared = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                UndergroundFeature.Column column = field[dx + 1][dz + 1];
                // Where a gallery wears the land's own rock, the lava is far off.
                if (column == null || column.outside() || column.natural() == NONE) continue;
                int top = Math.max(column.roof(), column.spring()) + CATCHES;
                for (int y = column.floor() - CATCHES; y <= Math.max(top, column.solid() ? column.floor() + 40 : top); y++) {
                    pos.set(chunk.getPos().getMinBlockX() + dx, y, chunk.getPos().getMinBlockZ() + dz);
                    BlockState state = chunk.getBlockState(pos);
                    if (state.isAir()) continue;
                    BlockState now = state;
                    if (state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE)) {
                        if (y <= HIGHEST + HEADROOM && column.look().theme() == UndergroundTheme.LAVA) {
                            now = column.look().rock(river.key, pos.getX(), y, pos.getZ(), Blocks.DEEPSLATE.defaultBlockState());
                        }
                    } else if (state.is(Blocks.LAVA)) {
                        // A mineshaft dug through a fall makes it run aside, and what ran aside would feed itself for good.
                        if (column.open(y) && !column.still(y) && !column.falling(y)) {
                            now = Blocks.AIR.defaultBlockState();
                        }
                    } else if (state.ignitedByLava() && !state.hasBlockEntity()) {
                        now = proof(level, pos, state);
                    }
                    if (now == state) continue;
                    chunk.setBlockState(pos, now, Block.UPDATE_SKIP_ON_PLACE);
                    cleared++;
                }
            }
        }
        return cleared;
    }

    /** Turns whatever fire could catch on within reach of lava to stone, also behind the walls of a hall. */
    private static int fireproof(ServerLevel level, LevelChunk chunk, int low, int high) {
        int turned = 0;
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            int bottom = level.getMinY() + (i << 4);
            if (bottom + 15 < low || bottom > high || !sections[i].maybeHas(LavaFalls::burns)) continue;
            for (int k = 0; k < 4096; k++) {
                BlockState state = sections[i].getBlockState(k & 15, k >> 8, k >> 4 & 15);
                if (!burns(state) || state.hasBlockEntity()) continue;
                BlockPos pos = new BlockPos(chunk.getPos().getMinBlockX() + (k & 15), bottom + (k >> 8),
                        chunk.getPos().getMinBlockZ() + (k >> 4 & 15));
                boolean hot = false;
                for (BlockPos near : BlockPos.betweenClosed(pos.offset(1 - CATCHES, -CATCHES, 1 - CATCHES),
                        pos.offset(CATCHES - 1, 1, CATCHES - 1))) {
                    hot |= level.getFluidState(near).is(FluidTags.LAVA);
                }
                if (!hot) continue;
                chunk.setBlockState(pos, proof(level, pos, state), Block.UPDATE_SKIP_ON_PLACE);
                turned++;
            }
        }
        return turned;
    }

    private static boolean burns(BlockState state) {
        return state.ignitedByLava() || state.is(BlockTags.FIRE);
    }

    /** What stands in for something that burns: rock for timber, so nothing it carries is left in the air. */
    private static BlockState proof(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.isSolidRender()) return fill(pos);
        for (Direction side : Direction.values()) {
            if (side == Direction.DOWN) continue;
            var beside = level.getFluidState(pos.relative(side));
            if (beside.is(FluidTags.LAVA) && beside.isSource()) return fill(pos);
        }
        if (state.is(BlockTags.FENCES)) return Blocks.BLACKSTONE_WALL.defaultBlockState();
        return Blocks.AIR.defaultBlockState();
    }

    /** How many of the blocks within reach of a block of lava could catch fire, for the audit. */
    static int fuel(ServerLevel level, BlockPos lava) {
        int found = 0;
        for (BlockPos pos : BlockPos.betweenClosed(lava.offset(-2, 0, -2), lava.offset(2, 3, 2))) {
            if (level.getBlockState(pos).ignitedByLava()) found++;
        }
        return found;
    }

    private static BlockState fill(BlockPos pos) {
        return (pos.getY() < 8 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
    }

    // --- smoke, ash and sound

    /** Lets a fall of lava roar and smoke; returns false where something else than lava falls. */
    static boolean burn(ServerLevel level, WaterfallEffects.Impact impact, long time) {
        BlockPos base = impact.base();
        if (!UndergroundLife.heard(level, base)) return false;
        var fluid = level.getFluidState(base);
        if (!fluid.is(FluidTags.LAVA)) return false;
        if (!fluid.getValue(FlowingFluid.FALLING)) return true;
        double x = base.getX() + 0.5;
        double z = base.getZ() + 0.5;
        float volume = Math.clamp(20 + impact.height() / 2 + impact.width() * 4, 24, 64) / 16F;
        float pitch = Math.clamp(0.72F - impact.height() * 0.004F, 0.5F, 0.72F);
        int step = Math.floorMod(time / 4 + base.hashCode(), 13);
        if (step == 0) UndergroundLife.play(level, SoundEvents.LAVA_AMBIENT, x, base.getY(), z, volume, pitch);
        else if (step == 6) UndergroundLife.play(level, SoundEvents.FIRE_AMBIENT, x, base.getY(), z, volume * 0.6F, 0.5F);
        double wide = 0.5 + impact.width() * 0.35;
        boolean acrossX = impact.direction().getStepX() == 0;
        int puffs = Math.min(9, 1 + impact.width() / 2 + impact.height() / 9);
        RandomSource random = level.getRandom();
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(x, base.getY(), z) > 80 * 80) continue;
            Senses.show(level, player, Setting.MIST, ParticleTypes.LARGE_SMOKE, true, x, base.getY() + 0.8, z, puffs,
                    acrossX ? wide : 0.9, 0.5 + impact.height() * 0.02, acrossX ? 0.9 : wide, 0.02);
            if (random.nextInt(3) == 0) {
                Senses.show(level, player, Setting.MIST, ParticleTypes.LAVA, true, x, base.getY() + 0.3, z, 1 + impact.width() / 3,
                        acrossX ? wide : 0.6, 0.1, acrossX ? 0.6 : wide, 0);
            }
        }
        return true;
    }

    /** The air of a hall: ash drifting down, smoke and embers over the lake, and now and then a rumble from the rock. */
    static void smoulder(ServerLevel level, UndergroundLife.Place place, List<ServerPlayer> near, RandomSource random) {
        for (ServerPlayer player : near) {
            Senses.show(level, player, Setting.MIST, ParticleTypes.ASH, false, player.getX(), player.getY() + 4, player.getZ(), 14,
                    10, 5, 10, 0);
        }
        for (int i = 0; i < 1 + place.reach() / 6; i++) {
            BlockPos over = overLake(level, place, random);
            if (over == null) continue;
            double x = over.getX() + 0.5;
            double z = over.getZ() + 0.5;
            UndergroundLife.show(level, near, Setting.MIST, ParticleTypes.LARGE_SMOKE, x, over.getY() + 0.3, z, 2, 0.6, 0.6, 0.01);
            if (random.nextInt(8) != 0) continue;
            UndergroundLife.show(level, near, Setting.MIST, ParticleTypes.LAVA, x, over.getY(), z, 1, 0.2, 0, 0);
            UndergroundLife.play(level, SoundEvents.LAVA_POP, x, over.getY(), z, 0.6F, 0.6F + random.nextFloat() * 0.3F);
        }
        if (random.nextInt(170) != 0) return;
        double angle = random.nextDouble() * Math.PI * 2;
        double x = place.pos().getX() + Math.cos(angle) * 20;
        double z = place.pos().getZ() + Math.sin(angle) * 20;
        UndergroundLife.play(level, SoundEvents.LIGHTNING_BOLT_THUNDER, x, place.pos().getY() + place.height() * 0.5, z,
                1.6F + random.nextFloat() * 0.8F, 0.5F);
    }

    /** The mutter of lava further down a gallery. */
    static void murmur(ServerLevel level, UndergroundLife.Place place) {
        UndergroundLife.play(level, SoundEvents.LAVA_AMBIENT, place.pos().getX() + 0.5, place.pos().getY(),
                place.pos().getZ() + 0.5, 0.2F + 0.7F * place.falls(), 0.5F + 0.1F * place.falls());
    }

    private static BlockPos overLake(ServerLevel level, UndergroundLife.Place place, RandomSource random) {
        double angle = random.nextDouble() * Math.PI * 2;
        double away = Math.sqrt(random.nextDouble()) * place.reach();
        BlockPos pos = BlockPos.containing(place.pos().getX() + 0.5 + Math.cos(angle) * away, place.pos().getY(),
                place.pos().getZ() + 0.5 + Math.sin(angle) * away);
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
                && level.getBlockState(pos).isAir() && level.getFluidState(pos.below()).is(FluidTags.LAVA) ? pos : null;
    }

    private static boolean near(double x, double z, double otherX, double otherZ, double reach) {
        double dx = x - otherX;
        double dz = z - otherZ;
        return dx * dx + dz * dz < reach * reach;
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
