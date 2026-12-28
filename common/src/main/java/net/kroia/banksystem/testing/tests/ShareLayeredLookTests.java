package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.ShareSymbolStore;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.layered.LayeredLookRegistry;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.client.cache.ShareVisualCache;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.minecraft.item.custom.share.StampedShareItem;
import net.kroia.modutilities.layered.LayeredLook;
import net.minecraft.world.item.ItemStack;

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
        addTest("real_share_stack_never_carries_the_look_component", this::stackGuard);
        addTest("share_base_item_resolves_company_look_and_card", this::renderResolve);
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

    /** The look of a share comes from the company: the stack must not carry the component (it would win over the company look). */
    private TestResult stackGuard() {
        ItemStack stack = StampedShareItem.ofCompany(BankSystemItems.STAMPED_SHARE.get(), 7);
        if (stack.has(LayeredLookRegistry.COMPONENT.get())) return fail("a freshly stamped share carries the look component");
        LayeredLookRegistry.setLook(stack, new LayeredLook(List.of(new net.kroia.modutilities.layered.ItemLayer("banksystem:leaf", 0xFFFFFFFF))));
        if (!StampedShareItem.stripLook(stack)) return fail("stripLook did not report the removal");
        if (stack.has(LayeredLookRegistry.COMPONENT.get())) return fail("component still on the stack after stripLook");
        if (StampedShareItem.getCompanyId(stack) == null || StampedShareItem.getCompanyId(stack) != 7) return fail("stripLook changed the company id");
        if (StampedShareItem.stripLook(stack)) return fail("stripLook on a clean stack must report false");
        return pass("The component is removed from a share stack; the company id stays.");
    }

    /** Client side: the share is a layered base with the old 16x16 area; the resolvers give the company's look and the matching card. */
    private TestResult renderResolve() {
        if (!dev.architectury.platform.Platform.getEnvironment().equals(dev.architectury.utils.Env.CLIENT)) return pass("skipped: not client env");
        LayeredLookRegistry.BaseItem base = LayeredLookRegistry.getBase(BankSystemItems.STAMPED_SHARE.get());
        if (base == null) return fail("the share item is not registered as a layered base item");
        float[] c = base.canvas();
        if (c == null || c.length != 4 || c[0] != 8f / 32f || c[1] != 6f / 32f || c[2] != 24f / 32f || c[3] != 22f / 32f)
            return fail("the share must use the old 16x16 drawing area");
        int companyId = 9_000_001; // not a real company: only the client cache knows it
        LayeredLook look = ShareVisuals.fromLegacy("leaf", 0xFF112233, "gear", 0xFF445566, 0xFF778899);
        ShareVisualCache.put(companyId, new ShareVisuals(look, "Resolve Co", ""), 1L, 10L);
        ItemStack stamped = StampedShareItem.ofCompany(BankSystemItems.STAMPED_SHARE.get(), companyId);
        if (!look.equals(LayeredLookRegistry.resolveLook(stamped))) return fail("a stamped share must resolve to its company's look");
        ItemStack blank = new ItemStack(BankSystemItems.STAMPED_SHARE.get());
        if (!LayeredLookRegistry.resolveLook(blank).layers().isEmpty()) return fail("an unstamped share must resolve to the plain card");
        if (base.cardSpriteResolver() == null || base.cardSpriteResolver().apply(stamped).equals(base.cardSpriteResolver().apply(blank)))
            return fail("stamped and unstamped shares must use different cards");
        // the editor preview stack carries the component: its look wins, and it shows the stamped card
        ItemStack preview = new ItemStack(BankSystemItems.STAMPED_SHARE.get());
        LayeredLook edited = new LayeredLook(List.of(new net.kroia.modutilities.layered.ItemLayer("banksystem:star", 0xFFFFFFFF)), 0xFF000000);
        LayeredLookRegistry.setLook(preview, edited);
        if (!edited.equals(LayeredLookRegistry.resolveLook(preview))) return fail("a stack that carries a look must show that look (editor preview)");
        if (!base.cardSpriteResolver().apply(preview).equals(base.cardSpriteResolver().apply(stamped))) return fail("the preview must show the stamped card");
        // a card missing from the renderer's atlas is drawn with the missing texture (MU-212)
        for (ItemStack stack : List.of(blank, stamped)) {
            var card = base.cardSpriteResolver().apply(stack);
            var drawn = net.kroia.modutilities.layered.client.LayeredItemRenderer.sprite(card).contents().name();
            if (!card.equals(drawn)) return fail("share card " + card + " is drawn with " + drawn);
        }
        return pass("Share resolves company look, plain card, preview look and the right card.");
    }
}
