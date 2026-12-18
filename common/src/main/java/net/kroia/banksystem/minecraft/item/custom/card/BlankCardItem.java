package net.kroia.banksystem.minecraft.item.custom.card;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.item.BankSystemCreativeModeTab;
import net.kroia.modutilities.RegistryCompat;
import net.minecraft.world.item.Item;

/** BS-330: empty credit card, the input of the card stamper. Not bankable (see {@link StampedCardItem#isCardItemID}). */
public class BlankCardItem extends Item {

    public static final String NAME = "blank_card";

    public BlankCardItem() {
        super(RegistryCompat.itemProperties(new Properties().stacksTo(16).arch$tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB), BankSystemMod.id(NAME)));
    }
}
