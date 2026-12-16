package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.networking.general.PaymentRequest.Op;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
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

/**
 * BS-330 C3: the settings form of the card stamper (opened from {@link CardStamperScreen}). Account (only accounts
 * where the player has MANAGE), card name, tint, users (account members), per-item limits (any item) and the reset
 * period. It either describes a new card ({@link #cardId()} 0) or loads an existing card of the account (picked in
 * the list or taken from the copy slot): then "Save changes" edits it ({@code CARD_EDIT}) and the stamper can stamp
 * a linked copy of it. The server decides everything; this screen only builds the request.
 */
public class CardStamperFormScreen extends BankSystemGuiScreen {
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".card_stamper.";
    private static final Component TITLE = Component.translatable(PREFIX + "form_title");
    private static final int SELECTED_COLOR = 0xFF3A7BD5;
    private static final int OK_COLOR = 0xFF55FF55;
    private static final int ERROR_COLOR = 0xFFFF6655;
    private static final int[] PALETTE = {0xFFFFFF, 0xD8D8D8, 0x808080, 0x1D1D21, 0x835432, 0xB02E26, 0xF9801D, 0xFED83D,
            0x80C71F, 0x5E7C16, 0x169C9C, 0x3AB3DA, 0x3C44AA, 0x8932B8, 0xC74EBD, 0xF38BAA};
    private static final long[] PERIODS = {CardSpec.PERIOD_NEVER, CardSpec.PERIOD_HOUR, CardSpec.PERIOD_DAY,
            CardSpec.PERIOD_WEEK, CardSpec.PERIOD_MONTH};
    private static final String[] PERIOD_KEYS = {"period_never", "period_hour", "period_day", "period_week", "period_month"};

    private static String t(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

    private final Screen parent;
    private boolean open = true;

    // chrome
    private final Label titleLabel = new Label(TITLE.getString());
    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Label statusLabel = new Label("");

    // left column
    private final Label accountLabel = new Label(t("account"));
    private final VerticalListView accountList = newList();
    private final Label cardsLabel = new Label(t("cards"));
    private final VerticalListView cardList = newList();
    private final Button newCardButton = new Button(t("new_card"), this::startNew);

    // right column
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
    private final Button saveButton = new Button(t("save"), this::onSave);
    private final Button doneButton = new Button(t("done"), this::onClose);

    // state
    private final List<BankAccountData> accounts = new ArrayList<>();
    private BankAccountData account;
    private int cardId = 0; // 0 = new card
    private int tint = PALETTE[0];
    private int periodIdx = 0;
    private boolean enabled = true;
    private final Map<UUID, CheckBox> userBoxes = new LinkedHashMap<>();
    private final List<LimitRow> limitRows = new ArrayList<>();
    private int cardsGen = 0;
    /** Admins see every account (the server answers the full account map to admins only). */
    private volatile boolean adminView = false;
    /** This server is an untrusted slave: the master refuses card changes from it. */
    private volatile boolean untrusted = false;
    /** Card the next account selection should load (copy slot / edit), 0 = none. */
    private int pendingCardId = 0;

    private static VerticalListView newList() {
        VerticalListView v = new VerticalListView();
        LayoutGrid l = new LayoutGrid();
        l.columns = 1; l.spacing = 1; l.padding = 0;
        l.stretchX = true; l.stretchY = false;
        l.alignment = GuiElement.Alignment.TOP;
        v.setLayout(l);
        return v;
    }

    public CardStamperFormScreen(Screen parent) {
        super(TITLE);
        this.parent = parent;
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);

        nameBox.setId("card_name");
        nameBox.setMaxChars(PaymentServiceLimits.MAX_NAME);
        nameBox.setText("");
        onlyListedBox.setId("card_only_listed");
        onlyListedBox.setChecked(true);
        onlyListedBox.setHoverTooltipSupplier(() -> t("only_listed_tooltip"));
        saveButton.setId("card_save");
        doneButton.setId("card_done");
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
        accountLabel.setHoverTooltipSupplier(() -> t("account_tooltip"));
        usersLabel.setHoverTooltipSupplier(() -> t("users_tooltip"));
        limitsLabel.setHoverTooltipSupplier(() -> t("limits_tooltip"));
        periodLabel.setHoverTooltipSupplier(() -> t("period_tooltip"));

        for (GuiElement e : new GuiElement[]{titleLabel, closeButton, statusLabel, accountLabel, accountList, cardsLabel,
                cardList, newCardButton, nameLabel, nameBox, tintLabel, periodLabel, usersLabel, userList, limitsLabel,
                addItemButton, onlyListedBox, limitList, saveButton, doneButton})
            addElement(e);
        for (EmptyButton b : swatches) addElement(b);
        for (Button b : periodButtons) addElement(b);

        refreshSwatches();
        refreshPeriods();
        refreshButtons();
        // own accounts, plus (admins only: the server sends the full account map to admins alone) every account
        getBankManager().getBankAccountsDataAsync(getThisPlayerUUID())
                .thenCombine(getBankManager().getBankManagerDataAsync(), (own, all) -> {
                    Map<Integer, BankAccountData> out = new java.util.HashMap<>();
                    if (own != null) for (BankAccountData a : own) out.put(a.accountNumber, a);
                    var me = net.minecraft.client.Minecraft.getInstance().player;
                    if (all != null && me != null && me.isCreative()) { // the server allows the admin bypass in creative only
                        adminView = true;
                        for (BankAccountData a : all.bankAccountsData().bankAccountMap().values())
                            out.putIfAbsent(a.accountNumber, a); // the player's own data (with its members) wins
                    }
                    return new ArrayList<>(out.values());
                })
                .thenAccept(list -> runLater(() -> onAccounts(list)));
        getBankManager().isServerTrustedAsync().thenAccept(t -> untrusted = !Boolean.TRUE.equals(t));
    }

