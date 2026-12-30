package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity.State;
import net.kroia.banksystem.networking.entity.ShopCounterRequest;
import net.kroia.banksystem.networking.entity.ShopCounterViewPacket;
import net.kroia.banksystem.screen.uiElements.CardUsageBar;
import net.kroia.banksystem.screen.uiElements.PlayerPickerPopup;
import net.kroia.banksystem.screen.uiElements.WrappedLabel;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.ItemSelectionScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * BS-330 C6: the shop counter screen. One screen class with three modes, chosen by {@link ShopCounterViewPacket.View#screen()}
 * (the server decides, a push can switch the mode at any time):
 * <ul>
 *   <li>CONFIG (owner/admin): receiving account, payment item, workers, "Open for customers".</li>
 *   <li>CHECKOUT (worker): amount field + keypad, Send offer; PENDING waits for the customer (Cancel); RESULT shows the
 *       outcome and "New sale". The owner has a small Settings button that switches back to CONFIG.</li>
 *   <li>CUSTOMER: amount, own balance, card name, limit and used bar, Accept / Decline; then the result.</li>
 * </ul>
 * All elements exist from the start; a mode only shows its own. Opening the account / item / player picker keeps the
 * session ({@link #keepSession}); closing this screen sends CLOSE. Views arrive live from the server.
 */
public class ShopCounterScreen extends BankSystemGuiScreen {

    private static final String P = "gui." + BankSystemMod.MOD_ID + ".shop_counter.";
    private static final int PAD = BankSystemGuiElement.padding, SP = BankSystemGuiElement.spacing, ROW = 20, LABEL_H = 12;
    /** Keypad keys in grid order (4 columns); id suffix, label. */
    private static final String[][] KEYS = {
            {"7", "7"}, {"8", "8"}, {"9", "9"}, {"back", "<"},
            {"4", "4"}, {"5", "5"}, {"6", "6"}, {"clear", "C"},
            {"1", "1"}, {"2", "2"}, {"3", "3"}, {"dot", "."},
            {"0", "0"}, {"00", "00"}};

    private static ShopCounterScreen active;

    private static String t(String key, Object... args) {
        return Component.translatable(P + key, args).getString();
    }

    /** The open counter screen (also while a picker screen is shown on top of it), or null. */
    public static ShopCounterScreen active() { return active; }

    private ShopCounterViewPacket.View view;
    private ShopCounterViewPacket.View previous;
    private boolean closedByServer = false;
    private boolean keepSession = false;

    // common
    private final Frame panel = new Frame();
    private final Label titleLabel = new Label("");
    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Button settingsButton = new Button(t("settings"));
    private final WrappedLabel statusLabel = new WrappedLabel("");
    private final ItemView itemIcon = new ItemView();
    private final Label itemNameLabel = new Label("");

    // config
    private final Label accountLabel = new Label(t("config.account"));
    private final Button accountButton = new Button("");
    private final Label itemLabel = new Label(t("config.item"));
    private final Button itemChooseButton = new Button(t("config.item_choose"));
    private final Button itemResetButton = new Button(t("config.item_reset"));
    private final Label workersLabel = new Label(t("config.workers"));
    private final Button workerAddButton = new Button(t("config.worker_add"));
    private final VerticalListView workerList = new VerticalListView();
    private final Button openButton = new Button(t("config.open"));

    // checkout
    private final TextBox amountBox = new TextBox();
    private final List<Button> keys = new ArrayList<>();
    private final Button sendButton = new Button(t("send"));
    private final Button cancelButton = new Button(t("cancel"));
    private final Button newSaleButton = new Button(t("new_sale"));

    // customer
    private final Label payLabel = new Label("");
    private final Label cardLabel = new Label("");
    private final Label balanceLabel = new Label("");
    private final Label limitLabel = new Label("");
    private final CardUsageBar usageBar = new CardUsageBar();
    private final Button acceptButton = new Button(t("accept"));
    private final Button declineButton = new Button(t("decline"));
    private final Button doneButton = new Button(t("done"));

    private final List<GuiElement> configElements;
    private final List<GuiElement> checkoutElements = new ArrayList<>();
    private final List<GuiElement> customerElements;

    public ShopCounterScreen(ShopCounterViewPacket.View view) {
        super(Component.translatable("block." + BankSystemMod.MOD_ID + ".shop_counter"));
        this.view = view;
        active = this;

        panel.setBackgroundColor(0xEE202020);
        panel.setEnableBackground(true);
        panel.setOutlineColor(0xFF666666);
        panel.setEnableOutline(true);
        closeButton.setId("sc_close");
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);
        titleLabel.setId("sc_title");
        statusLabel.setId("sc_status");
        itemNameLabel.setId("sc_item_name");
        settingsButton.setId("sc_settings");
        settingsButton.setHoverTooltipSupplier(() -> t("settings_tooltip"));
        settingsButton.setOnFallingEdge(() -> ShopCounterRequest.send(this.view.pos(), ShopCounterRequest.Op.SET_CONFIG_MODE, 1));

        // config
        accountButton.setId("sc_account");
        accountButton.setOnFallingEdge(this::pickAccount);
        itemChooseButton.setId("sc_item_choose");
        itemChooseButton.setOnFallingEdge(this::pickItem);
        itemResetButton.setId("sc_item_reset");
        itemResetButton.setOnFallingEdge(() -> ShopCounterRequest.send(this.view.pos(), ItemID.INVALID_ID));
        workerAddButton.setId("sc_worker_add");
        workerAddButton.setOnFallingEdge(this::pickWorker);
        openButton.setId("sc_open");
        openButton.setHoverTooltipSupplier(() -> t(this.view.targetAccount() == 0 ? "config.open_needs_account" : "config.open_tooltip"));
        itemResetButton.setHoverTooltipSupplier(() -> this.view.itemIsDefault() ? t("config.item_reset_unused") : "");
        openButton.setOnFallingEdge(() -> ShopCounterRequest.send(this.view.pos(), ShopCounterRequest.Op.SET_CONFIG_MODE, 0));
        LayoutGrid layout = new LayoutGrid();
        layout.columns = 1;
        layout.spacing = 2;
        layout.padding = 0;
        layout.stretchX = true;
        layout.stretchY = false;
        layout.alignment = GuiElement.Alignment.TOP;
        workerList.setLayout(layout);

        // checkout
        amountBox.setId("sc_amount");
        amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        amountBox.setTextFontScale(1.2f);
        amountBox.setOnTextChanged(s -> sendAmount());
        amountBox.setHoverTooltipSupplier(() -> t("amount_tooltip"));
        for (String[] k : KEYS) {
            Button b = new Button(k[1], () -> key(k[0]));
            b.setId("sc_key_" + k[0]);
            keys.add(b);
        }
        sendButton.setId("sc_send");
        sendButton.setOnFallingEdge(() -> {
            sendAmount();
            ShopCounterRequest.send(this.view.pos(), ShopCounterRequest.Op.SEND);
        });
        cancelButton.setId("sc_cancel");
        cancelButton.setOnFallingEdge(() -> ShopCounterRequest.send(this.view.pos(), ShopCounterRequest.Op.CANCEL));
        newSaleButton.setId("sc_new_sale");
        newSaleButton.setOnFallingEdge(() -> ShopCounterRequest.send(this.view.pos(), ShopCounterRequest.Op.BACK));

        // customer
        payLabel.setId("sc_pay");
        cardLabel.setId("sc_card");
        balanceLabel.setId("sc_balance");
        limitLabel.setId("sc_limit");
        usageBar.setId("sc_bar");
        acceptButton.setId("sc_accept");
        acceptButton.setOnFallingEdge(() -> ShopCounterRequest.sendAccept(this.view.pos(), this.view.amount(), this.view.item()));
        declineButton.setId("sc_decline");
        declineButton.setOnFallingEdge(() -> ShopCounterRequest.send(this.view.pos(), ShopCounterRequest.Op.DECLINE));
        doneButton.setId("sc_done");
        doneButton.setOnFallingEdge(this::onClose);

        addElement(panel);
        for (GuiElement e : new GuiElement[]{titleLabel, closeButton, settingsButton, statusLabel, itemIcon, itemNameLabel,
                accountLabel, accountButton, itemLabel, itemChooseButton, itemResetButton, workersLabel, workerAddButton,
                workerList, openButton, amountBox, sendButton, cancelButton, newSaleButton, payLabel, cardLabel, balanceLabel,
                limitLabel, usageBar, acceptButton, declineButton, doneButton})
            panel.addChild(e); // the panel contains its content (bounds are panel-local, see updateLayout)
        keys.forEach(panel::addChild);

        configElements = List.of(accountLabel, accountButton, itemLabel, itemChooseButton, itemResetButton, workersLabel,
                workerAddButton, workerList, openButton);
        checkoutElements.addAll(List.of(amountBox, sendButton, cancelButton, newSaleButton));
        checkoutElements.addAll(keys);
        customerElements = List.of(payLabel, cardLabel, balanceLabel, limitLabel, usageBar, acceptButton,
                declineButton, doneButton);
        refresh();
    }

    public ShopCounterViewPacket.View getView() { return view; }

    public void update(ShopCounterViewPacket.View v) {
        previous = view;
        view = v;
        refresh();
    }

    /** The server ended the session: do not send CLOSE back. */
    public void closeFromServer() { closedByServer = true; if (active == this) active = null; }

    // ---- actions ------------------------------------------------------------------------------------------------

    private void pickAccount() {
        // the owner's accounts with DEPOSIT (an admin acting for the owner lists every account the owner may deposit to)
        UUID owner = view.workers().isEmpty() ? getThisPlayerUUID() : view.workers().get(0).uuid();
        keepSession = true;
        switchScreen(new BankAccountSelectionScreen(this, owner,
                nr -> ShopCounterRequest.send(view.pos(), ShopCounterRequest.Op.SET_TARGET, nr),
                BankPermission.DEPOSIT.getValue(), true, false, !view.owner()));
    }

    private void pickItem() {
        ItemSelectionScreen picker = new ItemSelectionScreen(this, (ItemStack stack) -> {
            ItemID id = ItemID.of(stack);
            if (id.getShort() != ItemID.INVALID_ID.getShort()) ShopCounterRequest.send(view.pos(), id);
        });
        picker.sortItems();
        keepSession = true;
        switchScreen(picker);
    }

    private void pickWorker() {
        keepSession = true;
        switchScreen(new PlayerPickerPopup(this, name -> ShopCounterRequest.sendAddWorker(view.pos(), name)));
    }

    /** Keypad press: edits the amount field like typing, then tells the server. */
    private void key(String k) {
        String s = amountBox.getText();
        String next = switch (k) {
            case "back" -> s.isEmpty() ? s : s.substring(0, s.length() - 1);
            case "clear" -> "";
            case "dot" -> s.contains(".") ? s : (s.isEmpty() ? "0." : s + ".");
            default -> s + k;
        };
        if (!next.isEmpty()) {
            long raw = MoneyFormat.parseToRaw(next);
            if (raw < 0 || raw > ShopCounterBlockEntity.MAX_AMOUNT) return; // too many decimals / digits: ignore the key
        }
        amountBox.setText(next);
        sendAmount();
    }

    private void sendAmount() {
        String s = amountBox.getText();
        long raw = s.isEmpty() ? 0 : MoneyFormat.parseToRaw(s);
        if (raw >= 0) ShopCounterRequest.send(view.pos(), ShopCounterRequest.Op.SET_AMOUNT, raw);
    }

    // ---- view -> elements ---------------------------------------------------------------------------------------

    private static void show(List<? extends GuiElement> list, boolean on) {
        for (GuiElement e : list) e.setEnabled(on);
    }

    private static String amountText(long raw) {
        return raw <= 0 ? "" : MoneyFormat.plain(raw);
    }

    /** Result line: the key's text with {item_name} and {amount} filled in. */
    private String resultText() {
        if (view.result().isEmpty()) return "";
        return Component.translatable(view.result()).getString()
                .replace("{item_name}", net.kroia.banksystem.util.ItemDisplayName.of(view.item()))
                .replace("{amount}", MoneyFormat.format(view.amount()));
    }

    private void refresh() {
        ShopCounterBlockEntity.Screen mode = view.screen();
        boolean config = mode == ShopCounterBlockEntity.Screen.CONFIG;
        boolean checkout = mode == ShopCounterBlockEntity.Screen.CHECKOUT;
        boolean customer = mode == ShopCounterBlockEntity.Screen.CUSTOMER;
        State st = view.state();
        show(configElements, config);
        show(checkoutElements, checkout);
        show(customerElements, customer);
        titleLabel.setText(t(config ? "title_config" : customer ? "title_customer" : "title_checkout"));
        settingsButton.setEnabled(checkout && view.owner());
        itemIcon.setEnabled(!config);
        itemNameLabel.setEnabled(!config && !customer); // the customer view shows the name in payLabel
        itemIcon.setItemStack(view.item().getStack());
        statusLabel.setEnabled(false);

        if (config) refreshConfig();
        if (checkout) refreshCheckout(st);
        if (customer) refreshCustomer(st);
        if (getGui() != null) updateLayout(getGui());
    }

    private void refreshConfig() {
        accountButton.setText(view.targetAccount() == 0 ? t("config.account_none")
                : view.targetName() + " (#" + view.targetAccount() + ")");
        String item = view.itemIsDefault() ? t("config.item_default") : net.kroia.banksystem.util.ItemDisplayName.of(view.item());
        itemNameLabel.setText(item);
        itemNameLabel.setEnabled(true);
        itemIcon.setEnabled(true);
        itemResetButton.setInteractive(!view.itemIsDefault());
        openButton.setInteractive(view.targetAccount() != 0);
        workerList.removeChilds();
        for (int i = 0; i < view.workers().size(); i++)
            workerList.addChild(new WorkerRow(i, view.workers().get(i), i == 0));
    }

    private void refreshCheckout(State st) {
        itemNameLabel.setText(net.kroia.banksystem.util.ItemDisplayName.of(view.item()));
        boolean entry = st == State.ENTRY;
        amountBox.setEnabled(entry);
        keys.forEach(b -> b.setEnabled(entry));
        sendButton.setEnabled(entry);
        cancelButton.setEnabled(st == State.PENDING);
        newSaleButton.setEnabled(st == State.RESULT);
        // take the server's amount when the state changes (first view, Cancel, New sale), not on every echo of own typing
        if (entry && (previous == null || previous.state() != State.ENTRY || previous.screen() != view.screen()))
            amountBox.setText(amountText(view.amount()));
        String amount = MoneyFormat.format(view.amount());
        if (st == State.PENDING) {
            statusLabel.setText(t("waiting", amount, net.kroia.banksystem.util.ItemDisplayName.of(view.item())));
            statusLabel.setTextColor(0xFFFFFFFF);
            statusLabel.setEnabled(true);
        } else if (st == State.RESULT) {
            statusLabel.setText(resultText());
            statusLabel.setTextColor(ShopCounterBlockEntity.KEY_PAID.equals(view.result()) ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
            statusLabel.setEnabled(true);
        }
    }

    private void refreshCustomer(State st) {
        String name = net.kroia.banksystem.util.ItemDisplayName.of(view.item());
        itemNameLabel.setText(name);
        payLabel.setText(t("to_pay", MoneyFormat.format(view.amount()), name));
        cardLabel.setText(t("card", view.cardName().isEmpty() ? "-" : view.cardName()));
        balanceLabel.setText(view.balance() < 0 ? t("balance_unknown") : t("balance", MoneyFormat.format(view.balance()), name));
        boolean limited = view.cardLimit() >= 0;
        boolean unlimited = view.cardLimit() == ShopCounterBlockEntity.LIMIT_NONE;
        limitLabel.setText(limited ? t("limit", MoneyFormat.format(Math.max(0, view.cardUsed())) + " / " + MoneyFormat.format(view.cardLimit()))
                : t(unlimited ? "limit_none" : "no_limit"));
        limitLabel.setTextColor(limited || unlimited ? 0xFFFFFFFF : GuiColors.ERROR_TEXT);
        limitLabel.setEnabled(!view.cardName().isEmpty()); // no card data (not a user of the card): nothing to say about its limit
        usageBar.setEnabled(limited);
        usageBar.setRatio(limited && view.cardLimit() > 0 && view.cardUsed() >= 0 ? (float) ((double) view.cardUsed() / view.cardLimit()) : 0f);
        boolean preview = limited && view.cardLimit() > 0 && view.cardUsed() >= 0 && st == State.PENDING;
        usageBar.setPreviewRatio(preview ? (float) ((double) (view.cardUsed() + view.amount()) / view.cardLimit()) : 0f);
        boolean pending = st == State.PENDING;
        acceptButton.setEnabled(pending);
        declineButton.setEnabled(pending);
        doneButton.setEnabled(st == State.RESULT);
        if (st == State.RESULT) {
            statusLabel.setText(resultText());
            statusLabel.setTextColor(ShopCounterBlockEntity.KEY_PAID.equals(view.result()) ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
            statusLabel.setEnabled(true);
        } else if (st == State.ENTRY) {
            statusLabel.setText(t("not_ready"));
            statusLabel.setTextColor(0xFFFFFFFF);
            statusLabel.setEnabled(true);
        }
    }

    /** One worker: name, and a remove button unless it is the owner. */
    private class WorkerRow extends GuiElement {
        private final Label name;
        private final Button remove;

        WorkerRow(int index, ShopCounterBlockEntity.Worker w, boolean isOwner) {
            name = new Label(isOwner ? w.name() + " " + t("config.owner_tag") : w.name());
            name.setId("sc_worker_" + index);
            remove = new Button("X", () -> ShopCounterRequest.send(view.pos(), ShopCounterRequest.Op.REMOVE_WORKER, w.uuid()));
            remove.setId("sc_worker_remove_" + index);
            remove.setHoverTooltipSupplier(() -> t("config.worker_remove"));
            remove.setEnabled(!isOwner);
            setEnableBackground(false);
            setEnableOutline(false);
            addChild(name);
            addChild(remove);
            setHeight(ROW);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            if (remove == null) return; // super constructor
            remove.setBounds(getWidth() - ROW, 0, ROW, ROW);
            name.setBounds(0, 0, Math.max(0, getWidth() - ROW - 2), ROW);
        }
    }

    // ---- layout -------------------------------------------------------------------------------------------------

    @Override
    protected void updateLayout(Gui gui) {
        int sw = getWidth(), sh = getHeight();
        int pw = Math.min(sw - 10, 240);
        int iw = pw - 2 * PAD;
        ShopCounterBlockEntity.Screen mode = view.screen();
        int contentH = switch (mode) {
            case CONFIG -> 190 + 44;
            case CUSTOMER -> PAD + ROW + SP + 18 + 3 * LABEL_H + SP + 8 + SP + 26 + SP + ROW + PAD;
            default -> PAD + ROW + SP + 24 + SP + 4 * 22 + 3 * 2 + SP + 22 + PAD;
        };
        int ph = Math.min(sh - 10, contentH);
        int px = (sw - pw) / 2, py = (sh - ph) / 2;
        panel.setBounds(px, py, pw, ph);
        px = 0; py = 0; // children are laid out relative to the panel
        int x = px + PAD;
        closeButton.setBounds(px + pw - ROW - PAD, py + PAD, ROW, ROW);
        int setW = Math.min(70, closeButton.getTextWidth(settingsButton.getText()) + 10);
        settingsButton.setBounds(closeButton.getLeft() - SP - setW, py + PAD, setW, ROW);
        titleLabel.setBounds(x, py + PAD, (settingsButton.isEnabled() ? settingsButton.getLeft() : closeButton.getLeft()) - SP - x, ROW);
        int y = py + PAD + ROW + SP;
        switch (mode) {
            case CONFIG -> layoutConfig(x, y, iw, py + ph - PAD);
            case CUSTOMER -> layoutCustomer(x, y, iw, py + ph - PAD);
            default -> layoutCheckout(x, y, iw, py + ph - PAD);
        }
    }

    private void layoutConfig(int x, int y, int iw, int bottom) {
        // labels beside their value, in one column
        int labelW = Math.min(iw / 2, Math.max(closeButton.getTextWidth(accountLabel.getText()),
                closeButton.getTextWidth(itemLabel.getText())) + 4);
        int vx = x + labelW + SP, vw = iw - labelW - SP;
        accountLabel.setBounds(x, y, labelW, ROW);
        accountButton.setBounds(vx, y, vw, ROW);
        y += ROW + SP;
        itemLabel.setBounds(x, y, labelW, 16);
        itemIcon.setBounds(vx, y, 16, 16);
        itemNameLabel.setBounds(vx + 18, y, vw - 18, 16);
        y += 16 + 2;
        int half = (iw - SP) / 2;
        itemChooseButton.setBounds(x, y, half, ROW);
        itemResetButton.setBounds(x + half + SP, y, iw - half - SP, ROW);
        y += ROW + SP;
        int addW = Math.min(iw / 2, closeButton.getTextWidth(workerAddButton.getText()) + 10);
        workersLabel.setBounds(x, y + 4, iw - addW - SP, LABEL_H);
        workerAddButton.setBounds(x + iw - addW, y, addW, ROW);
        y += ROW + 2;
        openButton.setBounds(x, bottom - ROW, iw, ROW);
        workerList.setBounds(x, y, iw, Math.max(20, bottom - ROW - SP - y));
    }

    private void layoutCheckout(int x, int y, int iw, int bottom) {
        int amountW = Math.min(100, iw / 2);
        int rowH = 24;
        itemIcon.setBounds(x, y + 4, 16, 16);
        itemNameLabel.setBounds(x + 18, y + 6, iw - 18 - amountW - SP, 12);
        amountBox.setBounds(x + iw - amountW, y, amountW, rowH);
        // status (PENDING / RESULT) takes the keypad's place
        statusLabel.setBounds(x, y + rowH + SP, iw, bottom - (y + rowH + SP) - ROW - SP);
        int bottomButtonY = bottom - 22;
        cancelButton.setBounds(x, bottomButtonY, iw, 22);
        newSaleButton.setBounds(x, bottomButtonY, iw, 22);
        sendButton.setBounds(x, bottomButtonY, iw, 22);
        // keypad: 4 columns, 4 rows; the bottom row is "0" (two cells) and "00" (two cells)
        int top = y + rowH + SP;
        int rows = 4, gap = 2;
        int cellH = Math.max(14, (bottomButtonY - SP - top - (rows - 1) * gap) / rows);
        int cellW = (iw - 3 * gap) / 4;
        for (int i = 0; i < KEYS.length; i++) {
            int row = i / 4, col = i % 4;
            boolean wide = row == 3;
            int bx = wide ? x + col * 2 * (cellW + gap) : x + col * (cellW + gap);
            keys.get(i).setBounds(bx, top + row * (cellH + gap), wide ? 2 * cellW + gap : cellW, cellH);
        }
    }

    private void layoutCustomer(int x, int y, int iw, int bottom) {
        itemIcon.setBounds(x, y, 16, 16);
        payLabel.setBounds(x + 20, y + 2, iw - 20, 14);
        y += 18;
        cardLabel.setBounds(x, y, iw, LABEL_H);
        balanceLabel.setBounds(x, y + LABEL_H, iw, LABEL_H);
        limitLabel.setBounds(x, y + 2 * LABEL_H, iw, LABEL_H);
        y += 3 * LABEL_H + SP;
        usageBar.setBounds(x, y, iw, 8);
        statusLabel.setBounds(x, y + 8 + SP, iw, Math.max(12, bottom - ROW - SP - (y + 8 + SP)));
        int half = (iw - SP) / 2;
        acceptButton.setBounds(x, bottom - ROW, half, ROW);
        declineButton.setBounds(x + half + SP, bottom - ROW, iw - half - SP, ROW);
        doneButton.setBounds(x, bottom - ROW, iw, ROW);
    }

    @Override
    public void removed() {
        if (keepSession) { // a picker screen is shown on top; this screen comes back
            keepSession = false;
            super.removed();
            return;
        }
        if (active == this) active = null;
        if (!closedByServer) ShopCounterRequest.send(view.pos(), ShopCounterRequest.Op.CLOSE);
        super.removed();
    }
}
