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
import net.kroia.banksystem.screen.uiElements.CardSettingsElement;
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
    private final CardSettingsElement settings = new CardSettingsElement(this, m -> status(false, m),
            () -> updateLayout(getGui()));
    private final Button saveButton = new Button(t("save"), this::onSave);
    private final Button doneButton = new Button(t("done"), this::onClose);

    // state
    private final List<BankAccountData> accounts = new ArrayList<>();
    private boolean accountsLoaded;
    private BankAccountData account;
    private int cardId = 0; // 0 = new card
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

        saveButton.setId("card_save");
        doneButton.setId("card_done");
        accountLabel.setHoverTooltipSupplier(() -> t("account_tooltip"));
        for (GuiElement e : new GuiElement[]{titleLabel, closeButton, statusLabel, accountLabel, accountList, cardsLabel,
                cardList, newCardButton, settings, saveButton, doneButton})
            addElement(e);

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

    // ---- state read by CardStamperScreen ------------------------------------------------------------------------

    /** The account list arrived and holds no account whose cards the player may manage. */
    public boolean noAccounts() { return accountsLoaded && accounts.isEmpty(); }

    public int accountNr() { return account == null ? 0 : account.accountNumber; }
    public String accountName() { return account == null ? "" : account.accountName; }
    /** 0 = a new card; else the loaded existing card. */
    public int cardId() { return cardId; }
    public int tint() { return settings.tint(); }
    public String cardName() { return settings.cardName(); }

    /** The form as a request payload; null (with a status text) when a limit amount is unreadable. */
    public PaymentRequest.CardEdit toEdit() {
        return settings.toEdit();
    }

    /** Settings of nothing: what a link stamp sends (the server ignores it). */
    public static PaymentRequest.CardEdit emptyEdit() {
        return new PaymentRequest.CardEdit("", 0xFFFFFF, true, List.of(), List.of(), CardSpec.PERIOD_NEVER, true);
    }

    /** Loads an existing card (copy slot): switches to its account first if needed. */
    public void loadCard(int accountNr, int id, int slotTint) {
        settings.setTint(slotTint);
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
        settings.reset(getThisPlayerUUID());
        refreshButtons();
        updateLayout(getGui());
    }

    // ---- accounts / cards ---------------------------------------------------------------------------------------

    private void onAccounts(List<BankAccountData> list) {
        if (!open || list == null) return;
        accountsLoaded = true;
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
        Map<UUID, String> members = new java.util.LinkedHashMap<>();
        if (a.personalBankOwnerData != null) members.put(a.personalBankOwnerData.userUUID(), a.personalBankOwnerData.userName());
        for (BankUserData u : a.users.values()) members.putIfAbsent(u.userUUID, u.userName);
        settings.setMembers(members, !changed, getThisPlayerUUID());
        refreshCards();
        refreshButtons();
        updateLayout(getGui());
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
                                () -> { settings.setTint(c.tint()); apply(c); }); // picked in the list: its own color, not the form's old one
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
        // BS-348: the tint is the card record's (every copy shows it), so a stale slot stack never overrides it
        settings.apply(c, c.tint());
        refreshButtons();
        status(true, t("loaded") + " #" + c.cardId());
        updateLayout(getGui());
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
        BankSystemNetworking.CARD_MANAGE_REQUEST.sendRequestToServer(new PaymentRequest.Input(Op.CARD_EDIT, account.accountNumber,
                        0, cardId, ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0, edit))
                .thenAccept(out -> runLater(() -> {
                    if (!open) return;
                    showResult(out.result());
                    if (out.result() == PaymentResult.OK) {
                        refreshCards();
                        // CARD_EDIT saved the tint in the record (all copies follow); refresh the stack in the edit slot too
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
        saveButton.setBounds(rx + rw - bw(doneButton) - sp - bw(saveButton) - 10, bottom - rowH, bw(saveButton) + 10, rowH);
        doneButton.setBounds(rx + rw - bw(doneButton), bottom - rowH, bw(doneButton), rowH);
        settings.setBounds(rx, top, rw, Math.max(0, saveButton.getTop() - sp - top));
    }
}
