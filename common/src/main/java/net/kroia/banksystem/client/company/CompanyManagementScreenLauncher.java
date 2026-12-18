package net.kroia.banksystem.client.company;

import net.minecraft.client.Minecraft;

/**
 * Task #51 (v2.1.0) — thin client-side facade shielding packet code from the
 * (still-being-built) CompanyManagementScreen. Isolating the setScreen call here
 * lets the packet compile even if the screen class is temporarily missing during
 * feature slicing.
 */
public final class CompanyManagementScreenLauncher {

    private static net.kroia.banksystem.BankSystemModBackend.Instances BACKEND_INSTANCES;

    public static void setBackend(net.kroia.banksystem.BankSystemModBackend.Instances backend) { BACKEND_INSTANCES = backend; }

    private CompanyManagementScreenLauncher() {}

    public static void open(int companyId, String companyName) {
        open(companyId, companyName, false, false);
    }

    public static void open(int companyId, String companyName, boolean isFounder, boolean canManage) {
        try {
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                    new net.kroia.banksystem.screen.custom.CompanyManagementScreen(
                            companyId, companyName, isFounder, canManage));
        } catch (NoClassDefFoundError e) {
            BACKEND_INSTANCES.LOGGER.error("CompanyManagementScreen not available on client", e);
        } catch (Throwable t) {
            BACKEND_INSTANCES.LOGGER.error("Failed to open CompanyManagementScreen for #"
                    + companyId + " '" + companyName + "'", t);
        }
    }
}
