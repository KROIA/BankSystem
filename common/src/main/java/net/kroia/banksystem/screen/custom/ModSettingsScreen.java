package net.kroia.banksystem.screen.custom;

import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.ModSettingsRequest;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ExpandablePanel;
import net.kroia.modutilities.gui.elements.FeatureToggleSection;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.SettingsList;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.screens.CreativeModeItemSelectionScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.setting.Setting;
import net.kroia.modutilities.setting.SettingsGroup;
import net.kroia.modutilities.setting.SettingsStore;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Master-only admin screen for editing the master server's {@code settings.json}
 * in-game. Opened from the {@code BankSystemSettingScreen} (the management window,
 * {@code /banksystem manage}) via the "Mod Settings" button, which is visible only
 * when connected to the master server; the server additionally enforces BankSystem
 * admin + master status in {@link ModSettingsRequest}.
 * <p>
 * The screen never reads client-side settings — on open it fetches the current
 * values from the master (GET), and "Apply" sends the edited values (SET); the
 * server validates/clamps, persists to settings.json (targeted settings-only save)
 * and returns the confirmed state, which is re-displayed.
 * <p>
 * Fields are built generically from {@link BankSystemModSettings#getEditableGroups()}:
 * Booleans become checkboxes, Integer/Long/Float become numeric text boxes,
 * ItemStacks get an item view + creative-inventory item picker, {@code List<String>}
 * becomes a comma-separated text box and Strings become a plain text box.
 * Exception: the Integrations group is laid out by hand as collapsible on/off
 * sections ({@link #buildIntegrationSections}); new settings there must be added
 * explicitly.
 * <p>
 * <b>DEVELOPER NOTE — when adding a new setting:</b>
 * <ol>
 *   <li>You MUST also add a matching editing field to this screen. Settings of a
 *       supported type (Boolean/Integer/Long/Float/String/ItemStack/
 *       List&lt;String&gt;) inside a registered group appear automatically via
 *       the generic row builder — still add the label/tooltip lang keys
 *       ({@code gui.banksystem.mod_settings_screen.setting.<Group>.<NAME>[.tooltip]})
 *       and verify the field renders and applies correctly. Unsupported types need
 *       a dedicated editor row.</li>
 *   <li>If the new setting is only read ONCE (at startup / world load /
 *       construction and cached for the server lifetime), mark the field as
 *       restart-required by adding {@code "<Group>.<NAME>"} to
 *       {@link #RESTART_REQUIRED_SETTINGS}.</li>
 *   <li>Consider whether the value must be propagated to slave servers after a
 *       change — see the per-group propagation decision documented in
 *       {@link ModSettingsRequest#handleOnMasterServer}.</li>
 * </ol>
 */
public class ModSettingsScreen extends BankSystemGuiScreen {

    private static class Texts {
        private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".mod_settings_screen.";
        public static final Component TITLE = Component.translatable(PREFIX + "title");
        public static final Component SAVE = Component.translatable(PREFIX + "save");
        public static final Component SAVE_NOT_LOADED = Component.translatable(PREFIX + "save_not_loaded");
        public static final Component RELOAD = Component.translatable(PREFIX + "reload");
        public static final Component DEFAULTS = Component.translatable(PREFIX + "defaults");
        public static final Component DEFAULTS_TOOLTIP = Component.translatable(PREFIX + "defaults.tooltip");
        public static final Component SELECT_ITEM = Component.translatable(PREFIX + "select_item");
        public static final Component RESTART_REQUIRED = Component.translatable(PREFIX + "restart_required");
        public static final Component RESTART_REQUIRED_TOOLTIP = Component.translatable(PREFIX + "restart_required.tooltip");
        public static final Component STATUS_LOADING = Component.translatable(PREFIX + "status.loading");
        public static final Component STATUS_LOADED = Component.translatable(PREFIX + "status.loaded");
        public static final Component STATUS_SAVED = Component.translatable(PREFIX + "status.saved");
        public static final Component STATUS_FAILED = Component.translatable(PREFIX + "status.failed");
        public static final Component STATUS_NO_ANSWER = Component.translatable(PREFIX + "status.no_answer");
        public static final Component STATUS_NO_ANSWER_SAVE = Component.translatable(PREFIX + "status.no_answer_save");
        public static final Component STATUS_BAD_ANSWER = Component.translatable(PREFIX + "status.bad_answer");

        /** Heading label of a settings group ("Utilities", "Player", "ServerBank", "Audit", "Integrations"). */
        public static Component group(String groupName) {
            return Component.translatable(PREFIX + "group." + groupName);
        }
        /** Display label of one setting. */
        public static Component setting(String groupName, String settingName) {
            return Component.translatable(PREFIX + "setting." + groupName + "." + settingName);
        }
        /** Hover tooltip of one setting. */
        public static Component settingTooltip(String groupName, String settingName) {
            return Component.translatable(PREFIX + "setting." + groupName + "." + settingName + ".tooltip");
        }
        /** Description text of an Integrations section (one label per "\n"-separated line). */
        public static Component settingDescription(String groupName, String settingName) {
            return Component.translatable(PREFIX + "setting." + groupName + "." + settingName + ".description");
        }
    }

    private static final int ELEMENT_HEIGHT = 20;

    /** Reflective type of the {@code List<String>} component-id list settings. */
    private static final Type STRING_LIST_TYPE = new TypeToken<List<String>>() {}.getType();

    /**
     * Settings that accept negative integers (e.g. -1 for "unlimited").
     * The editor uses a signed regex for these instead of the positive-only default.
     */
    private static final Set<String> SIGNED_INTEGER_SETTINGS = Set.of(
            "Player.MAX_BANK_ACCOUNTS_PER_PLAYER",
            "Player.MAX_COMPANIES_PER_PLAYER"
    );

    /**
     * Settings ("&lt;GroupName&gt;.&lt;SETTING_NAME&gt;") whose value is only read once at
     * startup and cached/applied for the server lifetime — editing them requires a
     * server restart to take effect. Verified consumption points:
     * <ul>
     *   <li>{@code ServerBank.ADDITIONAL_VOLATILE_COMPONENTS} /
     *       {@code ServerBank.ADDITIONAL_DEPOSIT_GATED_COMPONENTS}: applied to
     *       {@code VolatileItemComponents} once during world load
     *       ({@code BankSystemDataHandler.applyVolatileComponentSettings()}) and
     *       evaluated by the startup ItemID merge guard. Runtime changes to ItemID
     *       identity are explicitly forbidden mid-session (same rule as the
     *       datapack-reload rejection), so the edit only takes effect — and is only
     *       safety-checked by the merge guard — at the next restart.</li>
     *   <li>{@code ServerBank.CONFIRM_ITEMID_MERGE} /
     *       {@code ServerBank.CONFIRM_ITEMID_REPAIR}: ONE-SHOT startup confirmation
     *       flags, consumed by the merge/repair guards during world load and
     *       automatically reset to false after use. Editing them here is exactly how
     *       an admin approves a pending merge/repair without editing settings.json —
     *       set to true, apply, then restart the server once.</li>
     *   <li>{@code Integrations.PLACEHOLDERS_ENABLED}: checked once at server start
     *       (placeholder registration is skipped when off).</li>
     *   <li>{@code Integrations.TOP_COUNT}: read once when the placeholders are
     *       registered during server startup (it fixes the number of
     *       {@code top_<n>} slots). The other Integrations settings are read live.</li>
     * </ul>
     * All other registered settings are read live at their point of use (autosave /
     * snapshot timers and logging flags per call or tick, starting balance per user
     * creation, block tick intervals per block tick).
     */
    private static final Set<String> RESTART_REQUIRED_SETTINGS = Set.of(
            "ServerBank.ADDITIONAL_VOLATILE_COMPONENTS",
            "ServerBank.ADDITIONAL_DEPOSIT_GATED_COMPONENTS",
            "ServerBank.CONFIRM_ITEMID_MERGE",
            "ServerBank.CONFIRM_ITEMID_REPAIR",
            "ServerBank.CONFIRM_ITEMID_REMOVE_MISSING",
            "Integrations.PLACEHOLDERS_ENABLED",
            "Integrations.TOP_COUNT"
    );

    /**
     * Binds one GUI editor widget to one {@link Setting} of the local working copy.
     * {@link #loadFromSetting()} writes setting → widget, {@link #storeToSetting()}
     * writes widget → setting (invalid input keeps the current setting value).
     */
    private interface FieldBinding {
        void loadFromSetting();
        void storeToSetting();
    }

    /**
     * Local working copy of the server settings. Populated from the master's GET
     * response, edited through the field bindings and serialized as the SET payload.
     * Never persisted locally — the master remains the single source of truth.
     */
    private final BankSystemModSettings workingCopy = new BankSystemModSettings();
    private final List<FieldBinding> bindings = new ArrayList<>();
    private boolean dirty = false;          // unsaved field edits
    private boolean closeAfterSave = false; // Save chosen in the unsaved-changes popup

    private final Label titleLabel;
    private final CloseButton closeButton;
    private final SettingsList settingsList;
    private final Label statusLabel;
    private final Button defaultsButton;
    private final Button reloadButton;
    private final Button saveButton;
    /** The fields hold the server's settings; until then Save would overwrite them with the empty form. */
    private boolean loaded = false;
    /** A SET request is under way (decides what a missing answer means). */
    private boolean saving = false;

    /**
     * Creates the screen and immediately fetches the current settings from the master.
     *
     * @param parent the screen to return to when this screen is closed
     *               (normally the BankSystemSettingScreen)
     */
    public ModSettingsScreen(BankSystemGuiScreen parent) {
        super(Texts.TITLE, parent);

        setGuiScale(BankSystemSettingScreen.GUI_SCALE); // one text size with the bank settings (and StockMarket's)

        titleLabel = new Label(Texts.TITLE.getString());
        titleLabel.setAlignment(Label.Alignment.LEFT);

        closeButton = new CloseButton(this::onClose);

        settingsList = new SettingsList();

        statusLabel = new Label("");
        statusLabel.setAlignment(Label.Alignment.LEFT);

        defaultsButton = new Button(Texts.DEFAULTS.getString(), this::onDefaults);
        defaultsButton.setHoverTooltipSupplier(Texts.DEFAULTS_TOOLTIP::getString);

        reloadButton = new Button(Texts.RELOAD.getString(), this::onReload);
        saveButton = new Button(Texts.SAVE.getString(), this::onSave);
        saveButton.setHoverTooltipSupplier(() -> saveButton.isInteractive() ? ""
                : (loaded ? Texts.STATUS_LOADING : Texts.SAVE_NOT_LOADED).getString());
        saveButton.setInteractive(false);

        buildRows();

        addElement(titleLabel);
        addElement(closeButton);
        addElement(settingsList);
        addElement(statusLabel);
        addElement(defaultsButton);
        addElement(reloadButton);
        addElement(saveButton);

        if (canOpen())
            loadFromServer(); // otherwise tick() closes the screen
    }

    /**
     * BS-221: Mod Settings need the master server and vanilla operator level
     * {@link ModSettingsRequest#REQUIRED_OP_LEVEL}. The BankSystem admin flag is implied: the
     * parent BankSystemSettingScreen only opens for admins. UI gate only; the server enforces both.
     */
    public static boolean canOpen() {
        var player = Minecraft.getInstance().player;
        return isMasterServer() && player != null
                && net.kroia.modutilities.PermissionCompat.hasPermission(player, ModSettingsRequest.REQUIRED_OP_LEVEL);
    }

    /** For the GUI test. */
    public boolean isApplyClickable() {
        return saveButton.isInteractive();
    }

    /** For the GUI test. */
    public SettingsList getSettingsList() {
        return settingsList;
    }

    /** For the GUI test. */
    public String statusText() {
        return statusLabel.getText();
    }

    @Override
    public void tick() {
        super.tick();
        if (!canOpen()) { // opened without rights, or op removed while open
            dirty = false;
            onClose();
        }
        // BS-243: amber Save while there are unsaved edits (cleared by a successful save/reload).
        setButtonColor(saveButton, saveButton.isInteractive() && dirty ? UNSAVED_COLOR : 0);
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = BankSystemGuiElement.padding;
        int s = BankSystemGuiElement.spacing;
        int w = getWidth() - 2 * p;

        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 20 - s, ELEMENT_HEIGHT);

        int bottomY = getHeight() - p - ELEMENT_HEIGHT;
        int buttonW = Math.max(60, w / 8);
        saveButton.setBounds(getWidth() - p - buttonW, bottomY, buttonW, ELEMENT_HEIGHT);
        reloadButton.setBounds(saveButton.getLeft() - s - buttonW, bottomY, buttonW, ELEMENT_HEIGHT);
        defaultsButton.setBounds(reloadButton.getLeft() - s - buttonW, bottomY, buttonW, ELEMENT_HEIGHT);
        statusLabel.setBounds(p, bottomY, defaultsButton.getLeft() - s - p, ELEMENT_HEIGHT);

        int listTop = titleLabel.getBottom() + s;
        settingsList.setBounds(p, listTop, w, bottomY - s - listTop);
    }

    // ------------------------------------------------------------------
    // Row construction
    // ------------------------------------------------------------------

    /**
     * Builds one collapsible category per group and one editor row per setting, generically
     * from the working copy's editable groups.
     */
    private void buildRows() {
        for (SettingsGroup group : workingCopy.getEditableGroups()) {
            ExpandablePanel category = settingsList.addCategory(Texts.group(group.getName()).getString());

            if (group == workingCopy.INTEGRATIONS) {
                buildIntegrationSections(category, workingCopy.INTEGRATIONS);
                continue;
            }
            for (Setting<?> setting : group.getAllSettings()) {
                addSettingRow(category, group, setting);
            }
        }
    }

    /**
     * Task #119: the Integrations group is laid out by hand as one collapsible
     * {@link FeatureToggleSection} per integration; the header check box is the
     * integration's on/off setting.
     */
    private void buildIntegrationSections(ExpandablePanel category, BankSystemModSettings.Integrations group) {
        FeatureToggleSection placeholders = addSection(category, group, group.PLACEHOLDERS_ENABLED);
        for (Setting<?> setting : List.of(group.PLAYER_REFRESH_MS, group.SERVER_REFRESH_MS, group.TOP_COUNT, group.MONEY_FORMAT))
            addSettingRow(placeholders, group, setting);
        addSection(category, group, group.SYNC_ADMIN_FLAG_WITH_PERMISSION);
        addSection(category, group, group.NUMISMATICS_ENABLED);
        addSection(category, group, group.LIGHTMANS_CURRENCY_ENABLED);
        if (net.kroia.banksystem.integration.computercraft.ComputerCraftBuild.INCLUDED) {
            FeatureToggleSection computerCraft = addSection(category, group, group.COMPUTERCRAFT_ENABLED);
            for (Setting<?> setting : List.of(group.DISPLAY_MAX_RENDERS_PER_SECOND, group.DISPLAY_MAX_DRAW_CALLS, group.DISPLAY_MAX_SERIES_POINTS))
                addSettingRow(computerCraft, group, setting);
        }
        addSection(category, group, group.DISCORD_ENABLED);
    }

    private void addSettingRow(GuiElement container, SettingsGroup group, Setting<?> setting) {
        SettingRow row = new SettingRow(group, setting);
        settingsList.addRow(container, row, row::searchText);
    }

    /** Adds a section titled with the toggle's setting label, its description lines and a binding for the toggle. */
    private FeatureToggleSection addSection(ExpandablePanel category, SettingsGroup group, Setting<Boolean> toggle) {
        FeatureToggleSection section = new FeatureToggleSection(Texts.setting(group.getName(), toggle.getName()).getString());
        // Header marker replaces the SettingRow marker for the toggle itself (static, like RESTART_REQUIRED_SETTINGS).
        section.setRestartRequired(RESTART_REQUIRED_SETTINGS.contains(group.getName() + "." + toggle.getName()));
        section.setRestartMarkerText(Texts.RESTART_REQUIRED, Texts.RESTART_REQUIRED_TOOLTIP); // BankSystem wording; harmless while hidden
        // Also fires on refreshFields(); handleResponse clears dirty after that (same as CheckBox).
        section.setOnFeatureToggled(enabled -> dirty = true);
        // Labels do not wrap: the lang text carries its own line breaks.
        for (String line : Texts.settingDescription(group.getName(), toggle.getName()).getString().split("\n")) {
            Label label = new Label(line);
            label.setTextColor(GuiColors.SECONDARY_TEXT);
            section.addChild(label);
        }
        bindings.add(new FieldBinding() {
            @Override public void loadFromSetting() {
                section.setFeatureEnabled(Boolean.TRUE.equals(toggle.get()));
            }
            @Override public void storeToSetting() {
                toggle.set(section.isFeatureEnabled());
            }
        });
        String searchText = Texts.setting(group.getName(), toggle.getName()).getString() + " "
                + Texts.settingDescription(group.getName(), toggle.getName()).getString()
                + (section.isRestartRequired() ? " " + Texts.RESTART_REQUIRED.getString() : "");
        settingsList.addRow(category, section, () -> searchText + " " + onOffText(section.isFeatureEnabled()));
        return section;
    }

    /** The word the search finds a check box by; the box itself shows none. */
    private static String onOffText(boolean on) {
        return Component.translatable(on ? "options.on" : "options.off").getString();
    }

    /**
     * A single "label | editor [| restart marker]" row for one setting.
     * Creates the appropriate editor widget for the setting's value type and
     * registers a {@link FieldBinding} for it.
     */
    private final class SettingRow extends BankSystemGuiElement {
        private final Label nameLabel;
        private CheckBox checkBox = null;
        private TextBox textBox = null;
        private ItemView itemView = null;
        private Button selectItemButton = null;
        private Label unsupportedLabel = null;
        private Label restartMarker = null;
        private final String tooltip;

        SettingRow(SettingsGroup group, Setting<?> setting) {
            setEnableBackground(false);
            setHeight(ELEMENT_HEIGHT + spacing);

            tooltip = Texts.settingTooltip(group.getName(), setting.getName()).getString();

            nameLabel = new Label(Texts.setting(group.getName(), setting.getName()).getString());
            nameLabel.setAlignment(Label.Alignment.LEFT);
            nameLabel.setHoverTooltipSupplier(() -> tooltip);
            addChild(nameLabel);

            createEditor(group.getName(), setting, tooltip);
            // User edits mark the screen dirty. CheckBox has no user-only hook, so its
            // state callback also fires on refreshFields(); handleResponse clears dirty after that.
            if (textBox != null) textBox.setOnTextChanged(text -> dirty = true);
            if (checkBox != null) checkBox.setOnStateChanged(checked -> dirty = true);

            if (RESTART_REQUIRED_SETTINGS.contains(group.getName() + "." + setting.getName())) {
                // Clearly visible warning-colored marker + explanatory hover tooltip
                // (the "restart" symbol is part of the lang string).
                restartMarker = new Label(Texts.RESTART_REQUIRED.getString());
                restartMarker.setAlignment(Label.Alignment.RIGHT);
                restartMarker.setTextColor(GuiColors.RESTART_REQUIRED);
                restartMarker.setHoverTooltipSupplier(Texts.RESTART_REQUIRED_TOOLTIP::getString);
                addChild(restartMarker);
            }
        }

        /**
         * Creates the editor widget matching the setting's value type and registers
         * the corresponding {@link FieldBinding} (unchecked casts are safe because
         * the widget was chosen from {@code setting.getType()}).
         */
        @SuppressWarnings("unchecked")
        private void createEditor(String groupName, Setting<?> setting, String tooltip) {
            Type type = setting.getType();

            if (type == Boolean.class) {
                Setting<Boolean> boolSetting = (Setting<Boolean>) setting;
                checkBox = new CheckBox("");
                checkBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(checkBox);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        checkBox.setChecked(Boolean.TRUE.equals(boolSetting.get()));
                    }
                    @Override public void storeToSetting() {
                        boolSetting.set(checkBox.isChecked());
                    }
                });
            }
            else if (type == Integer.class || type == Long.class) {
                boolean signed = SIGNED_INTEGER_SETTINGS.contains(groupName + "." + setting.getName());
                textBox = new TextBox();
                textBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, signed, 14, 0));
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                if (type == Integer.class) {
                    Setting<Integer> intSetting = (Setting<Integer>) setting;
                    bindings.add(new FieldBinding() {
                        @Override public void loadFromSetting() {
                            textBox.setText(intSetting.get() != null ? intSetting.get() : 0);
                        }
                        @Override public void storeToSetting() {
                            try { intSetting.set(textBox.getInt()); }
                            catch (Exception e) { /* invalid input — keep the current value */ }
                        }
                    });
                } else {
                    Setting<Long> longSetting = (Setting<Long>) setting;
                    bindings.add(new FieldBinding() {
                        @Override public void loadFromSetting() {
                            textBox.setText(longSetting.get() != null ? longSetting.get() : 0L);
                        }
                        @Override public void storeToSetting() {
                            try { longSetting.set(textBox.getLong()); }
                            catch (Exception e) { /* invalid input — keep the current value */ }
                        }
                    });
                }
            }
            else if (type == Float.class) {
                Setting<Float> floatSetting = (Setting<Float>) setting;
                textBox = new TextBox();
                // Positive decimals with up to 4 decimal digits.
                textBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 4));
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        float v = floatSetting.get() != null ? floatSetting.get() : 0f;
                        textBox.setText(String.valueOf(v));
                    }
                    @Override public void storeToSetting() {
                        try { floatSetting.set((float) textBox.getDouble()); }
                        catch (Exception e) { /* invalid input — keep the current value */ }
                    }
                });
            }
            else if (type == ItemStack.class) {
                // No registered BankSystem setting uses ItemStack today; the branch is
                // kept so future ItemStack settings appear automatically (spec parity
                // with the StockMarket implementation).
                Setting<ItemStack> stackSetting = (Setting<ItemStack>) setting;
                itemView = new ItemView();
                itemView.setShowTooltip(true);
                addChild(itemView);
                // Opens the vanilla creative inventory as an item picker; clicking an
                // item selects it (count forced to 1) and returns to this screen.
                selectItemButton = new Button(Texts.SELECT_ITEM.getString(), () -> {
                    CreativeModeItemSelectionScreen selectionScreen = new CreativeModeItemSelectionScreen(
                            clickedStack -> {
                                ItemStack copy = clickedStack.copy();
                                copy.setCount(1);
                                stackSetting.set(copy);
                                itemView.setItemStack(copy);
                                dirty = true;
                                net.kroia.modutilities.gui.client.ClientCompat.setScreen(ModSettingsScreen.this);
                            },
                            () -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(ModSettingsScreen.this));
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(selectionScreen);
                });
                selectItemButton.setHoverTooltipSupplier(() -> tooltip);
                addChild(selectItemButton);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        ItemStack v = stackSetting.get();
                        itemView.setItemStack(v != null ? v : ItemStack.EMPTY);
                    }
                    @Override public void storeToSetting() {
                        // The setting is already updated on selection; re-assert from the
                        // displayed stack for robustness.
                        ItemStack shown = itemView.getItemStack();
                        if (shown != null && !shown.isEmpty()) stackSetting.set(shown);
                    }
                });
            }
            else if (type.equals(STRING_LIST_TYPE)) {
                // Component-type-id lists (ADDITIONAL_VOLATILE_COMPONENTS /
                // ADDITIONAL_DEPOSIT_GATED_COMPONENTS): edited as a comma-separated
                // list. The server additionally trims/dedupes on apply (sanitize()).
                Setting<List<String>> listSetting = (Setting<List<String>>) setting;
                textBox = new TextBox();
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        List<String> v = listSetting.get();
                        textBox.setText(v == null ? "" : String.join(", ", v));
                    }
                    @Override public void storeToSetting() {
                        List<String> entries = new ArrayList<>();
                        for (String entry : Arrays.asList(textBox.getText().split(","))) {
                            String trimmed = entry.trim();
                            if (!trimmed.isEmpty()) entries.add(trimmed);
                        }
                        listSetting.set(entries);
                    }
                });
            }
            else if (type == String.class) {
                // Free-text settings (e.g. Integrations.MONEY_FORMAT): stored as typed;
                // the server validates on apply.
                Setting<String> stringSetting = (Setting<String>) setting;
                textBox = new TextBox();
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        String v = stringSetting.get();
                        textBox.setText(v == null ? "" : v);
                    }
                    @Override public void storeToSetting() {
                        stringSetting.set(textBox.getText());
                    }
                });
            }
            else {
                // Defensive fallback for future settings with unsupported types:
                // show the raw value read-only instead of hiding the setting.
                unsupportedLabel = new Label(String.valueOf(setting.get()));
                unsupportedLabel.setAlignment(Label.Alignment.LEFT);
                unsupportedLabel.setTextColor(GuiColors.SECONDARY_TEXT);
                addChild(unsupportedLabel);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        unsupportedLabel.setText(String.valueOf(setting.get()));
                    }
                    @Override public void storeToSetting() { /* read-only */ }
                });
            }
        }

        /** What the search box finds this row by: its texts and current value. */
        String searchText() {
            StringBuilder text = new StringBuilder(nameLabel.getText()).append(' ').append(tooltip);
            if (checkBox != null) text.append(' ').append(onOffText(checkBox.isChecked()));
            if (textBox != null) text.append(' ').append(textBox.getText());
            if (itemView != null && itemView.getItemStack() != null && !itemView.getItemStack().isEmpty())
                text.append(' ').append(itemView.getItemStack().getHoverName().getString());
            if (unsupportedLabel != null) text.append(' ').append(unsupportedLabel.getText());
            if (restartMarker != null) text.append(' ').append(restartMarker.getText());
            return text.toString();
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int w = getWidth() - 2 * padding;
            int labelW = (int) (w * 0.45);
            int markerW = restartMarker != null ? (int) (w * 0.2) : 0;
            int editorX = padding + labelW + spacing;
            int editorW = w - labelW - spacing - (markerW > 0 ? markerW + spacing : 0);

            nameLabel.setBounds(padding, padding / 2, labelW, ELEMENT_HEIGHT);

            if (checkBox != null)
                checkBox.setBounds(editorX, padding / 2, editorW, ELEMENT_HEIGHT);
            if (textBox != null)
                textBox.setBounds(editorX, padding / 2, editorW, ELEMENT_HEIGHT);
            if (itemView != null) {
                itemView.setBounds(editorX, padding / 2, ELEMENT_HEIGHT, ELEMENT_HEIGHT);
                selectItemButton.setBounds(itemView.getRight() + spacing, padding / 2,
                        editorW - ELEMENT_HEIGHT - spacing, ELEMENT_HEIGHT);
            }
            if (unsupportedLabel != null)
                unsupportedLabel.setBounds(editorX, padding / 2, editorW, ELEMENT_HEIGHT);
            if (restartMarker != null)
                restartMarker.setBounds(padding + w - markerW, padding / 2, markerW, ELEMENT_HEIGHT);
        }
    }

    // ------------------------------------------------------------------
    // Server communication
    // ------------------------------------------------------------------

    /**
     * Fetches the current settings from the master server (GET) and fills all
     * editor fields with the response.
     */
    private void loadFromServer() {
        setStatus(Texts.STATUS_LOADING.getString(), GuiColors.SECONDARY_TEXT);
        saveButton.setInteractive(false);
        saving = false;
        ModSettingsRequest.InputData input = new ModSettingsRequest.InputData(ModSettingsRequest.Action.GET, "");
        BankSystemNetworking.MOD_SETTINGS_REQUEST.sendRequestToServer(input)
                .exceptionally(t -> null) // Issue #85: timeout or lost link shows STATUS_FAILED
                .thenAccept(output -> Minecraft.getInstance().execute(() -> handleResponse(output, Texts.STATUS_LOADED.getString())));
    }

    /**
     * Sends all edited values to the master server (SET). The server validates,
     * clamps, persists to settings.json and returns the confirmed state, which is
     * re-displayed (so any clamped value becomes immediately visible).
     */
    private void onSave() {
        if (!loaded) { // the unsaved-changes window gets here without the Save button
            closeAfterSave = false;
            return;
        }
        for (FieldBinding binding : bindings)
            binding.storeToSetting();

        String payload = new SettingsStore().toJsonString(workingCopy.getEditableGroups());
        setStatus(Texts.STATUS_LOADING.getString(), GuiColors.SECONDARY_TEXT);
        saveButton.setInteractive(false);
        saving = true;
        ModSettingsRequest.InputData input = new ModSettingsRequest.InputData(ModSettingsRequest.Action.SET, payload);
        BankSystemNetworking.MOD_SETTINGS_REQUEST.sendRequestToServer(input)
                .exceptionally(t -> null)
                .thenAccept(output -> Minecraft.getInstance().execute(() -> handleResponse(output, Texts.STATUS_SAVED.getString())));
    }

    /**
     * Resets all FIELDS to the compile-time default values. Nothing is sent to the
     * server until the admin presses Save.
     */
    private void onDefaults() {
        for (SettingsGroup group : workingCopy.getEditableGroups())
            group.setToDefaultValue();
        refreshFields();
        dirty = true;
        setStatus("", GuiColors.SECONDARY_TEXT);
    }

    /** Reload drops the edits, so it asks first. */
    private void onReload() {
        if (dirty)
            askUnsaved(this::loadFromServer, this::onSave);
        else
            loadFromServer();
    }

    private void askUnsaved(Runnable onDiscard, Runnable onSaveChosen) {
        QuestionScreen question = QuestionScreen.unsavedChanges(this, onDiscard, onSaveChosen);
        if (!loaded) question.disableAction(Texts.SAVE_NOT_LOADED.getString());
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(question);
    }

    @Override
    public void onClose() {
        if (dirty) {
            askUnsaved(() -> { dirty = false; onClose(); }, () -> { closeAfterSave = true; onSave(); });
            return;
        }
        super.onClose();
    }

    /**
     * Applies a GET/SET response: loads the confirmed server state into the working
     * copy, refreshes all fields and updates the status label.
     *
     * @param output        the server response
     * @param successStatus status text shown when the response reports success
     *
     * <p>Public for the GUI test.
     */
    public void handleResponse(ModSettingsRequest.OutputData output, String successStatus) {
        saveButton.setInteractive(loaded);
        boolean closeNow = closeAfterSave;
        closeAfterSave = false;
        if (output == null) {
            setStatus((saving ? Texts.STATUS_NO_ANSWER_SAVE : Texts.STATUS_NO_ANSWER).getString(), GuiColors.ERROR_TEXT);
            return;
        }
        if (output.settingsJson() != null && !output.settingsJson().isEmpty()) {
            try {
                new SettingsStore().fromJson(workingCopy.getEditableGroups(),
                        JsonParser.parseString(output.settingsJson()));
                refreshFields();
                loaded = true;
                saveButton.setInteractive(true);
            } catch (Exception e) {
                error("Failed to parse mod settings response", e);
                setStatus(Texts.STATUS_BAD_ANSWER.getString(), GuiColors.ERROR_TEXT);
                return;
            }
        }
        if (output.success()) {
            dirty = false; // fields now show the confirmed server state
            setStatus(successStatus, GuiColors.SUCCESS_TEXT);
            if (closeNow) onClose();
        } else {
            String msg = output.message() == null || output.message().isEmpty()
                    ? Texts.STATUS_FAILED.getString() : output.message();
            setStatus(msg, GuiColors.ERROR_TEXT);
        }
    }

    /** Writes all working-copy values into their editor widgets. */
    private void refreshFields() {
        for (FieldBinding binding : bindings)
            binding.loadFromSetting();
    }

    private void setStatus(String text, int color) {
        statusLabel.setText(text);
        statusLabel.setTextColor(color);
    }
}
