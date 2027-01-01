package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.saveddata.maps.MapDecoration;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/** How a map, what it notes and what it costs are written where items have plain tags. */
final class MapItems {
    private static final String NOTE = "where_water_falls_map";
    private static final byte SCALE = 2;

    private MapItems() {}

    static void draw(ServerLevel level, ItemStack map, BlockPos target, Component name, String note) {
        ItemStack drawn = MapItem.create(level, target.getX(), target.getZ(), SCALE, true, true);
        MapItem.renderBiomePreviewMap(level, drawn);
        map.setTag(drawn.getTag());
        MapItemSavedData.addTargetDecoration(map, target, "+", MapDecoration.Type.RED_X);
        map.setHoverName(name.copy().withStyle(style -> style.withItalic(false)));
        write(map, note);
    }

    static String read(ItemStack stack) {
        if (!stack.is(Items.FILLED_MAP) || !stack.hasTag() || !stack.getTag().contains(NOTE)) return null;
        return stack.getTag().getString(NOTE);
    }

    static void write(ItemStack stack, String note) {
        stack.getOrCreateTag().putString(NOTE, note);
    }

    static MerchantOffer offer(int emeralds, ItemStack map, int uses, int experience) {
        return new MerchantOffer(new ItemStack(Items.EMERALD, emeralds), new ItemStack(Items.COMPASS), map, uses, experience, 0.2F);
    }

    static int cartographer(Villager villager) {
        var data = villager.getVillagerData();
        return data.getProfession() == VillagerProfession.CARTOGRAPHER ? data.getLevel() : 0;
    }
}
