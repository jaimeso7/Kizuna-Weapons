package net.pglol.katamod;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** A tournament bout's state, for the scorecard of everyone near the mat; and the bout's setup. */
public final class BoutNet {
    private BoutNet() {}

    /** The kinds of bout. */
    public static final int OFFICIAL = 0, KNOCKOUT = 1, KOTH = 2;

    /**
     * phase: 0 none, 1 waiting (waitSecs = seconds left, or 0 waiting on a challenger), 2 ready, 3 fight, 4 break,
     * 5 done, 6 being set up, 7 the line forming (king of the hill; waitSecs to the start). you: 1 if you're
     * aka, 2 if ao, 0 watching. A call (seq changes for each new one): kanji, romaji and a line under it; side 1
     * aka, 2 ao, 3 a foul, 0 the referee's own; minor calls (no score) flash small. mode: which kind of bout;
     * akaHp/aoHp: health, percent; line: who's next (king of the hill), names by commas.
     */
    public record Bout(int phase, String aka, String ao, int akaScore, int aoScore, int akaFouls, int aoFouls, int left, int you,
                       int seq, String kanji, String romaji, String sub, int side, boolean minor, int waitSecs,
                       int mode, int akaHp, int aoHp, String line) implements CustomPayload {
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
            b.writeVarInt(v.mode);
            b.writeVarInt(v.akaHp);
            b.writeVarInt(v.aoHp);
            b.writeString(v.line);
        }, b -> new Bout(b.readVarInt(), b.readString(), b.readString(), b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readVarInt(),
            b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readString(), b.readString(), b.readString(), b.readVarInt(), b.readBoolean(), b.readVarInt(),
            b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readString()));

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    /** To the first one on the mat: choose the bout (open), or the choice is gone (closed). */
    public record Setup(boolean open) implements CustomPayload {
        public static final Id<Setup> ID = new Id<>(Identifier.of(KataMod.ID, "bout_setup"));
        public static final PacketCodec<RegistryByteBuf, Setup> CODEC = PacketCodec.of((v, b) -> b.writeBoolean(v.open), b -> new Setup(b.readBoolean()));

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    /** The choice: mode (or -1, stepping aside), and the opponent (0 people: a challenger, or others lining up; 1 bots). */
    public record Choose(int mode, int bots) implements CustomPayload {
        public static final Id<Choose> ID = new Id<>(Identifier.of(KataMod.ID, "bout_choose"));
        public static final PacketCodec<RegistryByteBuf, Choose> CODEC = PacketCodec.of((v, b) -> {
            b.writeVarInt(v.mode);
            b.writeVarInt(v.bots);
        }, b -> new Choose(b.readVarInt(), b.readVarInt()));

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    static void register() {
        PayloadTypeRegistry.playS2C().register(Bout.ID, Bout.CODEC);
        PayloadTypeRegistry.playS2C().register(Setup.ID, Setup.CODEC);
        PayloadTypeRegistry.playC2S().register(Choose.ID, Choose.CODEC);
    }
}
