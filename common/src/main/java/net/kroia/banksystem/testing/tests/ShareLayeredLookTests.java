package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.ShareSymbolStore;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.layered.LayeredLookRegistry;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.List;

/** BS-328: share symbols in the ModUtilities layered symbol pool, and the share item as a layered base item. */
public class ShareLayeredLookTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.COMPANY;
    }

    @Override
    public void registerTests() {
        addTest("bundled_symbols_in_pool_and_dynamic_add_remove", this::symbolPool);
    }

    private TestResult symbolPool() {
        List<LayeredLookRegistry.Symbol> pool = LayeredLookRegistry.symbols(BankSystemMod.MOD_ID);
        for (String id : ShareSymbolStore.BUNDLED_IDS) {
            LayeredLookRegistry.Symbol s = LayeredLookRegistry.getSymbol("banksystem:" + id);
            if (s == null) return fail("bundled symbol missing from the pool: " + id);
            if (s.isDynamic()) return fail("bundled symbol must be an atlas sprite: " + id);
            if (!pool.contains(s)) return fail("bundled symbol not listed by symbols(\"banksystem\"): " + id);
        }
        String testId = "banksystem:zz_bs328_test";
        try {
            LayeredLookRegistry.registerDynamicSymbol(testId, BankSystemMod.id("dynamic/share_symbol/zz_bs328_test"));
            LayeredLookRegistry.Symbol dyn = LayeredLookRegistry.getSymbol(testId);
            if (dyn == null || !dyn.isDynamic()) return fail("admin symbol must register as dynamic");
            if (!LayeredLookRegistry.symbols(List.of(BankSystemMod.MOD_ID)).contains(dyn)) return fail("admin symbol missing from the merged pool");
            LayeredLookRegistry.unregisterSymbol(testId);
            if (LayeredLookRegistry.getSymbol(testId) != null) return fail("admin symbol still registered after removal");
            if (LayeredLookRegistry.getSymbol("banksystem:" + ShareSymbolStore.BUNDLED_IDS.get(0)) == null)
                return fail("removing an admin symbol must not touch bundled ones");
            return pass("45 bundled symbols static; admin symbols register and unregister.");
        } finally {
            LayeredLookRegistry.unregisterSymbol(testId);
        }
    }
}
