package net.kroia.banksystem.integration.computercraft.settings;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The settings screen of a computer block: per account of the owner an "exposed" toggle plus one toggle per right the
 * block kind offers, then one number field per limit it offers. Save sends {@link UpdateInterfaceSettingsPacket}; the
 * server checks again who may save.
 */
public class InterfaceSettingsScreen extends BankSystemGuiScreen {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".interface_settings.";
    private static final int COLUMN_WIDTH = 64;
    private static final int ROW_HEIGHT = 20;
    private static final int NAME_MIN_WIDTH = 150;
    private static final int NO_LIMIT_WIDTH = 60;
    private static final int ROW_NOT_EXPOSED = 0x55808080; // translucent grey: the normal state, not an error
    private static final int ROW_EXPOSED = 0x5540C060;     // light, translucent green

    private final BlockPos blockPos;
    private final List<InterfaceRight> rights;
    private final List<InterfaceLimit> limits;
    private final List<Row> rows = new ArrayList<>();
    private final Map<InterfaceLimit, TextBox> limitBoxes = new java.util.LinkedHashMap<>();
    private final Map<InterfaceLimit, Label> limitLabels = new java.util.HashMap<>();

    private final Map<InterfaceLimit, Label> noLimitLabels = new java.util.HashMap<>();

    private final Label titleLabel;
    private final Label accountHeader;
    private final Label[] headers;
    private final VerticalListView listView;
    private final Button saveButton;
    private final Button cancelButton;
    private final CloseButton closeButton;
    /** The form as opened; differs from {@link #state()} while there are unsaved changes. */
    private final String initialState;
    private boolean leave = false; // saved, cancelled or discarded: close without asking

