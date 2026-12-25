package net.kroia.banksystem.integration.vinery;

import com.mojang.serialization.Codec;
import dev.architectury.platform.Platform;
import dev.architectury.utils.Env;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.util.BankSystemClientHooks;
import net.kroia.modutilities.UtilitiesPlatform;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;

/**
 * BS-358: Let's Do Vinery wine is banked as one item per effect stage.
 * <p>
 * Vinery stores the brewing day on every bottle ({@code vinery:wine_year}), so each Minecraft day would be its own
 * ItemID. {@link #roundDown} replaces it with the <b>bank form</b> of the bottle's effect level: no component for
 * level 0 (the plain item; Vinery stamps the day itself once the bottle is in an inventory), else a fixed component
 * whose brewing day is {@link #BANK_FORM_DAY}. The bank form does not depend on the date or on Vinery's config, so it
 * is safe as an ItemID template, and Vinery still shows the right level for it. {@link #forWithdrawal} turns it back
 * into a normal bottle at the start of its stage.
 * <p>
 * Vinery is optional and only reached by reflection; without it every method leaves the stack alone.
 */
public final class VineryWineStages {
    /** Brewing day of the bank form: never reached, so the age of the form is only its bonus days. */
    private static final int BANK_FORM_DAY = Integer.MAX_VALUE;
    /** Bonus days per stage in the bank form: Vinery's default 24 days per year * 6 years per effect level. */
    private static final int BANK_FORM_DAYS_PER_STAGE = 24 * 6;

    private static final ResourceLocation WINE_YEAR = ResourceLocation.fromNamespaceAndPath("vinery", "wine_year"); // mc<=1.21.10
    //private static final Identifier WINE_YEAR = Identifier.fromNamespaceAndPath("vinery", "wine_year"); // mc>=1.21.11

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    private static @Nullable Api api;
    private static boolean failed;

    private VineryWineStages() {}

    /** Vinery's {@code WineYears} methods and {@code WineYearComponent} getters. */
    private record Api(Method effectLevel, Method setWineYear, Method setAgeDays,
                       Method brewedDay, Method bonusDays, Method daysPerYear, Method yearsPerLevel) {
        static Api load() throws ReflectiveOperationException {
            Class<?> years = Class.forName("net.satisfy.vinery.core.wine.WineYears");
            Class<?> component = Class.forName("net.satisfy.vinery.core.component.WineYearComponent");
            return new Api(years.getMethod("getEffectLevel", ItemStack.class, Level.class),
                    years.getMethod("setWineYear", ItemStack.class, Level.class),
                    years.getMethod("setWineAgeDays", ItemStack.class, Level.class, int.class),
                    component.getMethod("brewedDay"), component.getMethod("bonusDays"),
                    component.getMethod("daysPerYear"), component.getMethod("yearsPerEffectLevel"));
        }
    }

    /** Replaces the brewing day by the bank form of the wine's current effect level. Changes {@code stack}. */
    public static void roundDown(ItemStack stack) {
        DataComponentType<Object> type = type();
        Object wine = type == null ? null : stack.get(type);
        Level level = wine == null ? null : level();
        if (level == null)
            return;
        try {
            Api vinery = api();
            if (vinery == null || isBankForm(vinery, wine))
                return;
            int stage = (int) vinery.effectLevel.invoke(null, stack, level);
            if (stage <= 0)
                stack.remove(type);
            else
                stack.set(type, bankForm(type, stage));
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
        }
    }

    /** Turns the bank form into a normal bottle at the start of its stage. Changes and returns {@code stack}. */
    public static ItemStack forWithdrawal(ItemStack stack) {
        int stage = stage(stack);
        Level level = stage == 0 ? null : level();
        if (level != null)
            setStage(stack, level, stage);
        return stack;
    }

    /** Effect level of a bank form, 0 for every other stack (plain wine, a real bottle, any other item). */
    public static int stage(ItemStack stack) {
        DataComponentType<Object> type = type();
        Object wine = type == null ? null : stack.get(type);
        if (wine == null)
            return 0;
        try {
            Api vinery = api();
            return vinery != null && isBankForm(vinery, wine) ? (int) vinery.bonusDays.invoke(wine) / BANK_FORM_DAYS_PER_STAGE : 0;
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
            return 0;
        }
    }

    /** Brews {@code stack} anew with Vinery's current config and ages it to the first day of {@code stage}. */
    private static void setStage(ItemStack stack, Level level, int stage) {
        try {
            Api vinery = api();
            DataComponentType<Object> type = type();
            if (vinery == null || type == null)
                return;
            ItemStack bottle = stack.copy();
            bottle.remove(type);
            vinery.setWineYear.invoke(null, bottle, level);
            Object wine = bottle.get(type);
            long days = (long) stage * Math.max(1, (int) vinery.daysPerYear.invoke(wine)) * Math.max(1, (int) vinery.yearsPerLevel.invoke(wine));
            // Vinery's own setter: it also holds when the server lets wine age only in storage, where the brewing day is ignored.
            vinery.setAgeDays.invoke(null, bottle, level, (int) Math.min(Integer.MAX_VALUE / 2, days));
            stack.set(type, bottle.get(type));
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e); // the bank form is still a wine of the right level, it just doesn't age any further
        }
    }

    private static boolean isBankForm(Api vinery, Object wine) throws ReflectiveOperationException {
        return (int) vinery.brewedDay.invoke(wine) == BANK_FORM_DAY;
    }

    private static Object bankForm(DataComponentType<Object> type, int stage) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("brewedDay", BANK_FORM_DAY);
        tag.putInt("bonusDays", stage * BANK_FORM_DAYS_PER_STAGE);
        tag.putInt("maxLevel", stage);
        Codec<Object> codec = type.codecOrThrow();
        return codec.parse(NbtOps.INSTANCE, tag).getOrThrow(); // Vinery's defaults for the rest
    }

    @SuppressWarnings("unchecked")
    private static @Nullable DataComponentType<Object> type() {
        return (DataComponentType<Object>) BuiltInRegistries.DATA_COMPONENT_TYPE.getOptional(WINE_YEAR).orElse(null);
    }

    /** The level that tells the date: the overworld on a server, the client's level on a remote client. */
    private static @Nullable Level level() {
        MinecraftServer server = UtilitiesPlatform.getServer();
        if (server != null && server.isRunning())
            return server.overworld();
        return Platform.getEnvironment() == Env.CLIENT ? BankSystemClientHooks.clientLevel() : null;
    }

    private static @Nullable Api api() throws ReflectiveOperationException {
        if (api == null && !failed)
            api = Api.load();
        return api;
    }

    private static void fail(Exception e) {
        if (failed)
            return;
        failed = true;
        api = null;
        BACKEND_INSTANCES.LOGGER.error("[VineryWineStages] This Vinery version is not supported: wine is banked per brewing day.", e);
    }
}
