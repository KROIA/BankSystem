package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.integration.computercraft.drawing.DrawingHost;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity.DisplayType;

/** The Bank Display block entity behind a {@link BankDisplayLogic}: the shared drawing host plus the Configure Display options. */
public interface BankDisplayHost extends DrawingHost {

    /** The type of the whole screen (the controller's). */
    DisplayType displayType();

    /** The shown account of the whole screen, 0 = none. */
    int accountNumber();

    /** Applies type and account to the whole screen exactly as the Configure Display packet does (on the server thread). */
    void applyConfig(DisplayType type, int accountNumber);
}
