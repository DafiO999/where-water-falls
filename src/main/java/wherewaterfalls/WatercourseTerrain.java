package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import wherewaterfalls.settings.Settings;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Reads the terrain a watercourse crosses from the world's noise alone, so a plan never needs generated chunks and
 * comes out the same whichever chunk asks for it first. Each instance caches what it has read and belongs to one
 * planning thread; the {@link World} it is made from is shared.
 */
final class WatercourseTerrain {
    /** Chunks kept clear around each potential village or outpost, matching the old colossal exclusion zone. */
    private static final int VILLAGE_CLEARANCE = 4;
    /** The same for those with a set of their own from another mod, which build up to half as far again. */
    private static final int TOWN_CLEARANCE = 6;
    private static final TagKey<Structure> OUTPOSTS = TagKey.create(Registries.STRUCTURE,
            Identifier.withDefaultNamespace("pillager_outpost"));

    private final World world;
    private final Long2IntOpenHashMap floors = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap surfaces = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap villages = new Long2IntOpenHashMap();
    private final Long2ObjectOpenHashMap<Holder<Biome>> biomes = new Long2ObjectOpenHashMap<>();
    private final BiomeLookup biomeLookup;

    WatercourseTerrain(World world) {
        this.world = world;
        var resolver = world.generator.getBiomeSource().createCachingResolver(world.random);
        biomeLookup = resolver::getNoiseBiome;
    }

    /** Everything planning needs from a level, without holding on to the level itself. */
    record World(ChunkGenerator generator, RandomState random, LevelHeightAccessor heights,
                 ChunkGeneratorStructureState structures, java.util.List<Holder<StructureSet>> settlements, long seed,
                 int seaLevel, boolean shared, Heights read, Settings settings, OwnFalls.Site site, OwnFalls.Nearby nearby) {
        private static final Map<ServerLevel, Heights> READ = Collections.synchronizedMap(new WeakHashMap<>());

        static World of(ServerLevel level) {
            return of(level, Era.of(level));
        }

        static World of(ServerLevel level, Era era) {
            var source = level.getChunkSource();
            java.util.List<Holder<StructureSet>> settlements = new java.util.ArrayList<>();
            if (level.structureManager().shouldGenerateStructures()) {
                var sets = level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
                sets.get(BuiltinStructureSets.VILLAGES).ifPresent(settlements::add);
                sets.get(BuiltinStructureSets.PILLAGER_OUTPOSTS).ifPresent(settlements::add);
                sets.listElements().filter(set -> !known(set) && towns(set.value())).forEach(settlements::add);
            }
            return new World(source.getGenerator(), source.randomState(),
                    LevelHeightAccessor.create(level.getMinY(), level.getHeight()), source.getGeneratorState(),
                    java.util.List.copyOf(settlements), level.getSeed(), source.getGenerator().getSeaLevel(),
                    era.shared, READ.computeIfAbsent(level, key -> new Heights(source.getGenerator(), source.randomState())),
                    era.settings, era.site, era.nearby);
        }

        /** Whether this is the game's own set of villages or outposts, which other mods may add to. */
        private static boolean known(Holder<StructureSet> set) {
            return set.is(BuiltinStructureSets.VILLAGES) || set.is(BuiltinStructureSets.PILLAGER_OUTPOSTS);
        }

        /** Whether another mod's set holds villages or outposts. */
        private static boolean towns(StructureSet set) {
            return set.structures().stream().map(StructureSet.StructureSelectionEntry::structure)
                    .anyMatch(built -> built.is(StructureTags.VILLAGE) || built.is(OUTPOSTS));
        }
    }

    /**
     * The heights of the columns every search for a place reads, on a lattice of eight blocks. They follow from the noise
     * alone and take most of the time planning does, so all planners and threads of a level share them. Two threads may
     * read a column at once and come to the same heights.
     */
    static final class Heights {
        /** Blocks between columns, columns along the side of a tile, and tiles kept: land of 16 by 16 thousand blocks. */
        private static final int STEP = 8;
        private static final int SIDE = 32;
        private static final int TILES = 4096;

        /** Null where the land comes from another generator, which is asked itself. */
        private final NoiseHeights noise;

        Heights(ChunkGenerator generator, RandomState random) {
            // Generators that build on the game's may change what it makes of the noise.
            noise = generator.getClass() == NoiseBasedChunkGenerator.class
                    ? new NoiseHeights((NoiseBasedChunkGenerator) generator, random) : null;
        }

        private final LinkedHashMap<Long, int[]> tiles = new LinkedHashMap<>(256, 0.75F, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, int[]> eldest) {
                return size() > TILES;
            }
        };

        static boolean holds(int x, int z) {
            return ((x | z) & STEP - 1) == 0;
        }

        private static long tile(int x, int z) {
            return key(Math.floorDiv(x, STEP * SIDE), Math.floorDiv(z, STEP * SIDE));
        }

