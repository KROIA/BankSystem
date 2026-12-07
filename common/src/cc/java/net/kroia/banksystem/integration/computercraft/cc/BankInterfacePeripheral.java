package net.kroia.banksystem.integration.computercraft.cc;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.banksystem.integration.computercraft.BankInterfaceLogic;
import net.kroia.banksystem.minecraft.entity.custom.BankInterfaceBlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Lua face of the Bank Interface block, type "bank_interface". Loaded only when CC: Tweaked is installed (the loader glue
 * registers it). All logic is in {@link BankInterfaceLogic}; this class only reads arguments and waits for the result.
 * The account number is always the first argument; failures return {@code nil, errorText}.
 */
public final class BankInterfacePeripheral implements IPeripheral {

    private final BankInterfaceBlockEntity block;

    public BankInterfacePeripheral(BankInterfaceBlockEntity block) {
        this.block = block;
    }

    @Override
    public String getType() {
        return "bank_interface";
    }

    @Override
    public boolean equals(@Nullable IPeripheral other) {
        return other instanceof BankInterfacePeripheral p && p.block == block;
    }

    @Override
    public Object getTarget() {
        return block;
    }

    @LuaFunction(mainThread = true)
    public final MethodResult accounts(IComputerAccess computer) {
        return LuaAwait.await(computer, block.getLogic().accounts());
    }

    @LuaFunction(mainThread = true)
    public final MethodResult items(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().items(args.getString(0)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult balance(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().balance(LuaArgs.account(args, 0), LuaArgs.item(args, 1)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult balances(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().balances(LuaArgs.account(args, 0)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult deposit(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().deposit(LuaArgs.account(args, 0),
                LuaArgs.optItem(args, 1), args.optDouble(2).orElse(null)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult withdraw(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().withdraw(LuaArgs.account(args, 0), LuaArgs.item(args, 1), LuaArgs.positive(args, 2)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult transfer(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().transfer(LuaArgs.account(args, 0), LuaArgs.account(args, 1),
                LuaArgs.item(args, 2), LuaArgs.positive(args, 3)));
    }
}
