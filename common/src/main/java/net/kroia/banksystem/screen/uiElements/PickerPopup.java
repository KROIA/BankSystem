package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * BS-340: the one modal "pick a row" dialog (title, filter box, list, hint line, cancel) behind the player picker, the
 * company picker and the account browser. The subclass loads the items ({@link #setItems}); typing in the filter box
 * hides rows whose label does not contain the text, unless {@link #onFilterChanged} is overridden (account browser:
 * the server filters).
 */
public class PickerPopup<T> extends BankSystemGuiScreen {
    private final GuiScreen parent;
    private final Consumer<T> onPick;
    private final Function<T, String> label;
    private Component emptyText;
    private final Frame frame = new Frame();
    private final Label titleLabel;
    private final Label searchLabel = new Label(Component.translatable("gui.modutilities.search").getString());
    protected final TextBox filterBox = new TextBox();
    private final VerticalListView list = new VerticalListView();
    private final Label hintLabel = new Label("");
    private final Button cancel;
    private List<T> items = List.of();
    private boolean loaded;
    private int frameWidth = 260;
    private int frameHeight = 240;

    protected PickerPopup(GuiScreen parent, Component title, Component cancelText, Component emptyText,
                          Function<T, String> label, Consumer<T> onPick) {
        super(title);
        this.parent = parent;
        this.onPick = onPick;
        this.label = label;
        this.emptyText = emptyText;
        titleLabel = new Label(title.getString());
        LayoutGrid l = new LayoutGrid();
        l.columns = 1; l.rows = 0; l.spacing = 2; l.padding = 2;
        l.stretchX = true; l.stretchY = false;
        l.alignment = GuiElement.Alignment.TOP;
        list.setLayout(l);
        list.addChild(new Label(Component.translatable("gui.banksystem.loading").getString()));
        cancel = new Button(cancelText.getString(), () -> switchScreen(parent));
        filterBox.setId("picker_filter");
        filterBox.setMaxChars(net.kroia.banksystem.networking.general.PaymentRequest.MAX_RESOLVE_TEXT);
        filterBox.setOnTextChanged(this::onFilterChanged);
        addElement(frame);
        frame.addChild(titleLabel);
        frame.addChild(searchLabel);
        frame.addChild(filterBox);
        frame.addChild(list);
        frame.addChild(hintLabel);
        frame.addChild(cancel);
    }

    /** Called when the user edits the filter box. Default: re-filter the loaded items. */
    protected void onFilterChanged(String text) {
        populate();
    }

    /** True if the row is shown for the current filter text (default: label contains it, ignoring case). */
    protected boolean matches(T item, String filter) {
        return filter.isEmpty() || label.apply(item).toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT));
    }

    protected void setHint(String text) {
        hintLabel.setText(text);
    }

    /** Replaces the loaded rows (call on the client thread). */
    protected void setItems(List<T> newItems) {
        items = newItems;
        loaded = true;
        populate();
    }

    /** The items could not be loaded: the list says {@code why} instead of the "nothing there" line. */
    protected void fail(Component why) {
        emptyText = why;
        setItems(List.of());
    }

    private void populate() {
        if (!loaded) return; // the "Loading..." line stays until the items are here
        list.removeChilds();
        String f = filterBox.getText().trim();
        int shown = 0;
        for (T item : items) {
            if (!matches(item, f)) continue;
            shown++;
            Button row = new Button(label.apply(item), () -> {
                switchScreen(parent); // deferred swap; a direct setScreen inside a click callback CMEs
                onPick.accept(item);
            });
            row.setHeight(20);
            list.addChild(row);
        }
        if (shown == 0) list.addChild(new Label(emptyText.getString()));
        if (getGui() != null) updateLayout(getGui());
    }

    public void setSize(int w, int h) {
        frameWidth = w;
        frameHeight = h;
        if (getGui() != null) updateLayout(getGui());
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = 5;
        frame.setBounds((getWidth() - frameWidth) / 2, (getHeight() - frameHeight) / 2, frameWidth, frameHeight);
        titleLabel.setBounds(p, p, frameWidth - 2 * p, 20);
        int searchWidth = searchLabel.getTextWidth(searchLabel.getText()) + p;
        searchLabel.setBounds(p, titleLabel.getBottom() + 2, searchWidth, 20);
        filterBox.setBounds(p + searchWidth, searchLabel.getTop(), frameWidth - 2 * p - searchWidth, 20);
        cancel.setBounds(frameWidth - p - 60, frameHeight - p - 20, 60, 20);
        hintLabel.setBounds(p, frameHeight - p - 20, frameWidth - 3 * p - 60, 20);
        list.setBounds(p, filterBox.getBottom() + 2, frameWidth - 2 * p, hintLabel.getTop() - filterBox.getBottom() - 4);
    }

    /** BS-335: Esc (and every other close) goes back to the screen that opened the dialog, not out of the GUI. */
    @Override
    public void onClose() {
        if (parent != null && minecraft != null) net.kroia.modutilities.gui.client.ClientCompat.setScreen(parent);
        else super.onClose();
    }
}
