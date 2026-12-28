package wherewaterfalls;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;

/** What a chest still has to be filled with, which 1.20.1 only tells in what the chest saves. */
final class LegacyLoot {
    private LegacyLoot() {}

    /** The loot table, or null for a chest that was filled already. */
    static ResourceLocation table(RandomizableContainerBlockEntity chest) {
        CompoundTag saved = chest.saveWithoutMetadata();
        return saved.contains("LootTable") ? new ResourceLocation(saved.getString("LootTable")) : null;
    }

    static long seed(RandomizableContainerBlockEntity chest) {
        return chest.saveWithoutMetadata().getLong("LootTableSeed");
    }
}
