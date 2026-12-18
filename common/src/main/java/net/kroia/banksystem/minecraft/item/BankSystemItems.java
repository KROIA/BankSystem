package net.kroia.banksystem.minecraft.item;


import net.kroia.modutilities.RegistryCompat;
import com.google.common.base.Suppliers;
import dev.architectury.registry.registries.Registrar;
import dev.architectury.registry.registries.RegistrarManager;
import dev.architectury.registry.registries.RegistrySupplier;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.item.custom.money.*;
import net.kroia.banksystem.minecraft.item.custom.share.BlankShareItem;
import net.kroia.banksystem.minecraft.item.custom.share.StampedShareItem;
import net.kroia.banksystem.minecraft.item.custom.software.ATMSoftware;
import net.kroia.banksystem.minecraft.item.custom.software.BankingSoftware;
import net.kroia.banksystem.minecraft.item.custom.software.Software;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.function.Supplier;

public class BankSystemItems {
    // 1.19.4
    public static final Supplier<RegistrarManager> MANAGER = Suppliers.memoize(() -> RegistrarManager.get(BankSystemMod.MOD_ID));
    public static final Registrar<Item> ITEMS = MANAGER.get().get(Registries.ITEM);

    // 1.19.3 or below
    //public static final Supplier<Registries> REGISTRIES = Suppliers.memoize(() -> Registries.get(BankSystemMod.MOD_ID));
    //public static final Registrar<Item> ITEMS = REGISTRIES.get().get(Registry.ITEM_KEY);

    private static boolean initialized = false;
    public static void init(){
        // Force the class to be loaded to initialize static fields
        if(initialized) return;
        initialized = true;
        // BS-328: the 45 bundled share symbols are statically registered layer symbols ("banksystem:<id>").
        // Admin-added symbols are registered at runtime by ClientSymbolRegistry.
        net.kroia.modutilities.layered.LayeredLookRegistry.registerSymbols(BankSystemMod.MOD_ID, "share_symbol",
                net.kroia.banksystem.banking.company.ShareSymbolStore.BUNDLED_IDS);
        //net.kroia.banksystem.client.render.ShareLookResolver.register(); // mc<=1.21.1 (ports draw the share with StampedShareRenderer until MU-200)
    }


    public static final Supplier<Item> DISPLAY = registerItem("display", () -> new Item(RegistryCompat.itemProperties(new Item.Properties().arch$tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id("display"))));
    public static final Supplier<Item> CIRCUIT_BOARD = registerItem("circuit_board", () -> new Item(RegistryCompat.itemProperties(new Item.Properties().arch$tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id("circuit_board"))));
    public static final Supplier<Item> BANK_TRANSMITTER_MODULE = registerItem("bank_transmitter_module", () -> new Item(RegistryCompat.itemProperties(new Item.Properties().arch$tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id("bank_transmitter_module"))));
    public static final Supplier<Item> BANK_RECEIVER_MODULE = registerItem("bank_receiver_module", () -> new Item(RegistryCompat.itemProperties(new Item.Properties().arch$tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id("bank_receiver_module"))));

    // Software
    public static final Supplier<Item> SOFTWARE = registerItem(Software.NAME, Software::new);
    public static final Supplier<Item> BANKING_SOFTWARE = registerItem(BankingSoftware.NAME, BankingSoftware::new);
    public static final Supplier<Item> ATM_SOFTWARE = registerItem(ATMSoftware.NAME, ATMSoftware::new);

