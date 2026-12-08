package net.kroia.banksystem.integration.computercraft.drawing;

import io.netty.buffer.Unpooled;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/** The frame a display shows: the draw calls of one render(), in drawing order. Immutable; the empty frame clears the drawing. */
public record DrawFrame(List<DrawCall> calls) {

    public static final DrawFrame EMPTY = new DrawFrame(List.of());
    /** Hard cap when decoding, far above any configurable limit, so a corrupt tag cannot allocate without bound. */
    private static final int MAX_DECODED_CALLS = 65_536;
    private static final String TAG_KEY = "drawFrame";

    public DrawFrame {
        calls = List.copyOf(calls);
    }

    public boolean isEmpty() {
        return calls.isEmpty();
    }

    public byte[] toBytes() {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        buf.writeVarInt(calls.size());
        for (DrawCall call : calls)
            call.encode(buf);
        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        return bytes;
    }

    /** @throws IllegalArgumentException when the bytes are not a valid frame */
    public static DrawFrame fromBytes(byte[] bytes) {
        try {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_DECODED_CALLS)
                throw new IllegalArgumentException("bad draw call count " + count);
            List<DrawCall> calls = new ArrayList<>(count);
            for (int i = 0; i < count; i++)
                calls.add(DrawCall.decode(buf));
            return new DrawFrame(calls);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid draw frame: " + e.getMessage(), e);
        }
    }

    /** Writes the frame into {@code tag} (nothing for the empty frame). */
    public void save(CompoundTag tag) {
        if (!isEmpty())
            tag.put(TAG_KEY, new ByteArrayTag(toBytes()));
    }

    /** The frame saved in {@code tag}; empty when there is none or it is unreadable. */
    public static DrawFrame load(CompoundTag tag) {
        if (tag.get(TAG_KEY) instanceof ByteArrayTag bytes) {
            try {
                return fromBytes(bytes.getAsByteArray());
            } catch (IllegalArgumentException e) {
                return EMPTY;
            }
        }
        return EMPTY;
    }
}
