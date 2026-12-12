package net.kroia.banksystem.minecraft.block;

import com.google.common.base.Suppliers;
import dev.architectury.registry.registries.Registrar;
import dev.architectury.registry.registries.RegistrarManager;
import dev.architectury.registry.registries.RegistrySupplier;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.block.custom.*;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.world.level.block.Block;

import java.util.function.Supplier;

public class BankSystemBlocks {
    // 1.19.4
    public static final Supplier<RegistrarManager> MANAGER = Suppliers.memoize(() -> RegistrarManager.get(BankSystemMod.MOD_ID));
    private static final Registrar<Block> BLOCKS = MANAGER.get().get(Registries.BLOCK);

    // 1.19.3 or below
    //public static final Supplier<Registries> REGISTRIES = Suppliers.memoize(() -> Registries.get(BankSystemMod.MOD_ID));
    //public static final Registrar<Block> BLOCKS = REGISTRIES.get().get(Registry.BLOCK_KEY);

    private static boolean initialized = false;
    public static void init(){
        // Force the class to be loaded to initialize static fields
        if(initialized) return;
        initialized = true;
    }

    public static final RegistrySupplier<Block> METAL_CASE_BLOCK = registerBlock(MetalCaseBlock.NAME, MetalCaseBlock::new);
    public static final RegistrySupplier<TerminalBlock> TERMINAL_BLOCK = registerBlock(TerminalBlock.NAME, TerminalBlock::new);
    public static final RegistrySupplier<TerminalBlock> BANK_TERMINAL_BLOCK = registerBlock(BankTerminalBlock.NAME, BankTerminalBlock::new);
    public static final RegistrySupplier<TerminalBlock> ATM_BLOCK = registerBlock(ATMBlock.NAME, ATMBlock::new);
    public static final RegistrySupplier<Block> BANK_UPLOAD_BLOCK = registerBlock(BankUploadBlock.NAME, BankUploadBlock::new);
    public static final RegistrySupplier<Block> BANK_DOWNLOAD_BLOCK = registerBlock(BankDownloadBlock.NAME, BankDownloadBlock::new);
    // null in builds without the CC: Tweaked integration (ComputerCraftBuild)
    public static final RegistrySupplier<Block> BANK_INTERFACE_BLOCK = net.kroia.banksystem.integration.computercraft.ComputerCraftBuild.INCLUDED
            ? registerBlockNoItem(BankInterfaceBlock.NAME, BankInterfaceBlock::new) : null;
    static { // its own item class carries the tooltip
        if (BANK_INTERFACE_BLOCK != null)
            BankSystemItems.registerItem(BankInterfaceBlock.NAME, () -> new BankInterfaceBlock.TooltipItem(BANK_INTERFACE_BLOCK.get(),
                    net.kroia.modutilities.RegistryCompat.blockItemProperties(new net.minecraft.world.item.Item.Properties()
                            .arch$tab(net.kroia.banksystem.minecraft.item.BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id(BankInterfaceBlock.NAME))));
    }
    public static final RegistrySupplier<Block> MONEY_STOCKPILE_BLOCK = registerBlockNoItem(MoneyStockpileBlock.NAME, MoneyStockpileBlock::new);
    public static final RegistrySupplier<Block> BANKSYSTEM_DISPLAY_BLOCK = registerBlock(BankSystemDisplayBlock.NAME, BankSystemDisplayBlock::new);
    // Task #47 (v2.1.0) — Share Stamper block.
    public static final RegistrySupplier<Block> SHARE_STAMPER_BLOCK = registerBlock(ShareStamperBlock.NAME, ShareStamperBlock::new);

    // BS-330 C3 — Card Stamper block.
    public static final RegistrySupplier<Block> CARD_STAMPER_BLOCK = registerBlock(CardStamperBlock.NAME, CardStamperBlock::new);


    // BS-330 C5 — Shop Counter block.
    public static final RegistrySupplier<Block> SHOP_COUNTER_BLOCK = registerBlock(ShopCounterBlock.NAME, ShopCounterBlock::new);

    public static <T extends Block> RegistrySupplier<T> registerBlock(String name, Supplier<T> block)
    {
        RegistrySupplier<T> toReturn = BLOCKS.register(ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, name), block); // mc<=1.21.10
        //RegistrySupplier<T> toReturn = BLOCKS.register(Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, name), block); // mc>=1.21.11
        BankSystemItems.registerBlockItem(name, toReturn);
        return toReturn;
    }
    /*
    mc < 1.21
    public static <T extends Block> RegistrySupplier<T> registerBlockNoItem(String name, Supplier<T> block)
    {
        return BLOCKS.register(new ResourceLocation(BankSystemMod.MOD_ID, name), block);
    }
    */
    public static <T extends Block> RegistrySupplier<T> registerBlockNoItem(String name, Supplier<T> block)
    {
        return BLOCKS.register(ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, name), block); // mc<=1.21.10
        //return BLOCKS.register(Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, name), block); // mc>=1.21.11
    }
}
