package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

import java.util.Optional;

/** How a map, what it notes and what it costs are written. Versions before 1.21 have a class of their own for it. */
final class MapItems {
    private static final String NOTE = "where_water_falls_map";
    private static final byte SCALE = 2;

    private MapItems() {}

    /** Draws the land around a place on a map and marks it there, in the way of the game's own explorer maps. */
    static void draw(ServerLevel level, ItemStack map, BlockPos target, Component name, String note) {
        ItemStack drawn = MapItem.create(level, target.getX(), target.getZ(), SCALE, true, true);
        MapItem.renderBiomePreviewMap(level, drawn);
        map.set(DataComponents.MAP_ID, drawn.get(DataComponents.MAP_ID));
        map.remove(DataComponents.MAP_DECORATIONS);
        MapItemSavedData.addTargetDecoration(map, target, "+", MapDecorationTypes.RED_X);
        map.set(DataComponents.ITEM_NAME, name);
        write(map, note);
    }

    /** What the mod noted on a map, or null for any other item. */
    static String read(ItemStack stack) {
        if (!stack.is(Items.FILLED_MAP)) return null;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        var tag = data.copyTag();
        String note = tag.contains(NOTE) ? tag.getStringOr(NOTE, "") : "";
        return note.isEmpty() ? null : note;
    }

    static void write(ItemStack stack, String note) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(NOTE, note));
    }

    static MerchantOffer offer(int emeralds, ItemStack map, int uses, int experience) {
        return new MerchantOffer(new ItemCost(Items.EMERALD, emeralds), Optional.of(new ItemCost(Items.COMPASS)), map, uses, experience, 0.2F);
    }

    /** The level of a cartographer, or 0 for any other villager. */
    static int cartographer(Villager villager) {
        var data = villager.getVillagerData();
        return data.profession().is(VillagerProfession.CARTOGRAPHER) ? data.level() : 0;
    }
}
