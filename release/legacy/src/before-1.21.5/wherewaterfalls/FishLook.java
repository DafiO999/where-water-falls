package wherewaterfalls;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Salmon;
import net.minecraft.world.entity.animal.TropicalFish;

/** Gives fish their looks in versions that let nobody but the fish itself choose its pattern and colors. */
final class FishLook {
    private FishLook() {}

    /** Goes through what the fish saves of itself, so this is for a fish that isn't in the world yet. */
    static void set(Mob fish, TropicalFish.Variant look) {
        CompoundTag saved = fish.saveWithoutId(new CompoundTag());
        saved.putInt("Variant", look.getPackedId());
        fish.load(saved);
    }

    static void set(Mob fish, Salmon.Variant size) {
        if (fish instanceof Salmon salmon) salmon.setVariant(size);
    }
}
