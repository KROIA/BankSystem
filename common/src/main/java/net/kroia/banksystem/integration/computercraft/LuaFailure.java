package net.kroia.banksystem.integration.computercraft;

/** An expected refusal of a Lua call; its message is the errorText of the {@code nil, errorText} return. */
public final class LuaFailure extends RuntimeException {
    public LuaFailure(String message) {
        super(message, null, false, false);
    }
}
