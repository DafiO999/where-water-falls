package wherewaterfalls.settings;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * What the menu of a player and the server tell each other about settings. A game and a server may have different versions of
 * the mod: settings go by name, and whatever one side doesn't know is passed over.
 *
 * @param may    from the server, whether the player may change the world's settings
 * @param values the settings it is about
 */
public record SettingsMessage(Kind kind, boolean may, Map<Setting, Integer> values) implements CustomPacketPayload {
    public enum Kind {
        /** From a player: what they chose for themself. */
        OWN,
        /** From a player: asks for the settings of the world. */
        ASK,
        /** From a player: asks for other settings of the world. */
        CHANGE,
        /** From the server: the settings of the world, as they are now. */
        WORLD,
        /** From the server: a change was made, and new land will be different. */
        LAND_CHANGED,
        /** From the server: a change was made, and the land stays as it is. */
        CHANGED,
        /** From the server: a change was not made. */
        REFUSED
    }

    /** Far more than there are, and few enough that nobody can fill a server's memory. */
    private static final int MOST = 512;
    private static final int LONGEST = 64;

    public static final Type<SettingsMessage> TYPE = new Type<>(Identifier.fromNamespaceAndPath("where_water_falls", "settings"));
    public static final StreamCodec<FriendlyByteBuf, SettingsMessage> CODEC = StreamCodec.of((buffer, message) -> message.write(buffer), SettingsMessage::read);

    private static final Map<String, Setting> NAMES = new HashMap<>();

    static {
        for (Setting setting : Setting.values()) NAMES.put(name(setting), setting);
    }

    public SettingsMessage(Kind kind) {
        this(kind, false, Map.of());
    }

    private static String name(Setting setting) {
        return setting.subject.page.id + "." + setting.key();
    }

    private void write(FriendlyByteBuf buffer) {
        buffer.writeVarInt(kind.ordinal());
        buffer.writeBoolean(may);
        buffer.writeVarInt(values.size());
        values.forEach((setting, value) -> {
            buffer.writeUtf(name(setting), LONGEST);
            buffer.writeVarInt(value);
        });
    }

    private static SettingsMessage read(FriendlyByteBuf buffer) {
        int kind = buffer.readVarInt();
        boolean may = buffer.readBoolean();
        int count = buffer.readVarInt();
        if (kind < 0 || kind >= Kind.values().length || count < 0 || count > MOST) throw new IllegalArgumentException("Not a message about settings");
        Map<Setting, Integer> values = new EnumMap<>(Setting.class);
        for (int i = 0; i < count; i++) {
            Setting setting = NAMES.get(buffer.readUtf(LONGEST));
            int value = buffer.readVarInt();
            if (setting != null) values.put(setting, setting.allowed(value));
        }
        return new SettingsMessage(Kind.values()[kind], may, values);
    }

    @Override
    public Type<SettingsMessage> type() {
        return TYPE;
    }
}
