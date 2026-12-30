package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.banksystem.banking.clientdata.BankManagerData;
import net.kroia.banksystem.banking.clientdata.UserData;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * v2.1.0 UX6 — modal player picker. Replaces the raw transfer-target TextBox in
 * the Danger tab. Emits the selected display name back to the caller and returns
 * to the parent screen. Own name is filtered (transferring to self is meaningless).
 * <p>
 * The list comes from the BankSystem user registry, NOT from the players currently
 * loaded on this client — so offline players, and players who have only ever joined
 * another slave server, can be picked too.
 */
public class PlayerPickerPopup extends PickerPopup<String> {

    public static final Component TITLE = Component.translatable(
            "gui." + BankSystemMod.MOD_ID + ".player_picker.title");
    public static final Component CANCEL = Component.translatable(
            "gui." + BankSystemMod.MOD_ID + ".player_picker.cancel");
    public static final Component EMPTY = Component.translatable(
            "gui." + BankSystemMod.MOD_ID + ".player_picker.empty");

    private static final Component COULD_NOT_LOAD = Component.translatable(
            "gui." + BankSystemMod.MOD_ID + ".request.could_not_load");

    public PlayerPickerPopup(GuiScreen parent, Consumer<String> onPick) {
        super(parent, TITLE, CANCEL, EMPTY, n -> n, onPick);
        getBankManager().getBankManagerDataAsync()
                .thenAccept(data -> Minecraft.getInstance().tell(() -> populate(data))); // mc<=1.21.1
                //.thenAccept(data -> Minecraft.getInstance().schedule(() -> populate(data))); // mc>=1.21.2
    }

    /**
     * The same window over the user records, for callers that need the UUID (names are not unique). Lists every
     * registered user {@code shown} accepts.
     */
    public static PickerPopup<UserData> forUsers(GuiScreen parent, Predicate<UserData> shown, Consumer<UserData> onPick) {
        return new PickerPopup<>(parent, TITLE, CANCEL, EMPTY, UserData::userName, onPick) {
            {
                getBankManager().getBankManagerDataAsync().thenAccept(data -> Minecraft.getInstance().tell(() -> { // mc<=1.21.1
                //getBankManager().getBankManagerDataAsync().thenAccept(data -> Minecraft.getInstance().schedule(() -> { // mc>=1.21.2
                    if (data == null) fail(COULD_NOT_LOAD);
                    else setItems(data.userMapData().userMap().values().stream()
                            .filter(shown)
                            .sorted(Comparator.comparing(UserData::userName, String.CASE_INSENSITIVE_ORDER))
                            .toList());
                }));
            }
        };
    }

    /**
     * Fills the list from the server's registered-user map — every player the bank
     * system has ever seen, on this server or on any other server of the network,
     * online or not.
     */
    private void populate(BankManagerData data) {
        UUID self = getThisPlayerUUID();
        if (data == null) {
            fail(COULD_NOT_LOAD);
            return;
        }
        setItems(data.userMapData().userMap().values().stream()
                        .filter(u -> !u.userUUID().equals(self))
                        .map(UserData::userName)
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .toList());
    }
}