    public InterfaceSettingsScreen(BlockPos blockPos, InterfaceSettingsHolder holder,
                                   List<OpenInterfaceSettingsPacket.Account> accounts, InterfaceSettings settings) {
        super(holder.settingsTitle());
        this.blockPos = blockPos;
        this.rights = holder.offeredRights();
        this.limits = holder.offeredLimits();

        titleLabel = new Label(holder.settingsTitle().getString());
        addElement(titleLabel);
        closeButton = new CloseButton(this::onClose);
        addElement(closeButton);

        accountHeader = new Label(Component.translatable(PREFIX + "account").getString());
        addElement(accountHeader);
        headers = new Label[rights.size() + 1];
        headers[0] = new Label(Component.translatable(PREFIX + "exposed").getString());
        for (int i = 0; i < rights.size(); i++)
            headers[i + 1] = new Label(Component.translatable(PREFIX + "right." + rights.get(i).key()).getString());
        for (Label header : headers) {
            header.setAlignment(GuiElement.Alignment.CENTER);
            addElement(header);
        }

        listView = new VerticalListView();
        LayoutVertical layout = new LayoutVertical();
        layout.stretchX = true;
        listView.setLayout(layout);
        addElement(listView);
        if (accounts.isEmpty()) {
            Label none = new Label(Component.translatable(PREFIX + "no_accounts").getString());
            none.setAlignment(GuiElement.Alignment.CENTER);
            listView.addChild(none);
        }
        for (OpenInterfaceSettingsPacket.Account account : accounts) {
            Row row = new Row(account.number(), account.name() + " (#" + account.number() + ")", settings.rightsOf(account.number()));
            rows.add(row);
            listView.addChild(row);
        }

        for (InterfaceLimit limit : limits) {
            Label label = new Label(Component.translatable(limit.labelKey()).getString());
            limitLabels.put(limit, label);
            addElement(label);
            TextBox box = new TextBox();
            box.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 15, 0));
            long value = settings.limit(limit.key(), 0);
            box.setText(value > 0 ? String.valueOf(value) : ""); // 0 = no limit
            limitBoxes.put(limit, box);
            addElement(box);
            Label noLimit = new Label(Component.translatable(PREFIX + "no_limit").getString());
            noLimit.setEnabled(value <= 0);
            box.setOnTextChanged(text -> noLimit.setEnabled(box.getLong() <= 0));
            noLimitLabels.put(limit, noLimit);
            addElement(noLimit);
        }

        saveButton = new Button(Component.translatable(PREFIX + "save").getString());
        saveButton.setOnFallingEdge(this::onSave);
        addElement(saveButton);
        cancelButton = new Button(Component.translatable(PREFIX + "cancel").getString());
        cancelButton.setOnFallingEdge(() -> {
            leave = true;
            onClose();
        });
        addElement(cancelButton);
        initialState = state();
    }

    /** Everything the player can change, as one comparable text. */
    private String state() {
        StringBuilder out = new StringBuilder();
        for (Row row : rows)
            out.append(row.selected()).append(';');
        for (TextBox box : limitBoxes.values())
            out.append(box.getLong()).append(';');
        return out.toString();
    }

    private boolean isUnsaved() {
        return !state().equals(initialState);
    }

    @Override
    public void tick() {
        super.tick();
        setButtonColor(saveButton, isUnsaved() ? UNSAVED_COLOR : 0);
    }

    @Override
    public void onClose() {
        if (!leave && isUnsaved()) {
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(QuestionScreen.unsavedChanges(this, () -> {
                leave = true;
                onClose();
            }, this::onSave));
            return;
        }
        super.onClose();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = 5;
        int w = Math.min(getWidth() - 2 * p, NAME_MIN_WIDTH + COLUMN_WIDTH * headers.length + 60);
        int x = (getWidth() - w) / 2;
        int y = p;
        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, closeButton.getLeft() - 2 * p, 20);
        y += 25;
        int nameW = w - COLUMN_WIDTH * headers.length;
        accountHeader.setBounds(x + 4, y, Math.max(0, nameW - 4), 14);
        for (int i = 0; i < headers.length; i++)
            headers[i].setBounds(x + nameW + i * COLUMN_WIDTH, y, COLUMN_WIDTH, 14);
        y += 16;
        int limitsH = limits.size() * (ROW_HEIGHT + p);
        int listH = Math.max(40, getHeight() - y - limitsH - 22 - 3 * p);
        listView.setBounds(x, y, w, listH);
        y += listH + p;
        for (Map.Entry<InterfaceLimit, TextBox> e : limitBoxes.entrySet()) {
            limitLabels.get(e.getKey()).setBounds(x + 4, y, w / 2 - 8, ROW_HEIGHT);
            e.getValue().setBounds(x + w / 2, y, w / 2 - NO_LIMIT_WIDTH, ROW_HEIGHT);
            noLimitLabels.get(e.getKey()).setBounds(x + w - NO_LIMIT_WIDTH + 4, y, NO_LIMIT_WIDTH - 4, ROW_HEIGHT);
            y += ROW_HEIGHT + p;
        }
        int buttonW = w / 3, gap = 5;
        saveButton.setBounds(x + w / 2 - buttonW - gap / 2, y, buttonW, 22);
        cancelButton.setBounds(x + w / 2 + gap / 2, y, buttonW, 22);
    }

    private void onSave() {
        InterfaceSettings out = new InterfaceSettings();
        for (Row row : rows)
            out.set(row.account, row.selected());
        for (Map.Entry<InterfaceLimit, TextBox> e : limitBoxes.entrySet())
            out.setLimit(e.getKey().key(), e.getValue().getLong());
        UpdateInterfaceSettingsPacket.sendToServer(blockPos, out);
        leave = true;
        onClose();
    }

    /** One account: name, exposed toggle, one toggle per offered right. A right switches "exposed" on; "exposed" off clears them. */
    private final class Row extends GuiElement {
        final int account;
        final Label nameLabel;
        final CheckBox exposed = new CheckBox("");
        final Map<InterfaceRight, CheckBox> boxes = new EnumMap<>(InterfaceRight.class);

        Row(int account, String name, java.util.Set<InterfaceRight> current) {
            super(0, 0, 100, ROW_HEIGHT);
            this.account = account;
            setEnableBackground(true);
            setHoverTooltipSupplier(() -> exposed.isChecked() ? "" : Component.translatable(PREFIX + "not_exposed_tooltip").getString());
            setEnableOutline(false);
            nameLabel = new Label(name);
            nameLabel.setEllipsisEnabled(true);
            addChild(nameLabel);
            exposed.setChecked(!current.isEmpty());
            setBackgroundColor(exposed.isChecked() ? ROW_EXPOSED : ROW_NOT_EXPOSED);
            exposed.setOnStateChanged(on -> {
                setBackgroundColor(on ? ROW_EXPOSED : ROW_NOT_EXPOSED);
                if (!on) boxes.values().forEach(b -> b.setChecked(false));
            });
            addChild(exposed);
            for (InterfaceRight right : rights) {
                CheckBox box = new CheckBox("");
                box.setChecked(current.contains(right));
                box.setOnChecked(() -> exposed.setChecked(true));
                boxes.put(right, box);
                addChild(box);
            }
        }

        List<InterfaceRight> selected() {
            List<InterfaceRight> out = new ArrayList<>();
            if (!exposed.isChecked())
                return out;
            out.add(InterfaceRight.READ);
            boxes.forEach((right, box) -> { if (box.isChecked()) out.add(right); });
            return out;
        }

        @Override protected void render() {}

        @Override
        protected void layoutChanged() {
            int nameW = getWidth() - COLUMN_WIDTH * (rights.size() + 1);
            nameLabel.setBounds(2, 3, nameW - 4, 14);
            exposed.setBounds(nameW + COLUMN_WIDTH / 2 - 8, 1, 18, 18);
            int i = 1;
            for (InterfaceRight right : rights)
                boxes.get(right).setBounds(nameW + i++ * COLUMN_WIDTH + COLUMN_WIDTH / 2 - 8, 1, 18, 18);
        }
    }
}
