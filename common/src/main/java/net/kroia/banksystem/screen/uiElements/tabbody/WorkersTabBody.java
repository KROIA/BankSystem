package net.kroia.banksystem.screen.uiElements.tabbody;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.clientdata.UserData;
import net.kroia.banksystem.networking.general.UpdateBankAccountRequest;
import net.kroia.banksystem.screen.custom.BankAccountManagementScreen;
import net.kroia.banksystem.screen.custom.CompanyManagementScreen;
import net.kroia.banksystem.screen.uiElements.BankUserWidget;
import net.kroia.banksystem.screen.uiElements.PlayerPickerPopup;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.InfoScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.*;

/**
 * Task #51 (v2.1.0, spec §2) — Workers tab: every user with permissions on the
 * company's bound bank account.  MANAGE/founder users get full edit controls
 * (permission edit + remove via {@link BankUserWidget}); read-only viewers see
 * name-only rows.
 */
public class WorkersTabBody extends TabBody {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".company_management_screen.";

    private final Label titleLabel;
    private final Label appliesLabel;
    private final VerticalListView userList;
    private final Button addUserButton;
    private final Button openAccountButton;
    private final boolean canManage;

    /** Live widget map — keyed by UUID for dedup and targeted removal. */
    private final Map<UUID, BankUserWidget> userWidgets = new LinkedHashMap<>();

    public WorkersTabBody(CompanyManagementScreen screen) {
        super(screen);
        this.canManage = screen.canManageNow() || screen.isFounderNow();

        titleLabel = new Label(Component.translatable(PREFIX + "workers_list_title").getString());
        titleLabel.setAlignment(Label.Alignment.LEFT);

        appliesLabel = new Label(Component.translatable(PREFIX + "workers_apply_at_once").getString());
        appliesLabel.setAlignment(Label.Alignment.LEFT);
        appliesLabel.setTextColor(net.kroia.modutilities.gui.GuiColors.SECONDARY_TEXT);
        appliesLabel.setEnabled(canManage);

        userList = new VerticalListView();
        LayoutGrid l = new LayoutGrid();
        l.columns = 1; l.rows = 0; l.spacing = 2; l.padding = 2;
        l.stretchX = true; l.stretchY = false;
        l.alignment = GuiElement.Alignment.TOP;
        userList.setLayout(l);

        addUserButton = new Button(
                Component.translatable(PREFIX + "add_worker").getString(), this::onAddUser);
        openAccountButton = new Button(
                Component.translatable(PREFIX + "open_bank_account").getString(), this::onOpenAccount);

        addUserButton.setEnabled(canManage);

        addChild(titleLabel);
        addChild(appliesLabel);
        addChild(userList);
        addChild(addUserButton);
        addChild(openAccountButton);

        userList.addChild(new Label(Component.translatable(PREFIX + "stats_loading").getString()));
        fetchUsers();
    }

    // ------------------------------------------------------------------
    // Data fetch + population
    // ------------------------------------------------------------------

    private void fetchUsers() {
        var info = screen.info();
        if (info == null || !info.present()) {
            showPlaceholder();
            return;
        }
        screen.clientBankManager().getBankAccountDataAsync(info.bankAccountNr())
                .whenComplete((data, ex) -> onClientThread(() -> {
                    if (ex != null) showPlaceholder("gui." + BankSystemMod.MOD_ID + ".request.could_not_load"); // Issue #95
                    else populate(data);
                }));
    }

    private void showPlaceholder() {
        showPlaceholder(PREFIX + "workers_no_users");
    }

    private void showPlaceholder(String key) {
        userList.removeChilds();
        userList.addChild(new Label(Component.translatable(key).getString()));
        userWidgets.clear();
        layoutChangedInternal();
    }

    private void populate(BankAccountData data) {
        if (data == null) {
            showPlaceholder();
            return;
        }
        var info = screen.info();
        List<String> founders = (info != null && info.founderNames() != null)
                ? info.founderNames() : List.of();

        userList.removeChilds();
        userWidgets.clear();

        for (BankUserData u : data.users.values()) {
            BankUserWidget widget = new BankUserWidget(u, this::scheduleRemove, canManage, screen);
            widget.setOnPermissionChanged(this::save);
            // Founders' remove buttons are locked — founder management is the Danger tab's domain.
            if (founders.contains(u.userName)) {
                widget.setRemoveButtonEnabled(false);
            }
            userWidgets.put(u.userUUID, widget);
            userList.addChild(widget);
        }

        if (userWidgets.isEmpty()) {
            showPlaceholder();
            return;
        }
        refreshRemoveButtonStates(founders);
        layoutChangedInternal();
    }

    /**
     * Founders can never be removed here. Everybody else is removable as long as a
     * founder row is present — a founder always keeps MANAGE on the bound account, so
     * removing the last worker cannot orphan it. The "last one standing" lock only
     * applies when no founder is in the list at all.
     */
    private void refreshRemoveButtonStates(List<String> founders) {
        boolean founderPresent = userWidgets.values().stream()
                .anyMatch(w -> founders.contains(w.getUserData().userName));
        long nonFounderCount = userWidgets.values().stream()
                .filter(w -> !founders.contains(w.getUserData().userName))
                .count();
        for (BankUserWidget w : userWidgets.values()) {
            boolean isFounder = founders.contains(w.getUserData().userName);
            if (isFounder) {
                w.setRemoveButtonEnabled(false);
            } else {
                w.setRemoveButtonEnabled(founderPresent || nonFounderCount > 1);
            }
        }
    }

