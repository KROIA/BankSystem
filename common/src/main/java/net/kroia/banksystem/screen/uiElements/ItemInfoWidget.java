package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.clientdata.ItemInfoData;
import net.kroia.banksystem.banking.bankmanager.BankManager;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.minecraft.network.chat.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

public class ItemInfoWidget extends BankSystemGuiElement {


    private static final String PREFIX = "gui."+BankSystemMod.MOD_ID+".iteminfo_widget.";

    private static final Component ACCOUNT_NAME = Component.translatable(PREFIX+"account_name");
    private static final Component BALANCE = Component.translatable(PREFIX+"balance");
    private static final Component LOCKED_BALANCE = Component.translatable(PREFIX+"locked_balance");
    private static final Component TOTAL_BALANCE = Component.translatable(PREFIX+"total_balance");
    private static final Component SEARCH_PLAYER = Component.translatable(PREFIX+"search_player");


    ItemID itemID;


    final Label totalSuplyTextLabel;

    final Label totalLockedTextLabel;


    final Label accountNameLabel;
    final Label balanceLabel;
    final Label lockedBalanceLabel;
    final Label totalBalanceLabel;
    final Label searchLabel;
    final TextBox searchTextBox;
    final ListView playerDataView;
    /** Iteration order = order by amount, so that a search keeps it. */
    final LinkedHashMap<Integer, ItemInfoUserWidget> playerDataWidgets = new LinkedHashMap<>();



    public ItemInfoWidget()
    {
        super();
        this.itemID = null;

        totalSuplyTextLabel = new Label();
        totalLockedTextLabel = new Label();

        accountNameLabel = new Label(ACCOUNT_NAME.getString());
        balanceLabel = new Label(BALANCE.getString());
        lockedBalanceLabel = new Label(LOCKED_BALANCE.getString());
        totalBalanceLabel = new Label(TOTAL_BALANCE.getString());
        accountNameLabel.setAlignment(Alignment.CENTER);
        balanceLabel.setAlignment(Alignment.CENTER);
        lockedBalanceLabel.setAlignment(Alignment.CENTER);
        totalBalanceLabel.setAlignment(Alignment.CENTER);
        playerDataView = new VerticalListView();
        LayoutVertical layout = new LayoutVertical();
        layout.stretchX = true;
        layout.padding = 0;
        layout.spacing = 0;
        playerDataView.setLayout(layout);


        searchLabel = new Label(SEARCH_PLAYER.getString());
        searchTextBox = new TextBox();
        searchTextBox.setMaxChars(50);
        searchTextBox.setOnTextChanged(this::applyPlayerFiler);




        addChild(totalSuplyTextLabel);
        addChild(totalLockedTextLabel);
        addChild(searchLabel);
        addChild(searchTextBox);

        addChild(accountNameLabel);
        addChild(balanceLabel);
        addChild(lockedBalanceLabel);
        addChild(totalBalanceLabel);
        addChild(playerDataView);

    }

    @Override
    protected void render() {

    }

    @Override
    protected void layoutChanged() {
        int padding = BankSystemGuiElement.padding;
        int width = getWidth()-2*padding;
        int height = getHeight()-2*padding;
        int elementHeight = 20;

        int widthHalf = width/2;
        totalSuplyTextLabel.setBounds(padding, padding, width, elementHeight);
        totalLockedTextLabel.setBounds(padding, totalSuplyTextLabel.getBottom(), width, elementHeight);
        int textWidth = getTextWidth(SEARCH_PLAYER.getString())+10;
        int xPos = Math.max(width/3, getTextWidth(totalSuplyTextLabel.getText())+10);
        searchLabel.setBounds(xPos, padding, textWidth, elementHeight);
        searchTextBox.setBounds(searchLabel.getRight() + spacing, searchLabel.getTop(), width + padding - searchLabel.getRight() - spacing, elementHeight);

        int reducedWidth = width - playerDataView.getScrollbarThickness();
        int _nameRatio = ItemInfoUserWidget.nameRatio * reducedWidth / ItemInfoUserWidget.sumRatio;
        int _balanceRatio = ItemInfoUserWidget.balanceRatio * reducedWidth / ItemInfoUserWidget.sumRatio;
        int _lockedBalanceRatio = ItemInfoUserWidget.lockedBalanceRatio * reducedWidth / ItemInfoUserWidget.sumRatio;
        int _totalBalanceRatio = ItemInfoUserWidget.totalBalanceRatio * reducedWidth / ItemInfoUserWidget.sumRatio;
        accountNameLabel.setBounds(padding, totalLockedTextLabel.getBottom(), _nameRatio, elementHeight);
        balanceLabel.setBounds(accountNameLabel.getRight(), totalLockedTextLabel.getBottom(), _balanceRatio, elementHeight);
        lockedBalanceLabel.setBounds(balanceLabel.getRight(), totalLockedTextLabel.getBottom(), _lockedBalanceRatio, elementHeight);
        totalBalanceLabel.setBounds(lockedBalanceLabel.getRight(), totalLockedTextLabel.getBottom(), _totalBalanceRatio, elementHeight);
        playerDataView.setBounds(padding, accountNameLabel.getBottom(), width, height- accountNameLabel.getBottom()+padding);
    }


