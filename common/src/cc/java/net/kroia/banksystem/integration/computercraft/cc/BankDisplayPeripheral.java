package net.kroia.banksystem.integration.computercraft.cc;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;

/**
 * Lua face of the Bank Display block, type "bank_display": the shared drawing methods of {@link DrawingPeripheral} plus the
 * options of the Configure Display window. Loaded only when CC: Tweaked is installed. All logic is in
 * {@link net.kroia.banksystem.integration.computercraft.BankDisplayLogic}.
 */
public final class BankDisplayPeripheral extends DrawingPeripheral {

    private final BankSystemDisplayBlockEntity block;

    public BankDisplayPeripheral(BankSystemDisplayBlockEntity block) {
        this.block = block;
    }

    @Override
    public String getType() {
        return "bank_display";
    }

    @Override
    public Object getTarget() {
        return block;
    }

    @Override
    protected DrawingLogic drawingLogic() {
        return block.getLogic().drawing();
    }

    @LuaFunction(mainThread = true)
    public final MethodResult getDisplayType(IComputerAccess computer) {
        return LuaAwait.await(computer, block.getLogic().getType());
    }

    @LuaFunction(mainThread = true)
    public final MethodResult getAccount(IComputerAccess computer) {
        return LuaAwait.await(computer, block.getLogic().getAccount());
    }

    @LuaFunction(mainThread = true)
    public final MethodResult accounts(IComputerAccess computer) {
        return LuaAwait.await(computer, block.getLogic().accounts());
    }

    @LuaFunction(mainThread = true)
    public final MethodResult configure(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().configure(args.getString(0), LuaArgs.account(args, 1)));
    }
}
