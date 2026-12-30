package net.kroia.banksystem.screen.uiElements.tabbody;

import net.kroia.banksystem.screen.custom.CompanyManagementScreen;
import net.kroia.banksystem.screen.uiElements.PayoutsOverviewPanel;

/** Task #51 (v2.1.0, spec §3) — Payouts tab: the payout list with its actions ({@link PayoutsOverviewPanel}). */
public class PayoutsTabBody extends TabBody {

    private final PayoutsOverviewPanel panel;

    public PayoutsTabBody(CompanyManagementScreen screen) {
        super(screen);
        panel = new PayoutsOverviewPanel(screen, screen.getCompanyId(), screen.canManageNow() || screen.isFounderNow());
        addChild(panel);
    }

    @Override
    protected void layoutChanged() {
        panel.setBounds(PADDING, PADDING, getWidth() - 2 * PADDING, getHeight() - 2 * PADDING);
    }
}
