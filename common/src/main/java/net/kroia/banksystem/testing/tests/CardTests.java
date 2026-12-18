package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.UUID;

/**
 * BS-330 C1: credit card items, the CardSpec list on the account (NBT) and the rule that no card
 * can be banked (every stamped card is one ItemID, and card ItemIDs are blacklisted).
 */
public class CardTests extends TestSuite {

    private static final UUID CREATOR = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private LiveStateGuard stateGuard;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_ACCOUNT;
    }

    @Override
    public void setup() {
        stateGuard = LiveStateGuard.capture();
    }

    @Override
    public void teardown() {
        LiveStateGuard.restore(stateGuard);
        stateGuard = null;
    }

    @Override
    public void registerTests() {
        addTest("old_save_loads_without_cards", this::testOldSave);
        addTest("card_spec_round_trip", this::testRoundTrip);
        addTest("card_ids_never_reused", this::testIdsNotReused);
        addTest("period_reset_uses_the_anchor_grid", this::testPeriodReset);
        addTest("stamped_cards_share_one_item_id", this::testOneItemId);
        addTest("cards_cannot_be_deposited", this::testDepositRefused);
    }

    private static CompoundTag oldSave() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("accountNumber", 987655);
        tag.put("users", new ListTag());
        tag.put("banks", new ListTag());
        return tag;
    }

    private static ServerBankAccount reload(ServerBankAccount acc) {
        CompoundTag tag = new CompoundTag();
        acc.save(tag);
        return ServerBankAccount.createFromTag(tag);
    }

    private static CardSpec sample(ServerBankAccount acc, long now) {
        ItemID money = MoneyItem.getItemID();
        return CardSpec.create(acc.allocateCardId(), "Test card", 0x336699, List.of(CREATOR, USER),
                List.of(new CardSpec.ItemLimit(money, 100_000L, 2_500L)), CardSpec.PERIOD_DAY, now, CREATOR);
    }

    private TestResult testOldSave() {
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        TestResult r = assertTrue("old save loads", acc != null);
        if (!r.passed()) return r;
        r = assertTrue("no cards", acc.getCards().isEmpty());
        if (!r.passed()) return r;
        CompoundTag saved = new CompoundTag();
        acc.save(saved);
        r = assertTrue("defaults write no card tags", !saved.contains("cards") && !saved.contains("nextCardId"));
        if (!r.passed()) return r;
        return pass("old save loads without cards");
    }

    private TestResult testRoundTrip() {
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        CardSpec c1 = sample(acc, 5_000L);
        CardSpec c2 = sample(acc, 6_000L).withEnabled(false).withPeriod(CardSpec.PERIOD_NEVER).withUsers(List.of());
        acc.addCard(c1);
        acc.addCard(c2);
        TestResult r = assertTrue("add marks the account dirty", acc.hasChanges());
        if (!r.passed()) return r;
        ServerBankAccount back = reload(acc);
        r = assertEquals("cards survive", List.of(c1, c2), back.getCards());
        if (!r.passed()) return r;
        CardSpec c1b = c1.withUsed(MoneyItem.getItemID(), 99L).withName("Renamed");
        r = assertTrue("replace swaps by id", back.replaceCard(c1b) && c1b.equals(back.getCard(c1.cardId())));
        if (!r.passed()) return r;
        r = assertEquals("remove returns the card", c2, back.removeCard(c2.cardId()));
        if (!r.passed()) return r;
        r = assertEquals("after edits", List.of(c1b), reload(back).getCards());
        if (!r.passed()) return r;
        return pass("card spec round trip");
    }

    private TestResult testIdsNotReused() {
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        CardSpec c = sample(acc, 1L);
        acc.addCard(c);
        acc.removeCard(c.cardId());
        TestResult r = assertTrue("next id is above a removed one", reload(acc).allocateCardId() > c.cardId());
        if (!r.passed()) return r;
        return pass("card ids not reused");
    }

    private TestResult testPeriodReset() {
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        long day = CardSpec.PERIOD_DAY;
        CardSpec c = sample(acc, 1_000L); // anchor 1000, used 2500
        TestResult r = assertTrue("no reset inside the first period", c.resetIfDue(1_000L + day - 1) == c);
        if (!r.passed()) return r;
        CardSpec after = c.resetIfDue(1_000L + day + 5);
        r = assertEquals("reset zeroes the counter", 0L, after.getLimit(MoneyItem.getItemID()).used());
        if (!r.passed()) return r;
        r = assertEquals("reset lands on the grid", 1_000L + day, after.lastResetMs());
        if (!r.passed()) return r;
        r = assertEquals("next reset is one period later", 1_000L + 2 * day, after.nextResetMs(1_000L + day + 5));
        if (!r.passed()) return r;
        CardSpec never = c.withPeriod(CardSpec.PERIOD_NEVER);
        r = assertTrue("never-period card does not reset", never.resetIfDue(1_000L + 100 * day) == never && never.nextResetMs(5L) == -1L);
        if (!r.passed()) return r;
        return pass("period reset");
    }

    private TestResult testOneItemId() {
        ItemStack a = StampedCardItem.ofCard(111, 1, 0xFF0000);
        ItemStack b = StampedCardItem.ofCard(222, 9, 0x00FF00);
        ItemStack bare = new ItemStack(BankSystemItems.STAMPED_CARD.get());
        ItemID idA = stateGuard.register(a);
        if (!idA.isValid()) return fail("could not register the stamped card template");
        TestResult r = assertEquals("another card maps to the same ItemID", idA, ItemIDManager.getItemID(b));
        if (!r.passed()) return r;
        r = assertEquals("a ref-less card too", idA, ItemIDManager.getItemID(bare));
        if (!r.passed()) return r;
        r = assertTrue("the template carries no card ref", StampedCardItem.getCardRef(ItemIDManager.getItemStack(idA)) == null);
        if (!r.passed()) return r;
        return pass("stamped cards share one ItemID");
    }

    private TestResult testDepositRefused() {
        var manager = BankSystemMod.getAPI().getServerBankManager().getSync();
        ItemID stamped = stateGuard.register(StampedCardItem.ofCard(333, 2, 0x123456));
        ItemID blank = stateGuard.register(new ItemStack(BankSystemItems.BLANK_CARD.get()));
        if (!stamped.isValid() || !blank.isValid()) return fail("could not register the card templates");
        TestResult r = assertTrue("stamped card ItemID is blacklisted", manager.isItemIDBlacklisted(stamped));
        if (!r.passed()) return r;
        r = assertTrue("blank card ItemID is blacklisted", manager.isItemIDBlacklisted(blank));
        if (!r.passed()) return r;
        ServerBankAccount acc = ServerBankAccount.createFromTag(oldSave());
        r = assertTrue("no bank slot for a stamped card", acc.createBank(stamped, 0) == null);
        if (!r.passed()) return r;
        r = assertTrue("no bank slot for a blank card", acc.createBank(blank, 0) == null);
        if (!r.passed()) return r;
        return pass("cards are refused at the account chokepoint");
    }
}
