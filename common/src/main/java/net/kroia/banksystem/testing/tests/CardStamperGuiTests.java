package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.screen.custom.CardStamperFormScreen;
import net.kroia.banksystem.screen.custom.CardStamperScreen;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.CardStamperGuiFixtureRequest;
import net.kroia.banksystem.testing.CardStamperGuiFixtureRequest.Op;
import net.kroia.banksystem.testing.CardStamperGuiFixtureRequest.Output;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.autotest.ServerRole;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * BS-330 C3: the card stamper driven on the client. The fixture ({@link CardStamperGuiFixtureRequest}) gives the player
 * an account, places a stamper with blank cards and opens its menu; the tests fill the form, press Stamp and check the
 * master's state (output card ref, the spec behind it).
 * <p>
 * <b>Configs:</b> sp, mp and slave-trusted (spslave-trusted, slave-trusted: the block is on the slave, the master does
 * the card part through CARD_STAMP). Skips on an untrusted slave and with the master down. Needs the ModUtilities
 * GuiLocator. Register on the client only.
 */
public class CardStamperGuiTests extends TestSuite {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".card_stamper.";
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
        addTest("stamp_new_card", this::stampNew);
        addTest("copy_slot_stamps_the_same_ref", this::copySameRef);
        addTest("edit_changes_the_spec", this::edit);
        addTest("closing_with_unsaved_edits_asks", this::unsavedAsks); // BS-388 K1
        addTest("save_then_same_card_shows_the_saved_values", this::saveThenPick);
        addTest("personal_account_can_have_cards", this::personalAccount);
        addTest("only_listed_checkbox_checked_by_default", this::onlyListedDefault);
        addTest("share_stamper_says_max_supply_reached", this::shareStamperFull); // BS-364
        addTest("screenshot", this::screenshot);
    }

    @Override
    public void teardown() {
        if (!skipsHere()) {
            try {
                fixture(Op.CLEANUP);
            } catch (RuntimeException ignored) {
                // best effort: the next PREPARE removes leftovers
            }
        }
        if (Gui.screen() != null) Gui.close();
    }

    private static boolean skipsHere() {
        return AutoTest.isMasterDown() || AutoTest.serverRole() == ServerRole.SLAVE_UNTRUSTED;
    }

    private static Output fixture(Op op) {
        try {
            return CardStamperGuiFixtureRequest.INSTANCE.sendRequestToServer(new CardStamperGuiFixtureRequest.Input(op, 0)).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("fixture " + op + " failed: " + e, e);
        }
    }

    private static Output waitState(Predicate<Output> done) {
        Output o = fixture(Op.STATE);
        for (int i = 0; i < WAIT_TICKS / 5 && !done.test(o); i++) {
            Gui.waitTicks(5);
            o = fixture(Op.STATE);
        }
        return o;
    }

    private static String tr(String key) {
        return Gui.onClient(() -> Component.translatable(PREFIX + key).getString());
    }

    private static GuiNode waitFor(Predicate<GuiNode> filter, String what) {
        for (int i = 0; i < WAIT_TICKS && Gui.findAll(n -> n.visible() && filter.test(n)).isEmpty(); i++) Gui.waitTicks(1);
        return Gui.find(n -> n.visible() && filter.test(n), what);
    }

    private static GuiNode byId(String id) {
        return waitFor(n -> id.equals(n.name()), "#" + id);
    }

    private static void setText(GuiNode box, String text) {
        Gui.onClient(() -> ((TextBox) box.handle()).setText(text));
    }

    /** Prepares the fixture and opens the stamper screen; returns the fixture state. */
    private static Output openStamper() {
        Output fx = fixture(Op.PREPARE);
        if (fx.account() == 0) return fx;
        fixture(Op.OPEN);
        Gui.waitForScreen(CardStamperScreen.class, WAIT_TICKS);
        byId("card_stamp");
        return fx;
    }

    /** Settings screen: waits for the account list, names the card, goes back. */
    private static void fillForm(Output fx, String name) {
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        // the personal account is listed first and preselected: pick the fixture account explicitly
        Gui.click(byId("card_account_" + fx.account()));
        Gui.waitTicks(10);
        setText(byId("card_name"), name);
        Gui.click(byId("card_save")); // a new card: kept for the next stamp, back to the stamper
        Gui.waitForScreen(CardStamperScreen.class, 20);
        // the stamper's summary line shows the name once the form's settings are applied
        waitFor(n -> "card_summary".equals(n.name()) && n.text().contains(name), "summary with " + name);
    }

    private TestResult onlyListedDefault() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        GuiNode box = byId("card_only_listed");
        boolean checked = Gui.onClient(() -> ((net.kroia.modutilities.gui.elements.CheckBox) box.handle()).isChecked());
        // BS-364: with an empty list such a card can pay nothing, so the form says it; not once the box is unchecked
        waitFor(n -> "card_empty_hint".equals(n.name()), "hint for the empty limit list");
        Gui.click(box);
        Gui.waitTicks(3);
        boolean hintLeft = !Gui.findAll(n -> "card_empty_hint".equals(n.name())).isEmpty();
        Gui.click(byId("card_only_listed"));
        Gui.click(byId("card_done"));
        if (hintLeft) return fail("the hint for the empty limit list stays after unchecking 'only listed items'");
        return assertTrue("'only listed items' is checked for a new card", checked);
    }

    /** BS-364: the Share Stamper's supply line at the company's maximum. The menu's numbers are set here, no company needed. */
    private TestResult shareStamperFull() {
        Gui.onClient(() -> {
            var player = net.minecraft.client.Minecraft.getInstance().player;
            var menu = new net.kroia.banksystem.minecraft.menu.custom.ShareStamperContainerMenu(0, player.getInventory(),
                    (net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity) null);
            menu.setData(2, 0); // bound to company 0
            for (int low : new int[]{6, 8}) { // issued, max supply: 1,000,000 each, split into two 16-bit halves
                menu.setData(low, 1_000_000 & 0xFFFF);
                menu.setData(low + 1, 1_000_000 >> 16);
            }
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                    new net.kroia.banksystem.screen.custom.ShareStamperScreen(menu, player.getInventory(), Component.empty()));
        });
        Gui.waitForScreen(net.kroia.banksystem.screen.custom.ShareStamperScreen.class, 20);
        String want = Component.translatable("gui." + BankSystemMod.MOD_ID + ".share_stamper.cap_reached", 1_000_000L, 1_000_000L).getString();
        GuiNode line = waitFor(n -> want.equals(n.text()), "'" + want + "'");
        int textWidth = Gui.onClient(() -> net.minecraft.client.Minecraft.getInstance().font.width(want));
        Path p = Screenshots.take("banksystem/share_stamper_full.png");
        if (textWidth > line.width()) return fail("the supply line is cut off: text " + textWidth + " wide, label " + line);
        Gui.close();
        return assertTrue("supply line '" + line.text() + "'; " + p, Files.isRegularFile(p));
    }

    private TestResult stampNew() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        fillForm(fx, "GuiCard");
        Gui.click(byId("card_stamp"));
        Output after = waitState(o -> o.outCard() != 0);
        if (after.outCard() == 0) return fail("no card in the output: " + after);
        if (after.outAccount() != fx.account() || after.cards() != 1 || !"GuiCard".equals(after.specName()) || after.blanks() != CardStamperGuiFixtureRequest.BLANKS - 1)
            return fail("unexpected state: " + after);
        return pass("stamped card " + after.outCard() + " of account " + after.outAccount() + ", one spec, one blank used");
    }

    private TestResult copySameRef() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        fillForm(fx, "CopyCard");
        Gui.click(byId("card_stamp"));
        Output first = waitState(o -> o.outCard() != 0);
        if (first.outCard() == 0) return fail("first stamp failed: " + first);
        fixture(Op.MOVE_OUTPUT_TO_COPY);
        // the copy slot loads the card into the form: the button now says copy
        waitFor(n -> "card_stamp".equals(n.name()) && n.text().startsWith(tr("stamp_copy")), "copy button");
        Gui.click(byId("card_stamp"));
        // output again holds a card (the copy slot too); same ref, still one spec
        Output copy = waitState(o -> o.blanks() == CardStamperGuiFixtureRequest.BLANKS - 2);
        if (copy.blanks() != CardStamperGuiFixtureRequest.BLANKS - 2) return fail("no second blank used: " + copy);
        return assertTrue("copy keeps ref " + first.outCard() + " (state " + copy + ")",
                copy.outCard() == first.outCard() && copy.outAccount() == first.outAccount() && copy.cards() == 1);
    }

    private TestResult edit() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        fillForm(fx, "Before");
        Gui.click(byId("card_stamp"));
        if (waitState(o -> o.outCard() != 0).outCard() == 0) return fail("stamp failed");
        fixture(Op.MOVE_OUTPUT_TO_COPY);
        waitFor(n -> "card_stamp".equals(n.name()) && n.text().startsWith(tr("stamp_copy")), "copy button");
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        waitFor(n -> "card_save".equals(n.name()), "save button");
        setText(byId("card_name"), "After");
        Gui.click(byId("card_save"));
        Output after = waitState(o -> "After".equals(o.specName()));
        return assertEquals("After", after.specName());
    }

    /** "Save" in the question, then the picked card loads: the form must show the saved card, not the one before it. */
    private TestResult saveThenPick() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        fillForm(fx, "Before");
        Gui.click(byId("card_stamp"));
        Output stamped = waitState(o -> o.outCard() != 0);
        if (stamped.outCard() == 0) return fail("stamp failed: " + stamped);
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        Gui.click(byId("card_account_" + fx.account()));
        Gui.click(byId("card_pick_" + stamped.outCard()));
        waitFor(n -> "card_name".equals(n.name()) && "Before".equals(n.text()), "card loaded");
        setText(byId("card_name"), "After");
        Gui.click(byId("card_pick_" + stamped.outCard())); // unsaved edits: asks
        Gui.waitForScreen(net.kroia.modutilities.gui.screens.QuestionScreen.class, 20);
        String save = Gui.onClient(() -> net.kroia.modutilities.gui.elements.QuestionWindow.word("save"));
        Gui.click(waitFor(n -> save.equals(n.text()), "save button of the question"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        if (!"After".equals(waitState(o -> "After".equals(o.specName())).specName())) return fail("not saved");
        Gui.waitTicks(20); // the card list reload
        return assertEquals("After", byId("card_name").text());
    }

    /** X with a typed name asks; "Discard" throws the name away. */
    private TestResult unsavedAsks() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        Gui.click(byId("card_account_" + fx.account()));
        Gui.waitTicks(10);
        setText(byId("card_name"), "Typed");
        Gui.click(byId("card_close"));
        Gui.waitForScreen(net.kroia.modutilities.gui.screens.QuestionScreen.class, 20);
        String discard = Gui.onClient(() -> net.kroia.modutilities.gui.elements.QuestionWindow.word("discard"));
        Gui.click(waitFor(n -> discard.equals(n.text()), "discard button"));
        Gui.waitForScreen(CardStamperScreen.class, 20);
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        String name = byId("card_name").text();
        return assertTrue("name after Discard is empty: '" + name + "'", name.isEmpty());
    }

    /** The owner of a personal account (not in its member list) sees it in the form and can be a card user. */
    private TestResult personalAccount() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        java.util.UUID me = Gui.onClient(() -> net.minecraft.client.Minecraft.getInstance().player.getUUID());
        int personal;
        try {
            personal = BankSystemMod.getAPI().getClientBankManager().getBankAccountsDataAsync(me).get(30, TimeUnit.SECONDS)
                    .stream().filter(a -> a.personalBankOwnerData != null && me.equals(a.personalBankOwnerData.userUUID()))
                    .mapToInt(a -> a.accountNumber).findFirst().orElse(0);
        } catch (Exception e) {
            return fail("account list: " + e);
        }
        if (personal == 0) return skip("the test player has no personal account here");
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        Gui.click(byId("card_account_" + personal));
        byId("card_user_" + me);
        return pass("personal account " + personal + " listed, owner offered as card user");
    }

    private TestResult screenshot() {
        if (skipsHere()) return skip("untrusted slave (the master refuses its card requests) or master down");
        Output fx = openStamper();
        if (fx.account() == 0) return fail("fixture not prepared");
        Gui.waitTicks(10);
        Path main = Screenshots.take("banksystem/card_stamper.png");
        Gui.click(byId("card_configure"));
        Gui.waitForScreen(CardStamperFormScreen.class, 20);
        byId("card_account_" + fx.account());
        Gui.waitTicks(10);
        Path form = Screenshots.take("banksystem/card_stamper_form.png");
        return assertTrue("screenshots written: " + main + ", " + form, Files.isRegularFile(main) && Files.isRegularFile(form));
    }
}
