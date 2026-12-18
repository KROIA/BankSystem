package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.networking.general.PaymentRequest.CardLimitView;
import net.kroia.modutilities.gui.elements.Frame;

import java.util.List;

/**
 * BS-330 C4: usage bar of a credit card. Empty = nothing used, full = limit reached. A dark track with a filled
 * child; the fill is green, amber from 70 %, red at 100 %. {@link #tipX()} is where the fill ends (relative to the
 * bar), so a label can follow it.
 */
public class CardUsageBar extends Frame {
    private static final int TRACK_COLOR = 0xFF1E1E1E;
    private static final int OUTLINE_COLOR = 0xFF555555;
    private static final int PREVIEW_COLOR = 0xFF9BD79E; // lighter green: where the bar lands after a pending payment
    private final Frame preview = new Frame();
    private final Frame fill = new Frame();
    private float ratio = 0f;
    private float previewRatio = 0f;

    public CardUsageBar() {
        setBackgroundColor(TRACK_COLOR);
        setEnableBackground(true);
        setOutlineColor(OUTLINE_COLOR);
        setEnableOutline(true);
        preview.setBackgroundColor(PREVIEW_COLOR);
        preview.setEnableBackground(true);
        preview.setEnableOutline(false);
        addChild(preview); // behind the fill: only the part beyond the fill shows
        fill.setEnableBackground(true);
        fill.setEnableOutline(false);
        addChild(fill);
        setRatio(0f);
    }

    /** 0..1; values outside are clamped. */
    public void setRatio(float r) {
        ratio = Float.isNaN(r) ? 0f : Math.max(0f, Math.min(1f, r));
        fill.setBackgroundColor(ratio >= 1f ? 0xFFD94040 : ratio >= 0.7f ? 0xFFE0A030 : 0xFF4CAF50);
        layoutChanged();
    }

    /** Where the bar will end after the pending payment (0..1, clamped); 0 = no preview. */
    public void setPreviewRatio(float r) {
        previewRatio = Float.isNaN(r) ? 0f : Math.max(0f, Math.min(1f, r));
        layoutChanged();
    }

    public float getRatio() { return ratio; }

    /** X of the end of the filled part, relative to this bar's left edge. */
    public int tipX() {
        return 1 + Math.round((getWidth() - 2) * ratio);
    }

    @Override
    protected void layoutChanged() {
        if (fill == null) return; // called from the super constructor
        preview.setBounds(1, 1, Math.round(Math.max(0, getWidth() - 2) * previewRatio), Math.max(0, getHeight() - 2));
        fill.setBounds(1, 1, Math.round(Math.max(0, getWidth() - 2) * ratio), Math.max(0, getHeight() - 2));
    }

    /** used / limit of one limit (0 when the limit is not positive). */
    public static float ratioOf(CardLimitView l) {
        return l.limit() <= 0 ? 0f : (float) ((double) l.used() / l.limit());
    }

    /**
     * The one ratio a card is summarised by: the item closest to its limit. Amounts of different items cannot be
     * added up (diamonds and money), and the most used item is the one that decides when a payment is refused.
     */
    public static float maxRatio(List<CardLimitView> limits) {
        float max = 0f;
        for (CardLimitView l : limits) max = Math.max(max, ratioOf(l));
        return max;
    }
}
