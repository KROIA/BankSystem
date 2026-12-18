package net.kroia.banksystem.banking.company;

import net.kroia.modutilities.NbtCompat;
import net.kroia.modutilities.layered.ItemLayer;
import net.kroia.modutilities.layered.LayeredLook;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * Value type for a Company's share visuals (BS-328): the layered look of ModUtilities (up to
 * {@link LayeredLook#MAX_LAYERS} layers plus the card colour) with the display name and description.
 *
 * <p>Looks created before BS-328 had two fixed layers (background and foreground symbol, each with a tint) and a card
 * colour. They are converted on load, see {@link #fromLegacy}: background becomes layer 1 (full size), foreground
 * layer 2 (half size, centered), the card colour the card tint. {@link #getBgLayer()}/{@link #getFgLayer()} are
 * read-only views of layers 1 and 2 for code that still thinks in two layers (the public API).
 */
public final class ShareVisuals {

    /** Namespace of BankSystem's share symbols; legacy ids had no namespace. */
    public static final String SYMBOL_NAMESPACE = "banksystem";

    /** A single visual layer view: a symbol id (may be empty) and an ARGB tint. */
    public record ShareLayer(String symbolId, int tint) {
        public static final ShareLayer EMPTY = new ShareLayer("", 0xFFFFFFFF);
    }

    public static final ShareVisuals EMPTY = new ShareVisuals(LayeredLook.EMPTY, "", "");

    private final LayeredLook look;
    private final String displayName;
    private final String description;

    public ShareVisuals(LayeredLook look, String displayName, String description) {
        this.look = look != null ? look : LayeredLook.EMPTY;
        this.displayName = displayName == null ? "" : displayName;
        this.description = description == null ? "" : description;
    }

    /** Two-layer constructor (pre BS-328 shape); converts through {@link #fromLegacy}. */
    public ShareVisuals(ShareLayer bgLayer, ShareLayer fgLayer, int baseTint,
                        String displayName, String description) {
        this(legacyLook(bgLayer, fgLayer, baseTint), displayName, description);
    }

    public ShareVisuals(ShareLayer bgLayer, ShareLayer fgLayer, String displayName, String description) {
        this(bgLayer, fgLayer, 0xFFFFFFFF, displayName, description);
    }

    public LayeredLook getLook() { return look; }
    public String getDisplayName() { return displayName; }
    public String getDescription() { return description; }
    /** ARGB card colour (opaque). */
    public int getBaseTint() { return look.cardTint(); }

    /** View of layer 1: symbol id without the {@code banksystem:} prefix; empty for a missing or game item layer. */
    public ShareLayer getBgLayer() { return view(0); }
    /** View of layer 2, like {@link #getBgLayer()}. */
    public ShareLayer getFgLayer() { return view(1); }

    /** Legacy compat: the foreground layer's symbol id. */
    public String getIconPresetId() { return getFgLayer().symbolId(); }
    /** Legacy compat: the background layer's tint. */
    public int getTint() { return getBgLayer().tint(); }

    private ShareLayer view(int index) {
        if (index >= look.layers().size()) return ShareLayer.EMPTY;
        ItemLayer l = look.layers().get(index);
        return new ShareLayer(stripNamespace(l.item().isEmpty() ? l.symbol() : ""), l.tint());
    }

    /** {@code banksystem:leaf} to {@code leaf}; ids of other namespaces stay unchanged. */
    public static String stripNamespace(String id) {
        return id != null && id.startsWith(SYMBOL_NAMESPACE + ":") ? id.substring(SYMBOL_NAMESPACE.length() + 1) : (id == null ? "" : id);
    }

    /** {@code leaf} to {@code banksystem:leaf}; empty and namespaced ids stay unchanged. */
    public static String addNamespace(String id) {
        return id == null || id.isEmpty() || id.indexOf(':') >= 0 ? (id == null ? "" : id) : SYMBOL_NAMESPACE + ":" + id;
    }

    private static LayeredLook legacyLook(ShareLayer bg, ShareLayer fg, int baseTint) {
        ShareLayer b = bg != null ? bg : ShareLayer.EMPTY, f = fg != null ? fg : ShareLayer.EMPTY;
        return fromLegacy(b.symbolId(), b.tint(), f.symbolId(), f.tint(), baseTint);
    }

    /**
     * Converts the old two-layer visuals. Background: layer 1, full size; foreground: layer 2, half size, centered
     * (the same placement the old renderer used). An empty background stays an empty placeholder layer so the
     * foreground keeps its place; trailing empty layers are dropped. Unknown symbol ids are kept (they drew nothing
     * before and draw nothing now).
     */
    public static LayeredLook fromLegacy(String bgId, int bgTint, String fgId, int fgTint, int baseTint) {
        List<ItemLayer> layers = new ArrayList<>(2);
        layers.add(new ItemLayer(addNamespace(bgId), bgTint));
        layers.add(new ItemLayer(addNamespace(fgId), "", fgTint, true, ItemLayer.SLOT_CENTER));
        while (!layers.isEmpty() && layers.get(layers.size() - 1).isEmpty()) layers.remove(layers.size() - 1);
        return new LayeredLook(layers, (baseTint & 0xFF000000) == 0 ? baseTint | 0xFF000000 : baseTint);
    }

    /** Network form of a look: its persistent codec as NBT (bounded: 4 layers, 64 character ids). */
    public static void writeLook(FriendlyByteBuf buf, LayeredLook look) {
        // readNbt accepts only a compound, but the codec writes a white-card look as a plain list: wrap it.
        CompoundTag wrap = new CompoundTag();
        wrap.put("l", LayeredLook.CODEC.encodeStart(NbtOps.INSTANCE, look != null ? look : LayeredLook.EMPTY)
                .result().orElseGet(net.minecraft.nbt.ListTag::new));
        buf.writeNbt(wrap);
    }

    /** Reads {@link #writeLook}; an unreadable look gives {@link LayeredLook#EMPTY}. */
    public static LayeredLook readLook(FriendlyByteBuf buf) {
        CompoundTag wrap = buf.readNbt();
        Tag t = wrap == null ? null : wrap.get("l");
        return t == null ? LayeredLook.EMPTY : LayeredLook.CODEC.parse(NbtOps.INSTANCE, t).result().orElse(LayeredLook.EMPTY);
    }

    /** Writes the look under {@code look}; the old bg/fg keys are no longer written (they are read on load only). */
    public void save(CompoundTag tag) {
        LayeredLook.CODEC.encodeStart(NbtOps.INSTANCE, look).result().ifPresent(t -> tag.put("look", t));
        tag.putString("displayName", displayName);
        tag.putString("description", description);
    }

    public static ShareVisuals load(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return EMPTY;
        }
        String name = tag.contains("displayName") ? NbtCompat.getString(tag, "displayName") : "";
        String desc = tag.contains("description") ? NbtCompat.getString(tag, "description") : "";
        int baseTint = tag.contains("baseTint") ? NbtCompat.getInt(tag, "baseTint") : 0xFFFFFFFF;
        Tag lookTag = tag.get("look");
        if (lookTag != null) {
            LayeredLook l = LayeredLook.CODEC.parse(NbtOps.INSTANCE, lookTag).result().orElse(LayeredLook.EMPTY);
            return new ShareVisuals(l, name, desc);
        }
        if (tag.contains("bgSymbolId")) {
            // Two-layer format (v2.1.0 .. v2.3.x).
            return new ShareVisuals(fromLegacy(
                    NbtCompat.getString(tag, "bgSymbolId"),
                    tag.contains("bgTint") ? NbtCompat.getInt(tag, "bgTint") : 0xFFFFFFFF,
                    tag.contains("fgSymbolId") ? NbtCompat.getString(tag, "fgSymbolId") : "",
                    tag.contains("fgTint") ? NbtCompat.getInt(tag, "fgTint") : 0xFFFFFFFF,
                    baseTint), name, desc);
        }
        // Legacy single-layer format: iconPresetId/tint was the foreground, no background.
        return new ShareVisuals(fromLegacy("", 0xFFFFFFFF,
                tag.contains("iconPresetId") ? NbtCompat.getString(tag, "iconPresetId") : "",
                tag.contains("tint") ? NbtCompat.getInt(tag, "tint") : 0xFFFFFFFF,
                baseTint), name, desc);
    }
}
