package net.kroia.banksystem.integration.computercraft.cc;

import dan200.computercraft.api.lua.ILuaCallback;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.lua.ObjectArguments;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Test plumbing for the in-game suites that drive a block's CC: Tweaked peripheral without a computer (BS-323): find the
 * peripheral the way a computer does (the platform lookup the peripherals are registered with), list its Lua methods and
 * call them with CC's own argument type. Shared by the BankSystem and StockMarket CC suites; CC classes only, so it lives in
 * src/cc and suites using it must be registered only when {@code ComputerCraftBuild.INCLUDED}.
 */
public final class CcPeripherals {

    private static final int TIMEOUT_MS = 5000;

    private CcPeripherals() {}

    /** The peripheral CC would attach for the block at {@code pos}, or null (no block entity, nothing registered). Server thread. */
    public static @Nullable IPeripheral find(Level level, BlockPos pos) {
        try {
            try {
                Class<?> lookup = Class.forName("net.fabricmc.fabric.api.lookup.v1.block.BlockApiLookup");
                //Object api = lookup.getMethod("get", net.minecraft.resources.ResourceLocation.class, Class.class, Class.class).invoke(null, // mc<=1.21.10
                Object api = lookup.getMethod("get", net.minecraft.resources.Identifier.class, Class.class, Class.class).invoke(null, // mc>=1.21.11
                        //net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("computercraft", "peripheral"), // mc<=1.21.10
                        net.minecraft.resources.Identifier.fromNamespaceAndPath("computercraft", "peripheral"), // mc>=1.21.11
                        IPeripheral.class, Direction.class);
                return (IPeripheral) lookup.getMethod("find", Level.class, BlockPos.class, Object.class).invoke(api, level, pos, Direction.UP);
            } catch (ClassNotFoundException notFabric) {
                Object capability = Class.forName("dan200.computercraft.api.peripheral.PeripheralCapability").getMethod("get").invoke(null);
                for (Method m : level.getClass().getMethods())
                    if (m.getName().equals("getCapability") && m.getParameterCount() == 3)
                        return (IPeripheral) m.invoke(level, capability, pos, Direction.UP);
                throw new IllegalStateException("no getCapability on " + level.getClass());
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("peripheral lookup failed: " + e, e);
        }
    }

    /** The Lua names of the peripheral's methods (what {@code peripheral.getMethods} lists). */
    public static List<String> methods(IPeripheral peripheral) {
        List<String> names = new ArrayList<>();
        for (Method m : peripheral.getClass().getMethods()) {
            LuaFunction f = m.getAnnotation(LuaFunction.class);
            if (f != null)
                names.addAll(f.value().length == 0 ? List.of(m.getName()) : Arrays.asList(f.value()));
        }
        return names;
    }

    /**
     * Calls a Lua method like a computer: arguments as an {@link ObjectArguments} (Lua numbers are doubles), a stand-in
     * {@link IComputerAccess}, and a method that yields for an event is resumed with the events it queues.
     *
     * @return the Lua return values
     * @throws LuaException the method rejected its arguments (a Lua error)
     */
    public static Object[] call(IPeripheral peripheral, String method, Object... args) throws LuaException {
        BlockingQueue<Object[]> events = new LinkedBlockingQueue<>();
        IComputerAccess computer = (IComputerAccess) Proxy.newProxyInstance(CcPeripherals.class.getClassLoader(),
                new Class<?>[]{IComputerAccess.class}, (proxy, m, a) -> {
                    switch (m.getName()) {
                        case "queueEvent" -> {
                            Object[] params = a[1] == null ? new Object[0] : (Object[]) a[1];
                            Object[] event = new Object[params.length + 1];
                            event[0] = a[0];
                            System.arraycopy(params, 0, event, 1, params.length);
                            events.add(event);
                            return null;
                        }
                        case "getID" -> { return 0; }
                        case "getAttachmentName" -> { return "test"; }
                        case "equals" -> { return proxy == a[0]; }
                        case "hashCode" -> { return System.identityHashCode(proxy); }
                        default -> throw new UnsupportedOperationException(m.getName());
                    }
                });
        for (Method m : peripheral.getClass().getMethods()) {
            LuaFunction f = m.getAnnotation(LuaFunction.class);
            if (f == null || !(f.value().length == 0 ? List.of(m.getName()) : Arrays.asList(f.value())).contains(method))
                continue;
            Object[] params = new Object[m.getParameterCount()];
            for (int i = 0; i < params.length; i++) {
                Class<?> type = m.getParameterTypes()[i];
                if (type == IComputerAccess.class) params[i] = computer;
                else if (type.isAssignableFrom(ObjectArguments.class)) params[i] = new ObjectArguments(args);
                else throw new IllegalStateException(method + ": unsupported parameter " + type.getSimpleName());
            }
            try {
                MethodResult result = (MethodResult) m.invoke(peripheral, params);
                while (result.getCallback() != null) {
                    Object[] event = events.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (event == null)
                        throw new IllegalStateException(method + " yielded and no event arrived in " + TIMEOUT_MS + " ms");
                    ILuaCallback callback = result.getCallback();
                    result = callback.resume(event);
                }
                Object[] values = result.getResult();
                return values != null ? values : new Object[0];
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof LuaException le) throw le;
                throw new IllegalStateException(method + " threw " + e.getCause(), e.getCause());
            } catch (IllegalAccessException | InterruptedException e) {
                throw new IllegalStateException(method + ": " + e, e);
            }
        }
        throw new IllegalArgumentException("no Lua method " + method + " on " + peripheral.getType());
    }
}
