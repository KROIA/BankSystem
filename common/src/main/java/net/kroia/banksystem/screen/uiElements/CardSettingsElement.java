package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemDisplayName;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.EmptyButton;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.ItemSelectionScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * BS-344: the settings of one credit card (name, tint, reset period, users, per-item limits, only-listed), shared by
 * the card stamper form and the card settings screen of /bank manage. It only holds and edits the values; the
 * screens pick the account / card, send the request and show its result.
 */
public class CardSettingsElement extends GuiElement {
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".card_stamper.";
    /** The swatches of the layered look editor (share design), so cards and shares offer one colour set. */
    public static final int[] PALETTE = java.util.Arrays.stream(
            net.kroia.modutilities.layered.client.LayeredLookEditor.palette()).map(c -> c & 0xFFFFFF).toArray();
    private static final long[] PERIODS = {CardSpec.PERIOD_NEVER, CardSpec.PERIOD_HOUR, CardSpec.PERIOD_DAY,
            CardSpec.PERIOD_WEEK, CardSpec.PERIOD_MONTH};
    private static final String[] PERIOD_KEYS = {"period_never", "period_hour", "period_day", "period_week", "period_month"};

    private static String t(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

    /** Free space in front of the icon or name of a list row. */
    private static final int ROW_PADDING = BankSystemGuiElement.padding;

    private final Screen host;
    private final Consumer<String> onError;
    private final Runnable relayout;

    private final Label nameLabel = new Label(t("name"));
    private final TextBox nameBox = new TextBox();
    private final Label tintLabel = new Label(t("tint"));
    private final EmptyButton[] swatches = new EmptyButton[PALETTE.length];
    private final Label periodLabel = new Label(t("period"));
    private final Button[] periodButtons = new Button[PERIODS.length];
    private final Label usersLabel = new Label(t("users"));
    private final VerticalListView userList = newList();
    private final Label limitsLabel = new Label(t("limits"));
    private final Button addItemButton = new Button(t("add_item"), this::onAddItem);
    private final CheckBox onlyListedBox = new CheckBox(t("only_listed"));
    private final VerticalListView limitList = newList();
    private final Label emptyHint = new Label(t("only_listed_empty")); // in limitList while the card could pay nothing

    private int tint = PALETTE[0];
    private int periodIdx = 0;
    private boolean enabled = true;
    private final Map<UUID, CheckBox> userBoxes = new LinkedHashMap<>();
    private final List<LimitRow> limitRows = new ArrayList<>();
    private State clean;

    /** Everything the form holds, for "are there unsaved edits?". */
    public record State(String name, int tint, int periodIdx, boolean enabled, boolean onlyListed, Set<UUID> users,
                        List<Limit> limits) {}

    /** One limit row as typed. */
    public record Limit(ItemID item, String amount) {}

    /**
     * @param host     the screen that shows this element (parent of the item picker)
     * @param onError  receives a message when the form cannot be turned into a request
     * @param relayout asks the host to lay out again (after rows were added or removed)
     */
    public CardSettingsElement(Screen host, Consumer<String> onError, Runnable relayout) {
        this.host = host;
        this.onError = onError;
        this.relayout = relayout;
        nameBox.setId("card_name");
        nameBox.setMaxChars(net.kroia.banksystem.banking.payment.PaymentService.MAX_CARD_NAME);
        nameBox.setText("");
        onlyListedBox.setId("card_only_listed");
        emptyHint.setId("card_empty_hint");
        onlyListedBox.setChecked(true);
        onlyListedBox.setOnStateChanged(v -> { refreshEmptyHint(); relayout.run(); });
        onlyListedBox.setHoverTooltipSupplier(() -> t("only_listed_tooltip"));
        addItemButton.setId("card_add_item");
        for (int i = 0; i < PALETTE.length; i++) {
            final int color = PALETTE[i];
            swatches[i] = new EmptyButton(() -> { tint = color; refreshSwatches(); });
            swatches[i].setHoverTooltipSupplier(() -> String.format("#%06X", color));
        }
        for (int i = 0; i < PERIODS.length; i++) {
            final int idx = i;
            periodButtons[i] = new Button(t(PERIOD_KEYS[i]), () -> { periodIdx = idx; refreshPeriods(); });
        }
        usersLabel.setHoverTooltipSupplier(() -> t("users_tooltip"));
        limitsLabel.setHoverTooltipSupplier(() -> t("limits_tooltip"));
        periodLabel.setHoverTooltipSupplier(() -> t("period_tooltip"));
        for (GuiElement e : new GuiElement[]{nameLabel, nameBox, tintLabel, periodLabel, usersLabel, userList, limitsLabel,
                addItemButton, onlyListedBox, limitList})
            addChild(e);
        for (EmptyButton b : swatches) addChild(b);
        for (Button b : periodButtons) addChild(b);
        refreshSwatches();
        refreshPeriods();
        refreshEmptyHint();
        markClean();
    }

    private static VerticalListView newList() {
        VerticalListView v = new VerticalListView();
        LayoutGrid l = new LayoutGrid();
        l.columns = 1; l.spacing = 1; l.padding = 0;
        l.stretchX = true; l.stretchY = false;
        l.alignment = GuiElement.Alignment.TOP;
        v.setLayout(l);
        return v;
    }

    // ---- values -------------------------------------------------------------------------------------------------

    public int tint() { return tint & 0xFFFFFF; }

    public void setTint(int t) {
        tint = t & 0xFFFFFF;
        refreshSwatches();
    }

    public String cardName() { return nameBox.getText().trim(); }

    // ---- unsaved edits ------------------------------------------------------------------------------------------

    public State state() {
        List<Limit> limits = new ArrayList<>();
        for (LimitRow r : limitRows) limits.add(new Limit(r.item, r.amountBox.getText()));
        return new State(nameBox.getText(), tint(), periodIdx, enabled, onlyListedBox.isChecked(), checkedUsers(), limits);
    }

    private Set<UUID> checkedUsers() {
        Set<UUID> users = new HashSet<>();
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet()) if (e.getValue().isChecked()) users.add(e.getKey());
        return users;
    }

