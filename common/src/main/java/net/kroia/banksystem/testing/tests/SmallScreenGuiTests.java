package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.clientdata.ItemInfoData;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.entity.custom.BankTerminalBlockEntity;
import net.kroia.banksystem.minecraft.menu.custom.BankTerminalContainerMenu;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.screen.custom.BankDownloadScreen;
import net.kroia.banksystem.screen.custom.BankTerminalScreen;
import net.kroia.banksystem.screen.custom.ModSettingsScreen;
import net.kroia.banksystem.screen.custom.TransfersScreen;
import net.kroia.banksystem.screen.uiElements.ItemInfoWidget;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** BS-390 on the client: screen state only, nothing is shown and no answer is waited for. Register on the client only. */
public class SmallScreenGuiTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("download_accounts_need_withdraw", this::downloadPermission);
        addTest("settings_apply_off_after_failed_load", this::applyOffAfterFailedLoad);
        addTest("account_search_keeps_amount_order", this::searchKeepsOrder);
        addTest("terminal_search_keeps_could_not_load", this::terminalCouldNotLoad);
        addTest("audit_columns_do_not_overlap", this::auditColumns);
        addTest("button_texts_fit_in_every_language", this::buttonTextsFit);
        addTest("transfer_form_stays_inside_the_window", this::transferFormInside);
        addTest("forms_stay_inside_the_window", this::formsInside);
        addTest("transfer_form_same_after_other_tab", this::transferFormAfterOtherTab);
        addTest("card_settings_have_padding_and_wide_lists", this::cardSettingsPadding);
        addTest("payout_history_shows_an_entry", this::payoutHistory);
        addTest("download_headers_cut_off_with_hover_text", this::downloadHeaders);
        addTest("icons_in_list_rows_have_free_space", this::rowIcons);
        addTest("long_names_in_the_history_are_whole_in_the_hover_text", this::historyHoverText);
    }

    private TestResult downloadPermission() {
        int filter = Gui.onClient(() -> BankDownloadScreen.accountSelection(null,
                Minecraft.getInstance().player.getUUID(), accountNr -> {}).permissionFilter());
        return assertEquals(BankPermission.WITHDRAW.getValue(), filter);
    }

    private TestResult applyOffAfterFailedLoad() {
        boolean clickable = Gui.onClient(() -> {
            ModSettingsScreen screen = new ModSettingsScreen(null);
            screen.handleResponse(null, ""); // the load got no answer
            return screen.isApplyClickable();
        });
        return assertFalse("Apply usable without loaded settings", clickable);
    }

    /** Every column of the audit list has room of its own, down to a 1280x960 window at GUI scale 3. */
    private TestResult auditColumns() {
        String widths = Gui.onClient(() -> {
            var screen = new net.kroia.banksystem.screen.custom.AuditScreen(1);
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
            StringBuilder tooSmall = new StringBuilder();
            try {
                var colW = screen.getClass().getDeclaredField("colW");
                colW.setAccessible(true);
                for (int width : new int[]{640, 426}) {
                    net.kroia.testkit.compat.InputCompat.resize(screen, width, 320);
                    for (int w : (int[]) colW.get(screen))
                        if (w < 12) tooSmall.append(width).append(": ").append(java.util.Arrays.toString((int[]) colW.get(screen))).append(' ');
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            } finally {
                screen.onClose();
            }
            return tooSmall.toString();
        });
        return assertEquals("", widths);
    }

    /** The Bank Terminal and the bank settings at 1920x1080, GUI scale 2: no text is wider than its button or label. */
    private TestResult buttonTextsFit() {
        StringBuilder clipped = new StringBuilder();
        inEveryLanguage(code -> {
            clippedTexts(code, SmallScreenGuiTests::terminal, clipped);
            clippedTexts(code, net.kroia.banksystem.screen.custom.BankSystemSettingScreen::new, clipped);
        });
        return assertEquals("", clipped.toString());
    }

    private static BankTerminalScreen terminal() {
        var inventory = Minecraft.getInstance().player.getInventory();
        return new BankTerminalScreen(new BankTerminalContainerMenu(9_502, inventory,
                new BankTerminalBlockEntity(BlockPos.ZERO, BankSystemBlocks.BANK_TERMINAL_BLOCK.get().defaultBlockState())),
                inventory, Component.empty());
    }

    private static void inEveryLanguage(java.util.function.Consumer<String> check) {
        Minecraft mc = Minecraft.getInstance();
        var before = net.minecraft.locale.Language.getInstance();
        try {
            for (String code : List.of("en_us", "de_de", "de_ch", "zh_cn")) {
                Gui.onClient(() -> net.minecraft.locale.Language.inject(net.minecraft.client.resources.language.ClientLanguage
                        .loadFrom(mc.getResourceManager(), List.of("en_us", code), false)));
                check.accept(code);
            }
        } finally {
            Gui.onClient(() -> net.minecraft.locale.Language.inject(before));
        }
    }

    /** BS-398: in Minecraft's default window (427x240) every element of the form is fully shown, in each state and language. */
    private TestResult transferFormInside() {
        StringBuilder bad = new StringBuilder();
        inEveryLanguage(code -> Gui.onClient(() -> {
            var screen = new TransfersScreen(null, Integer.MAX_VALUE); // no such account: only the form counts
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
            try {
                for (TransferForm form : TransferForm.values()) {
                    form.apply(screen);
                    Inside.resize(screen, 427, 240);
                    String cut = Inside.cutOff(screen);
                    if (!cut.isEmpty()) bad.append(code).append(' ').append(form).append(": ").append(cut).append('\n');
                }
            } finally {
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
            }
        }));
        return assertEquals("", bad.toString());
    }

    /** BS-398: the other forms with buttons or fields that a low or narrow window could push out. */
    private TestResult formsInside() {
        var player = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        var payout = new net.kroia.banksystem.banking.company.PayoutSchedule(1L, player, 150_000L, 72_000L, 0L, false, 0L, player, 1,
                "Tester", "Tester", net.kroia.banksystem.banking.company.PayoutSchedule.Mode.FIXED_PAYOUT,
                net.kroia.banksystem.banking.company.PayoutSchedule.MONEY_CURRENCY, 150_000L, 1);
        List<java.util.function.Supplier<net.minecraft.client.gui.screens.Screen>> forms = List.of(
                SmallScreenGuiTests::terminal,
                () -> new net.kroia.banksystem.screen.custom.PayDividendScreen(null, Integer.MAX_VALUE, player),
                () -> new net.kroia.banksystem.screen.uiElements.PayMissedPopupScreen(null, Integer.MAX_VALUE, payout, player, () -> {}),
                () -> new net.kroia.banksystem.screen.custom.PayoutEditScreen(null, Integer.MAX_VALUE, payout, player, true, () -> {}),
                () -> new net.kroia.banksystem.screen.custom.CardStamperFormScreen(null),
                SmallScreenGuiTests::cardSettings,
                () -> new net.kroia.banksystem.screen.custom.CompanyManagementScreen(Integer.MAX_VALUE, "Test", true, true));
        StringBuilder bad = new StringBuilder();
        inEveryLanguage(code -> {
            for (var form : forms)
                Gui.onClient(() -> {
                    var screen = form.get();
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
                    try {
                        Inside.resize(screen, 427, 240);
                        String cut = Inside.cutOff(screen);
                        if (!cut.isEmpty())
                            bad.append(code).append(' ').append(screen.getClass().getSimpleName()).append(": ").append(cut).append('\n');
                    } finally {
                        net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
                    }
                });
        });
        return assertEquals("", bad.toString());
    }

    /** The card settings of the account management: two members and two limits. */
    private static net.kroia.banksystem.screen.custom.CardSettingsScreen cardSettings() {
        var member = new java.util.UUID(0, 1);
        return new net.kroia.banksystem.screen.custom.CardSettingsScreen(null, new PaymentRequest.CardView(1, "Test", 1, "Test", 0xFFFFFF, true,
                List.of(new PaymentRequest.CardUser(member, "Tester")),
                List.of(new PaymentRequest.CardLimitView(new ItemID((short) 1), 50_000L, 0L, 0L), new PaymentRequest.CardLimitView(new ItemID((short) 2), 6_400L, 0L, 0L)),
                net.kroia.banksystem.banking.card.CardSpec.PERIOD_DAY, -1L, 0L, true),
                Map.of(member, "Tester", new java.util.UUID(0, 2), "Tester 2"), edit -> {});
    }

    /** In the card settings only the two lists touch the panel's edges, and a whole limit row fits, in both screens that have them. */
    private TestResult cardSettingsPadding() {
        StringBuilder bad = new StringBuilder();
        List<java.util.function.Supplier<net.kroia.modutilities.gui.client.GuiScreen>> screens = List.of(
                SmallScreenGuiTests::cardSettings, () -> new net.kroia.banksystem.screen.custom.CardStamperFormScreen(null));
        inEveryLanguage(code -> Gui.onClient(() -> {
            for (var make : screens) {
                var screen = make.get();
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
                try {
                    Inside.resize(screen, 427, 240);
                    GuiElement panel = screen.getGui().getElements().stream()
                            .filter(e -> e instanceof net.kroia.banksystem.screen.uiElements.CardSettingsElement).findFirst().orElseThrow();
                    for (GuiElement e : panel.getRenderedChilds()) {
                        boolean list = e instanceof net.kroia.modutilities.gui.elements.VerticalListView;
                        if (list ? e.getLeft() != 0 || e.getWidth() != panel.getWidth() || e.getHeight() < 24
                                : e.getLeft() < 5 || e.getRight() > panel.getWidth() - 5 || e.getTop() < 1)
                            bad.append(code).append(' ').append(screen.getClass().getSimpleName()).append(' ').append(e.getClass().getSimpleName())
                                    .append(' ').append(e.getLeft()).append(',').append(e.getTop()).append(' ').append(e.getWidth()).append('x')
                                    .append(e.getHeight()).append(" in ").append(panel.getWidth()).append('x').append(panel.getHeight()).append('\n');
                    }
                } finally {
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
                }
            }
        }));
        return assertEquals("", bad.toString());
    }

    private enum TransferForm {
        ONE_TIME(false, 2, true, 0), REPEAT(true, 2, true, 0), CUSTOM(true, 3, true, 0), COUNTED(true, 3, false, 0), EDIT(true, 3, false, 1);

        private final boolean repeat, forever;
        private final int interval;
        private final long order;

        TransferForm(boolean repeat, int interval, boolean forever, long order) {
            this.repeat = repeat;
            this.interval = interval;
            this.forever = forever;
            this.order = order;
        }

        void apply(TransfersScreen screen) {
            try {
                ((CheckBox) field("repeatCheckBox").get(screen)).setChecked(repeat);
                ((CheckBox) field("foreverCheckBox").get(screen)).setChecked(forever);
                field("intervalIdx").setInt(screen, interval);
                field("editOrderId").setLong(screen, order);
                var state = TransfersScreen.class.getDeclaredMethod("applyRepeatState");
                state.setAccessible(true);
                state.invoke(screen);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private static java.lang.reflect.Field field(String name) throws NoSuchFieldException {
            var field = TransfersScreen.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }
    }

    /** BS-398: a list that arrives while another tab is open lays the hidden form out; its rows must not move by that. */
    private TestResult transferFormAfterOtherTab() {
        var font = Gui.onClient(() -> {
            new TransfersScreen(null, Integer.MAX_VALUE); // the first library screen installs the font
            return net.kroia.modutilities.gui.Gui.getFallbackGraphics();
        });
        net.kroia.modutilities.gui.Gui.setFallbackGraphics(font); // hands it to this thread: the client thread gets the estimate
        try {
            return Gui.onClient(() -> {
                var screen = new TransfersScreen(null, Integer.MAX_VALUE);
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
                try {
                    var submit = (net.kroia.modutilities.gui.elements.Button) TransferForm.field("submitButton").get(screen);
                    var tabs = (net.kroia.modutilities.gui.elements.TabElement) TransferForm.field("tabs").get(screen);
                    Inside.resize(screen, 427, 240);
                    int shown = submit.getTop();
                    tabs.selectTab(3);
                    Inside.resize(screen, 427, 240);
                    return assertEquals(shown, submit.getTop());
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                } finally {
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
                }
            });
        } finally {
            Gui.onClient(() -> net.kroia.modutilities.gui.Gui.setFallbackGraphics(font));
        }
    }

    /** BS-403: at 427x240 a whole entry of the payout history is visible, and no two controls of the editor overlap. */
    private TestResult payoutHistory() {
        StringBuilder bad = new StringBuilder();
        var player = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        inEveryLanguage(code -> Gui.onClient(() -> {
            for (var mode : List.of(net.kroia.banksystem.banking.company.PayoutSchedule.Mode.FIXED_PAYOUT, net.kroia.banksystem.banking.company.PayoutSchedule.Mode.ONE_TIME))
                for (long interval : new long[]{72_000L, 84_000L}) { // 84'000 ticks: the field for a custom interval is shown
                    var screen = new net.kroia.banksystem.screen.custom.PayoutEditScreen(null, Integer.MAX_VALUE,
                            new net.kroia.banksystem.banking.company.PayoutSchedule(1L, player, 150_000L, interval, 0L, false, 0L, player, 1, "Tester", "Tester",
                                    mode, net.kroia.banksystem.banking.company.PayoutSchedule.MONEY_CURRENCY, 150_000L, 1), player, true, () -> {});
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
                    try {
                        Inside.resize(screen, 427, 240);
                        var field = screen.getClass().getDeclaredField("historyListView");
                        field.setAccessible(true);
                        GuiElement list = (GuiElement) field.get(screen);
                        if (list.getHeight() < 15 + 4) bad.append(code).append(' ').append(mode).append(": history list ").append(list.getHeight()).append(" high\n");
                        List<GuiElement> shown = screen.getGui().getElements().stream().filter(e -> e.isEnabled() && e.getHeight() > 0
                                && !(e instanceof net.kroia.modutilities.gui.elements.Frame)).toList();
                        for (int i = 0; i < shown.size(); i++)
                            for (int j = i + 1; j < shown.size(); j++)
                                if (area(shown.get(i)).intersects(area(shown.get(j))))
                                    bad.append(code).append(' ').append(mode).append(' ').append(interval).append(": ").append(shown.get(i).getClass().getSimpleName()).append(area(shown.get(i)))
                                            .append(" overlaps ").append(shown.get(j).getClass().getSimpleName()).append(area(shown.get(j))).append('\n');
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    } finally {
                        net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
                    }
                }
        }));
        return assertEquals("", bad.toString());
    }

    private static java.awt.Rectangle area(GuiElement e) {
        return new java.awt.Rectangle(e.getLeft(), e.getTop(), e.getWidth(), e.getHeight());
    }

    /** BS-403: a column header of the Download block that is too long ends in "..." and its hover text has the whole word. */
    private TestResult downloadHeaders() {
        StringBuilder bad = new StringBuilder();
        int[] cut = {0};
        inEveryLanguage(code -> Gui.onClient(() -> {
            var inv = Minecraft.getInstance().player.getInventory();
            var screen = new BankDownloadScreen(new net.kroia.banksystem.minecraft.menu.custom.BankDownloadContainerMenu(9504, inv,
                    new net.kroia.banksystem.minecraft.entity.custom.BankDownloadBlockEntity(net.minecraft.core.BlockPos.ZERO,
                            net.kroia.banksystem.minecraft.block.BankSystemBlocks.BANK_DOWNLOAD_BLOCK.get().defaultBlockState())), inv, net.minecraft.network.chat.Component.empty());
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
            try {
                Inside.resize(screen, 427, 240);
                Object menu = value(screen, "settingsMenu"), items = value(menu, "itemView");
                for (String name : List.of("bankBalanceLabel", "targetAmountLabel", "conditionLabel", "conditionValueLabel")) {
                    Label header = (Label) value(items, name);
                    String shown = header.getDisplayedText();
                    if (header.getTextWidth(shown) > header.getWidth()) bad.append(code).append(": ").append(header.getText()).append(" is wider than its column\n");
                    if (shown.equals(header.getText())) continue;
                    cut[0]++;
                    String hover = header.getHoverTooltipSupplier().get();
                    if (!hover.startsWith(header.getText() + "\n")) bad.append(code).append(": ").append(header.getText()).append(" is missing in ").append(hover).append('\n');
                }
            } finally {
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
            }
        }));
        if (cut[0] == 0) bad.append("no header was cut off: nothing tested");
        return assertEquals("", bad.toString());
    }

    private static Object value(Object owner, String name) {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass())
            try {
                var field = c.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException e) {
                // in a superclass
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        throw new IllegalStateException("no field " + name);
    }

    /** BS-401: 5 px in front of the icon in every kind of list row, and nothing leaves the row or covers the icon. */
    private TestResult rowIcons() {
        StringBuilder bad = new StringBuilder();
        Gui.onClient(() -> {
            ItemID item = new ItemID((short) 1);
            List<GuiElement> rows = new ArrayList<>();
            var account = new net.kroia.banksystem.screen.custom.BankAccountSelectionScreen.AccountButton(
                    new BankAccountData(1, LONG_NAMES.get(1), null, null, Map.of(), Map.of()));
            rows.add(account);
            rows.add(new net.kroia.banksystem.screen.custom.atm.MoneyElement(item.getStack(), row -> {}));
            try {
                var download = Class.forName(BankDownloadScreen.class.getName() + "$WithdrawOrderGuiElement")
                        .getDeclaredConstructor(ItemID.class, java.util.function.Consumer.class);
                download.setAccessible(true);
                java.util.function.Consumer<GuiElement> nothing = row -> {};
                rows.add((GuiElement) download.newInstance(item, nothing));
                var wire = net.kroia.banksystem.banking.company.AsyncCompanyManager.HistoryRowWire.class;
                var payout = Class.forName(net.kroia.banksystem.screen.custom.PayoutEditScreen.class.getName() + "$HistoryRowElement").getDeclaredConstructor(wire);
                payout.setAccessible(true);
                rows.add((GuiElement) payout.newInstance(new net.kroia.banksystem.banking.company.AsyncCompanyManager.HistoryRowWire(1, 1, 1, 1, null,
                        150_000L, 1_798_000_000_000L, 0, "Tester", LONG_NAMES.get(0), net.kroia.banksystem.banking.company.PayoutSchedule.MONEY_CURRENCY, 0)));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            var screen = longHistory();
            try {
                for (GuiElement row : rows) {
                    row.setRoot(screen.getGui()); // no layout without a window
                    row.setBounds(0, 0, 200, row.getHeight());
                }
                rows.add(shownHistoryRows(screen).keySet().iterator().next().getParent());
                for (GuiElement row : rows) {
                    GuiElement icon = row.getRenderedChilds().stream()
                            .filter(e -> e instanceof net.kroia.modutilities.gui.elements.ItemView).findFirst().orElseThrow();
                    if (icon.getLeft() != 5) bad.append(row.getClass().getSimpleName()).append(": icon at ").append(icon.getLeft()).append('\n');
                    for (GuiElement e : row.getRenderedChilds())
                        if (e != icon && (e.getLeft() < icon.getRight() || e.getWidth() < 0 || e.getRight() > row.getWidth()))
                            bad.append(row.getClass().getSimpleName()).append(": ").append(e.getClass().getSimpleName()).append(' ').append(e.getLeft())
                                    .append("..").append(e.getRight()).append(" in ").append(row.getWidth()).append('\n');
                }
            } finally {
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
            }
        });
        return assertEquals("", bad.toString());
    }

    /** Other accounts with names of the greatest length, one with spaces and one without. */
    private static final List<String> LONG_NAMES = List.of(
            "Savings of the Northern Harbour Trading Company 42", "W".repeat(ServerBankAccount.MAX_ACCOUNT_NAME_LENGTH));

    /** The History tab at 427x240 with more rows than fit. Client thread. */
    static TransfersScreen longHistory() {
        var screen = new TransfersScreen(null, Integer.MAX_VALUE);
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
        try {
            ((net.kroia.modutilities.gui.elements.TabElement) TransferForm.field("tabs").get(screen)).selectTab(2);
            TransferForm.field("historyGen").setInt(screen, -1); // drops the server's answer: these rows stay
            List<PaymentRequest.HistoryRow> rows = new ArrayList<>();
            for (int i = 0; i < 20; i++)
                rows.add(new PaymentRequest.HistoryRow(1_798_000_000_000L, (short) 1, -1_234_567L, 1_000 + i, LONG_NAMES.get(i % 2), "Tester", ""));
            var show = TransfersScreen.class.getDeclaredMethod("showHistoryPage", PaymentRequest.Output.class, int.class);
            show.setAccessible(true);
            ((GuiElement) TransferForm.field("historyList").get(screen)).removeChilds();
            show.invoke(screen, new PaymentRequest.Output(PaymentResult.OK, 0, false, List.of(), List.of(), List.of(), List.of(), rows, false), 0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        Inside.resize(screen, 427, 240);
        return screen;
    }

    /** The lowest visible point of each shown history row's text, by its label. Client thread. */
    static Map<Label, java.awt.Point> shownHistoryRows(TransfersScreen screen) {
        Map<Label, java.awt.Point> shown = new java.util.LinkedHashMap<>();
        try {
            for (GuiElement row : ((GuiElement) TransferForm.field("historyList").get(screen)).getChilds()) {
                var field = row.getClass().getDeclaredField("label");
                field.setAccessible(true);
                Label label = (Label) field.get(row);
                var at = label.getGlobalPosition();
                for (int y = at.y + label.getHeight() - 1; y >= at.y && !shown.containsKey(label); y--)
                    if (label.isOver(at.x + label.getWidth() / 2, y)) shown.put(label, new java.awt.Point(at.x, y));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return shown;
    }

    /** A history row too long for the window ends in "...", its hover text is the whole text and is drawn inside the window. */
    private TestResult historyHoverText() {
        StringBuilder bad = new StringBuilder();
        Gui.onClient(() -> {
            var screen = longHistory();
            var gui = screen.getGui();
            var real = gui.getGraphics();
            try {
                var shown = shownHistoryRows(screen);
                if (shown.size() < 4 || shown.size() >= 20) bad.append("rows shown: ").append(shown.size());
                shown.forEach((label, at) -> {
                    if (!label.getDisplayedText().endsWith("...")) bad.append("not shortened: ").append(label.getDisplayedText()).append('\n');
                    label.setHoverTooltipDelay(-1); // at once
                    for (int x : new int[]{at.x + 1, at.x + label.getWidth() / 2, at.x + label.getWidth() - 2}) {
                        float scale = gui.getGuiScale();
                        gui.storeMousePos((x + 0.5) * scale, (at.y + 0.5) * scale);
                        gui.storeScreenSize(screen.width, screen.height);
                        gui.setGraphicsBackend(new DrawnArea(real));
                        gui.renderTooltip(); // starts the delay
                        var drawn = new DrawnArea(real);
                        gui.setGraphicsBackend(drawn);
                        gui.renderTooltip();
                        gui.setGraphicsBackend(real);
                        String where = "mouse " + x + "," + at.y + ": ";
                        if (!drawn.text.toString().equals(label.getText().replaceAll("\\s", "")))
                            bad.append(where).append("hover text '").append(drawn.text).append("' instead of '").append(label.getText()).append("'\n");
                        if (drawn.area == null || !new java.awt.geom.Rectangle2D.Double(0, 0, screen.width, screen.height).contains(drawn.area))
                            bad.append(where).append("hover text drawn at ").append(drawn.area).append(" in ").append(screen.width).append('x').append(screen.height).append('\n');
                    }
                });
            } finally {
                gui.setGraphicsBackend(real);
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(null);
            }
        });
        return assertEquals("", bad.toString());
    }

    /** Draws nothing; notes the texts (without spaces) and the area they and their backgrounds cover on the screen. */
    private static final class DrawnArea implements net.kroia.modutilities.gui.IGraphics {
        private final net.kroia.modutilities.gui.IGraphics font;
        private final java.util.ArrayDeque<java.awt.geom.AffineTransform> poses = new java.util.ArrayDeque<>(List.of(new java.awt.geom.AffineTransform()));
        private final StringBuilder text = new StringBuilder();
        private java.awt.geom.Rectangle2D area;

        DrawnArea(net.kroia.modutilities.gui.IGraphics font) {
            this.font = font;
        }

        private void add(double x, double y, double width, double height) {
            var r = poses.peek().createTransformedShape(new java.awt.geom.Rectangle2D.Double(x, y, width, height)).getBounds2D();
            area = area == null ? r : area.createUnion(r);
        }

        @Override
        public void drawString(Object f, String line, int x, int y, int color) {
            text.append(line.replaceAll("\\s", ""));
            add(x, y, getTextWidth(line), getFontLineHeight());
        }

        @Override
        public void fill(int x1, int y1, int x2, int y2, int color) {
            add(x1, y1, x2 - x1, y2 - y1);
        }

        @Override
        public void translate(float x, float y, float z) {
            poses.peek().translate(x, y);
        }

        @Override
        public void scale(float x, float y, float z) {
            poses.peek().scale(x, y);
        }

        @Override
        public void pushPose() {
            poses.push(new java.awt.geom.AffineTransform(poses.peek()));
        }

        @Override
        public void popPose() {
            poses.pop();
        }

        @Override
        public int getFontLineHeight() {
            return font.getFontLineHeight();
        }

        @Override
        public int getTextWidth(String line) {
            return font.getTextWidth(line);
        }
    }

    private static void clippedTexts(String language, java.util.function.Supplier<net.minecraft.client.gui.screens.Screen> screen,
                                     StringBuilder out) {
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen.get()));
        try {
            for (var p : Gui.layoutProblems(1920, 1080, 2))
                if (p.kind() == net.kroia.testkit.gui.Layout.Kind.TEXT) out.append(language).append(' ').append(p).append("; ");
        } finally {
            Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(null));
        }
    }

    /** Typing in the search box after a failed load must not bring "Loading..." back. */
    private TestResult terminalCouldNotLoad() {
        String note = Gui.onClient(() -> {
            var terminal = new BankTerminalBlockEntity(BlockPos.ZERO,
                    BankSystemBlocks.BANK_TERMINAL_BLOCK.get().defaultBlockState());
            var player = Minecraft.getInstance().player;
            var screen = new BankTerminalScreen(new BankTerminalContainerMenu(9_501, player.getInventory(), terminal),
                    player.getInventory(), Component.empty());
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen); // onClose needs a shown screen
            try {
                var fail = BankTerminalScreen.class.getDeclaredMethod("showCouldNotLoad");
                var search = BankTerminalScreen.class.getDeclaredMethod("onSearchChanged", String.class);
                var listNote = BankTerminalScreen.class.getDeclaredField("listNote");
                fail.setAccessible(true);
                search.setAccessible(true);
                listNote.setAccessible(true);
                var rows = BankTerminalScreen.class.getDeclaredField("bankElements");
                rows.setAccessible(true);
                ((java.util.List<?>) rows.get(screen)).add(null); // a row from before the failed load
                fail.invoke(screen);
                if (!((java.util.List<?>) rows.get(screen)).isEmpty()) return "old rows kept: the next update adds none";
                search.invoke(screen, "a");
                Label label = (Label) listNote.get(screen);
                return label == null ? "" : label.getText();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            } finally {
                screen.onClose(); // drops the answers of the requests it sent
            }
        });
        String expected = Gui.onClient(() -> Component.translatable("gui.banksystem.request.could_not_load").getString());
        return assertEquals(expected, note);
    }

    private TestResult searchKeepsOrder() {
        ItemID item = new ItemID((short) 1);
        List<BankAccountData> accounts = new ArrayList<>();
        for (int nr = 1; nr <= 8; nr++) // the higher the number, the more it holds
            accounts.add(new BankAccountData(nr, "Account " + nr, null, null, Map.of(),
                    Map.of(item, new BankData(item, nr * 100L, 0L))));
        List<Integer> shown = Gui.onClient(() -> {
            ItemInfoWidget widget = new ItemInfoWidget();
            widget.setItemInfo(new ItemInfoData(item, 36, 0, accounts));
            widget.applyPlayerFiler("account");
            return widget.shownAccounts();
        });
        return assertEquals(List.of(8, 7, 6, 5, 4, 3, 2, 1), shown);
    }
}
