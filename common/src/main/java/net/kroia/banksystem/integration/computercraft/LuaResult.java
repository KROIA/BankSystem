package net.kroia.banksystem.integration.computercraft;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/** The Lua return convention of the computer blocks: the value, or {@code nil, errorText}. CC-free, so tests can call it. */
public final class LuaResult {

    private LuaResult() {}

    public static Object[] ok(@Nullable Object value) {
        return value == null ? new Object[0] : new Object[]{value};
    }

    public static Object[] error(String text) {
        return new Object[]{null, text};
    }

    /** A Lua array (keys 1..n) as a map, which every CC version converts to a table. */
    public static Map<Integer, Object> array(List<?> list) {
        Map<Integer, Object> table = new LinkedHashMap<>();
        for (int i = 0; i < list.size(); i++)
            table.put(i + 1, list.get(i));
        return table;
    }

    /**
     * Runs one Lua call. A refused call ({@link ComputerCraftSupport#refusal}) answers at once and {@code body} is not run.
     * A {@link LuaFailure} anywhere in the body's future becomes {@code nil, message}; any other exception is logged and
     * answers {@code nil, "internal error"}.
     */
    public static CompletableFuture<Object[]> run(@Nullable UUID owner, Supplier<CompletableFuture<?>> body) {
        String refusal = ComputerCraftSupport.refusal(owner);
        if (refusal != null)
            return CompletableFuture.completedFuture(error(refusal));
        CompletableFuture<?> future;
        try {
            future = body.get();
        } catch (LuaFailure e) {
            return CompletableFuture.completedFuture(error(e.getMessage()));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(internal(e));
        }
        return future.handle((value, ex) -> {
            if (ex == null)
                return ok(value);
            Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
            return cause instanceof LuaFailure ? error(cause.getMessage()) : internal(cause);
        });
    }

    private static Object[] internal(Throwable e) {
        ComputerCraftSupport.logger().error("[ComputerCraft] Lua call failed", e);
        return error("internal error");
    }
}
