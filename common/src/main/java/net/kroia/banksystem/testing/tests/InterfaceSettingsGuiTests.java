package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.integration.computercraft.settings.InterfaceLimit;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsHolder;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsScreen;
import net.kroia.banksystem.integration.computercraft.settings.OpenInterfaceSettingsPacket;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.Layout;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * BS-318: the settings screen of the computer blocks, opened on the client with three accounts and a fake block (no
 * world block needed) for a look at the UI. Client only; the screenshot is {@code banksystem/bank-interface-settings.png}.
 */
public class InterfaceSettingsGuiTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("screenshot", this::screenshot);
        addTest("limit_has_label", this::limitHasLabel);
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof InterfaceSettingsScreen) Gui.close();
    }

    /** Each limit field gets its label (a missing lang key renders as the key itself). */
    private TestResult limitHasLabel() {
        String key = "gui.banksystem.test.limit_label";
        InterfaceSettings settings = new InterfaceSettings();
        InterfaceSettingsHolder holder = new InterfaceSettingsHolder() {
            @Override public @Nullable UUID owner() { return null; }
            @Override public InterfaceSettings settings() { return settings; }
            @Override public void setSettings(InterfaceSettings s) {}
            @Override public List<InterfaceRight> offeredRights() { return List.of(InterfaceRight.DEPOSIT); }
            @Override public List<InterfaceLimit> offeredLimits() { return List.of(new InterfaceLimit("test_limit", key)); }
            @Override public Component settingsTitle() { return Component.translatable("gui.banksystem.interface_settings.title.bank_interface"); }
        };
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new InterfaceSettingsScreen(BlockPos.ZERO, holder, List.of(), settings)));
        Gui.waitForScreen(InterfaceSettingsScreen.class, 20);
        Gui.waitTicks(5);
        return assertTrue("limit label shown", Gui.findAll(n -> n.visible() && key.equals(n.text())).size() == 1);
    }

    private TestResult screenshot() {
        InterfaceSettings settings = new InterfaceSettings();
        settings.set(101, List.of(InterfaceRight.READ, InterfaceRight.DEPOSIT, InterfaceRight.TRANSFER));
        settings.set(102, List.of(InterfaceRight.READ));
        InterfaceSettingsHolder holder = new InterfaceSettingsHolder() {
            private InterfaceSettings current = settings;
            @Override public @Nullable UUID owner() { return null; }
            @Override public InterfaceSettings settings() { return current; }
            @Override public void setSettings(InterfaceSettings s) { current = s; }
            @Override public List<InterfaceRight> offeredRights() { return List.of(InterfaceRight.DEPOSIT, InterfaceRight.WITHDRAW, InterfaceRight.TRANSFER); }
            @Override public Component settingsTitle() { return Component.translatable("gui.banksystem.interface_settings.title.bank_interface"); }
        };
        List<OpenInterfaceSettingsPacket.Account> accounts = List.of(
                new OpenInterfaceSettingsPacket.Account(101, "Personal"),
                new OpenInterfaceSettingsPacket.Account(102, "Shop"),
                new OpenInterfaceSettingsPacket.Account(103, "Savings"));
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new InterfaceSettingsScreen(BlockPos.ZERO, holder, accounts, settings)));
        Gui.waitForScreen(InterfaceSettingsScreen.class, 20);
        Gui.waitTicks(10);
        List<Layout.Problem> layout = Gui.layoutProblems(1920, 1080, 2);
        Path file = Screenshots.take("banksystem/bank-interface-settings.png");
        TestResult r = assertTrue("screenshot written: " + file, Files.isRegularFile(file));
        // layout problems are reported, not failed: the picture is checked by eye
        return r.passed() ? pass(file + "; layout problems " + layout.size()
                + (layout.isEmpty() ? "" : ": " + layout.stream().limit(6).map(Layout.Problem::message).toList())) : r;
    }
}
