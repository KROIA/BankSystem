package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity.DisplayType;

import java.util.concurrent.CompletableFuture;

/**
 * The Lua API of the Bank Display block as plain Java, so it runs (and is tested) without CC: Tweaked. The drawing methods
 * are the shared ones ({@link #drawing()}); the configuration methods give the script the options the Configure Display
 * window gives a player: the display type and the account. The ComputerCraft setting is checked on every call; the
 * owner only for the configuration methods (they touch bank data). Drawing never checks the owner: it only shows things.
 */
public final class BankDisplayLogic {

    public static final String TYPE_OVERVIEW = "overview";
    public static final String TYPE_HISTORY = "history";

    private final BankDisplayHost host;
    private final DrawingLogic drawing;

    public BankDisplayLogic(BankDisplayHost host) {
        this.host = host;
        this.drawing = new DrawingLogic(host);
    }

    public DrawingLogic drawing() {
        return drawing;
    }

    /** getType() -> "overview", "history" or "none" (not configured yet) */
    public CompletableFuture<Object[]> getType() {
        return LuaResult.run(host.owner(), () -> CompletableFuture.completedFuture(typeName(host.displayType())));
    }

    /** getAccount() -> the shown account number, nil when none is set */
    public CompletableFuture<Object[]> getAccount() {
        return LuaResult.run(host.owner(), () -> CompletableFuture.completedFuture(host.accountNumber() > 0 ? host.accountNumber() : null));
    }

    /** accounts() -> { {nr, name, type}, ... }: the accounts the owner can show */
    public CompletableFuture<Object[]> accounts() {
        return LuaResult.run(host.owner(), () -> LuaAccounts.list(host.owner()));
    }

    /**
     * configure(type, account): type "overview" or "history", an account the owner is a user of. Sets both at once, like
     * Save in the Configure Display window; the account must be one of the owner's.
     */
    public CompletableFuture<Object[]> configure(String type, int account) {
        return LuaResult.run(host.owner(), () -> {
            DisplayType displayType = parseType(type);
            return LuaAccounts.member(host.owner(), account).thenApply(acc -> {
                host.applyConfig(displayType, account);
                return true;
            });
        });
    }

    static DisplayType parseType(String type) {
        if (TYPE_OVERVIEW.equals(type)) return DisplayType.BALANCE_OVERVIEW;
        if (TYPE_HISTORY.equals(type)) return DisplayType.BALANCE_HISTORY;
        throw new LuaFailure("type must be \"" + TYPE_OVERVIEW + "\" or \"" + TYPE_HISTORY + "\"");
    }

    private static String typeName(DisplayType type) {
        return switch (type) {
            case BALANCE_OVERVIEW -> TYPE_OVERVIEW;
            case BALANCE_HISTORY -> TYPE_HISTORY;
            case NONE -> "none";
        };
    }
}
