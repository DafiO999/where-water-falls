package wherewaterfalls.effects;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * All that a server has a player's game show in one tick. The particles are no particle types of the game: a server with
 * more of those than a player's game would turn the player away, and players without the mod can join.
 *
 * @param amounts how much foam and mist to make at the falls, or null where that is as it was
 */
public record PuffMessage(List<Puff> puffs, Amounts amounts) implements CustomPacketPayload {
    /** The most puffs in one message. */
    public static final int MOST = 1024;

    public static final Type<PuffMessage> TYPE = new Type<>(Identifier.fromNamespaceAndPath("where_water_falls", "puffs"));
    public static final StreamCodec<FriendlyByteBuf, PuffMessage> CODEC = StreamCodec.of((buffer, message) -> message.write(buffer), PuffMessage::read);

    private void write(FriendlyByteBuf buffer) {
        buffer.writeVarInt(puffs.size());
        for (Puff puff : puffs) {
            buffer.writeByte(puff.kind().ordinal());
            buffer.writeDouble(puff.x());
            buffer.writeDouble(puff.y());
            buffer.writeDouble(puff.z());
            buffer.writeFloat(puff.dx());
            buffer.writeFloat(puff.dy());
            buffer.writeFloat(puff.dz());
            buffer.writeFloat(puff.size());
        }
        buffer.writeBoolean(amounts != null);
        if (amounts == null) return;
        buffer.writeFloat(amounts.foam());
        buffer.writeFloat(amounts.mist());
    }

    private static PuffMessage read(FriendlyByteBuf buffer) {
        int size = buffer.readVarInt();
        if (size < 0 || size > MOST) throw new IllegalArgumentException("Not a message about particles");
        List<Puff> puffs = new ArrayList<>(size);
        Puff.Kind[] kinds = Puff.Kind.values();
        for (int i = 0; i < size; i++) {
            int kind = buffer.readUnsignedByte();
            // A kind that only a newer server knows is read all the same, so that the next one is found.
            Puff puff = new Puff(kinds[Math.min(kind, kinds.length - 1)], buffer.readDouble(), buffer.readDouble(), buffer.readDouble(),
                    buffer.readFloat(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
            if (kind < kinds.length) puffs.add(puff);
        }
        return new PuffMessage(puffs, buffer.readBoolean() ? new Amounts(buffer.readFloat(), buffer.readFloat()) : null);
    }

    @Override
    public Type<PuffMessage> type() {
        return TYPE;
    }
}