    /** Server-side name limit, mirrored for the text box. */
    private static final class PaymentServiceLimits {
        static final int MAX_NAME = net.kroia.banksystem.banking.payment.PaymentService.MAX_CARD_NAME;
    }

    // ---- state read by CardStamperScreen ------------------------------------------------------------------------

    public int accountNr() { return account == null ? 0 : account.accountNumber; }
    public String accountName() { return account == null ? "" : account.accountName; }
    /** 0 = a new card; else the loaded existing card. */
    public int cardId() { return cardId; }
    public int tint() { return tint & 0xFFFFFF; }
    public String cardName() { return nameBox.getText().trim(); }

    /** The form as a request payload; null (with a status text) when a limit amount is unreadable. */
    public PaymentRequest.CardEdit toEdit() {
        List<CardSpec.ItemLimit> limits = new ArrayList<>();
        for (LimitRow r : limitRows) {
            long raw = MoneyFormat.parseToRaw(r.amountBox.getText());
            if (raw <= 0) {
                status(false, t("bad_limit") + " " + net.kroia.banksystem.util.ItemDisplayName.of(r.item));
                return null;
            }
            limits.add(new CardSpec.ItemLimit(r.item, raw, 0L));
        }
        List<UUID> users = new ArrayList<>();
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet())
            if (e.getValue().isChecked()) users.add(e.getKey());
        return new PaymentRequest.CardEdit(cardName(), tint(), enabled, users, limits, PERIODS[periodIdx], onlyListedBox.isChecked());
    }

    /** Settings of nothing: what a link stamp sends (the server ignores it). */
    public static PaymentRequest.CardEdit emptyEdit() {
        return new PaymentRequest.CardEdit("", 0xFFFFFF, true, List.of(), List.of(), CardSpec.PERIOD_NEVER, true);
    }

    /** Loads an existing card (copy slot): switches to its account first if needed. */
    public void loadCard(int accountNr, int id, int slotTint) {
        tint = slotTint & 0xFFFFFF;
        refreshSwatches();
        if (account != null && account.accountNumber == accountNr) {
            requestCard(id);
            return;
        }
        for (BankAccountData a : accounts)
            if (a.accountNumber == accountNr) {
                pendingCardId = id;
                selectAccount(a);
                return;
            }
        pendingCardId = id; // account list not here yet (or no MANAGE): applied when the list arrives
        status(false, BankSystemTextMessages.getPaymentResultMessage(PaymentResult.NO_PERMISSION, "", "", ""));
    }

    /** Back to "a new card" (empty copy slot). */
    public void startNew() {
        cardId = 0;
        pendingCardId = 0;
        enabled = true;
        onlyListedBox.setChecked(true);
        nameBox.setText("");
        periodIdx = 0;
        refreshPeriods();
        for (CheckBox c : userBoxes.values()) c.setChecked(false);
        setSelfChecked(true);
        limitRows.clear();
        limitList.removeChilds();
        refreshButtons();
        updateLayout(getGui());
    }

    // ---- accounts / cards ---------------------------------------------------------------------------------------

    private void onAccounts(List<BankAccountData> list) {
        if (!open || list == null) return;
        accounts.clear();
        UUID me = getThisPlayerUUID();
        for (BankAccountData a : list) {
            if (adminView || a.hasPermission(me, BankPermission.MANAGE)) accounts.add(a); // also the personal account's owner
        }
        accounts.sort((a, b) -> Integer.compare(a.accountNumber, b.accountNumber));
        accountList.removeChilds();
        for (BankAccountData a : accounts)
            accountList.addChild(new AccountRowButton(a));
        if (accounts.isEmpty()) accountList.addChild(new Label(t("no_accounts")));
        if (account == null && !accounts.isEmpty()) selectAccount(accounts.get(0));
        else if (account != null) selectAccount(account);
        updateLayout(getGui());
    }

    private class AccountRowButton extends Button {
        final BankAccountData data;
        AccountRowButton(BankAccountData data) {
            super(data.accountName + " (#" + data.accountNumber + ")", () -> selectAccount(data));
            this.data = data;
            setId("card_account_" + data.accountNumber);
            setHeight(18);
        }
    }

    private void selectAccount(BankAccountData a) {
        boolean changed = account == null || account.accountNumber != a.accountNumber;
        account = a;
        if (changed) cardId = 0;
        for (GuiElement e : accountList.getChilds())
            if (e instanceof AccountRowButton b) setButtonColor(b, b.data.accountNumber == a.accountNumber ? SELECTED_COLOR : 0);
        // members as check boxes; the player starts checked
        Set<UUID> keep = new HashSet<>();
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet()) if (e.getValue().isChecked()) keep.add(e.getKey());
        userBoxes.clear();
        userList.removeChilds();
        Map<UUID, String> members = new java.util.LinkedHashMap<>();
        if (a.personalBankOwnerData != null) members.put(a.personalBankOwnerData.userUUID(), a.personalBankOwnerData.userName());
        for (BankUserData u : a.users.values()) members.putIfAbsent(u.userUUID, u.userName);
        for (Map.Entry<UUID, String> m : members.entrySet()) {
            CheckBox c = new CheckBox(m.getValue());
            c.setId("card_user_" + m.getKey());
            c.setHeight(15);
            c.setChecked(changed ? m.getKey().equals(getThisPlayerUUID()) : keep.contains(m.getKey()));
            userBoxes.put(m.getKey(), c);
            userList.addChild(c);
        }
        refreshCards();
        refreshButtons();
        updateLayout(getGui());
    }

    private void setSelfChecked(boolean v) {
        CheckBox c = userBoxes.get(getThisPlayerUUID());
        if (c != null) c.setChecked(v);
    }

    /** Reloads the account's card list; loads {@link #pendingCardId} when set. */
    private void refreshCards() {
        if (account == null) return;
        int gen = ++cardsGen;
        int nr = account.accountNumber;
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(PaymentRequest.Input.of(Op.CARD_LIST, nr))
                .thenAccept(out -> runLater(() -> {
                    if (!open || gen != cardsGen) return;
                    cardList.removeChilds();
                    if (out.result() != PaymentResult.OK) { showResult(out.result()); return; }
                    for (PaymentRequest.CardView c : out.cards()) {
                        Button b = new Button(c.name().isEmpty() ? "#" + c.cardId() : c.name() + " (#" + c.cardId() + ")",
                                () -> { tint = c.tint(); apply(c); }); // picked in the list: its own color, not the form's old one
                        b.setId("card_pick_" + c.cardId());
                        b.setHeight(18);
                        cardList.addChild(b);
                    }
                    if (out.cards().isEmpty()) cardList.addChild(new Label(t("no_cards")));
                    if (pendingCardId != 0) {
                        int id = pendingCardId;
                        pendingCardId = 0;
                        for (PaymentRequest.CardView c : out.cards()) if (c.cardId() == id) apply(c);
                    }
                    refreshButtons();
                    updateLayout(getGui());
                }));
    }

    private void requestCard(int id) {
        if (account == null) return;
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(Op.CARD_INFO, account.accountNumber,
                        0, id, ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0))
                .thenAccept(out -> runLater(() -> {
                    if (!open) return;
                    if (out.result() != PaymentResult.OK || out.cards().isEmpty()) { showResult(out.result()); return; }
                    apply(out.cards().get(0));
                }));
    }

    /** Puts an existing card into the form (edit / link mode). */
    private void apply(PaymentRequest.CardView c) {
        cardId = c.cardId();
        enabled = c.enabled();
        onlyListedBox.setChecked(c.onlyListed());
        nameBox.setText(c.name());
        // the stamped copy keeps the tint chosen in the stamper (or the slot); the palette starts at the card's own
        if (account == null || tint == PALETTE[0]) tint = c.tint();
        refreshSwatches();
        periodIdx = 0;
        for (int i = 0; i < PERIODS.length; i++) if (PERIODS[i] == c.periodMs()) periodIdx = i;
        refreshPeriods();
        Set<UUID> users = new HashSet<>();
        for (PaymentRequest.CardUser u : c.users()) users.add(u.uuid());
        for (Map.Entry<UUID, CheckBox> e : userBoxes.entrySet()) e.getValue().setChecked(users.contains(e.getKey()));
        limitRows.clear();
        limitList.removeChilds();
        for (PaymentRequest.CardLimitView l : c.limits()) addLimit(l.item(), l.limit());
        refreshButtons();
        status(true, t("loaded") + " #" + c.cardId());
        updateLayout(getGui());
    }

    // ---- limits -------------------------------------------------------------------------------------------------

    private void onAddItem() {
        ItemSelectionScreen picker = new ItemSelectionScreen(this, stack -> {
            ItemID id = ItemID.of(stack);
            if (id.getShort() == ItemID.INVALID_ID.getShort()) { status(false, t("bad_item")); return; }
            for (LimitRow r : limitRows) if (r.item.equals(id)) return;
            addLimit(id, BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
            updateLayout(getGui());
        });
        picker.sortItems();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(picker);
    }

    private void addLimit(ItemID id, long raw) {
        LimitRow row = new LimitRow(id, raw);
        limitRows.add(row);
        limitList.addChild(row);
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
            name = new Label(net.kroia.banksystem.util.ItemDisplayName.of(item));
            name.setEllipsisEnabled(true);
            amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
            amountBox.setText(String.format("%d.%02d", raw / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR,
                    raw % BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR));
            amountBox.setHoverTooltipSupplier(() -> t("limit_tooltip"));
            remove = new Button(t("remove"), () -> {
                limitRows.remove(this);
                limitList.removeChild(this);
                updateLayout(getGui());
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

    // ---- actions ------------------------------------------------------------------------------------------------

    /** True (with the status text) on an untrusted slave. */
    public boolean refuseUntrusted() {
        if (!untrusted) return false;
        status(false, BankAccountManagementScreen.UNTRUSTED_SERVER.getString());
        return true;
    }

    private void onSave() {
        if (account == null || cardId == 0 || refuseUntrusted()) return;
        PaymentRequest.CardEdit edit = toEdit();
        if (edit == null) return;
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(Op.CARD_EDIT, account.accountNumber,
                        0, cardId, ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0, edit))
                .thenAccept(out -> runLater(() -> {
                    if (!open) return;
                    showResult(out.result());
                    if (out.result() == PaymentResult.OK) {
                        refreshCards();
                        // the physical card keeps its own tint: re-color the one in the stamper's edit slot
                        if (parent instanceof CardStamperScreen st) st.onCardSaved(account.accountNumber, cardId, tint());
                    }
                }));
    }

    private void showResult(PaymentResult r) {
        status(r.isSuccess(), r == PaymentResult.OK ? t("saved") : BankSystemTextMessages.getPaymentResultMessage(r, "", "", ""));
    }

    private void status(boolean ok, String text) {
        statusLabel.setText(text);
        statusLabel.setTextColor(ok ? OK_COLOR : ERROR_COLOR);
    }

    private void refreshSwatches() {
        for (int i = 0; i < swatches.length; i++) {
            boolean sel = PALETTE[i] == (tint & 0xFFFFFF);
            setButtonColor(swatches[i], 0xFF000000 | PALETTE[i]);
            swatches[i].setOutlineColor(sel ? 0xFFFFFFFF : 0xFF000000);
        }
    }

    private void refreshPeriods() {
        for (int i = 0; i < periodButtons.length; i++) setButtonColor(periodButtons[i], i == periodIdx ? SELECTED_COLOR : 0);
    }

    private void refreshButtons() {
        saveButton.setEnabled(cardId != 0);
        newCardButton.setEnabled(cardId != 0);
        for (GuiElement e : cardList.getChilds()) // mark the loaded card's button
            if (e instanceof Button b && b.getId() != null && b.getId().startsWith("card_pick_"))
                setButtonColor(b, b.getId().equals("card_pick_" + cardId) ? SELECTED_COLOR : 0);
    }

    @Override
    public void onClose() {
        // with a parent (the stamper) the form lives on as its state holder: answers must still apply after Done
        if (parent == null) open = false;
        if (parent != null && minecraft != null) net.kroia.modutilities.gui.client.ClientCompat.setScreen(parent);
        else super.onClose();
    }

    // ---- layout -------------------------------------------------------------------------------------------------

    private int bw(Button b) {
        return closeButton.getTextWidth(b.getText()) + 12;
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = 5, sp = 4, rowH = 18;
        int w = getWidth() - 2 * p;
        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 30, 20);
        int top = p + 24;
        int statusH = Label.DEFAULT_HEIGHT;
        statusLabel.setBounds(p, getHeight() - p - statusH, w, statusH);
        int bottom = getHeight() - p - statusH - sp;

        // left column
        int lw = Math.min(170, w / 3);
        accountLabel.setBounds(p, top, lw, Label.DEFAULT_HEIGHT);
        int accH = Math.min(accountList.getChilds().size() * 19 + 4, (bottom - top) / 3);
        accountList.setBounds(p, accountLabel.getBottom() + 2, lw, Math.max(20, accH));
        cardsLabel.setBounds(p, accountList.getBottom() + sp, lw, Label.DEFAULT_HEIGHT);
        newCardButton.setBounds(p, bottom - rowH, lw, rowH);
        cardList.setBounds(p, cardsLabel.getBottom() + 2, lw, Math.max(0, newCardButton.getTop() - sp - cardsLabel.getBottom() - 2));

        // right column
        int rx = p + lw + sp * 2;
        int rw = getWidth() - p - rx;
        int y = top;
        nameLabel.setBounds(rx, y, 50, rowH);
        nameBox.setBounds(rx + 54, y, Math.min(rw - 54, 220), rowH);
        y += rowH + sp;
        tintLabel.setBounds(rx, y, 50, rowH);
        int sx = rx + 54, sz = 14;
        for (int i = 0; i < swatches.length; i++)
            swatches[i].setBounds(sx + i * (sz + 2), y + 2, sz, sz);
        y += rowH + sp;
        periodLabel.setBounds(rx, y, 50, rowH);
        int px = rx + 54;
        for (Button b : periodButtons) {
            b.setBounds(px, y, bw(b), rowH);
            px = b.getRight() + sp;
        }
        y += rowH + sp;
        usersLabel.setBounds(rx, y, rw, Label.DEFAULT_HEIGHT);
        int userH = Math.min(Math.max(1, userBoxes.size()) * 15 + 4, (bottom - y) / 4 + 10);
        // at least two rows (2 * 15 + 4); the limits list below gives up the space (it takes the remainder)
        userList.setBounds(rx, usersLabel.getBottom() + 2, rw, Math.max(2 * 15 + 4, userH));
        y = userList.getBottom() + sp;
        int limW = closeButton.getTextWidth(limitsLabel.getText()) + 4;
        limitsLabel.setBounds(rx, y + 4, limW, Label.DEFAULT_HEIGHT);
        addItemButton.setBounds(rx + limW + 4, y, bw(addItemButton) + 10, rowH);
        int obx = addItemButton.getRight() + sp * 2;
        onlyListedBox.setBounds(obx, y, Math.max(0, rx + rw - obx), rowH);
        y += rowH + sp;
        saveButton.setBounds(rx + rw - bw(doneButton) - sp - bw(saveButton) - 10, bottom - rowH, bw(saveButton) + 10, rowH);
        doneButton.setBounds(rx + rw - bw(doneButton), bottom - rowH, bw(doneButton), rowH);
        limitList.setBounds(rx, y, rw, Math.max(0, saveButton.getTop() - sp - y));
    }
}
