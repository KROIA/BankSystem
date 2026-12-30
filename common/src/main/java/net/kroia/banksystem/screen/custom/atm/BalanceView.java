package net.kroia.banksystem.screen.custom.atm;

import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.GuiColors;
import net.minecraft.network.chat.Component;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.layout.LayoutHorizontal;

/**
 * Balance + selection-sum row extracted from the pre-Task-#39 {@code ATMScreen}. The
 * left cell renders the balance (bank balance in {@link WithdrawView}, cache balance in
 * {@link ConverterView}); the right cell renders the currently-selected withdraw sum.
 * {@link #enableWarning(boolean)} tints the sum label red when the user has selected
 * more than the balance permits.
 */
class BalanceView extends BankSystemGuiElement {

    private final ItemView coinItemView;
    private final Label balanceLabel;
    private final Label sumLabel;

    private final int defaultTextColor;

    private final String availableKey;
    private final String sumKey;

    /** The lang keys of the two texts, each with an {@code {amount}} placeholder: the two tabs word them differently. */
    BalanceView(String availableKey, String sumKey) {
        super();
        this.availableKey = availableKey;
        this.sumKey = sumKey;
        coinItemView = new ItemView(BankSystemItems.MONEY.get().getDefaultInstance());
        balanceLabel = new Label();
        balanceLabel.setAlignment(Alignment.CENTER);
        sumLabel = new Label();
        sumLabel.setAlignment(Alignment.CENTER);

        setLayout(new LayoutHorizontal());

        defaultTextColor = sumLabel.getTextColor();

        addChild(coinItemView);
        addChild(balanceLabel);
        addChild(sumLabel);
    }

    @Override
    protected void render() { }

    @Override
    protected void layoutChanged() {
        coinItemView.setBounds(0, 0, this.getHeight(), this.getHeight());
        int x = coinItemView.getWidth(), w = this.getWidth() - x;
        if (Math.max(getTextWidth(balanceLabel.getText()), getTextWidth(sumLabel.getText())) + 2 <= w / 2) {
            balanceLabel.setBounds(x, 0, w / 2, this.getHeight());
            sumLabel.setBounds(balanceLabel.getRight(), 0, w / 2, this.getHeight());
        } else { // no room side by side: one line each
            balanceLabel.setBounds(x, 0, w, this.getHeight() / 2);
            sumLabel.setBounds(x, this.getHeight() / 2, w, this.getHeight() / 2);
        }
    }

    void updateBalance(long amount) {
        balanceLabel.setText(text(availableKey, amount));
        layoutChangedInternal();
    }

    void updateSum(long amount) {
        sumLabel.setText(text(sumKey, amount));
        layoutChangedInternal();
    }

    void enableWarning(boolean enabled) {
        sumLabel.setTextColor(enabled ? GuiColors.ERROR_TEXT : defaultTextColor);
    }

    /** The translated text of {@code key} with its {@code {amount}} as money with two decimals. */
    static String text(String key, long amount) {
        return Component.translatable(key).getString().replace("{amount}", MoneyFormat.format(amount));
    }
}
