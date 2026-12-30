package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.screen.uiElements.CardSettingsElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * BS-344: settings of one existing card, opened from its row in /bank manage. The card is already chosen, so there is
 * no account or card list: only the shared {@link CardSettingsElement}. Save hands the edit to the
 * management screen as a pending change (BS-350); its "Save changes" sends {@code CARD_EDIT} as a
 * {@code CardManageRequest}, and the server applies the same rights as for stamping (MANAGE on the account, admin bypass
 * in creative only). The tint only
 * changes the card's spec: physical copies keep their colour until they are stamped again.
 */
public class CardSettingsScreen extends BankSystemGuiScreen {
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".card_stamper.";
    private static final Component TITLE = Component.translatable(PREFIX + "form_title");

    private final Screen parent;
    private final Consumer<PaymentRequest.CardEdit> onApply;

    private final Label titleLabel = new Label(TITLE.getString());
    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Label statusLabel = new Label("");
    private final CardSettingsElement settings = new CardSettingsElement(this, this::showError,
            () -> updateLayout(getGui()));
    private final Button saveButton = new Button(QuestionWindow.word("save"), this::onSave);
    private final Button cancelButton = new Button(QuestionWindow.word("cancel"), this::leave);

    /** @param members the account's members (uuid to name) for the user check boxes */
    public CardSettingsScreen(Screen parent, PaymentRequest.CardView card, Map<UUID, String> members,
                              Consumer<PaymentRequest.CardEdit> onApply) {
        super(TITLE);
        this.parent = parent;
        this.onApply = onApply;
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);
        saveButton.setId("card_save");
        cancelButton.setId("card_done");
        closeButton.setId("card_close");
        titleLabel.setText(TITLE.getString() + " - " + (card.name().isEmpty() ? "" : card.name() + " ") + "(#" + card.cardId() + ")");
        for (var e : new net.kroia.modutilities.gui.elements.base.GuiElement[]{titleLabel, closeButton, statusLabel, settings,
                saveButton, cancelButton})
            addElement(e);
        settings.setMembers(members, false, getThisPlayerUUID());
        settings.apply(card, card.tint());
        settings.markClean();
    }

    /** BS-350: hands the edit to the management screen (a pending change, sent with its Save changes) and returns. */
    private void onSave() {
        PaymentRequest.CardEdit edit = settings.toEdit();
        if (edit == null) return;
        onApply.accept(edit);
        leave();
    }

    private void showError(String text) {
        statusLabel.setText(text);
        statusLabel.setTextColor(GuiColors.ERROR_TEXT);
    }

    /** Leaves without asking: Cancel, after Save and "Discard". */
    private void leave() {
        if (parent != null && minecraft != null) ClientCompat.setScreen(parent);
        else super.onClose();
    }

    @Override
    public void onClose() {
        if (settings.isDirty()) ClientCompat.setScreen(QuestionScreen.unsavedChanges(this, this::leave, this::onSave));
        else leave();
    }

    @Override
    public void tick() {
        setButtonColor(saveButton, settings.isDirty() ? GuiColors.UNSAVED : 0);
    }

    private int bw(Button b) {
        return closeButton.getTextWidth(b.getText()) + 12;
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = 5, sp = 5, rowH = 20;
        int w = getWidth() - 2 * p;
        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 30, 20);
        int top = p + 24;
        int statusH = Label.DEFAULT_HEIGHT;
        statusLabel.setBounds(p, getHeight() - p - statusH, w, statusH);
        int bottom = getHeight() - p - statusH - sp;
        int buttonW = Math.max(50, Math.max(bw(saveButton), bw(cancelButton)));
        saveButton.setBounds(p + w - 2 * buttonW - sp, bottom - rowH, buttonW, rowH);
        cancelButton.setBounds(p + w - buttonW, bottom - rowH, buttonW, rowH);
        settings.setBounds(p, top, w, Math.max(0, saveButton.getTop() - sp - top));
    }
}
