package net.kroia.banksystem.integration.computercraft.cc;

import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Turns the future of a Lua call into a {@link MethodResult}. On a master or single server the bank API answers inline,
 * so the result is returned at once. On a slave the answer comes later: the computer yields until an event carries the
 * result back. A call that never completes can be ended with terminate (Ctrl+T); the bank API's own request timeouts
 * complete the future with an error.
 */
public final class LuaAwait {

    private static final String EVENT = "bank_result";
    private static final AtomicLong IDS = new AtomicLong();

    private LuaAwait() {}

    public static MethodResult await(IComputerAccess computer, CompletableFuture<Object[]> future) {
        if (future.isDone() && !future.isCompletedExceptionally())
            return MethodResult.of(future.join());
        String id = EVENT + IDS.incrementAndGet();
        future.whenComplete((result, error) -> {
            Object[] values = error == null ? result : new Object[]{null, "internal error"};
            Object[] event = new Object[values.length + 1];
            event[0] = id;
            System.arraycopy(values, 0, event, 1, values.length);
            computer.queueEvent(EVENT, event);
        });
        return waitFor(id);
    }

    private static MethodResult waitFor(String id) {
        return MethodResult.pullEvent(EVENT, args -> {
            if (args.length > 1 && id.equals(args[1]))
                return MethodResult.of(Arrays.copyOfRange(args, 2, args.length));
            return waitFor(id);
        });
    }
}