    public void setItemInfo(ItemInfoData info) {
        if(info == null) {
            this.itemID = null;
            return;
        }
        this.itemID = info.itemID();
        if(this.itemID == null)
            return;

        double totalSupply = info.totalSupply(); //BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getTotalSupply(itemID);
        double totalLocked = info.totalLocked(); //BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getTotalLocked(itemID);


        boolean money = MoneyItem.isMoney(itemID);
        totalSuplyTextLabel.setText(BankSystemTextMessages.getItemInfoWidgetTotalSuplyMessage(
                amountText(money, BankManager.convertToRawAmountStatic(totalSupply))));
        totalLockedTextLabel.setText(BankSystemTextMessages.getItemInfoWidgetTotalLockedMessage(
                amountText(money, BankManager.convertToRawAmountStatic(totalLocked))));


        List<BankAccountData> bankData = info.bankAccounts();
        if(bankData == null)
            return;
        // sort by total balance
        bankData = bankData.stream().sorted((a, b) -> {
            BankData bData = b.bankData.get(info.itemID());
            BankData aData = a.bankData.get(info.itemID());
            long bTotal = bData != null ? bData.balance() + bData.lockedBalance() : 0;
            long aTotal = aData != null ? aData.balance() + aData.lockedBalance() : 0;
            return Long.compare(bTotal, aTotal);
        }).toList();

        playerDataView.getLayout().enabled = false;
        HashMap<Integer, ItemInfoUserWidget> toRemoveItems = new HashMap<>(playerDataWidgets);

        for(BankAccountData account : bankData)
        {
            BankData bankDataItem = account.bankData.get(itemID);
            if(bankDataItem == null) continue;
            ItemInfoUserWidget userWidget = toRemoveItems.get(account.accountNumber);
            if(userWidget == null)
            {
                userWidget = new ItemInfoUserWidget();
                playerDataView.addChild(userWidget);
            }
            else
                toRemoveItems.remove(account.accountNumber);
            playerDataWidgets.remove(account.accountNumber); // re-insert: moves it to its place in the order
            playerDataWidgets.put(account.accountNumber, userWidget);

            userWidget.setMoney(money);
            userWidget.setBalance(bankDataItem.balance());
            userWidget.setLockedBalance(bankDataItem.lockedBalance());
            userWidget.setTotalBalance(bankDataItem.balance() + bankDataItem.lockedBalance());
            userWidget.setAccountNumber(account.accountNumber);
            userWidget.setAccountName(account.accountName);
            userWidget.setUserNames(account.getSearchTexts());

        }
        for(ItemInfoUserWidget item : toRemoveItems.values())
        {
            playerDataView.removeChild(item);
            playerDataWidgets.remove(item.getAccountNumber());
        }
        playerDataView.getLayout().enabled = true;
        layoutChangedInternal();
    }

    /** Money with two decimals, item amounts grouped with a fraction only when there is one. */
    public static String amountText(boolean money, long raw) {
        return money ? MoneyFormat.format(raw) : ServerBank.getFormattedAmountStatic(raw);
    }

    /** Public for the GUI test. */
    public void applyPlayerFiler(String name)
    {
        name = name.toLowerCase();
        playerDataView.removeChilds();
        for(ItemInfoUserWidget widget : playerDataWidgets.values())
        {
            if(widget.hasUserName(name))
                playerDataView.addChild(widget);
        }
    }

    /** Account numbers of the listed rows, top to bottom (for the GUI test). */
    public List<Integer> shownAccounts() {
        return playerDataView.getChilds().stream()
                .filter(c -> c instanceof ItemInfoUserWidget)
                .map(c -> ((ItemInfoUserWidget) c).getAccountNumber()).toList();
    }
}
