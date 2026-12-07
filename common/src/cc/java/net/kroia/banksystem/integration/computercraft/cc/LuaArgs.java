package net.kroia.banksystem.integration.computercraft.cc;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;

/** Argument helpers for the computer blocks; invalid arguments throw a Lua error (operational failures return nil, text). */
public final class LuaArgs {

    private LuaArgs() {}

    /** The account number: the required first argument of every method that names an account (a whole number >= 1). */
    public static int account(IArguments args, int index) throws LuaException {
        int nr = args.getInt(index);
        if (nr < 1)
            throw new LuaException("bad argument #" + (index + 1) + " (account number must be positive)");
        return nr;
    }

    /** An item: its bank ItemID number, a registry name such as "minecraft:diamond", or "money". */
    public static Object item(IArguments args, int index) throws LuaException {
        Object value = args.get(index);
        if (value instanceof Number || value instanceof String)
            return value;
        throw new LuaException("bad argument #" + (index + 1) + " (item number or name expected)");
    }

    /** An optional item (nil: no item given). */
    public static @org.jetbrains.annotations.Nullable Object optItem(IArguments args, int index) throws LuaException {
        return args.get(index) == null ? null : item(args, index);
    }

    /** A required positive number (item amount or price). */
    public static double positive(IArguments args, int index) throws LuaException {
        double value = args.getDouble(index);
        if (!(value > 0) || Double.isInfinite(value))
            throw new LuaException("bad argument #" + (index + 1) + " (amount must be positive)");
        return value;
    }
}
