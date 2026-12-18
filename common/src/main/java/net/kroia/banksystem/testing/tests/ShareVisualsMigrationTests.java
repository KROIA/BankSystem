package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.layered.ItemLayer;
import net.kroia.modutilities.layered.LayeredLook;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;

import java.util.List;

/** BS-328: old two-layer share visuals in saved NBT convert losslessly to the layered look; the new form round trips. */
public class ShareVisualsMigrationTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.COMPANY;
    }

    @Override
    public boolean needsGame() {
        return false;
    }

    @Override
    public void registerTests() {
        addTest("two_layer_nbt_becomes_layers_1_and_2", this::twoLayer);
        addTest("empty_background_keeps_foreground_slot", this::emptyBackground);
        addTest("legacy_single_layer_and_zero_alpha_base_tint", this::legacySingle);
        addTest("new_form_round_trip_and_wins_over_old_keys", this::roundTrip);
        addTest("api_views_strip_namespace", this::views);
    }

    private static CompoundTag oldTag(String bg, int bgTint, String fg, int fgTint, int base) {
        CompoundTag t = new CompoundTag();
        t.putString("bgSymbolId", bg);
        t.putInt("bgTint", bgTint);
        t.putString("fgSymbolId", fg);
        t.putInt("fgTint", fgTint);
        t.putInt("baseTint", base);
        t.putString("displayName", "Acme");
        t.putString("description", "desc");
        return t;
    }

    private TestResult twoLayer() {
        ShareVisuals v = ShareVisuals.load(oldTag("leaf", 0xFF112233, "gear", 0xFF445566, 0xFF778899));
        List<ItemLayer> l = v.getLook().layers();
        if (l.size() != 2) return fail("expected 2 layers, got " + l.size());
        if (!l.get(0).equals(new ItemLayer("banksystem:leaf", 0xFF112233))) return fail("layer 1 wrong: " + l.get(0));
        if (!l.get(1).equals(new ItemLayer("banksystem:gear", "", 0xFF445566, true, ItemLayer.SLOT_CENTER))) return fail("layer 2 wrong: " + l.get(1));
        if (v.getLook().cardTint() != 0xFF778899) return fail("card tint wrong");
        if (!"Acme".equals(v.getDisplayName()) || !"desc".equals(v.getDescription())) return fail("name/description lost");
        return pass("bg/fg/baseTint became layers 1/2 + card tint.");
    }

    private TestResult emptyBackground() {
        ShareVisuals v = ShareVisuals.load(oldTag("", 0xFFFFFFFF, "gear", 0xFF445566, 0xFFFFFFFF));
        List<ItemLayer> l = v.getLook().layers();
        if (l.size() != 2 || !l.get(0).isEmpty()) return fail("empty bg must stay a placeholder layer");
        if (!l.get(1).small() || l.get(1).slot() != ItemLayer.SLOT_CENTER) return fail("fg must stay half size and centered");
        ShareVisuals none = ShareVisuals.load(oldTag("", 0xFFFFFFFF, "", 0xFFFFFFFF, 0xFFFFFFFF));
        if (!none.getLook().layers().isEmpty()) return fail("two empty layers must give no layers");
        return pass("placeholder keeps the foreground position.");
    }

    private TestResult legacySingle() {
        CompoundTag t = new CompoundTag();
        t.putString("iconPresetId", "star");
        t.putInt("tint", 0xFF0000FF);
        t.putInt("baseTint", 0x00123456); // zero alpha means "no tint": stored opaque
        ShareVisuals v = ShareVisuals.load(t);
        List<ItemLayer> l = v.getLook().layers();
        if (l.size() != 2 || !l.get(0).isEmpty() || !"banksystem:star".equals(l.get(1).symbol())) return fail("legacy icon must be layer 2");
        if (l.get(1).tint() != 0xFF0000FF) return fail("legacy tint lost");
        if (v.getLook().cardTint() != 0xFF123456) return fail("zero-alpha base tint must become opaque: " + Integer.toHexString(v.getLook().cardTint()));
        return pass("legacy single layer converted.");
    }

    private TestResult roundTrip() {
        LayeredLook look = new LayeredLook(List.of(
                new ItemLayer("banksystem:leaf", 0xFF010203),
                new ItemLayer("stockmarket:bars", "", 0xFFFFFFFF, true, 2),
                ItemLayer.ofItem("minecraft:diamond").withRotation(10, 20, 30),
                new ItemLayer("banksystem:gear", 0xFFABCDEF)), 0xFF334455);
        CompoundTag t = new CompoundTag();
        new ShareVisuals(look, "N", "D").save(t);
        if (t.contains("bgSymbolId") || t.contains("baseTint")) return fail("old keys must not be written");
        ShareVisuals back = ShareVisuals.load(t);
        if (!look.equals(back.getLook())) return fail("look changed by save/load: " + back.getLook());
        // new key wins when an old save carries both
        t.putString("bgSymbolId", "leaf");
        if (!look.equals(ShareVisuals.load(t).getLook())) return fail("look key must win over old keys");
        // untinted card: plain list form
        CompoundTag t2 = new CompoundTag();
        new ShareVisuals(new LayeredLook(List.of(new ItemLayer("banksystem:leaf", 0xFFFFFFFF))), "", "").save(t2);
        if (t2.get("look") instanceof CompoundTag) return fail("untinted look must be stored as the plain list");
        return pass("4-layer look with item layer, rotation and card tint round trips.");
    }

    private TestResult views() {
        ShareVisuals v = new ShareVisuals(new LayeredLook(List.of(new ItemLayer("banksystem:leaf", 0xFF010203),
                ItemLayer.ofItem("minecraft:diamond"))), "", "");
        if (!"leaf".equals(v.getBgLayer().symbolId()) || v.getBgLayer().tint() != 0xFF010203) return fail("bg view wrong");
        if (!v.getFgLayer().symbolId().isEmpty()) return fail("an item layer has no symbol id in the view");
        if (!ShareVisuals.EMPTY.getFgLayer().symbolId().isEmpty()) return fail("missing layer must give the empty view");
        return pass("bg/fg views strip the namespace.");
    }
}
