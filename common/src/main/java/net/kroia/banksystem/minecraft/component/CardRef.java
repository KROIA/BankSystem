package net.kroia.banksystem.minecraft.component;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * BS-330: what a stamped credit card carries. The card data itself (limits, users, usage) lives in
 * the account's {@code CardSpec} list; the card only points at it.
 * <p>
 * Linked cards are several physical cards with the same {@code (accountNr, cardId)}. {@code tint}
 * is only a fallback copy of the card record's tint (0xRRGGBB): every copy shows the record's color live (BS-348).
 * <p>
 * Stripped by {@code VolatileItemComponents.normalize}: every stamped card has the same ItemID.
 */
public record CardRef(int accountNr, int cardId, int tint) {

    public static final Codec<CardRef> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.fieldOf("account").forGetter(CardRef::accountNr),
            Codec.INT.fieldOf("card").forGetter(CardRef::cardId),
            Codec.INT.fieldOf("tint").forGetter(CardRef::tint)
    ).apply(i, CardRef::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, CardRef> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.INT, CardRef::accountNr,
            ByteBufCodecs.INT, CardRef::cardId,
            ByteBufCodecs.INT, CardRef::tint,
            CardRef::new);
}
