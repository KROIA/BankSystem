package net.kroia.banksystem.fabric;

import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.banksystem.integration.computercraft.cc.BankDisplayPeripheral;
import net.kroia.banksystem.integration.computercraft.cc.BankInterfacePeripheral;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.entity.custom.BankInterfaceBlockEntity;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** CC: Tweaked peripheral registration. Call only when CC is installed (ComputerCraftSupport.isInstalled()). */
public final class FabricComputerCraft {

    private FabricComputerCraft() {}

    public static void register() {
        // CC's PeripheralLookup.get() is exactly this lookup; opening it here needs only the plain core-api jar, not CC's
        // remapped fabric-api jar (whose Loom version 1.21.11's Loom refuses).
        net.fabricmc.fabric.api.lookup.v1.block.BlockApiLookup.get(
                //net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("computercraft", "peripheral"), // mc<=1.21.10
                net.minecraft.resources.Identifier.fromNamespaceAndPath("computercraft", "peripheral"), // mc>=1.21.11
                IPeripheral.class, net.minecraft.core.Direction.class).registerForBlockEntity(
                (be, direction) -> new BankInterfacePeripheral(be),
                (BlockEntityType<BankInterfaceBlockEntity>) (BlockEntityType<?>) BankSystemEntities.BANK_INTERFACE_BLOCK_ENTITY.get());
        net.fabricmc.fabric.api.lookup.v1.block.BlockApiLookup.get(
                //net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("computercraft", "peripheral"), // mc<=1.21.10
                net.minecraft.resources.Identifier.fromNamespaceAndPath("computercraft", "peripheral"), // mc>=1.21.11
                IPeripheral.class, net.minecraft.core.Direction.class).registerForBlockEntity(
                (be, direction) -> new BankDisplayPeripheral(be),
                (BlockEntityType<BankSystemDisplayBlockEntity>) (BlockEntityType<?>) BankSystemEntities.BANKSYSTEM_DISPLAY_BLOCK_ENTITY.get());
        net.kroia.banksystem.integration.computercraft.ComputerCraftSupport.logActive();
    }
}
