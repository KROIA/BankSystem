package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.payment.QueuedPayment;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.banking.payment.StandingOrder;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.UUID;

/**
 * BS-329 P1: NBT persistence of the payment data on {@link ServerBankAccount} (auto-accept flag,
 * queued payments, standing orders). Works on accounts built from a tag, so no bank manager
 * state or account events are touched.
 */
public class PaymentStoreTests extends TestSuite {

    private static final UUID CREATOR = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_ACCOUNT;
    }

    @Override
    public void registerTests() {
        addTest("old_save_loads_with_defaults", this::testOldSaveDefaults);
        addTest("auto_accept_saved_only_when_false", this::testAutoAcceptRoundTrip);
        addTest("queued_payments_and_orders_round_trip", this::testRoundTrip);
        addTest("standing_order_countdown_survives_restart", this::testCountdownSurvivesRestart); // BS-360
        addTest("ids_never_reused_after_reload", this::testIdsNotReused);
    }

    /** A save written before BS-329: none of the new tags. */
    private static CompoundTag oldSave() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("accountNumber", 987654);
        tag.put("users", new ListTag());
        tag.put("banks", new ListTag());
        return tag;
    }

    private static ServerBankAccount reload(ServerBankAccount acc) {
        CompoundTag tag = new CompoundTag();
        acc.save(tag);
        return ServerBankAccount.createFromTag(tag);
    }

    private TestResult testOldSaveDefaults() {
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        TestResult r = assertTrue("old save loads", acc != null);
        if (!r.passed()) return r;
        r = assertTrue("auto-accept defaults to true", acc.isAutoAccept());
        if (!r.passed()) return r;
        r = assertTrue("no queued payments", acc.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        r = assertTrue("no standing orders", acc.getStandingOrders().isEmpty());
        if (!r.passed()) return r;
        CompoundTag saved = new CompoundTag();
        acc.save(saved);
        r = assertTrue("defaults write no new tags",
                !saved.contains("noAutoAccept") && !saved.contains("queuedPayments")
                        && !saved.contains("standingOrders") && !saved.contains("nextPaymentId"));
        if (!r.passed()) return r;
        return pass("old save loads with defaults");
    }

    private TestResult testAutoAcceptRoundTrip() {
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        acc.setAutoAccept(false);
        TestResult r = assertTrue("flag change marks the account dirty", acc.hasChanges());
        if (!r.passed()) return r;
        ServerBankAccount back = reload(acc);
        r = assertTrue("auto-accept false survives", !back.isAutoAccept());
        if (!r.passed()) return r;
        back.setAutoAccept(true);
        r = assertTrue("auto-accept true survives", reload(back).isAutoAccept());
        if (!r.passed()) return r;
        return pass("auto-accept round trip");
    }

    /** BS-360: a day-long order with 700 ticks left has 700 left after a restart (clock back at 0), not a full day. */
    private TestResult testCountdownSurvivesRestart() {
        long day = 24_000L, before = PaymentService.getLastTick();
        StandingOrder o = new StandingOrder(1L, 21, MoneyItem.getItemID(), 100L, day, StandingOrder.FOREVER, before + 700L, false, CREATOR, 0);
        CompoundTag tag = o.save(), overdue = o.withNextRunTick(before - 5L).save();
        try {
            PaymentService.onMasterStart(); // what a server start does before it loads the accounts
            TestResult r = assertEquals("ticks left after the restart", 700L, StandingOrder.load(tag).nextRunTick());
            if (!r.passed()) return r;
            r = assertEquals("overdue runs at once", 0L, StandingOrder.load(overdue).nextRunTick());
            if (!r.passed()) return r;
            tag.remove("remaining");
            r = assertEquals("no saved countdown: one full interval", day, StandingOrder.load(tag).nextRunTick());
            if (!r.passed()) return r;
        } finally {
            PaymentService.tick(before);
        }
        return pass("the countdown continues after a restart");
    }

    private TestResult testRoundTrip() {
        ItemID money = MoneyItem.getItemID();
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        QueuedPayment p1 = new QueuedPayment(acc.allocatePaymentId(), 11, money, 12_345L, 1_000L, QueuedPayment.NO_ORDER);
        QueuedPayment p2 = new QueuedPayment(acc.allocatePaymentId(), 12, money, 500L, 2_000L, 7L);
        acc.addQueuedPayment(p1);
        acc.addQueuedPayment(p2);
        StandingOrder o1 = new StandingOrder(acc.allocatePaymentId(), 21, money, 9_900L, 1200L, StandingOrder.FOREVER, PaymentService.getLastTick() + 500L, false, CREATOR, 0);
        StandingOrder o2 = new StandingOrder(acc.allocatePaymentId(), 22, money, 100L, 72000L, 3, PaymentService.getLastTick() + 9_000L, true, CREATOR, 2);
        acc.addStandingOrder(o1);
        acc.addStandingOrder(o2);

        ServerBankAccount back = reload(acc);
        TestResult r = assertEquals("queued payments", java.util.List.of(p1, p2), back.getQueuedPayments());
        if (!r.passed()) return r;
        r = assertEquals("standing orders", java.util.List.of(o1, o2), back.getStandingOrders());
        if (!r.passed()) return r;

        r = assertEquals("remove returns the payment", p1, back.removeQueuedPayment(p1.id()));
        if (!r.passed()) return r;
        r = assertTrue("removed payment is gone", back.getQueuedPayment(p1.id()) == null && back.getQueuedPayments().size() == 1);
        if (!r.passed()) return r;
        StandingOrder o2b = o2.withPaused(false).withRemainingRuns(2).withMissedCount(0).withNextRunTick(PaymentService.getLastTick() + 1L);
        r = assertTrue("replace swaps by id", back.replaceStandingOrder(o2b) && o2b.equals(back.getStandingOrder(o2.id())));
        if (!r.passed()) return r;
        r = assertEquals("remove order", o1, back.removeStandingOrder(o1.id()));
        if (!r.passed()) return r;

        ServerBankAccount again = reload(back);
        r = assertEquals("after edits: payments", java.util.List.of(p2), again.getQueuedPayments());
        if (!r.passed()) return r;
        r = assertEquals("after edits: orders", java.util.List.of(o2b), again.getStandingOrders());
        if (!r.passed()) return r;
        return pass("queued payments and standing orders round trip");
    }

    private TestResult testIdsNotReused() {
        ItemID money = MoneyItem.getItemID();
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        long id = acc.allocatePaymentId();
        acc.addQueuedPayment(new QueuedPayment(id, 11, money, 1L, 0L, QueuedPayment.NO_ORDER));
        acc.removeQueuedPayment(id); // empty again, but the counter must stay ahead
        ServerBankAccount back = reload(acc);
        TestResult r = assertTrue("next id is above a removed one", back.allocatePaymentId() > id);
        if (!r.passed()) return r;
        return pass("ids not reused");
    }
}
