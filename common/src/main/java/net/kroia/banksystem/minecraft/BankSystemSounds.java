package net.kroia.banksystem.minecraft;

import com.google.common.base.Suppliers;
import dev.architectury.registry.registries.Registrar;
import dev.architectury.registry.registries.RegistrarManager;
import dev.architectury.registry.registries.RegistrySupplier;
import net.kroia.banksystem.BankSystemMod;
import net.minecraft.core.registries.Registries;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.sounds.SoundEvent;

import java.util.function.Supplier;

public class BankSystemSounds {
    public static final Supplier<RegistrarManager> MANAGER = Suppliers.memoize(() -> RegistrarManager.get(BankSystemMod.MOD_ID));
    private static final Registrar<SoundEvent> SOUNDS = MANAGER.get().get(Registries.SOUND_EVENT);

    private static boolean initialized = false;
    public static void init() {
        // Force the class to be loaded to initialize static fields
        if (initialized) return;
        initialized = true;
    }

    public static final RegistrySupplier<SoundEvent> SHARE_STAMPER_PRINT = register("block.share_stamper.print");
    public static final RegistrySupplier<SoundEvent> SHARE_STAMPER_STOP = register("block.share_stamper.stop");
    public static final RegistrySupplier<SoundEvent> CARD_STAMPER_STAMP = register("block.card_stamper.stamp");
    public static final RegistrySupplier<SoundEvent> SHOP_COUNTER_APPROVED = register("block.shop_counter.approved");
    public static final RegistrySupplier<SoundEvent> SHOP_COUNTER_DECLINED = register("block.shop_counter.declined");

    private static RegistrySupplier<SoundEvent> register(String name) {
        //ResourceLocation id = ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, name); // mc<=1.21.10
        Identifier id = Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, name); // mc>=1.21.11
        return SOUNDS.register(id, () -> SoundEvent.createVariableRangeEvent(id));
    }
}
