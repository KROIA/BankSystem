package net.kroia.banksystem.screen.uiElements.tabbody;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.screen.custom.CompanyManagementScreen;
import net.kroia.banksystem.screen.uiElements.PickerPopup;
import net.kroia.banksystem.screen.uiElements.PlayerPickerPopup;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.screens.InfoScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.Comparator;
import java.util.UUID;

/**
 * Task #51 (v2.1.0, spec §6) — Danger Zone tab (founder-only): transfer the founder role to a worker, close the
 * company's share market (only shown while one exists), or dissolve the company. Closing and dissolving need the
 * exact company name; all three ask first.
 */
public class DangerTabBody extends TabBody {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".company_management_screen.";

    private final Label warningLabel;
    private final Label transferHeader;
    private final Label targetLabel;
    private final Button targetPickerButton;
    private final Button transferButton;
    private final net.kroia.banksystem.screen.uiElements.HorizontalDivider divider;
    private final Label closeHintLabel;
    private final TextBox closeConfirmBox;
    private final Button closeMarketButton;
    private final net.kroia.banksystem.screen.uiElements.HorizontalDivider closeDivider;
    private boolean hasMarket = false;
    private final Label dissolveHeader;
    private final Label dissolveHintLabel;
    private final TextBox dissolveConfirmBox;
    private final Button dissolveButton;

    private BankUserData selectedTarget;

    public DangerTabBody(CompanyManagementScreen screen) {
        super(screen);

        warningLabel = new Label("⚠ " + tr("danger_warning"));
        warningLabel.setAlignment(Label.Alignment.LEFT);
        warningLabel.setTextColor(net.kroia.modutilities.gui.GuiColors.ERROR_TEXT);

        transferHeader = new Label(tr("transfer_founder") + ":");
        transferHeader.setAlignment(Label.Alignment.LEFT);
        targetLabel = new Label(tr("new_founder") + ":");
        targetLabel.setAlignment(Label.Alignment.RIGHT);
        targetPickerButton = new Button(tr("choose_target"), this::onPickTarget);
        transferButton = new Button(tr("transfer_founder"), this::onTransfer);
        setAllowed(transferButton, false, tr("transfer_pick_first"));

        // Spec A.2 — primitive 1-px divider instead of a dashes label.
        divider = new net.kroia.banksystem.screen.uiElements.HorizontalDivider();

        dissolveHeader = new Label(tr("dissolve") + ":");
        dissolveHeader.setAlignment(Label.Alignment.LEFT);
        dissolveHintLabel = new Label(tr("dissolve_hint"));
        dissolveHintLabel.setAlignment(Label.Alignment.LEFT);
        dissolveConfirmBox = new TextBox();
        dissolveConfirmBox.setMaxChars(Short.MAX_VALUE); // company names have no length limit (default: 20)
        dissolveButton = new Button(tr("dissolve"), this::onDissolve);
        setAllowed(dissolveButton, false, tr("dissolve_hint"));
        dissolveConfirmBox.setOnTextChanged(t -> setAllowed(dissolveButton, nameMatches(dissolveConfirmBox), tr("dissolve_hint")));

        closeHintLabel = new Label(tr("close_market_confirm_msg"));
        closeHintLabel.setAlignment(Label.Alignment.LEFT);
        closeConfirmBox = new TextBox();
        closeConfirmBox.setMaxChars(Short.MAX_VALUE);
        closeMarketButton = new Button(tr("close_market"), this::onCloseMarket);
        net.kroia.modutilities.gui.GuiColors.setButtonColor(closeMarketButton, net.kroia.modutilities.gui.GuiColors.DANGER);
        setAllowed(closeMarketButton, false, tr("close_market_confirm_msg"));
        closeConfirmBox.setOnTextChanged(t -> setAllowed(closeMarketButton, nameMatches(closeConfirmBox), tr("close_market_confirm_msg")));
        closeDivider = new net.kroia.banksystem.screen.uiElements.HorizontalDivider();
        net.kroia.modutilities.gui.GuiColors.setButtonColor(dissolveButton, net.kroia.modutilities.gui.GuiColors.DANGER);

        addChild(warningLabel);
        addChild(transferHeader);
        addChild(targetLabel);
        addChild(targetPickerButton);
        addChild(transferButton);
        addChild(divider);
        addChild(dissolveHeader);
        addChild(dissolveHintLabel);
        addChild(dissolveConfirmBox);
        addChild(dissolveButton);
        addChild(closeHintLabel);
        addChild(closeConfirmBox);
        addChild(closeMarketButton);
        addChild(closeDivider);
        showCloseMarket(false);
        if (dev.architectury.platform.Platform.isModLoaded("stockmarket")) {
            AsyncCompanyManager.marketExistsForCompanyAsync(screen.getCompanyId()).thenAccept(out -> onClientThread(() ->
                    showCloseMarket(out != null && out.code() == AsyncCompanyManager.MARKET_EXISTS_YES)));
        }
    }

