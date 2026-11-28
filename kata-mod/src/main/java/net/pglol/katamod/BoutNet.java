package net.pglol.katamod;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** A tournament bout's state, for the scorecard of everyone near the mat. */
public final class BoutNet {
    private BoutNet() {}

    /**
     * phase: 0 none, 1 waiting (waitSecs = seconds left), 2 ready, 3 fight, 4 break, 5 done. you: 1 if you're aka,
     * 2 if ao, 0 watching. A call (seq changes for each new one): kanji, romaji and a line under it; side 1 aka,
     * 2 ao, 3 a foul, 0 the referee's own; minor calls (no score) flash small.
     */
    public record Bout(int phase, String aka, String ao, int akaScore, int aoScore, int akaFouls, int aoFouls, int left, int you,
                       int seq, String kanji, String romaji, String sub, int side, boolean minor, int waitSecs) implements CustomPayload {
        public static final Id<Bout> ID = new Id<>(Identifier.of(KataMod.ID, "bout"));
        public static final PacketCodec<RegistryByteBuf, Bout> CODEC = PacketCodec.of((v, b) -> {
            b.writeVarInt(v.phase);
            b.writeString(v.aka);
            b.writeString(v.ao);
            b.writeVarInt(v.akaScore);
            b.writeVarInt(v.aoScore);
            b.writeVarInt(v.akaFouls);
            b.writeVarInt(v.aoFouls);
            b.writeVarInt(v.left);
            b.writeVarInt(v.you);
            b.writeVarInt(v.seq);
            b.writeString(v.kanji);
            b.writeString(v.romaji);
            b.writeString(v.sub);
            b.writeVarInt(v.side);
            b.writeBoolean(v.minor);
            b.writeVarInt(v.waitSecs);
        }, b -> new Bout(b.readVarInt(), b.readString(), b.readString(), b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readVarInt(),
            b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readString(), b.readString(), b.readString(), b.readVarInt(), b.readBoolean(), b.readVarInt()));

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    static void register() {
        PayloadTypeRegistry.playS2C().register(Bout.ID, Bout.CODEC);
    }
}
