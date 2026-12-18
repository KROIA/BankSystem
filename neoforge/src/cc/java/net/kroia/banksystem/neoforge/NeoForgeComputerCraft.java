package net.kroia.banksystem.neoforge;

import dan200.computercraft.api.peripheral.PeripheralCapability;
import net.kroia.banksystem.integration.computercraft.cc.BankDisplayPeripheral;
import net.kroia.banksystem.integration.computercraft.cc.BankInterfacePeripheral;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.entity.custom.BankInterfaceBlockEntity;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

/** CC: Tweaked peripheral registration. Call only when CC is installed (ComputerCraftSupport.isInstalled()). */
public final class NeoForgeComputerCraft {

    private NeoForgeComputerCraft() {}

    public static void register(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(
                PeripheralCapability.get(),
                (BlockEntityType<BankInterfaceBlockEntity>) (BlockEntityType<?>) BankSystemEntities.BANK_INTERFACE_BLOCK_ENTITY.get(),
                (be, side) -> new BankInterfacePeripheral(be));
        event.registerBlockEntity(
                PeripheralCapability.get(),
                (BlockEntityType<BankSystemDisplayBlockEntity>) (BlockEntityType<?>) BankSystemEntities.BANKSYSTEM_DISPLAY_BLOCK_ENTITY.get(),
                (be, side) -> new BankDisplayPeripheral(be));
        net.kroia.banksystem.integration.computercraft.ComputerCraftSupport.logActive();
    }
}