    private void showCloseMarket(boolean show) {
        hasMarket = show;
        closeHintLabel.setEnabled(show);
        closeConfirmBox.setEnabled(show);
        closeMarketButton.setEnabled(show);
        closeDivider.setEnabled(show);
        layoutChangedInternal();
    }

    private static String tr(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

    private String canonicalName() {
        var info = screen.info();
        return info != null && info.present() ? info.name() : screen.getCompanyName();
    }

    private boolean nameMatches(TextBox box) {
        String canonical = canonicalName();
        return !canonical.isEmpty() && box.getText().equals(canonical);
    }

    /** Only workers can become founder, so only they are offered. */
    private void onPickTarget() {
        var info = screen.info();
        if (info == null || !info.present()) return;
        openTargetPicker(info.bankAccountNr());
    }

    /** Public for the GUI test. */
    public void openTargetPicker(int accountNr) {
        var bank = screen.clientBankManager();
        UUID self = screen.callerUUID();
        BankSystemGuiScreen.switchScreen(new PickerPopup<BankUserData>(screen, PlayerPickerPopup.TITLE, PlayerPickerPopup.CANCEL,
                Component.translatable(PREFIX + "no_other_workers"), u -> u.userName, this::chooseTarget) {
            {
                bank.getBankAccountDataAsync(accountNr).whenComplete((data, ex) -> onClientThread(() -> {
                    if (data == null) fail(Component.translatable("gui.banksystem.request.could_not_load"));
                    else setItems(data.users.values().stream()
                            .filter(u -> !u.userUUID.equals(self)) // the server refuses anyone who is a founder already
                            .sorted(Comparator.comparing((BankUserData u) -> u.userName, String.CASE_INSENSITIVE_ORDER))
                            .toList());
                }));
            }
        });
    }

    private void chooseTarget(BankUserData target) {
        selectedTarget = target;
        targetPickerButton.setText(target.userName);
        setAllowed(transferButton, true, "");
    }

    private void onTransfer() {
        BankUserData target = selectedTarget;
        if (target == null) return;
        String msg = tr("transfer_confirm_msg")
                .replace("%company%", canonicalName())
                .replace("%target%", target.userName);
        BankSystemGuiScreen.switchScreen(new QuestionScreen(screen, tr("transfer_confirm_title"), msg, tr("transfer"),
                () -> AsyncCompanyManager.transferFounderAsync(canonicalName(), screen.callerUUID(), target.userUUID)
                        .thenAccept(out -> onClientThread(() -> {
                            if (out != null && out.resultCode() == AsyncCompanyManager.CODE_OK) {
                                screen.onClose();
                            } else {
                                error(out != null && out.resultCode() == AsyncCompanyManager.CODE_NOT_A_WORKER
                                        ? tr("transfer_not_worker").replace("%target%", target.userName) : tr("action_failed"));
                            }
                        }))).danger());
    }

    private void onDissolve() {
        if (!nameMatches(dissolveConfirmBox)) return;
        BankSystemGuiScreen.switchScreen(new QuestionScreen(screen, tr("dissolve_confirm_title"),
                tr("dissolve_confirm_msg") + "\n" + canonicalName(), tr("dissolve_action"),
                () -> AsyncCompanyManager.dissolveCompanyAsync(canonicalName(), screen.callerUUID())
                        .thenAccept(out -> onClientThread(() -> {
                            if (out != null && out.resultCode() == AsyncCompanyManager.CODE_OK) {
                                screen.onClose();
                            } else {
                                error(tr("action_failed"));
                            }
                        }))).danger());
    }

    private void onCloseMarket() {
        if (!nameMatches(closeConfirmBox)) return;
        BankSystemGuiScreen.switchScreen(new QuestionScreen(screen, tr("close_market_confirm_title"),
                tr("close_market_permanent_msg"), tr("close_market"),
                () -> AsyncCompanyManager.closeShareMarketAsync(screen.getCompanyId(), screen.callerUUID())
                        .thenAccept(out -> onClientThread(() -> {
                            int status = out == null ? AsyncCompanyManager.SM_STATUS_UNAVAILABLE : out.status();
                            if (status == AsyncCompanyManager.SM_STATUS_SUCCESS) {
                                BankSystemGuiScreen.switchScreen(new InfoScreen(screen, tr("tab.market"), tr("close_market_success")));
                            } else {
                                error(MarketTabBody.errorText(status));
                            }
                            screen.refreshInfo(); // the Market tab shows the new state
                        }))).danger());
    }

    private void error(String message) {
        BankSystemGuiScreen.switchScreen(new InfoScreen(screen, tr("error_title"), message));
    }

    @Override
    protected void layoutChanged() {
        int w = getWidth();
        int inputX = PADDING + LABEL_WIDTH + ROW_SPACING;
        int inputW = w - inputX - PADDING;
        int y = PADDING;
        warningLabel.setBounds(PADDING, y, w - 2 * PADDING, ROW_HEIGHT);
        y += ROW_HEIGHT + SECTION_SPACING;
        transferHeader.setBounds(PADDING, y, w - 2 * PADDING, ROW_HEIGHT);
        y += ROW_HEIGHT + ROW_SPACING;
        int buttonW = 120; // wider if a translation needs it
        for (Button b : new Button[]{transferButton, closeMarketButton, dissolveButton})
            if (b != null) buttonW = Math.max(buttonW, b.getTextWidth(b.getText()) + 12);
        int buttonX = w - PADDING - buttonW;
        targetLabel.setBounds(PADDING, y, LABEL_WIDTH, ROW_HEIGHT);
        targetPickerButton.setBounds(inputX, y, Math.min(160, buttonX - ROW_SPACING - inputX), ROW_HEIGHT);
        transferButton.setBounds(buttonX, y, buttonW, ROW_HEIGHT);
        y += ROW_HEIGHT + ROW_SPACING;
        divider.setBounds(PADDING, y, w - 2 * PADDING, 1);
        y += 1 + ROW_SPACING;
        if (hasMarket) {
            closeHintLabel.setBounds(PADDING, y, w - 2 * PADDING, ROW_HEIGHT);
            y += ROW_HEIGHT + ROW_SPACING;
            closeConfirmBox.setBounds(PADDING, y, buttonX - ROW_SPACING - PADDING, ROW_HEIGHT);
            closeMarketButton.setBounds(buttonX, y, buttonW, ROW_HEIGHT);
            y += ROW_HEIGHT + ROW_SPACING;
            closeDivider.setBounds(PADDING, y, w - 2 * PADDING, 1);
            y += 1 + ROW_SPACING;
        }
        dissolveHeader.setBounds(PADDING, y, w - 2 * PADDING, ROW_HEIGHT);
        y += ROW_HEIGHT + ROW_SPACING;
        dissolveHintLabel.setBounds(PADDING, y, w - 2 * PADDING, ROW_HEIGHT);
        y += ROW_HEIGHT + ROW_SPACING;
        dissolveConfirmBox.setBounds(PADDING, y, buttonX - ROW_SPACING - PADDING, ROW_HEIGHT);
        dissolveButton.setBounds(buttonX, y, buttonW, ROW_HEIGHT);
    }
}