        private static int index(int x, int z) {
            return Math.floorMod(x, STEP * SIDE) / STEP * SIDE + Math.floorMod(z, STEP * SIDE) / STEP;
        }

        synchronized int[] at(long tile) {
            return tiles.computeIfAbsent(tile, ignored -> new int[SIDE * SIDE]);
        }

        /** Both heights of a column in one number, which is never 0. */
        private static int pack(int surface, int floor) {
            return surface + 0x4000 << 16 | floor + 0x4000;
        }
    }

    private long tile;
    private int[] heights;
    private NoiseHeights.Reader noise;

    private interface BiomeLookup {
        Holder<Biome> at(int quartX, int quartY, int quartZ);
    }

    /** What was chosen for the land this is read for. */
    Settings settings() {
        return world.settings;
    }

    long seed() {
        return world.seed;
    }

    int seaLevel() {
        return world.seaLevel;
    }

    int minY() {
        return world.heights.getMinY();
    }

    /** The top solid block of the column, ignoring water above it. */
    int floor(int x, int z) {
        long key = key(x, z);
        if (!floors.containsKey(key)) read(x, z, key);
        return floors.get(key);
    }

    /** The top block of the column that is not air: the water surface where water stands over the floor. */
    int surface(int x, int z) {
        long key = key(x, z);
        if (!surfaces.containsKey(key)) read(x, z, key);
        return surfaces.get(key);
    }

    /** Finds both heights of a column, which is most of what planning takes. */
    private void read(int x, int z, long key) {
        // Finished land is read as it is, with the water another mod gave it.
        if (world.site != null && world.site.land().holds(x, z)) {
            int ground = world.site.land().ground(x, z);
            floors.put(key, ground);
            surfaces.put(key, Math.max(ground, world.site.land().water(x, z)));
            return;
        }
        if (world.nearby != null) {
            int ground = world.nearby.ground(x, z);
            floors.put(key, ground);
            surfaces.put(key, Math.max(ground, world.nearby.water(x, z)));
            return;
        }
        if (!Heights.holds(x, z)) {
            work(x, z, key);
            return;
        }
        long wanted = Heights.tile(x, z);
        if (heights == null || tile != wanted) {
            heights = world.read.at(wanted);
            tile = wanted;
        }
        int index = Heights.index(x, z);
        int known = heights[index];
        if (known == 0) {
            work(x, z, key);
            heights[index] = Heights.pack(surfaces.get(key), floors.get(key));
        } else {
            surfaces.put(key, (known >>> 16) - 0x4000);
            floors.put(key, (known & 0xFFFF) - 0x4000);
        }
    }

    private void work(int x, int z, long key) {
        if (world.read.noise != null) {
            if (noise == null) noise = world.read.noise.new Reader(world.heights);
            if (noise.read(x, z)) {
                surfaces.put(key, noise.surface);
                floors.put(key, noise.floor);
                return;
            }
        }
        surfaces.put(key, world.generator.getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, world.heights,
                world.random));
        floors.put(key, world.generator.getFirstOccupiedHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, world.heights,
                world.random));
    }

    /**
     * About how high the land of a column is, from the flat noise that shapes it: mostly within four blocks of
     * {@link #floor}, and thirty times cheaper. For searches over wide land that look closer at what they find.
     */
    int about(int x, int z) {
        if (world.generator.getClass() != NoiseBasedChunkGenerator.class) return floor(x, z);
        var depth = ((NoiseBasedChunkGenerator) world.generator).generatorSettings().value().noiseRouter().depth();
        float low = world.random.sampleBlockValueUncached(depth, x, world.seaLevel, z);
        float high = world.random.sampleBlockValueUncached(depth, x, world.seaLevel + 64, z);
        // It falls evenly with the height, and the land ends about where it comes to nothing.
        if (!(low > high)) return floor(x, z);
        return (int) Math.clamp(world.seaLevel + 1 + 64.0 * low / (low - high), minY(), minY() + world.heights.getHeight() - 1);
    }

    /** Whether the noise already puts water over this column: a sea, a river or an aquifer lake. */
    boolean water(int x, int z) {
        return surface(x, z) > floor(x, z);
    }

    /** Solid rock a sinkhole needs under the course before the cave, so the pool above stays on rock. */
    static final int SINK_ROOF = 6;
    /** How far below the course a cave may lie. */
    private static final int SINK_DEPTH = 56;
    /** Open height a cave needs above where the water lands, so the fall is seen. */
    private static final int SINK_HEADROOM = 6;
    /** Solid ground a cave floor needs under the pool the water lands in. */
    private static final int SINK_FLOOR = 4;

    /**
     * Where water dropping down a shaft from a course at {@code level} would land in a cave below it: the top of the
     * cave floor, or the surface of water already in the cave. {@link Integer#MIN_VALUE} when no cave lies below
     * within reach, the rock above it is too thin, the cave is too low to see a fall in, or it holds lava.
     */
    int cavern(int x, int z, int level) {
        NoiseColumn column = world.generator.getBaseColumn(x, z, world.heights, world.random);
        for (int y = level - SINK_ROOF; y < level; y++) {
            if (!solid(block(column, y))) return Integer.MIN_VALUE;
        }
        int lowest = Math.max(minY() + SINK_FLOOR + 8, level - SINK_DEPTH);
        int roof = Integer.MIN_VALUE;
        for (int y = level - SINK_ROOF - 1; y >= lowest; y--) {
            BlockState state = block(column, y);
            if (solid(state)) continue;
            if (!state.isAir()) return Integer.MIN_VALUE;
            roof = y;
            break;
        }
        if (roof == Integer.MIN_VALUE) return Integer.MIN_VALUE;
        for (int y = roof - 1; y >= lowest; y--) {
            BlockState state = block(column, y);
            if (state.isAir()) continue;
            if (roof - y < SINK_HEADROOM || state.getFluidState().is(FluidTags.LAVA)) return Integer.MIN_VALUE;
            // Water already in the cave takes the fall as it is.
            if (!state.getFluidState().isEmpty()) return y;
            for (int below = y - 1; below >= y - SINK_FLOOR; below--) {
                if (!solid(block(column, below))) return Integer.MIN_VALUE;
            }
            return y;
        }
        return Integer.MIN_VALUE;
    }

    /** Whether the ground of a column hangs over a hollow somewhere above a height. */
    boolean undercut(int x, int z, int level) {
        int top = floor(x, z);
        if (top <= level) return false;
        NoiseColumn column = world.generator.getBaseColumn(x, z, world.heights, world.random);
        for (int y = top; y > level; y--) if (!solid(block(column, y))) return true;
        return false;
    }

    /** The noise column below a point as runs of blocks, top down, for the debug command. */
    String describeColumn(int x, int z, int from, int to) {
        NoiseColumn column = world.generator.getBaseColumn(x, z, world.heights, world.random);
        StringBuilder text = new StringBuilder();
        String run = null;
        int start = from;
        for (int y = from; y >= to; y--) {
            BlockState raw = column.getBlock(y);
            String name = raw == null ? "null" : raw.isAir() ? "air" : !raw.getFluidState().isEmpty() ? "fluid" : "solid";
            if (!name.equals(run)) {
                if (run != null) text.append(start).append("..").append(y + 1).append(' ').append(run).append(", ");
                run = name;
                start = y;
            }
        }
        text.append(start).append("..").append(to).append(' ').append(run);
        return text.toString();
    }

    /** A block of a noise column; some versions leave the world's default rock out of it. */
    private static BlockState block(NoiseColumn column, int y) {
        BlockState state = column.getBlock(y);
        return state != null ? state : Blocks.STONE.defaultBlockState();
    }

    private static boolean solid(BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty();
    }

    Holder<Biome> biome(int x, int y, int z) {
        int qx = QuartPos.fromBlock(x);
        int qy = QuartPos.fromBlock(y);
        int qz = QuartPos.fromBlock(z);
        long key = BlockPos.asLong(qx, qy, qz);
        Holder<Biome> biome = biomes.get(key);
        if (biome == null) {
            biome = biomeLookup.at(qx, qy, qz);
            biomes.put(key, biome);
        }
        return biome;
    }

    /** Whether a village or an outpost could start close enough to this block that a watercourse would cut it. */
    boolean nearVillage(int x, int z) {
        if (world.settlements.isEmpty()) return false;
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        long key = key(chunkX, chunkZ);
        int known = villages.getOrDefault(key, -1);
        if (known >= 0) return known == 1;
        boolean near = false;
        for (Holder<StructureSet> set : world.settlements) {
            near |= world.structures.hasStructureChunkInRange(set, chunkX, chunkZ,
                    World.known(set) ? VILLAGE_CLEARANCE : TOWN_CLEARANCE);
        }
        villages.put(key, near ? 1 : 0);
        return near;
    }

    /**
     * Whether anything built on the land could start within some chunks of this block: a camp, a ruin, a temple or a
     * mansion, of the game or of another mod, wherever the biome here allows it.
     */
    boolean nearBuilding(int x, int z, int chunks) {
        if (world.settlements.isEmpty()) return false;
        Holder<Biome> biome = biome(x, floor(x, z), z);
        for (Holder<StructureSet> set : world.structures.possibleStructureSets()) {
            // Strongholds lie deep, and what may start in nearly every chunk is small.
            if (!(set.value().placement() instanceof RandomSpreadStructurePlacement spread) || spread.spacing() < 8) continue;
            boolean stands = set.value().structures().stream().map(entry -> entry.structure().value())
                    .anyMatch(built -> (built.step() == GenerationStep.Decoration.SURFACE_STRUCTURES
                            || built.terrainAdaptation() == TerrainAdjustment.BURY) && built.biomes().contains(biome));
            if (stands && world.structures.hasStructureChunkInRange(set, x >> 4, z >> 4, chunks)) return true;
        }
        return false;
    }

    static long key(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }
}