    /** Asks, then removes the worker. Both run after the click pass, so the list is not changed while it is drawn. */
    private void scheduleRemove(BankUserWidget widget) {
        BankSystemGuiScreen.switchScreen(new QuestionScreen(screen,
                Component.translatable(PREFIX + "remove_worker_title").getString(),
                Component.translatable(PREFIX + "remove_worker_msg", widget.getUserData().userName).getString(),
                Component.translatable(PREFIX + "remove_worker_action").getString(),
                () -> remove(widget)).danger());
    }

    private void remove(BankUserWidget widget) {
        userList.removeChild(widget);
        userWidgets.remove(widget.getUserData().userUUID);
        var info = screen.info();
        List<String> founders = (info != null && info.founderNames() != null)
                ? info.founderNames() : List.of();
        refreshRemoveButtonStates(founders);
        layoutChangedInternal();
        save();
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private void onAddUser() {
        if (!canManage) return;
        BankSystemGuiScreen.switchScreen(new PlayerPickerPopup(screen, this::addWorker));
    }

    private void addWorker(String name) {
        screen.clientBankManager().getBankManagerDataAsync().thenAccept(data -> onClientThread(() -> {
            if (data == null) return;
            UserData user = data.userMapData().userMap().values().stream()
                    .filter(u -> u.userName().equals(name)).findFirst().orElse(null);
            if (user == null || userWidgets.containsKey(user.userUUID())) return;
            BankUserData bud = new BankUserData(user.userUUID(), user.userName(), BankPermission.DEPOSIT.getValue());
            BankUserWidget widget = new BankUserWidget(bud, this::scheduleRemove, canManage, screen);
            widget.setOnPermissionChanged(this::save);
            userWidgets.put(user.userUUID(), widget);
            userList.addChild(widget);
            var info = screen.info();
            List<String> founders = (info != null && info.founderNames() != null)
                    ? info.founderNames() : List.of();
            refreshRemoveButtonStates(founders);
            layoutChangedInternal();
            save();
        }));
    }

    /** Pushes the current worker roster + permissions to the server. Fired by every edit. */
    private void save() {
        if (!canManage) return;
        var info = screen.info();
        if (info == null || !info.present()) return;

        Map<UUID, Integer> setUsers = new HashMap<>();
        for (BankUserWidget w : userWidgets.values()) {
            BankUserData ud = w.getUserData();
            setUsers.put(ud.userUUID, ud.permissions);
        }

        UpdateBankAccountRequest.InputData input = new UpdateBankAccountRequest.InputData(
                info.bankAccountNr(),
                "",          // no account-name change
                null,        // no icon change
                List.of(),   // no bank-slot changes
                setUsers);

        // Issue #95: on a refusal or no answer, say so and reload the server's roster instead of
        // leaving the edit on screen as if it was saved.
        screen.clientBankManager().requestUpdateBankAccount(input)
                .whenComplete((data, ex) -> onClientThread(() -> {
                    if (ex == null && data != null) {
                        populate(data);
                        return;
                    }
                    BankSystemGuiScreen.switchScreen(new InfoScreen(screen,
                            Component.translatable(PREFIX + "error_title").getString(),
                            Component.translatable(ex != null ? "gui." + BankSystemMod.MOD_ID + ".request.no_answer"
                                    : PREFIX + "action_failed").getString()));
                    fetchUsers();
                }));
    }

    private void onOpenAccount() {
        var info = screen.info();
        if (info == null || !info.present()) return;
        BankAccountManagementScreen.openScreen(info.bankAccountNr(), screen, false);
    }

    // ------------------------------------------------------------------
    // TabBody contract
    // ------------------------------------------------------------------

    @Override
    public void onInfoUpdated() {
        fetchUsers();
    }

    @Override
    protected void layoutChanged() {
        int w = getWidth();
        int h = getHeight();

        // Title row
        titleLabel.setBounds(PADDING, PADDING, w - 2 * PADDING, ROW_HEIGHT);
        appliesLabel.setBounds(PADDING, PADDING + ROW_HEIGHT, w - 2 * PADDING, ROW_HEIGHT);
        int listTop = PADDING + 2 * ROW_HEIGHT + ROW_SPACING;

        // Bottom row: all action buttons side-by-side
        int btnRowY = h - PADDING - ROW_HEIGHT;
        int openBtnW = Math.min(220, w - 2 * PADDING);

        if (canManage) {
            int manageBtnW = Math.min(120, w - 2 * PADDING - ROW_SPACING - openBtnW);
            addUserButton.setBounds(PADDING, btnRowY, manageBtnW, ROW_HEIGHT);
        } else {
            addUserButton.setBounds(0, 0, 0, 0);
        }
        openAccountButton.setBounds(w - PADDING - openBtnW, btnRowY, openBtnW, ROW_HEIGHT);

        // User list fills all space between title and the button row
        int listHeight = Math.max(ROW_HEIGHT, btnRowY - ROW_SPACING - listTop);
        userList.setBounds(PADDING, listTop, w - 2 * PADDING, listHeight);
    }
}
