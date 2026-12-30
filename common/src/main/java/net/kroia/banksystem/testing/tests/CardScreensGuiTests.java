package net.kroia.banksystem.testing.tests;

import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.screen.custom.BankAccountManagementScreen;
import net.kroia.banksystem.screen.custom.CardInfoScreen;
import net.kroia.banksystem.screen.custom.CardSettingsScreen;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.CardScreensGuiFixtureRequest;
import net.kroia.banksystem.testing.CardScreensGuiFixtureRequest.Op;
import net.kroia.banksystem.testing.CardScreensGuiFixtureRequest.Output;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.autotest.ServerRole;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.kroia.testkit.gui.Layout;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * BS-330 C4: the card info screen (right-click on a held card) and the card list of the account management screen,
 * driven on the client. The fixture ({@link CardScreensGuiFixtureRequest}) gives the player an account with one card
 * and puts the card into their hand.
 * <p>
 * <b>Configs:</b> sp, mp and slave-trusted (the card is in a hand on the slave, its data on the master; the card
 * requests are forwarded). Skips on an untrusted slave (the master refuses its card changes) and with the master
 * down. Needs the ModUtilities GuiLocator. Register on the client only.
 */
public class CardScreensGuiTests extends TestSuite {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".";
    private static final int WAIT_TICKS = 600;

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
        addTest("info_screen_opens_from_held_card", this::infoOpens);
        addTest("info_screen_usage_bar_and_label", this::infoUsage);
        addTest("info_screen_shows_account_balance", this::infoBalance);
        addTest("info_screen_layout_scale_2_and_3", this::infoLayout);
        addTest("card_tooltip_has_account_and_id_only", this::tooltip);
        addTest("management_card_list_shows_the_card", this::listShows);
        addTest("management_disable_enable_reset_delete", this::manage);
        addTest("management_remove_member_and_disable_card_in_one_save", this::removeMemberAndDisable);
        addTest("management_card_settings_edit_limit", this::settingsEditLimit);
        addTest("management_card_settings_close_asks", this::settingsCloseAsks); // BS-388 K1
        addTest("management_admin_edits_foreign_card_in_creative_only", this::foreignCardCreativeOnly); // BS-361
        addTest("management_layout_scale_2_and_3", this::managementLayout);
        addTest("management_picked_icon_kept_until_the_save_is_accepted", this::iconPendingUntilSaved);
    }

    @Override
    public void teardown() {
        if (!skipsHere()) {
            try {
                fixture(Op.CLEANUP, 0, 0, 0);
            } catch (RuntimeException ignored) {
                // best effort: the next PREPARE removes leftovers
            }
        }
        if (Gui.screen() != null) Gui.close();
    }

    private static boolean skipsHere() {
        return AutoTest.isMasterDown() || AutoTest.serverRole() == ServerRole.SLAVE_UNTRUSTED;
    }

    private static Output fixture(Op op, int account, int card, int percent) {
        try {
            return CardScreensGuiFixtureRequest.INSTANCE
                    .sendRequestToServer(new CardScreensGuiFixtureRequest.Input(op, account, card, percent)).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("fixture " + op + " failed: " + e, e);
        }
    }

    private static Output waitState(Predicate<Output> done) {
        Output o = fixture(Op.STATE, 0, 0, 0);
        for (int i = 0; i < WAIT_TICKS / 5 && !done.test(o); i++) {
            Gui.waitTicks(5);
            o = fixture(Op.STATE, 0, 0, 0);
        }
        return o;
    }

    private static GuiNode waitFor(Predicate<GuiNode> filter, String what) {
        for (int i = 0; i < WAIT_TICKS && Gui.findAll(n -> n.visible() && filter.test(n)).isEmpty(); i++) Gui.waitTicks(1);
        return Gui.find(n -> n.visible() && filter.test(n), what);
    }

    private static GuiNode byId(String id) {
        return waitFor(n -> id.equals(n.name()), "#" + id);
    }

    /** Account with one card, the card in the main hand (waits until the client sees it). */
    private static Output prepareHeld() {
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fx;
        fixture(Op.GIVE, fx.account(), fx.card(), 0);
        // waitUntil already evaluates the condition on the client thread
        Gui.waitUntil(() -> {
            CardRef ref = StampedCardItem.getCardRef(Minecraft.getInstance().player.getMainHandItem());
            // the account too: a card left in the hand by an earlier suite can have the same card id
            return ref != null && ref.cardId() == fx.card() && ref.accountNr() == fx.account();
        }, WAIT_TICKS);
        return fx;
    }

    /** Right-click with the held card, like the use key (the item's use action on the client). */
    private static void useHeldCard() {
        if (Gui.screen() != null) Gui.close();
        Gui.onClient(() -> {
            Minecraft mc = Minecraft.getInstance();
            ItemStack stack = mc.player.getItemInHand(InteractionHand.MAIN_HAND);
            stack.getItem().use(mc.level, mc.player, InteractionHand.MAIN_HAND);
        });
    }

    private static void openInfo() {
        useHeldCard();
        Gui.waitForScreen(CardInfoScreen.class, 20);
        byId("card_info_bar_0");
        Gui.waitTicks(2);
    }

    private TestResult infoOpens() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = prepareHeld();
        if (fx.account() == 0) return fail("fixture not prepared");
        openInfo();
        GuiNode name = byId("card_info_name");
        GuiNode account = byId("card_info_account");
        GuiNode status = byId("card_info_status");
        GuiNode reset = byId("card_info_reset");
        String enabled = Component.translatable(PREFIX + "card_info.enabled").getString();
        if (!CardScreensGuiFixtureRequest.CARD_NAME.equals(name.text())) return fail("name: " + name);
        if (!account.text().contains(CardScreensGuiFixtureRequest.ACCOUNT) || !account.text().contains("#" + fx.account()))
            return fail("account: " + account);
        if (!enabled.equals(status.text())) return fail("status: " + status);
        // 1 day period, anchored at the stamp: a countdown of at most 1 day, ticking
        String first = reset.text();
        Gui.waitTicks(45);
        String later = byId("card_info_reset").text();
        if (first.isEmpty() || later.equals(first)) return fail("countdown does not tick: '" + first + "' -> '" + later + "'");
        return pass("info screen of card " + fx.card() + ": " + name.text() + ", " + account.text() + ", " + later);
    }

    private TestResult infoBalance() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = prepareHeld();
        if (fx.account() == 0) return fail("fixture not prepared");
        openInfo();
        GuiNode balance = byId("card_info_balance_0");
        String want = Gui.onClient(() -> Component.translatable(PREFIX + "card_info.balance", MoneyFormat.format(0L),
                net.kroia.banksystem.util.ItemDisplayName.of(net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID())).getString());
        return assertTrue("balance line '" + balance.text() + "' = '" + want + "'", want.equals(balance.text()));
    }

    private TestResult infoUsage() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = prepareHeld();
        if (fx.account() == 0) return fail("fixture not prepared");
        for (int pct : new int[]{0, 50, 100}) {
            fixture(Op.SET_USED, fx.account(), fx.card(), pct);
            openInfo();
            String want = MoneyFormat.format(CardScreensGuiFixtureRequest.LIMIT * pct / 100);
            String text = want + " / " + MoneyFormat.format(CardScreensGuiFixtureRequest.LIMIT);
            waitFor(n -> "card_info_limit_0".equals(n.name()) && text.equals(n.text()), "spent / limit " + text);
            Path shot = Screenshots.take("banksystem/card_info_" + pct + ".png");
            if (!Files.isRegularFile(shot)) return fail("no screenshot at " + pct + " %");
        }
        return pass("spent / limit at 0, 50 and 100 %; screenshots card_info_0/50/100.png");
    }

    private TestResult infoLayout() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = prepareHeld();
        if (fx.account() == 0) return fail("fixture not prepared");
        fixture(Op.SET_USED, fx.account(), fx.card(), 50);
        openInfo();
        return noCardProblems("card_info_");
    }

    private TestResult noCardProblems(String idPrefix) {
        for (int scale : new int[]{2, 3}) {
            List<Layout.Problem> problems = Gui.layoutProblems(1280, 720, scale);
            for (Layout.Problem p : problems) {
                if (touches(p.node(), idPrefix) || touches(p.other(), idPrefix))
                    return fail("GUI scale " + scale + ": " + p);
            }
        }
        return pass("no card element overlaps or leaves the screen at GUI scale 2 and 3");
    }

    private static boolean touches(GuiNode n, String idPrefix) {
        if (n == null) return false;
        return n.name() != null && n.name().startsWith(idPrefix);
    }

    private TestResult tooltip() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = prepareHeld();
        if (fx.account() == 0) return fail("fixture not prepared");
        List<String> lines = Gui.onClient(() -> {
            Minecraft mc = Minecraft.getInstance();
            ItemStack stack = mc.player.getMainHandItem();
            return stack.getTooltipLines(net.minecraft.world.item.Item.TooltipContext.of(mc.level), mc.player, TooltipFlag.NORMAL)
                    .stream().map(Component::getString).toList();
        });
        String all = String.join("|", lines);
        if (!all.contains("#" + fx.account()) || !all.contains("#" + fx.card())) return fail("tooltip lacks account / card id: " + all);
        if (all.contains(CardScreensGuiFixtureRequest.CARD_NAME) || all.contains(MoneyFormat.format(CardScreensGuiFixtureRequest.LIMIT)))
            return fail("tooltip shows private data: " + all);
        return pass("tooltip: " + all);
    }

    private void openManagement(int account) {
        Gui.onClient(() -> BankAccountManagementScreen.openScreen(account, null, false));
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
    }

    private TestResult listShows() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        fixture(Op.SET_USED, fx.account(), fx.card(), 50);
        openManagement(fx.account());
        byId("card_row_" + fx.card());
        String name = byId("card_name_" + fx.card()).text();
        String on = Component.translatable(PREFIX + "bank_account_management_screen.card_on").getString();
        GuiNode state = byId("card_state_" + fx.card());
        GuiNode bar = byId("card_bar_" + fx.card());
        if (!name.contains(CardScreensGuiFixtureRequest.CARD_NAME)) return fail("name: " + name);
        if (!on.equals(state.text())) return fail("state: " + state);
        if (bar.width() <= 0 || bar.height() <= 0) return fail("bar: " + bar);
        Gui.waitTicks(5);
        Path shot = Screenshots.take("banksystem/card_list.png");
        return assertTrue("card list shows '" + name + "', " + state.text() + "; " + shot, Files.isRegularFile(shot));
    }

    private TestResult manage() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        openManagement(fx.account());
        int id = fx.card();
        String p = PREFIX + "bank_account_management_screen.";
        // disable: pending (row shows Off, server unchanged) until Save changes
        Gui.click(byId("card_toggle_" + id));
        waitFor(n -> ("card_state_" + id).equals(n.name()) && Component.translatable(p + "card_off").getString().equals(n.text()), "state Off");
        Gui.waitTicks(10);
        if (!fixture(Op.STATE, 0, 0, 0).enabled()) return fail("Disable applied before Save changes");
        Gui.click(byId("account_save"));
        if (waitState(o -> !o.enabled()).enabled()) return fail("card still enabled after Disable + Save");
        // enable again
        Gui.click(byId("card_toggle_" + id));
        Gui.click(byId("account_save"));
        if (!waitState(Output::enabled).enabled()) return fail("card still disabled after Enable + Save");
        // reset used
        fixture(Op.SET_USED, fx.account(), id, 100);
        Gui.waitTicks(1);
        Gui.click(byId("card_reset_" + id));
        Gui.waitTicks(10);
        if (fixture(Op.STATE, 0, 0, 0).usedPercent() == 0) return fail("Reset applied before Save changes");
        Gui.click(byId("account_save"));
        Output afterReset = waitState(o -> o.usedPercent() == 0);
        if (afterReset.usedPercent() != 0) return fail("used not reset: " + afterReset);
        // delete: confirm popup, then pending (row gone, card still on the server) until Save changes
        Gui.click(byId("card_delete_" + id));
        Gui.waitForScreen(QuestionScreen.class, 20);
        String delete = Gui.onClient(() -> Component.translatable(p + "card_delete").getString());
        Gui.click(waitFor(n -> delete.equals(n.text()), "question: " + delete));
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
        for (int i = 0; i < 20 && !Gui.findAll(n -> n.visible() && ("card_row_" + id).equals(n.name())).isEmpty(); i++) Gui.waitTicks(1);
        if (!Gui.findAll(n -> n.visible() && ("card_row_" + id).equals(n.name())).isEmpty()) return fail("row still shown after Delete");
        Gui.waitTicks(10);
        if (!fixture(Op.STATE, 0, 0, 0).exists()) return fail("Delete applied before Save changes");
        Gui.click(byId("account_save"));
        Output gone = waitState(o -> !o.exists());
        return assertTrue("card deleted (state " + gone + ")", !gone.exists() && gone.cards() == 0);
    }

    /** BS-355: the pending card edit still lists the member removed by the same save; it must go through all the same. */
    private TestResult removeMemberAndDisable() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        if (fixture(Op.ADD_MEMBER, fx.account(), fx.card(), 0).users() != 2) return fail("member not on the card");
        openManagement(fx.account());
        Gui.click(byId("card_toggle_" + fx.card()));
        Gui.click(byId("user_remove_" + CardScreensGuiFixtureRequest.MEMBER));
        Gui.waitTicks(3); // the row is removed in the screen's tick
        Gui.click(byId("account_save"));
        Output o = waitState(s -> !s.enabled() && s.users() == 1);
        return assertTrue("card disabled and the removed member off it: " + o, o.exists() && !o.enabled() && o.users() == 1);
    }

    /** BS-344: Settings button of a card row opens the settings screen; a changed limit is a pending edit shown in the row. */
    private TestResult settingsEditLimit() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        openManagement(fx.account());
        int id = fx.card();
        Gui.click(byId("card_settings_" + id));
        Gui.waitForScreen(CardSettingsScreen.class, 20);
        long newLimit = CardScreensGuiFixtureRequest.LIMIT / 4;
        GuiNode box = byId("card_limit_0");
        Gui.onClient(() -> ((net.kroia.modutilities.gui.elements.TextBox) box.handle())
                .setText(String.format("%d.%02d", newLimit / 100, newLimit % 100)));
        Gui.click(byId("card_save")); // BS-350: a pending edit, applied by Save changes
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
        Gui.click(byId("card_expand_" + id));
        String want = MoneyFormat.format(newLimit);
        GuiNode label = waitFor(n -> ("card_item_limit_" + id + "_0").equals(n.name()) && n.text().contains(want), "limit label with " + want);
        return pass("row shows the new limit: " + label.text());
    }

    /** X on changed card settings asks; "Discard" leaves without a pending edit. */
    private TestResult settingsCloseAsks() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        openManagement(fx.account());
        int id = fx.card();
        Gui.click(byId("card_settings_" + id));
        Gui.waitForScreen(CardSettingsScreen.class, 20);
        GuiNode box = byId("card_limit_0");
        Gui.onClient(() -> ((net.kroia.modutilities.gui.elements.TextBox) box.handle()).setText("1.00"));
        Gui.click(byId("card_close"));
        Gui.waitForScreen(net.kroia.modutilities.gui.screens.QuestionScreen.class, 20);
        String discard = Gui.onClient(() -> net.kroia.modutilities.gui.elements.QuestionWindow.word("discard"));
        Gui.click(waitFor(n -> discard.equals(n.text()), "discard button"));
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
        Gui.click(byId("card_expand_" + id));
        String want = MoneyFormat.format(CardScreensGuiFixtureRequest.LIMIT);
        GuiNode label = waitFor(n -> ("card_item_limit_" + id + "_0").equals(n.name()) && n.text().contains(want), "unchanged limit " + want);
        return pass("discarded, row still shows: " + label.text());
    }

    /** BS-361: an admin sees another player's card, but gets its buttons only in creative. */
    private TestResult foreignCardCreativeOnly() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        fixture(Op.FOREIGN_ADMIN, fx.account(), fx.card(), 0);
        try {
            for (boolean creative : new boolean[]{false, true}) {
                fixture(Op.GAME_MODE, 0, 0, creative ? 1 : 0);
                if (!Gui.waitUntil(() -> Minecraft.getInstance().player.isCreative() == creative, WAIT_TICKS))
                    return fail("game mode did not reach the client");
                Gui.onClient(() -> BankAccountManagementScreen.openScreen(fx.account(), null, true));
                Gui.waitForScreen(BankAccountManagementScreen.class, 20);
                byId("card_row_" + fx.card());
                Gui.waitTicks(10);
                boolean buttons = !Gui.findAll(n -> n.visible() && ("card_toggle_" + fx.card()).equals(n.name())).isEmpty();
                Screenshots.take("banksystem/card_foreign_" + (creative ? "creative" : "survival") + ".png");
                if (buttons != creative) return fail((creative ? "creative" : "survival") + ": card buttons shown = " + buttons);
            }
            Gui.click(byId("card_toggle_" + fx.card()));
            Gui.click(byId("account_save"));
            Output o = waitState(s -> !s.enabled());
            return assertTrue("no buttons in survival; Disable + Save works in creative: " + o, o.exists() && !o.enabled());
        } finally {
            fixture(Op.CLEANUP, 0, 0, 0); // game mode and admin flag back
        }
    }

    /** A failed save must not lose the picked icon: it stays pending until the server has accepted it. */
    private TestResult iconPendingUntilSaved() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        openManagement(fx.account());
        byId("card_row_" + fx.card()); // the account data is there
        boolean pending = Gui.onClient(() -> {
            var screen = (BankAccountManagementScreen) net.kroia.modutilities.gui.client.ClientCompat.screen();
            var id = net.kroia.banksystem.util.ItemIDManager.getItemIDMap().keySet().stream()
                    .filter(net.kroia.banksystem.util.ItemIDManager::isResolvableOnThisServer).findFirst().orElseThrow();
            screen.pickIcon(id, id.getStack());
            screen.onSaveChangesButtonClicked();
            return screen.iconPending(); // the answer cannot be here yet
        });
        if (!pending) return fail("the picked icon is dropped before the server answered");
        return assertTrue("cleared by the accepted save", Gui.waitUntil(() ->
                net.kroia.modutilities.gui.client.ClientCompat.screen() instanceof BankAccountManagementScreen s
                        && !s.iconPending(), WAIT_TICKS));
    }

    private TestResult managementLayout() {
        if (skipsHere()) return skip("untrusted slave or master down");
        Output fx = fixture(Op.PREPARE, 0, 0, 0);
        if (fx.account() == 0) return fail("fixture not prepared");
        fixture(Op.SET_USED, fx.account(), fx.card(), 50);
        openManagement(fx.account());
        byId("card_row_" + fx.card());
        Gui.waitTicks(2);
        return noCardProblems("card_");
    }
}