    // Money
    public static final Supplier<Item> MONEY_CENT1     = registerItem(MoneyItemCent1.NAME, MoneyItemCent1::new);
    public static final Supplier<Item> MONEY_CENT5     = registerItem(MoneyItemCent5.NAME, MoneyItemCent5::new);
    public static final Supplier<Item> MONEY_CENT10     = registerItem(MoneyItemCent10.NAME, MoneyItemCent10::new);
    public static final Supplier<Item> MONEY_CENT20     = registerItem(MoneyItemCent20.NAME, MoneyItemCent20::new);
    public static final Supplier<Item> MONEY_CENT50     = registerItem(MoneyItemCent50.NAME, MoneyItemCent50::new);
    public static final Supplier<Item> MONEY     = registerItem(MoneyItem.NAME, MoneyItem::new);
    public static final Supplier<Item> MONEY5    = registerItem(MoneyItem5.NAME, MoneyItem5::new);
    public static final Supplier<Item> MONEY10   = registerItem(MoneyItem10.NAME, MoneyItem10::new);
    public static final Supplier<Item> MONEY20   = registerItem(MoneyItem20.NAME, MoneyItem20::new);
    public static final Supplier<Item> MONEY50   = registerItem(MoneyItem50.NAME, MoneyItem50::new);
    public static final Supplier<Item> MONEY100  = registerItem(MoneyItem100.NAME, MoneyItem100::new);
    public static final Supplier<Item> MONEY200  = registerItem(MoneyItem200.NAME, MoneyItem200::new);
    public static final Supplier<Item> MONEY500  = registerItem(MoneyItem500.NAME, MoneyItem500::new);
    public static final Supplier<Item> MONEY1000 = registerItem(MoneyItem1000.NAME, MoneyItem1000::new);
    public static final Supplier<Item> MONEY5000 = registerItem(MoneyItem5000.NAME, MoneyItem5000::new);
    public static final Supplier<Item> MONEY10000 = registerItem(MoneyItem10000.NAME, MoneyItem10000::new);
    public static final Supplier<Item> MONEY20000 = registerItem(MoneyItem20000.NAME, MoneyItem20000::new);
    public static final Supplier<Item> MONEY50000 = registerItem(MoneyItem50000.NAME, MoneyItem50000::new);
    public static final Supplier<Item> MONEY100000 = registerItem(MoneyItem100000.NAME, MoneyItem100000::new);
    public static final Supplier<Item> MONEY500000 = registerItem(MoneyItem500000.NAME, MoneyItem500000::new);
    public static final Supplier<Item> MONEY1000000 = registerItem(MoneyItem1000000.NAME, MoneyItem1000000::new);

    // Company shares (Task #46, v2.1.0) — physical stamped/blank share items.
    public static final Supplier<Item> BLANK_SHARE   = registerItem(BlankShareItem.NAME,   BlankShareItem::new);
    public static final Supplier<Item> STAMPED_SHARE = registerItem(StampedShareItem.NAME, StampedShareItem::new);


    // Credit cards (BS-330)
    public static final Supplier<Item> BLANK_CARD   = registerItem(net.kroia.banksystem.minecraft.item.custom.card.BlankCardItem.NAME,   net.kroia.banksystem.minecraft.item.custom.card.BlankCardItem::new);
    public static final Supplier<Item> STAMPED_CARD = registerItem(net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem.NAME, net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem::new);


    public static ArrayList<ItemStack> getMoneyItems() {
        ArrayList<ItemStack> moneyItems = new ArrayList<>();
        moneyItems.add(new ItemStack(MONEY_CENT1.get()));
        moneyItems.add(new ItemStack(MONEY_CENT5.get()));
        moneyItems.add(new ItemStack(MONEY_CENT10.get()));
        moneyItems.add(new ItemStack(MONEY_CENT20.get()));
        moneyItems.add(new ItemStack(MONEY_CENT50.get()));
        moneyItems.add(new ItemStack(MONEY.get()));
        moneyItems.add(new ItemStack(MONEY5.get()));
        moneyItems.add(new ItemStack(MONEY10.get()));
        moneyItems.add(new ItemStack(MONEY20.get()));
        moneyItems.add(new ItemStack(MONEY50.get()));
        moneyItems.add(new ItemStack(MONEY100.get()));
        moneyItems.add(new ItemStack(MONEY200.get()));
        moneyItems.add(new ItemStack(MONEY500.get()));
        moneyItems.add(new ItemStack(MONEY1000.get()));
        moneyItems.add(new ItemStack(MONEY5000.get()));
        moneyItems.add(new ItemStack(MONEY10000.get()));
        moneyItems.add(new ItemStack(MONEY20000.get()));
        moneyItems.add(new ItemStack(MONEY50000.get()));
        moneyItems.add(new ItemStack(MONEY100000.get()));
        moneyItems.add(new ItemStack(MONEY500000.get()));
        moneyItems.add(new ItemStack(MONEY1000000.get()));
        return moneyItems;
    }


    public static <T extends Item> RegistrySupplier<T> registerItem(String name, Supplier<T> item)
    {
        return ITEMS.register(ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, name), item); // mc<=1.21.10
        //return ITEMS.register(Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, name), item); // mc>=1.21.11
    }
    public static <T extends Block> RegistrySupplier<Item> registerBlockItem(String name, RegistrySupplier<T> block)
    {
        //return registerItem(name, () -> new BlockItem(block.get(), new Item.Properties().tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB))); // 1.19.3 or below
        return registerItem(name, () -> new BlockItem(block.get(), RegistryCompat.blockItemProperties(new Item.Properties().arch$tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id(name))));
    }
}
