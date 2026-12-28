package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import wherewaterfalls.settings.Setting;

import java.util.SplittableRandom;

/** How much is in the chests of this mod. */
final class Riches {
    private static final long SALT = 0x526963686573L;

    private Riches() {}

    /**
     * Fills a chest that was just given its loot table, where the settings want more or less in it than that has. At 100
     * percent it is left as it is, to be filled by the game when it is opened.
     */
    static void settle(ServerLevel level, BlockGetter blocks, BlockPos pos, ResourceKey<LootTable> loot, Setting rich) {
        double share = Era.of(level).settings.share(rich);
        if (share == 1 || !(blocks.getBlockEntity(pos) instanceof RandomizableContainerBlockEntity chest) || chest.getLootTable() == null) return;
        long seed = WatercoursePlanner.mix(level.getSeed() ^ SALT, pos.getX(), pos.getZ()) + pos.getY();
        var random = new SplittableRandom(seed);
        LootTable table = level.getServer().reloadableRegistries().getLootTable(loot);
        LootParams params = new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(pos)).create(LootContextParamSets.CHEST);
        chest.setLootTable(null);
        // So many times the whole of it, and of the last time a share of the stacks.
        for (double left = share; left > 0; left--) {
            for (ItemStack stack : table.getRandomItems(params, random.nextLong())) {
                if (left < 1 && random.nextDouble() >= left) continue;
                put(chest, stack, random);
            }
        }
    }

    private static void put(RandomizableContainerBlockEntity chest, ItemStack stack, SplittableRandom random) {
        int size = chest.getContainerSize();
        int from = random.nextInt(size);
        for (int i = 0; i < size; i++) {
            int slot = (from + i) % size;
            if (!chest.getItem(slot).isEmpty()) continue;
            chest.setItem(slot, stack);
            return;
        }
    }
}
