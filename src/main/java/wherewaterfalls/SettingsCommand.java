package wherewaterfalls;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import wherewaterfalls.settings.Preset;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;
import wherewaterfalls.settings.SettingsFile;

import java.util.List;
import java.util.function.Supplier;

/** {@code /wwf config}: says what a world's settings are, and takes up a file that was changed by hand. */
final class SettingsCommand {
    private SettingsCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("config")
                .executes(context -> show(context.getSource()))
                .then(Commands.literal("show").executes(context -> show(context.getSource())))
                .then(Commands.literal("reload").requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_ADMIN)))
                        .executes(context -> reload(context.getSource())));
    }

    // Players without the mod read these too, so they are sent as words and not as keys.
    private static String word(String key) {
        return SettingsFile.word(key);
    }

    private static int show(CommandSourceStack source) {
        Settings now = WorldSettings.of(source.getServer()).now();
        Preset preset = Preset.of(now);
        say(source, () -> "Waterfall settings of this world: " + word(preset == null ? "where_water_falls.menu.custom" : preset.text()));
        int changed = 0;
        for (Setting setting : Setting.values()) {
            if (!WorldSettings.WORLD.test(setting) || now.get(setting) == setting.standard) continue;
            changed++;
            String name = word(setting.subject.page.text()) + ", " + word(setting.subject.text()) + (setting.part.isEmpty() ? "" : ", " + word(setting.text()));
            String value = switch (setting.unit) {
                case SWITCH -> word(now.on(setting) ? "where_water_falls.menu.on" : "where_water_falls.menu.off");
                case PERCENT -> now.get(setting) + "%";
                case BLOCKS -> now.get(setting) + " blocks";
            };
            say(source, () -> "  " + name + ": " + value);
        }
        if (changed == 0) say(source, () -> "  Everything is as the mod makes it by itself.");
        return changed;
    }

    private static int reload(CommandSourceStack source) {
        SettingsFile.Read read = WorldSettings.of(source.getServer()).reread();
        if (read == null) {
            source.sendFailure(Component.literal("The settings file was missing or could not be read. A new one was made from the settings of this world."));
            return 0;
        }
        List<String> problems = read.problems();
        for (String problem : problems) say(source, () -> "  " + problem);
        boolean land = SettingsTalk.change(source.getServer(), read.settings());
        source.sendSuccess(() -> Component.literal((problems.isEmpty() ? "Settings read again." : "Settings read again, and the file was put right.")
                + (land ? " New land will follow them. Land that is there stays as it is." : "")), true);
        return 1;
    }

    private static void say(CommandSourceStack source, Supplier<String> text) {
        source.sendSuccess(() -> Component.literal(text.get()), false);
    }
}