    public void markClean() { clean = state(); }

    /** For a save that was answered later: {@code saved} is what was sent. */
    public void markClean(State saved) { clean = saved; }

    /** The member list was replaced: only the checked users count as unchanged, the other edits stay. */
    public void markUsersClean() {
        clean = new State(clean.name(), clean.tint(), clean.periodIdx(), clean.enabled(), clean.onlyListed(), checkedUsers(), clean.limits());
    }

    public boolean isDirty() { return !state().equals(clean); }

    public State cleanState() { return clean; }

    /** Back to the last clean state. */
    public void revert() {
        enabled = clean.enabled();
        onlyListedBox.setChecked(clean.onlyListed());
        nameBox.setText(clean.name());
        setTint(clean.tint());
        periodIdx = clean.periodIdx();
        refreshPeriods();
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet()) e.getValue().setChecked(clean.users().contains(e.getKey()));
        limitRows.clear();
        limitList.removeChilds();
        for (Limit l : clean.limits()) addLimit(l.item(), 0).amountBox.setText(l.amount());
        refreshEmptyHint();
    }

    /** The form as a request payload; null (after {@code onError}) when a limit amount is unreadable. */
    public PaymentRequest.CardEdit toEdit() {
        List<CardSpec.ItemLimit> limits = new ArrayList<>();
        for (LimitRow r : limitRows) {
            long raw = MoneyFormat.parseToRaw(r.amountBox.getText());
            if (raw <= 0) {
                onError.accept(t("bad_limit") + " " + ItemDisplayName.of(r.item));
                return null;
            }
            limits.add(new CardSpec.ItemLimit(r.item, raw, 0L));
        }
        List<UUID> users = new ArrayList<>();
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet())
            if (e.getValue().isChecked()) users.add(e.getKey());
        return new PaymentRequest.CardEdit(cardName(), tint(), enabled, users, limits, PERIODS[periodIdx], onlyListedBox.isChecked());
    }

    /** Replaces the user check boxes by the members; checked ones stay checked when {@code keepChecked}, else only {@code self}. */
    public void setMembers(Map<UUID, String> members, boolean keepChecked, UUID self) {
        Set<UUID> keep = new HashSet<>();
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet()) if (e.getValue().isChecked()) keep.add(e.getKey());
        userBoxes.clear();
        userList.removeChilds();
        for (Map.Entry<UUID, String> m : members.entrySet()) {
            CheckBox c = new UserRow(m.getValue());
            c.setId("card_user_" + m.getKey());
            c.setHeight(15);
            c.setChecked(keepChecked ? keep.contains(m.getKey()) : m.getKey().equals(self));
            userBoxes.put(m.getKey(), c);
            userList.addChild(c);
        }
    }

    public void setSelfChecked(UUID self, boolean v) {
        CheckBox c = userBoxes.get(self);
        if (c != null) c.setChecked(v);
    }

    /** Back to the defaults of a new card (tint stays). */
    public void reset(UUID self) {
        enabled = true;
        onlyListedBox.setChecked(true);
        nameBox.setText("");
        periodIdx = 0;
        refreshPeriods();
        for (CheckBox c : userBoxes.values()) c.setChecked(false);
        setSelfChecked(self, true);
        limitRows.clear();
        limitList.removeChilds();
        refreshEmptyHint();
    }

    /** Puts an existing card into the form; {@code tintToUse} is the colour the palette shows. */
    public void apply(PaymentRequest.CardView c, int tintToUse) {
        enabled = c.enabled();
        onlyListedBox.setChecked(c.onlyListed());
        nameBox.setText(c.name());
        setTint(tintToUse);
        periodIdx = 0;
        for (int i = 0; i < PERIODS.length; i++) if (PERIODS[i] == c.periodMs()) periodIdx = i;
        refreshPeriods();
        Set<UUID> users = new HashSet<>();
        for (PaymentRequest.CardUser u : c.users()) users.add(u.uuid());
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet()) e.getValue().setChecked(users.contains(e.getKey()));
        limitRows.clear();
        limitList.removeChilds();
        for (PaymentRequest.CardLimitView l : c.limits()) addLimit(l.item(), l.limit());
        refreshEmptyHint();
    }

    /** Number of rows the user list wants (for the host's sizing). */
    public int memberCount() { return userBoxes.size(); }

    // ---- limits -------------------------------------------------------------------------------------------------

    private void onAddItem() {
        ItemSelectionScreen picker = new ItemSelectionScreen(host, stack -> {
            ItemID id = ItemID.of(stack);
            if (id.getShort() == ItemID.INVALID_ID.getShort()) { onError.accept(t("bad_item")); return; }
            for (LimitRow r : limitRows) if (r.item.equals(id)) return;
            addLimit(id, BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
            relayout.run();
        });
        picker.sortItems();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(picker);
    }

    private LimitRow addLimit(ItemID id, long raw) {
        LimitRow row = new LimitRow(id, raw);
        limitRows.add(row);
        limitList.addChild(row);
        refreshEmptyHint();
        return row;
    }

    /** "Only listed items" with an empty list: the card can pay nothing, so say it in the empty list. */
    private void refreshEmptyHint() {
        limitList.removeChild(emptyHint);
        if (onlyListedBox.isChecked() && limitRows.isEmpty()) limitList.addChild(emptyHint);
    }

    private static class UserRow extends CheckBox {
        UserRow(String name) {
            super(name);
        }

        @Override
        protected void layoutChanged() {
            super.layoutChanged();
            GuiElement name = getRenderedChilds().get(0);
            name.setBounds(ROW_PADDING, name.getTop(), Math.max(0, name.getRight() - ROW_PADDING), name.getHeight());
        }
    }

    private class LimitRow extends GuiElement {
        final ItemID item;
        final ItemView icon;
        final Label name;
        final TextBox amountBox = new TextBox();
        final Button remove;

        LimitRow(ItemID item, long raw) {
            super();
            this.item = item;
            setHeight(20);
            icon = new ItemView(item.getStack());
            icon.setShowCount(false);
            name = new Label(ItemDisplayName.of(item));
            name.setEllipsisEnabled(true);
            amountBox.setId("card_limit_" + limitRows.size());
            amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
            amountBox.setText(BankAccountManagementItem.formatAmount(item, raw).replace("'", "")); // parseToRaw reads it back
            amountBox.setHoverTooltipSupplier(() -> t("limit_tooltip"));
            remove = new Button("X", () -> {
                limitRows.remove(this);
                limitList.removeChild(this);
                refreshEmptyHint();
                relayout.run();
            });
            remove.setHoverTooltipSupplier(() -> t("remove"));
            addChild(icon);
            addChild(name);
            addChild(amountBox);
            addChild(remove);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int rw = getHeight();
            remove.setBounds(getWidth() - rw, 0, rw, getHeight());
            amountBox.setBounds(remove.getLeft() - 2 - 70, 0, 70, getHeight());
            icon.setBounds(ROW_PADDING, 2, 16, 16);
            name.setBounds(icon.getRight() + 2, 0, Math.max(0, amountBox.getLeft() - icon.getRight() - 4), getHeight());
        }
    }

    // ---- look ---------------------------------------------------------------------------------------------------

    private void refreshSwatches() {
        for (int i = 0; i < swatches.length; i++) {
            boolean sel = PALETTE[i] == (tint & 0xFFFFFF);
            BankSystemGuiScreen.setButtonColor(swatches[i], 0xFF000000 | PALETTE[i]);
            swatches[i].setOutlineColor(sel ? 0xFFFFFFFF : 0xFF000000);
        }
    }

    private void refreshPeriods() {
        for (int i = 0; i < periodButtons.length; i++) BankSystemGuiScreen.setButtonColor(periodButtons[i], i == periodIdx ? GuiColors.SELECTED : 0);
    }

    private int bw(Button b) {
        return getTextWidth(b.getText()) + 12;
    }

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged() {
        if (limitList == null) return; // super constructor
        // BS-398: in a low window the rows get lower until one limit row (20 + frame) fits below them
        for (int h = 20; layoutRows(h) + 24 > getHeight() && h > 12; ) h--;
    }

    /** Lays everything out with rows of this height; returns where the limits list starts. */
    private int layoutRows(int rowH) {
        int sp = Math.max(1, BankSystemGuiElement.spacing - (20 - rowH));
        int rw = getWidth();
        int left = BankSystemGuiElement.padding, right = rw - left; // the two lists use the full width instead
        int y = Math.max(2, sp);
        // one label column, as wide as the longest of its labels
        int labelW = Math.max(getTextWidth(nameLabel.getText()),
                Math.max(getTextWidth(tintLabel.getText()), getTextWidth(periodLabel.getText()))) + 4;
        int fx = left + labelW + sp;
        nameLabel.setBounds(left, y, labelW, rowH);
        nameBox.setBounds(fx, y, Math.min(right - fx, 220), rowH);
        y += rowH + sp;
        tintLabel.setBounds(left, y, labelW, rowH);
        // as big as one line allows, or two lines in the same row height when that gives bigger ones
        int oneLine = (right - fx + 2) / swatches.length - 2;
        int sz = Math.min(Math.min(14, rowH), Math.max(oneLine, (rowH - 4) / 2));
        int perLine = sz <= oneLine ? swatches.length : Math.max(1, (right - fx + 2) / (sz + 2));
        for (int i = 0; i < swatches.length; i++)
            swatches[i].setBounds(fx + i % perLine * (sz + 2), y + (sz <= oneLine ? (rowH - sz) / 2 : 1) + i / perLine * (sz + 2), sz, sz);
        y += rowH + sp;
        periodLabel.setBounds(left, y, labelW, rowH);
        // narrow: first tighter buttons, then their own line(s) under the label
        int textW = 0;
        for (Button b : periodButtons) textW += getTextWidth(b.getText());
        int n = periodButtons.length;
        boolean wide = fx + textW + n * 12 + (n - 1) * sp <= right;
        int pad = wide ? 12 : 4, gap = wide ? sp : 2;
        int px = fx;
        if (fx + textW + n * pad + (n - 1) * gap > right) {
            px = left;
            y += rowH + gap;
        }
        for (Button b : periodButtons) {
            int w = getTextWidth(b.getText()) + pad;
            if (px > left && px + w > right) {
                px = left;
                y += rowH + gap;
            }
            b.setBounds(px, y, w, rowH);
            px = b.getRight() + gap;
        }
        y += rowH + sp;
        usersLabel.setBounds(left, y, right - left, Math.min(rowH, Label.DEFAULT_HEIGHT));
        int userH = Math.min(Math.max(1, userBoxes.size()) * 15 + 4, (getHeight() + rowH + sp - y) / 4 + 10);
        // at least two rows (2 * 15 + 4); the limits list below gives up the space (it takes the remainder)
        userList.setBounds(0, usersLabel.getBottom() + 2, rw, Math.max(2 * 15 + 4, userH));
        y = userList.getBottom() + sp;
        int limW = getTextWidth(limitsLabel.getText()) + 4;
        limitsLabel.setBounds(left, y, limW, rowH);
        addItemButton.setBounds(left + limW + 4, y, bw(addItemButton) + 10, rowH);
        int obx = addItemButton.getRight() + sp * 2;
        if (obx + onlyListedBox.getTextWidth(onlyListedBox.getText()) + 24 > right) {
            obx = left;
            y += rowH + sp;
        }
        onlyListedBox.setBounds(obx, y, Math.max(0, right - obx), rowH);
        y += rowH + sp;
        limitList.setBounds(0, y, rw, Math.max(0, getHeight() - y));
        return y;
    }
}
