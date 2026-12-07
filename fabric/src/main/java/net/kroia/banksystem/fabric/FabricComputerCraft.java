package net.kroia.banksystem.fabric;

import dan200.computercraft.api.peripheral.PeripheralLookup;
import net.kroia.banksystem.integration.computercraft.cc.BankInterfacePeripheral;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.entity.custom.BankInterfaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** CC: Tweaked peripheral registration. Call only when CC is installed (ComputerCraftSupport.isInstalled()). */
public final class FabricComputerCraft {

    private FabricComputerCraft() {}

    public static void register() {
        PeripheralLookup.get().registerForBlockEntity(
                (be, direction) -> new BankInterfacePeripheral(be),
                (BlockEntityType<BankInterfaceBlockEntity>) (BlockEntityType<?>) BankSystemEntities.BANK_INTERFACE_BLOCK_ENTITY.get());
    }
}
