package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.BankInterfaceLogic;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsAccess;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.entity.custom.BankInterfaceBlockEntity;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * BS-300: the Bank Interface block, tested through its plain logic class (no CC: Tweaked needed): the buffer face rules,
 * no owner, the ComputerCraft setting, deposit / withdraw / transfer, and the permission refusals.
 * Run with {@code --only banksystem/item_bank/BankInterfaceTests}.
 */
public class BankInterfaceTests extends TestSuite {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000b300");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000c300");
    private static final int FULL = BankPermission.DEPOSIT.getValue() | BankPermission.WITHDRAW.getValue();

    private IServerBankManager manager;
    private int full;        // OWNER: DEPOSIT + WITHDRAW
    private int depositOnly; // OWNER: DEPOSIT
    private int withdrawOnly; // OWNER: WITHDRAW
    private int stranger;    // OWNER is no member
    private ItemID diamond;
    private ItemID gold;
    private final java.util.List<ItemID> allowedHere = new java.util.ArrayList<>();
    private boolean settingBefore;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.ITEM_BANK;
    }

    @Override
    public void registerTests() {
        addTest("face_rules", this::faceRules);
        addTest("mined_with_pickaxe", this::minedWithPickaxe); // BS-390
        addTest("no_owner_answers_nil", this::noOwner);
        addTest("setting_off_refuses_and_keeps_items", this::settingOff);
        addTest("deposit_withdraw_balance", this::depositWithdraw);
        addTest("withdraw_only_what_fits_output", this::withdrawFits);
        addTest("deposit_item_and_amount", this::depositFilter);
        addTest("withdraw_money_items", this::withdrawMoney);
        addTest("unbankable_moves_to_output", this::unbankable);
        addTest("permission_refusals", this::permissions);
        addTest("frozen_account_refused", this::frozen);
        addTest("transfer", this::transfer);
        addTest("item_variants_by_number", this::variants);
        addTest("new_block_exposes_nothing", this::exposesNothing);
        addTest("read_only_block", this::readOnly);
        addTest("rights_gate_each_call", this::rightsGate);
        addTest("settings_survive_save_load", this::settingsRoundTrip);
        addTest("only_owner_or_admin_may_edit", this::mayEdit);
    }

    @Override
    public void setup() {
        manager = BankSystemMod.getAPI().getServerBankManager().getSync();
        settingBefore = settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        manager.addUser(new User(OWNER, "BankInterfaceOwner"));
        manager.addUser(new User(OTHER, "BankInterfaceOther"));
        full = account("bi_full", FULL);
        depositOnly = account("bi_deposit_only", BankPermission.DEPOSIT.getValue());
        withdrawOnly = account("bi_withdraw_only", BankPermission.WITHDRAW.getValue());
        stranger = account("bi_stranger", -1);
        diamond = ItemID.of(new ItemStack(Items.DIAMOND));
        gold = ItemID.of(new ItemStack(Items.GOLD_INGOT));
    }

    @Override
    public void teardown() {
        settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(settingBefore);
        if (manager == null)
            return;
        for (int nr : new int[]{full, depositOnly, withdrawOnly, stranger})
            manager.deleteBankAccount(nr);
        manager.removeUser(OWNER);
        manager.removeUser(OTHER);
        allowedHere.forEach(manager::disallowItemID);
        allowedHere.clear();
    }

    private static net.kroia.banksystem.BankSystemModSettings settings() {
        return BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS;
    }

    /** A shared account where OWNER holds {@code permission} (-1: OWNER is no member, OTHER is). */
    private int account(String name, int permission) {
        IServerBankAccount account = manager.createBankAccount(name);
        if (permission < 0)
            account.addUser(manager.getUserByUUID(OTHER), FULL);
        else
            account.addUser(manager.getUserByUUID(OWNER), permission);
        return account.getAccountNumber();
    }

    private void fund(int account, ItemID item, long raw) {
        manager.getBankAccount(account).getOrCreateBank(item).deposit(raw);
    }

    private double balanceOf(int account, ItemID item) {
        return manager.getBankAccount(account).getBank(item).getRealBalance();
    }

    /** A block that exposes the test accounts with every right, so the older tests see the full access they assume. */
    private BankInterfaceBlockEntity block(UUID owner) {
        BankInterfaceBlockEntity be = bareBlock(owner);
        InterfaceSettings all = new InterfaceSettings();
        for (int nr : new int[]{full, depositOnly, withdrawOnly, stranger, 999_999_999})
            all.set(nr, java.util.List.of(InterfaceRight.DEPOSIT, InterfaceRight.WITHDRAW, InterfaceRight.TRANSFER));
        be.setSettings(all);
        return be;
    }

    /** A new block as the player places it: nothing exposed. */
    private BankInterfaceBlockEntity bareBlock(UUID owner) {
        BankInterfaceBlockEntity be = new BankInterfaceBlockEntity(BlockPos.ZERO, BankSystemBlocks.BANK_INTERFACE_BLOCK.get().defaultBlockState());
        be.setOwner(owner);
        return be;
    }

    private static Object[] call(CompletableFuture<Object[]> future) {
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Lua call did not complete: " + e, e);
        }
    }

    private static boolean isError(Object[] result, String text) {
        return result.length == 2 && result[0] == null && text.equals(result[1]);
    }

    private static boolean startsError(Object[] result, String prefix) {
        return result.length == 2 && result[0] == null && result[1] instanceof String s && s.startsWith(prefix);
    }

    private static int count(net.minecraft.world.Container c, net.minecraft.world.item.Item item) {
        int n = 0;
        for (int i = 0; i < c.getContainerSize(); i++)
            if (c.getItem(i).is(item)) n += c.getItem(i).getCount();
        return n;
    }

    /** The row of a Lua array of {id, item, label, balance} rows with this item name and balance (label: null = any). */
    private static java.util.Map<?, ?> row(Object table, String item, double balance) {
        return row(table, item, null, balance);
    }

    private static java.util.Map<?, ?> row(Object table, String item, String label, double balance) {
        if (!(table instanceof java.util.Map<?, ?> t))
            return null;
        for (Object r : t.values())
            if (r instanceof java.util.Map<?, ?> m && item.equals(m.get("item")) && (label == null || label.equals(m.get("label")))
                    && (balance < 0 || Double.valueOf(balance).equals(m.get("balance"))))
                return m;
        return null;
    }

    private static ItemStack named(net.minecraft.world.item.Item item, String name, int count) {
        ItemStack stack = new ItemStack(item, count);
        stack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal(name));
        return stack;
    }

    // ---------------------------------------------------------------- tests

    private TestResult minedWithPickaxe() {
        return assertTrue("bank_interface_block is in the pickaxe tag",
                net.kroia.banksystem.minecraft.block.BankSystemBlocks.BANK_INTERFACE_BLOCK.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE));
    }

    private TestResult faceRules() {
        BankInterfaceBlockEntity be = block(OWNER);
        ItemStack stack = new ItemStack(Items.STONE);
        for (Direction side : Direction.values()) {
            int[] slots = be.getSlotsForFace(side);
            if (slots.length != 54) return fail("face " + side + " exposes " + slots.length + " slots, expected all 54");
            for (int slot : slots) {
                boolean input = slot < BankInterfaceBlockEntity.BUFFER_SIZE;
                if (be.canPlaceItemThroughFace(slot, stack, side) != input)
                    return fail("insert through " + side + " into slot " + slot + " must be " + input);
                if (be.canTakeItemThroughFace(slot, stack, side) == input)
                    return fail("extract through " + side + " from slot " + slot + " must be " + !input);
            }
        }
        return pass("insert only into input slots 0-26, extract only from output slots 27-53, on every side");
    }

    private TestResult noOwner() {
        BankInterfaceBlockEntity be = block(null);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 3));
        BankInterfaceLogic l = be.getLogic();
        Object[][] results = {
                call(l.accounts()), call(l.balance(full, "minecraft:diamond")), call(l.balances(full)),
                call(l.deposit(full, null, null)), call(l.withdraw(full, "minecraft:diamond", 1)),
                call(l.transfer(full, stranger, "minecraft:diamond", 1))};
        for (int i = 0; i < results.length; i++)
            if (!isError(results[i], "no owner")) return fail("method #" + i + " answered " + java.util.Arrays.toString(results[i]));
        return assertEquals("input untouched", 3, count(be.input(), Items.DIAMOND));
    }

    private TestResult settingOff() {
        BankInterfaceBlockEntity be = block(OWNER);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 3));
        be.output().setItem(0, new ItemStack(Items.GOLD_INGOT, 2));
        settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(false);
        try {
            BankInterfaceLogic l = be.getLogic();
            if (!isError(call(l.accounts()), ComputerCraftSupport.ERR_DISABLED)) return fail("accounts() while off");
            if (!isError(call(l.deposit(full, null, null)), "disabled on this server")) return fail("deposit() while off");
            if (!isError(call(l.withdraw(full, "minecraft:diamond", 1)), "disabled on this server")) return fail("withdraw() while off");
        } finally {
            settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        }
        TestResult r = assertEquals("input keeps its items", 3, count(be.input(), Items.DIAMOND));
        if (!r.passed()) return r;
        return assertEquals("output keeps its items", 2, count(be.output(), Items.GOLD_INGOT));
    }

    private TestResult depositWithdraw() {
        BankInterfaceBlockEntity be = block(OWNER);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 10));
        Object[] dep = call(be.getLogic().deposit(full, null, null));
        if (dep.length != 1 || !Double.valueOf(10.0).equals(dep[0])) return fail("deposit answered " + java.util.Arrays.toString(dep));
        if (count(be.input(), Items.DIAMOND) != 0) return fail("input not emptied");
        Object[] bal = call(be.getLogic().balance(full, "minecraft:diamond"));
        if (bal.length != 1 || !Double.valueOf(10.0).equals(bal[0])) return fail("balance answered " + java.util.Arrays.toString(bal));
        Object[] wd = call(be.getLogic().withdraw(full, "minecraft:diamond", 4));
        if (wd.length != 1 || !Integer.valueOf(4).equals(wd[0])) return fail("withdraw answered " + java.util.Arrays.toString(wd));
        TestResult r = assertEquals("output holds the withdrawn items", 4, count(be.output(), Items.DIAMOND));
        if (!r.passed()) return r;
        r = assertEquals("account balance", 6.0, balanceOf(full, diamond));
        if (!r.passed()) return r;
        Object[] all = call(be.getLogic().balances(full));
        if (all.length != 1 || row(all[0], "minecraft:diamond", 6.0) == null)
            return fail("balances answered " + java.util.Arrays.deepToString(all));
        Object[] list = call(be.getLogic().accounts());
        // OWNER is a member of full, depositOnly and withdrawOnly; the stranger account lists only OTHER
        if (list.length != 1 || !(list[0] instanceof java.util.Map<?, ?> t) || t.size() != 3
                || t.values().stream().noneMatch(row -> row instanceof java.util.Map<?, ?> rowMap && Integer.valueOf(full).equals(rowMap.get("nr"))))
            return fail("accounts() answered " + java.util.Arrays.deepToString(list));
        return pass("accounts() lists the owner's 3 accounts");
    }

    /** Items with the same registry name but other components (like enchanted books) are told apart by their number. */
    private TestResult variants() {
        BankInterfaceBlockEntity be = block(OWNER);
        // Blocks only bank variants the bank already knows and allows, as the Upload block does.
        for (String name : new String[]{"BS-300 A", "BS-300 B"}) {
            ItemID id = net.kroia.banksystem.util.ItemIDManager.registerItemStackServerSide_direct(named(Items.EMERALD, name, 1));
            if (id.getShort() == ItemID.INVALID_ID.getShort()) return fail("registering " + name + " gave no ItemID");
            if (!manager.isItemIDAllowed(id) && manager.allowItemID(id))
                allowedHere.add(id);
        }
        be.input().setItem(0, named(Items.EMERALD, "BS-300 A", 2));
        be.input().setItem(1, named(Items.EMERALD, "BS-300 B", 3));
        Object[] dep = call(be.getLogic().deposit(full, null, null));
        if (dep.length != 1 || !Double.valueOf(5.0).equals(dep[0])) return fail("deposit answered " + java.util.Arrays.toString(dep));

        Object[] found = call(be.getLogic().items("minecraft:emerald"));
        java.util.Map<?, ?> a = found.length == 1 ? row(found[0], "minecraft:emerald", "BS-300 A", -1) : null;
        java.util.Map<?, ?> b = found.length == 1 ? row(found[0], "minecraft:emerald", "BS-300 B", -1) : null;
        if (a == null || b == null || a.get("id").equals(b.get("id")))
            return fail("items() did not list both variants with their own number: " + java.util.Arrays.deepToString(found));
        if (!(a.get("tooltip") instanceof java.util.Map<?, ?> tip) || !"BS-300 A".equals(tip.get(1)))
            return fail("items() tooltip: " + a.get("tooltip"));

        Object[] all = call(be.getLogic().balances(full));
        if (row(all[0], "minecraft:emerald", "BS-300 A", 2.0) == null || row(all[0], "minecraft:emerald", "BS-300 B", 3.0) == null)
            return fail("balances() mixed the variants: " + java.util.Arrays.deepToString(all));
        Object[] bal = call(be.getLogic().balance(full, a.get("id")));
        if (bal.length != 1 || !Double.valueOf(2.0).equals(bal[0])) return fail("balance(id) answered " + java.util.Arrays.toString(bal));

        Object[] wd = call(be.getLogic().withdraw(full, b.get("id"), 1));
        if (wd.length != 1 || !Integer.valueOf(1).equals(wd[0])) return fail("withdraw(id) answered " + java.util.Arrays.toString(wd));
        ItemStack out = be.output().getItem(0);
        if (!out.is(Items.EMERALD) || !"BS-300 B".equals(out.getHoverName().getString()))
            return fail("withdraw(id) gave " + out);

        be.input().setItem(0, named(Items.EMERALD, "BS-300 A", 1));
        Object[] byName = call(be.getLogic().deposit(full, "minecraft:emerald", null));
        if (byName.length != 1 || !Double.valueOf(1.0).equals(byName[0])) return fail("deposit by name skipped the variant: " + java.util.Arrays.toString(byName));
        if (!startsError(call(be.getLogic().balance(full, 32000)), "unknown item")) return fail("unknown number accepted");
        return startsError(call(be.getLogic().items(" ")), "search text") ? pass("variants by number") : fail("empty search accepted");
    }

    private TestResult withdrawFits() {
        BankInterfaceBlockEntity be = block(OWNER);
        fund(full, diamond, 100_000); // 1000 diamonds
        for (int i = 0; i < 26; i++)
            be.output().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        double before = balanceOf(full, diamond);
        Object[] wd = call(be.getLogic().withdraw(full, "minecraft:diamond", 200));
        if (wd.length != 1 || !Integer.valueOf(64).equals(wd[0])) return fail("one free slot holds 64, withdraw answered " + java.util.Arrays.toString(wd));
        TestResult r = assertEquals("only what fits is debited", before - 64, balanceOf(full, diamond));
        if (!r.passed()) return r;
        Object[] none = call(be.getLogic().withdraw(full, "minecraft:diamond", 5));
        if (none.length != 1 || !Integer.valueOf(0).equals(none[0])) return fail("full output answered " + java.util.Arrays.toString(none));
        return assertEquals("balance unchanged by the refused withdraw", before - 64, balanceOf(full, diamond));
    }

    private TestResult depositFilter() {
        BankInterfaceBlockEntity be = block(OWNER);
        double before = manager.getBankAccount(full).getBank(diamond) == null ? 0 : balanceOf(full, diamond);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 10));
        be.input().setItem(1, new ItemStack(Items.GOLD_INGOT, 5));
        Object[] dep = call(be.getLogic().deposit(full, "minecraft:diamond", 3.0));
        if (dep.length != 1 || !Double.valueOf(3.0).equals(dep[0])) return fail("deposit answered " + java.util.Arrays.toString(dep));
        TestResult r = assertEquals("rest of the diamonds stays in the input", 7, count(be.input(), Items.DIAMOND));
        if (!r.passed()) return r;
        r = assertEquals("other items stay", 5, count(be.input(), Items.GOLD_INGOT));
        if (!r.passed()) return r;
        r = assertEquals("credited", before + 3, balanceOf(full, diamond));
        if (!r.passed()) return r;
        if (!startsError(call(be.getLogic().deposit(full, "minecraft:diamond", 0.5)), "amount")) return fail("fractional amount accepted");
        return startsError(call(be.getLogic().deposit(full, "nope:nothing", null)), "unknown item")
                ? pass("filter and amount respected") : fail("unknown item accepted");
    }

    private TestResult withdrawMoney() {
        BankInterfaceBlockEntity be = block(OWNER);
        fund(full, net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID(), 500); // 5.00
        Object[] wd = call(be.getLogic().withdraw(full, "money", 3));
        if (wd.length != 1 || !Integer.valueOf(3).equals(wd[0])) return fail("money withdraw answered " + java.util.Arrays.toString(wd));
        return assertEquals("money items in the output", 3, count(be.output(), net.kroia.banksystem.minecraft.item.BankSystemItems.MONEY.get()));
    }

    private TestResult unbankable() {
        BankInterfaceBlockEntity be = block(OWNER);
        ItemStack damaged = new ItemStack(Items.IRON_PICKAXE);
        damaged.setDamageValue(5);
        be.input().setItem(0, damaged);
        call(be.getLogic().deposit(full, null, null));
        TestResult r = assertTrue("input is clear", be.input().isEmpty());
        if (!r.passed()) return r;
        return assertEquals("the pickaxe moved to the output", 1, count(be.output(), Items.IRON_PICKAXE));
    }

    private TestResult permissions() {
        BankInterfaceBlockEntity be = block(OWNER);
        BankInterfaceLogic l = be.getLogic();
        fund(depositOnly, diamond, 1000);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 2));
        if (!startsError(call(l.withdraw(depositOnly, "minecraft:diamond", 1)), "no permission to withdraw")) return fail("withdraw without WITHDRAW");
        if (!startsError(call(l.deposit(withdrawOnly, null, null)), "no permission to deposit")) return fail("deposit without DEPOSIT");
        if (count(be.input(), Items.DIAMOND) != 2) return fail("refused deposit must keep the items in the input");
        if (!startsError(call(l.deposit(stranger, null, null)), "no access to account")) return fail("deposit into a stranger's account");
        if (!startsError(call(l.balance(stranger, "minecraft:diamond")), "no access to account")) return fail("balance of a stranger's account");
        if (!startsError(call(l.balances(stranger)), "no access to account")) return fail("balances of a stranger's account");
        if (!startsError(call(l.balance(999_999_999, "minecraft:diamond")), "no access to account")) return fail("balance of a missing account");
        if (!startsError(call(l.transfer(depositOnly, full, "minecraft:diamond", 1)), "no permission to withdraw")) return fail("transfer without WITHDRAW on the source");
        if (!startsError(call(l.transfer(stranger, full, "minecraft:diamond", 1)), "no access to account")) return fail("transfer from a stranger's account");
        return assertEquals("source untouched", 10.0, balanceOf(depositOnly, diamond));
    }

    private TestResult frozen() {
        BankInterfaceBlockEntity be = block(OWNER);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 2));
        ServerBankAccount account = (ServerBankAccount) manager.getBankAccount(full);
        account.setFrozen(true);
        try {
            if (!startsError(call(be.getLogic().deposit(full, null, null)), "account " + full + " is frozen")) return fail("deposit into a frozen account");
            if (!startsError(call(be.getLogic().withdraw(full, "minecraft:diamond", 1)), "account " + full + " is frozen")) return fail("withdraw from a frozen account");
            if (!startsError(call(be.getLogic().transfer(full, withdrawOnly, "minecraft:diamond", 1)), "account " + full + " is frozen")) return fail("transfer from a frozen account");
        } finally {
            account.setFrozen(false);
        }
        return assertEquals("input untouched", 2, count(be.input(), Items.DIAMOND));
    }

    private TestResult transfer() {
        BankInterfaceBlockEntity be = block(OWNER);
        BankInterfaceLogic l = be.getLogic();
        fund(withdrawOnly, gold, 1000); // 10 gold; OWNER holds WITHDRAW only: enough for the source side
        Object[] ok = call(l.transfer(withdrawOnly, stranger, "minecraft:gold_ingot", 4));
        if (ok.length != 1 || !Boolean.TRUE.equals(ok[0])) return fail("transfer answered " + java.util.Arrays.toString(ok));
        TestResult r = assertEquals("source debited", 6.0, balanceOf(withdrawOnly, gold));
        if (!r.passed()) return r;
        r = assertEquals("target (not owned by OWNER) credited", 4.0, balanceOf(stranger, gold));
        if (!r.passed()) return r;
        if (!startsError(call(l.transfer(withdrawOnly, stranger, "minecraft:gold_ingot", 100)), "not enough funds")) return fail("transfer over the balance");
        if (!startsError(call(l.transfer(withdrawOnly, withdrawOnly, "minecraft:gold_ingot", 1)), "cannot transfer to the same")) return fail("transfer to the same account");
        if (!startsError(call(l.transfer(withdrawOnly, 999_999_999, "minecraft:gold_ingot", 1)), "account 999999999 not found")) return fail("transfer to a missing account");
        ServerBankAccount target = (ServerBankAccount) manager.getBankAccount(stranger);
        target.setFrozen(true);
        try {
            if (!startsError(call(l.transfer(withdrawOnly, stranger, "minecraft:gold_ingot", 1)), "account " + stranger + " is frozen")) return fail("transfer into a frozen account");
        } finally {
            target.setFrozen(false);
        }
        return assertEquals("balance after the refusals", 6.0, balanceOf(withdrawOnly, gold));
    }

    // ---------------------------------------------------------------- BS-318: block settings

    private TestResult exposesNothing() {
        BankInterfaceBlockEntity be = bareBlock(OWNER);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 2));
        BankInterfaceLogic l = be.getLogic();
        Object[] list = call(l.accounts());
        if (list.length != 1 || !(list[0] instanceof java.util.Map<?, ?> t) || !t.isEmpty()) return fail("accounts() answered " + java.util.Arrays.deepToString(list));
        String text = "account " + full + " is not exposed by this block";
        if (!isError(call(l.balance(full, "minecraft:diamond")), text)) return fail("balance on a hidden account");
        if (!isError(call(l.balances(full)), text)) return fail("balances on a hidden account");
        if (!isError(call(l.deposit(full, null, null)), text)) return fail("deposit on a hidden account");
        if (!isError(call(l.withdraw(full, "minecraft:diamond", 1)), text)) return fail("withdraw on a hidden account");
        if (!isError(call(l.transfer(full, stranger, "minecraft:diamond", 1)), text)) return fail("transfer from a hidden account");
        return assertEquals("input untouched", 2, count(be.input(), Items.DIAMOND));
    }

    private TestResult readOnly() {
        BankInterfaceBlockEntity be = bareBlock(OWNER);
        be.settings().set(full, java.util.List.of(InterfaceRight.READ));
        double before = manager.getBankAccount(full).getBank(diamond) == null ? 0 : balanceOf(full, diamond); // the shared account keeps earlier tests' diamonds
        fund(full, diamond, 1000);
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 2));
        BankInterfaceLogic l = be.getLogic();
        Object[] bal = call(l.balance(full, "minecraft:diamond"));
        if (bal.length != 1 || !Double.valueOf(before + 10.0).equals(bal[0])) return fail("balance answered " + java.util.Arrays.toString(bal));
        Object[] list = call(l.accounts());
        if (list.length != 1 || !(list[0] instanceof java.util.Map<?, ?> t) || t.size() != 1) return fail("accounts() answered " + java.util.Arrays.deepToString(list));
        if (!isError(call(l.deposit(full, null, null)), "this block does not allow deposit on account " + full)) return fail("deposit read-only");
        if (!isError(call(l.withdraw(full, "minecraft:diamond", 1)), "this block does not allow withdraw on account " + full)) return fail("withdraw read-only");
        if (!isError(call(l.transfer(full, stranger, "minecraft:diamond", 1)), "this block does not allow transfer on account " + full)) return fail("transfer read-only");
        TestResult r = assertEquals("input untouched", 2, count(be.input(), Items.DIAMOND));
        if (!r.passed()) return r;
        return assertEquals("balance untouched", before + 10.0, balanceOf(full, diamond));
    }

    /** Each of deposit / withdraw / transfer works only with its own right (the owner holds every account right here). */
    private TestResult rightsGate() {
        fund(full, diamond, 1000);
        BankInterfaceBlockEntity be = bareBlock(OWNER);
        BankInterfaceLogic l = be.getLogic();
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 1));

        be.settings().set(full, java.util.List.of(InterfaceRight.DEPOSIT));
        if (call(l.deposit(full, null, null)).length != 1) return fail("deposit with DEPOSIT");
        if (!isError(call(l.withdraw(full, "minecraft:diamond", 1)), "this block does not allow withdraw on account " + full)) return fail("withdraw with only DEPOSIT");
        if (!isError(call(l.transfer(full, stranger, "minecraft:diamond", 1)), "this block does not allow transfer on account " + full)) return fail("transfer with only DEPOSIT");

        be.settings().set(full, java.util.List.of(InterfaceRight.WITHDRAW));
        Object[] wd = call(l.withdraw(full, "minecraft:diamond", 1));
        if (wd.length != 1 || !Integer.valueOf(1).equals(wd[0])) return fail("withdraw with WITHDRAW answered " + java.util.Arrays.toString(wd));
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 1));
        if (!isError(call(l.deposit(full, null, null)), "this block does not allow deposit on account " + full)) return fail("deposit with only WITHDRAW");

        be.settings().set(full, java.util.List.of(InterfaceRight.TRANSFER));
        Object[] tr = call(l.transfer(full, stranger, "minecraft:diamond", 1)); // the target needs no exposure
        if (tr.length != 1 || !Boolean.TRUE.equals(tr[0])) return fail("transfer with TRANSFER answered " + java.util.Arrays.toString(tr));
        if (!isError(call(l.withdraw(full, "minecraft:diamond", 1)), "this block does not allow withdraw on account " + full)) return fail("withdraw with only TRANSFER");
        // the owner's own rights still apply on top of the block's
        be.settings().set(depositOnly, java.util.List.of(InterfaceRight.WITHDRAW));
        return startsError(call(l.withdraw(depositOnly, "minecraft:diamond", 1)), "no permission to withdraw")
                ? pass("each right gates its call; owner rights still apply") : fail("block right overrode the owner's missing WITHDRAW");
    }

    private TestResult settingsRoundTrip() {
        BankInterfaceBlockEntity be = bareBlock(OWNER);
        be.settings().set(full, java.util.List.of(InterfaceRight.DEPOSIT, InterfaceRight.TRANSFER));
        be.settings().set(withdrawOnly, java.util.List.of(InterfaceRight.READ));
        be.settings().setLimit("max_order_size", 250);
        net.minecraft.nbt.CompoundTag tag = be.settings().save();
        InterfaceSettings loaded = InterfaceSettings.load(tag);
        net.minecraft.network.FriendlyByteBuf buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        be.settings().write(buf);
        InterfaceSettings sent = InterfaceSettings.read(buf);
        for (InterfaceSettings s : new InterfaceSettings[]{loaded, sent}) {
            if (!s.allows(full, InterfaceRight.DEPOSIT) || !s.allows(full, InterfaceRight.TRANSFER) || s.allows(full, InterfaceRight.WITHDRAW))
                return fail("rights of the full account changed: " + s.rightsOf(full));
            if (!s.isExposed(withdrawOnly) || s.allows(withdrawOnly, InterfaceRight.DEPOSIT)) return fail("read-only account changed");
            if (s.isExposed(stranger)) return fail("hidden account appeared");
            if (s.limit("max_order_size", 0) != 250) return fail("limit lost");
        }
        return pass("NBT and network round trip keep rights and limits");
    }

    private TestResult mayEdit() {
        BankInterfaceBlockEntity be = bareBlock(OWNER);
        if (!InterfaceSettingsAccess.mayEdit(OWNER, be).join()) return fail("the owner was refused");
        if (InterfaceSettingsAccess.mayEdit(OTHER, be).join()) return fail("a non-owner non-admin was allowed");
        return pass("owner allowed, other player refused");
    }
}
