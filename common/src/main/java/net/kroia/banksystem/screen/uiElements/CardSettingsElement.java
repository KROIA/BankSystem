package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemDisplayName;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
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
    private static final int SELECTED_COLOR = 0xFF3A7BD5;
    public static final int[] PALETTE = {0xFFFFFF, 0xD8D8D8, 0x808080, 0x1D1D21, 0x835432, 0xB02E26, 0xF9801D, 0xFED83D,
            0x80C71F, 0x5E7C16, 0x169C9C, 0x3AB3DA, 0x3C44AA, 0x8932B8, 0xC74EBD, 0xF38BAA};
    private static final long[] PERIODS = {CardSpec.PERIOD_NEVER, CardSpec.PERIOD_HOUR, CardSpec.PERIOD_DAY,
            CardSpec.PERIOD_WEEK, CardSpec.PERIOD_MONTH};
    private static final String[] PERIOD_KEYS = {"period_never", "period_hour", "period_day", "period_week", "period_month"};

    private static String t(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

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
            CheckBox c = new CheckBox(m.getValue());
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

    private void addLimit(ItemID id, long raw) {
        LimitRow row = new LimitRow(id, raw);
        limitRows.add(row);
        limitList.addChild(row);
        refreshEmptyHint();
    }

    /** "Only listed items" with an empty list: the card can pay nothing, so say it in the empty list. */
    private void refreshEmptyHint() {
        limitList.removeChild(emptyHint);
        if (onlyListedBox.isChecked() && limitRows.isEmpty()) limitList.addChild(emptyHint);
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
            amountBox.setText(String.format("%d.%02d", raw / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR,
                    raw % BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR));
            amountBox.setHoverTooltipSupplier(() -> t("limit_tooltip"));
            remove = new Button(t("remove"), () -> {
                limitRows.remove(this);
                limitList.removeChild(this);
                refreshEmptyHint();
                relayout.run();
            });
            addChild(icon);
            addChild(name);
            addChild(amountBox);
            addChild(remove);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int rw = remove.getTextWidth(remove.getText()) + 12;
            remove.setBounds(getWidth() - rw, 0, rw, getHeight());
            amountBox.setBounds(remove.getLeft() - 2 - 70, 0, 70, getHeight());
            icon.setBounds(0, 2, 16, 16);
            name.setBounds(18, 0, Math.max(0, amountBox.getLeft() - 20), getHeight());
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
        for (int i = 0; i < periodButtons.length; i++) BankSystemGuiScreen.setButtonColor(periodButtons[i], i == periodIdx ? SELECTED_COLOR : 0);
    }

    private int bw(Button b) {
        return getTextWidth(b.getText()) + 12;
    }

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged() {
        if (limitList == null) return; // super constructor
        int sp = 4, rowH = 18;
        int rw = getWidth();
        int y = 0;
        nameLabel.setBounds(0, y, 50, rowH);
        nameBox.setBounds(54, y, Math.min(rw - 54, 220), rowH);
        y += rowH + sp;
        tintLabel.setBounds(0, y, 50, rowH);
        int sz = 14;
        for (int i = 0; i < swatches.length; i++)
            swatches[i].setBounds(54 + i * (sz + 2), y + 2, sz, sz);
        y += rowH + sp;
        periodLabel.setBounds(0, y, 50, rowH);
        int px = 54;
        for (Button b : periodButtons) {
            b.setBounds(px, y, bw(b), rowH);
            px = b.getRight() + sp;
        }
        y += rowH + sp;
        usersLabel.setBounds(0, y, rw, Label.DEFAULT_HEIGHT);
        int userH = Math.min(Math.max(1, userBoxes.size()) * 15 + 4, (getHeight() + rowH + sp - y) / 4 + 10);
        // at least two rows (2 * 15 + 4); the limits list below gives up the space (it takes the remainder)
        userList.setBounds(0, usersLabel.getBottom() + 2, rw, Math.max(2 * 15 + 4, userH));
        y = userList.getBottom() + sp;
        int limW = getTextWidth(limitsLabel.getText()) + 4;
        limitsLabel.setBounds(0, y + 4, limW, Label.DEFAULT_HEIGHT);
        addItemButton.setBounds(limW + 4, y, bw(addItemButton) + 10, rowH);
        int obx = addItemButton.getRight() + sp * 2;
        onlyListedBox.setBounds(obx, y, Math.max(0, rw - obx), rowH);
        y += rowH + sp;
        limitList.setBounds(0, y, rw, Math.max(0, getHeight() - y));
    }
}
