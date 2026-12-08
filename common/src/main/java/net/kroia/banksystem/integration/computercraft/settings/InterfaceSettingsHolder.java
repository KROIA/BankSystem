package net.kroia.banksystem.integration.computercraft.settings;

import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * Implemented by the block entity of a computer block (Bank Interface, Market Interface) so the shared settings screen
 * and its packets can find it by position. The block's {@code useWithoutItem} calls {@link InterfaceSettingsAccess#open}.
 */
public interface InterfaceSettingsHolder {
    /** The player who placed the block, or null. */
    @Nullable UUID owner();

    InterfaceSettings settings();

    /** Replaces the settings (the save handler has checked who asks) and marks the block entity changed. */
    void setSettings(InterfaceSettings settings);

    /** The rights this block kind offers besides the implied READ, in screen order. */
    List<InterfaceRight> offeredRights();

    /** The number limits this block kind offers; none by default. */
    default List<InterfaceLimit> offeredLimits() {
        return List.of();
    }

    /** The screen title. */
    Component settingsTitle();
}
