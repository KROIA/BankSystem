package net.kroia.banksystem.testing.tests;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.cc.CcPeripherals;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.entity.custom.BankInterfaceBlockEntity;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.List;
import java.util.UUID;

/**
 * BS-323: the Bank Interface and Bank Display driven through CC: Tweaked's peripheral API (the platform lookup, the
 * {@code @LuaFunction} methods, {@code ObjectArguments}), complementing the CC-free BankInterfaceTests / BankDisplayLuaTests.
 * {@link #requiredMods()} names "computercraft": it runs only in the integration grid. Register it only when
 * ComputerCraftBuild.INCLUDED (BankSystemTestRegistration does, by name).
 * Run with {@code --integration computercraft --only banksystem/item_bank/BankCcPeripheralTests}.
 */
public class BankCcPeripheralTests extends TestSuite {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000b323");
    private static final int FULL = BankPermission.DEPOSIT.getValue() | BankPermission.WITHDRAW.getValue();

    private IServerBankManager manager;
    private int source, target;
    private boolean settingBefore;
    private final List<BlockPos> placed = new java.util.ArrayList<>();
    private ServerLevel level;

    @Override
    public List<String> requiredMods() {
        return List.of(ComputerCraftSupport.MOD_ID);
    }

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.ITEM_BANK;
    }

    @Override
    public void registerTests() {
        addTest("peripheral_types_and_methods", this::typesAndMethods);
        addTest("interface_accounts_balance_transfer", this::accountsBalanceTransfer);
        addTest("interface_owner_gate", this::ownerGate);
        addTest("interface_setting_off", this::settingOff);
        addTest("interface_bad_arguments_are_lua_errors", this::badArguments);
        addTest("display_drawing_render", this::displayDrawing);
        addTest("display_configure_and_owner_gate", this::displayConfigure);
    }

    @Override
    public void setup() {
        manager = BankSystemMod.getAPI().getServerBankManager().getSync();
        BankSystemModBackend.Instances inst = BankSystemModBackend.getInstances_forTesting();
        settingBefore = inst.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        inst.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        manager.addUser(new User(OWNER, "BankCcOwner"));
        source = account("cc_source");
        target = account("cc_target");
    }

    @Override
    public void teardown() {
        if (level != null)
            for (BlockPos p : placed)
                level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        placed.clear();
        BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(settingBefore);
        if (manager == null)
            return;
        manager.deleteBankAccount(source);
        manager.deleteBankAccount(target);
        manager.removeUser(OWNER);
    }

    // ---------------------------------------------------------------- helpers

    private int account(String name) {
        var account = manager.createBankAccount(name);
        account.addUser(manager.getUserByUUID(OWNER), FULL);
        return account.getAccountNumber();
    }

    private IPeripheral place(net.minecraft.world.level.block.Block block, UUID owner) {
        var server = getServer();
        if (server == null || server.getPlayerList().getPlayers().isEmpty())
            return null;
        ServerPlayer player = server.getPlayerList().getPlayers().get(0);
        level = (ServerLevel) player.level();
        BlockPos pos = player.blockPosition().offset(2 + 2 * placed.size(), 3, 0); // a new spot per block, all removed in teardown
        if (!level.getBlockState(pos).isAir())
            return null;
        level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(pos);
        if (level.getBlockEntity(pos) instanceof BankInterfaceBlockEntity be) {
            be.setOwner(owner);
            InterfaceSettings all = new InterfaceSettings();
            for (int nr : new int[]{source, target})
                all.set(nr, List.of(InterfaceRight.DEPOSIT, InterfaceRight.WITHDRAW, InterfaceRight.TRANSFER));
            be.setSettings(all);
        } else if (level.getBlockEntity(pos) instanceof BankSystemDisplayBlockEntity be) {
            be.setOwner(owner);
        }
        return CcPeripherals.find(level, pos);
    }

    private IPeripheral placeInterface(UUID owner) {
        return place(BankSystemBlocks.BANK_INTERFACE_BLOCK.get(), owner);
    }

    private IPeripheral placeDisplay(UUID owner) {
        return place(BankSystemBlocks.BANKSYSTEM_DISPLAY_BLOCK.get(), owner);
    }

    private static Object[] lua(IPeripheral p, String method, Object... args) {
        try {
            return CcPeripherals.call(p, method, args);
        } catch (LuaException e) {
            throw new IllegalStateException(method + " raised a Lua error: " + e.getMessage(), e);
        }
    }

    private static boolean isError(Object[] r, String text) {
        return r.length == 2 && r[0] == null && text.equals(r[1]);
    }

    private BankInterfaceBlockEntity interfaceAt(IPeripheral p) {
        return (BankInterfaceBlockEntity) p.getTarget();
    }

    // ---------------------------------------------------------------- tests

    private TestResult typesAndMethods() {
        IPeripheral bi = placeInterface(OWNER), bd = placeDisplay(OWNER);
        if (bi == null || bd == null) return skip("no online player or no free air next to the player");
        if (!"bank_interface".equals(bi.getType())) return fail("interface type " + bi.getType());
        if (!"bank_display".equals(bd.getType())) return fail("display type " + bd.getType());
        List<String> im = CcPeripherals.methods(bi), dm = CcPeripherals.methods(bd);
        for (String m : List.of("accounts", "items", "balance", "balances", "deposit", "withdraw", "transfer"))
            if (!im.contains(m)) return fail("bank_interface lacks " + m + ": " + im);
        for (String m : List.of("getId", "getCanvasSize", "drawLine", "drawLineSeries", "drawRect", "drawPoint", "drawText", "render",
                "getDisplayType", "getAccount", "accounts", "configure"))
            if (!dm.contains(m)) return fail("bank_display lacks " + m + ": " + dm);
        return pass("bank_interface " + im.size() + " methods, bank_display " + dm.size() + " methods");
    }

    private TestResult accountsBalanceTransfer() {
        IPeripheral bi = placeInterface(OWNER);
        if (bi == null) return skip("no online player or no free air next to the player");
        BankInterfaceBlockEntity be = interfaceAt(bi);
        ItemID diamond = ItemID.of(new ItemStack(Items.DIAMOND));
        be.input().setItem(0, new ItemStack(Items.DIAMOND, 10));
        Object[] dep = lua(bi, "deposit", (double) source, "minecraft:diamond");
        if (dep.length != 1 || !Double.valueOf(10.0).equals(dep[0])) return fail("deposit answered " + java.util.Arrays.toString(dep));
        Object[] bal = lua(bi, "balance", (double) source, "minecraft:diamond");
        if (bal.length != 1 || !Double.valueOf(10.0).equals(bal[0])) return fail("balance answered " + java.util.Arrays.toString(bal));
        Object[] list = lua(bi, "accounts");
        if (list.length != 1 || !(list[0] instanceof java.util.Map<?, ?> t) || t.size() != 2) return fail("accounts answered " + java.util.Arrays.deepToString(list));
        Object[] tr = lua(bi, "transfer", (double) source, (double) target, "minecraft:diamond", 4.0);
        if (tr.length != 1 || !Boolean.TRUE.equals(tr[0])) return fail("transfer answered " + java.util.Arrays.toString(tr));
        Object[] wd = lua(bi, "withdraw", (double) target, "minecraft:diamond", 3.0);
        if (wd.length != 1 || !Integer.valueOf(3).equals(wd[0])) return fail("withdraw answered " + java.util.Arrays.toString(wd));
        TestResult r = assertEquals("source balance", 6.0, manager.getBankAccount(source).getBank(diamond).getRealBalance());
        if (!r.passed()) return r;
        r = assertEquals("target balance", 1.0, manager.getBankAccount(target).getBank(diamond).getRealBalance());
        if (!r.passed()) return r;
        Object[] all = lua(bi, "balances", (double) source);
        return all.length == 1 && all[0] instanceof java.util.Map<?, ?> ? pass("deposit, balance, accounts, transfer, withdraw, balances through the peripheral")
                : fail("balances answered " + java.util.Arrays.deepToString(all));
    }

    private TestResult ownerGate() {
        IPeripheral bi = placeInterface(null);
        if (bi == null) return skip("no online player or no free air next to the player");
        if (!isError(lua(bi, "accounts"), ComputerCraftSupport.ERR_NO_OWNER)) return fail("accounts() without owner");
        if (!isError(lua(bi, "balance", (double) source, "minecraft:diamond"), ComputerCraftSupport.ERR_NO_OWNER)) return fail("balance() without owner");
        interfaceAt(bi).setOwner(OWNER);
        Object[] list = lua(bi, "accounts");
        return list.length == 1 && list[0] instanceof java.util.Map<?, ?> ? pass("no owner: nil, \"no owner\"; with the owner the call works")
                : fail("accounts() with owner answered " + java.util.Arrays.deepToString(list));
    }

    /** ponytail: the peripheral stays registered when the setting is off (the logic refuses each call); the board text "no peripheral" is not how the mod behaves. */
    private TestResult settingOff() {
        IPeripheral bi = placeInterface(OWNER);
        if (bi == null) return skip("no online player or no free air next to the player");
        var setting = BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED;
        setting.set(false);
        try {
            if (!isError(lua(bi, "accounts"), ComputerCraftSupport.ERR_DISABLED)) return fail("accounts() while off");
            if (!isError(lua(bi, "withdraw", (double) source, "minecraft:diamond", 1.0), ComputerCraftSupport.ERR_DISABLED)) return fail("withdraw() while off");
        } finally {
            setting.set(true);
        }
        return pass("setting off: every call answers nil, \"disabled on this server\"");
    }

    private TestResult badArguments() {
        IPeripheral bi = placeInterface(OWNER);
        if (bi == null) return skip("no online player or no free air next to the player");
        try {
            CcPeripherals.call(bi, "balance", "not a number", "minecraft:diamond");
            return fail("a non-number account must be a Lua error");
        } catch (LuaException expected) {
            // fine
        }
        try {
            CcPeripherals.call(bi, "balance", 0.0, "minecraft:diamond");
            return fail("account 0 must be a Lua error");
        } catch (LuaException expected) {
            return pass("invalid arguments raise Lua errors");
        }
    }

    private TestResult displayDrawing() {
        IPeripheral bd = placeDisplay(null); // drawing needs no owner
        if (bd == null) return skip("no online player or no free air next to the player");
        BankSystemDisplayBlockEntity be = (BankSystemDisplayBlockEntity) bd.getTarget();
        if (lua(bd, "getCanvasSize").length == 0) return fail("getCanvasSize returned nothing");
        if (lua(bd, "getId").length == 0) return fail("getId returned nothing");
        lua(bd, "drawLine", 0.0, 0.0, 10.0, 10.0, (double) 0xFF0000);
        lua(bd, "drawRect", 1.0, 1.0, 5.0, 5.0, (double) 0x00FF00, true);
        lua(bd, "drawPoint", 2.0, 2.0, (double) 0x0000FF);
        lua(bd, "drawText", 3.0, 3.0, "hi", (double) 0xFFFFFF);
        lua(bd, "drawLineSeries", java.util.Map.of(1.0, java.util.Map.of(1.0, 0.0, 2.0, 0.0), 3.0, java.util.Map.of("x", 5.0, "y", 5.0)), (double) 0xFF00FF);
        if (be.drawing().pendingCount() != 5) return fail("pending " + be.drawing().pendingCount() + ", expected 5");
        if (!be.drawing().shown().isEmpty()) return fail("shown before render()");
        Object[] r = lua(bd, "render");
        if (r.length != 1 || !Boolean.TRUE.equals(r[0])) return fail("render answered " + java.util.Arrays.toString(r));
        if (be.drawing().shown().calls().size() != 5) return fail("shown " + be.drawing().shown().calls().size() + " calls, expected 5");
        try {
            CcPeripherals.call(bd, "drawLine", 1.0);
            return fail("drawLine with missing arguments must be a Lua error");
        } catch (LuaException expected) {
            return pass("5 draw calls collected, render() shows them; bad arguments are Lua errors");
        }
    }

    private TestResult displayConfigure() {
        IPeripheral bd = placeDisplay(null);
        if (bd == null) return skip("no online player or no free air next to the player");
        if (!isError(lua(bd, "getAccount"), ComputerCraftSupport.ERR_NO_OWNER)) return fail("getAccount() without owner");
        ((BankSystemDisplayBlockEntity) bd.getTarget()).setOwner(OWNER);
        Object[] cfg = lua(bd, "configure", "overview", (double) source);
        if (cfg.length != 1 || !Boolean.TRUE.equals(cfg[0])) return fail("configure answered " + java.util.Arrays.toString(cfg));
        Object[] acc = lua(bd, "getAccount");
        if (acc.length != 1 || !Double.valueOf(source).equals(((Number) acc[0]).doubleValue())) return fail("getAccount answered " + java.util.Arrays.toString(acc));
        Object[] type = lua(bd, "getDisplayType");
        return type.length == 1 && "overview".equals(type[0]) ? pass("configure(overview, account) sets type and account")
                : fail("getDisplayType answered " + java.util.Arrays.toString(type));
    }
}
