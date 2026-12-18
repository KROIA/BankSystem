package net.kroia.banksystem.api.company;

import net.kroia.modutilities.layered.ItemLayer;
import net.kroia.modutilities.layered.LayeredLook;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Task #50 (v2.1.0) / v2.1.0 two-layer — public read-only value type for per-company
 * share visuals + supply. Consumed by external mods (e.g. StockMarket) via
 * {@link IBankSystemVisualLookup#getShareVisuals(net.kroia.banksystem.util.ItemID)}.
 *
 * <p>Since 2.4.0 a share look is a {@link LayeredLook} (up to {@link LayeredLook#MAX_LAYERS} layers, symbol or game
 * item layers, plus the card colour): see {@link #look()}. {@link #bgSymbolId()}/{@link #bgTint()} are the first
 * layer and {@link #fgSymbolId()}/{@link #fgTint()} the second layer, kept so existing readers stay valid. Their
 * symbol ids have no namespace ({@code leaf}, not {@code banksystem:leaf}) and are empty for a missing layer or a
 * game item layer.
 */
public final class ShareVisuals {

    private final String bgSymbolId;
    private final int bgTint;
    private final String fgSymbolId;
    private final int fgTint;
    private final Component displayName;
    private final Component description;
    private final long totalSharesIssued;
    private final long maxSupply;
    private final LayeredLook look;

    /** Full look constructor (BankSystem 2.4.0). The bg/fg values are derived from layers 1 and 2. */
    public ShareVisuals(LayeredLook look, Component displayName, Component description,
                        long totalSharesIssued, long maxSupply) {
        this.look = look == null ? LayeredLook.EMPTY : look;
        List<ItemLayer> l = this.look.layers();
        ItemLayer bg = l.size() > 0 ? l.get(0) : null, fg = l.size() > 1 ? l.get(1) : null;
        this.bgSymbolId = symbolOf(bg);
        this.bgTint = bg != null ? bg.tint() : 0xFFFFFFFF;
        this.fgSymbolId = symbolOf(fg);
        this.fgTint = fg != null ? fg.tint() : 0xFFFFFFFF;
        this.displayName = displayName == null ? Component.empty() : displayName;
        this.description = description == null ? Component.empty() : description;
        this.totalSharesIssued = totalSharesIssued;
        this.maxSupply = maxSupply;
    }

    private static String symbolOf(ItemLayer layer) {
        if (layer == null || !layer.item().isEmpty()) return "";
        String s = layer.symbol();
        return s.startsWith("banksystem:") ? s.substring("banksystem:".length()) : s;
    }

    /** Two-layer constructor (before 2.4.0), kept for source compatibility; builds the look from bg/fg with the same placement as before. */
    public ShareVisuals(String bgSymbolId, int bgTint,
                        String fgSymbolId, int fgTint,
                        Component displayName,
                        Component description,
                        long totalSharesIssued,
                        long maxSupply) {
        this(net.kroia.banksystem.banking.company.ShareVisuals.fromLegacy(bgSymbolId, bgTint, fgSymbolId, fgTint, 0xFFFFFFFF),
                displayName, description, totalSharesIssued, maxSupply);
    }

    /** The full look: layers (bottom first) and card tint. */
    public LayeredLook look() { return look; }

    /** Background layer symbol id; empty when unset. */
    public String bgSymbolId() { return bgSymbolId; }
    /** Background layer ARGB tint. */
    public int bgTint() { return bgTint; }
    /** Foreground layer symbol id; empty when unset. */
    public String fgSymbolId() { return fgSymbolId; }
    /** Foreground layer ARGB tint. */
    public int fgTint() { return fgTint; }

    /** Human-readable company name; {@link Component#empty()} when unset. */
    public Component displayName() { return displayName; }
    /** Company description; {@link Component#empty()} when unset. */
    public Component description() { return description; }
    /** Current outstanding share count. */
    public long totalSharesIssued() { return totalSharesIssued; }
    /** Immutable cap set at company creation; {@code 0} means unlimited. */
    public long maxSupply() { return maxSupply; }
}
