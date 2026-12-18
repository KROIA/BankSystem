package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.api.StartupRefusalContributor;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.ArrayList;
import java.util.List;

/** BS-327: the refusal text collects contributor texts, skips throwing/blank ones. */
public class StartupRefusalContributorTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.MONEY;
    }

    @Override
    public boolean needsGame() {
        return false;
    }

    @Override
    public void registerTests() {
        addTest("collect_skips_throwing_and_blank", this::testCollect);
    }

    private TestResult testCollect() {
        List<String> warnings = new ArrayList<>();
        String text = StartupRefusalContributor.collect(List.of(
                items -> { throw new IllegalStateException("boom"); },
                items -> "  ",
                items -> null,
                items -> "Shares: " + items.size()), List.of("a:b", "c:d"), warnings::add);
        if (!text.equals("Shares: 2"))
            return fail("combined text: " + text);
        if (warnings.size() != 1)
            return fail("expected 1 warning, got " + warnings.size());
        return pass("combined text ok, throwing contributor skipped");
    }
}
