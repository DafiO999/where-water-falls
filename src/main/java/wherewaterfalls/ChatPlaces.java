package wherewaterfalls;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

/** Makes the places in an answer clickable: a click puts the command that goes there in the chat box, as /locate does. */
final class ChatPlaces {
    private static final String NUMBER = "-?\\d++(?:\\.\\d++)?+";
    /**
     * A command that goes somewhere, a block as the game writes it, or numbers in a row: x and z, x y z, or x y z and the
     * way to look. Cells are counted in numbers of their own, and "75->62" and "3..5" are no places.
     */
    private static final Pattern PLACE = Pattern.compile("(?<![\\w.>/-])(?<!cell )(?:/tp @s (?<go>N(?: N)++)|N, N, N(?!, \\d)|N(?: N)++)(?![\\w%/-]|\\.*\\d)"
            .replace("N", NUMBER));
    /** How far over the ground somebody who can fly arrives where only x and z are known, to see the place from above. */
    private static final int OVER = 30;

    private ChatPlaces() {}

    static Component of(CommandSourceStack source, String text) {
        ServerPlayer player = source.getPlayer();
        // The console can't click, and the ground needn't be looked up for it.
        if (player == null) return Component.literal(text);
        MutableComponent line = Component.empty();
        Matcher found = PLACE.matcher(text);
        int from = 0;
        while (found.find()) {
            String[] at = (found.group("go") != null ? found.group("go") : found.group()).split(",? ");
            if (at.length != 2 && at.length != 3 && at.length != 5) continue;
            String place = at.length == 2 ? at[0] + " " + height(source.getLevel(), player, at) + " " + at[1] : String.join(" ", at);
            String command = "/tp @s " + place;
            line.append(text.substring(from, found.start()));
            line.append(Component.literal(found.group()).withStyle(style -> style.withColor(ChatFormatting.GREEN)
                    .withClickEvent(new ClickEvent.SuggestCommand(command))
                    .withHoverEvent(new HoverEvent.ShowText(Component.translatable("chat.coordinates.tooltip")))));
            from = found.end();
        }
        return line.append(text.substring(from));
    }

    /** Where to arrive over x and z: on the ground, or well over it for who can fly. */
    private static String height(ServerLevel level, ServerPlayer player, String[] at) {
        int x = (int) Math.floor(Double.parseDouble(at[0]));
        int z = (int) Math.floor(Double.parseDouble(at[1]));
        int ground;
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null) ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        else if (level.dimension() == Level.OVERWORLD) ground = Era.of(level).rivers().terrain().surface(x, z) + 1;
        else return "~";
        return Integer.toString(ground + (player.getAbilities().mayfly ? OVER : 0));
    }
}
