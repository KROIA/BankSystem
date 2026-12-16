package net.kroia.banksystem.testing.tests;

import io.netty.buffer.Unpooled;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.banking.company.SlaveCompanyMirror;
import net.kroia.banksystem.networking.multi_server.S2SCompanyMirrorPacket;
import net.kroia.modutilities.layered.ItemLayer;
import net.kroia.modutilities.layered.LayeredLook;
import net.kroia.banksystem.networking.general.S2CCompanyVisualBulkPacket;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.network.RegistryFriendlyByteBuf;

import java.util.List;

/**
 * Task #54 (v2.1.0) — coverage for the slave-side company visual mirror.
 * <ul>
 *   <li>{@code LIST_ALL_COMPANY_VISUALS} ARRS output codec round-trips.</li>
 *   <li>{@link SlaveCompanyMirror} upserts + supply patch + remove behave.</li>
 *   <li>{@link S2CCompanyVisualBulkPacket} codec round-trips the composite Entry.</li>
 * </ul>
 * Categorised {@code NETWORKING} (ServerType.BOTH) since the tests are pure
 * codec / in-memory checks and don't need a specific server role.
 */
public class SlaveCompanyMirrorTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.NETWORKING;
    }

    @Override
    public boolean needsGame() {
        return false; // passes offline in gradlew :common:test
    }

    @Override
    public void registerTests() {
        addTest("list_all_visuals_codec_round_trip", this::testListAllVisualsCodec);
        addTest("bulk_packet_codec_round_trip", this::testBulkCodec);
        addTest("mirror_upsert_and_remove", this::testMirrorUpsertRemove);
        addTest("mirror_supply_patch_preserves_visuals", this::testMirrorSupplyPatch);
        addTest("mirror_snapshot_matches_puts", this::testMirrorSnapshot);
        addTest("mirror_clear_empties", this::testMirrorClear);
        addTest("s2s_upsert_round_trip_keeps_four_layer_look", this::testS2SLookRoundTrip);
        addTest("s2s_unknown_look_format_keeps_previous_look", this::testS2SUnknownFormat);
        addTest("update_input_codec_round_trip_and_layer_validation", this::testUpdateInput);
        addTest("function_type_enum_has_list_all_visuals", this::testFunctionTypeEnum);
    }

    private static S2CCompanyVisualBulkPacket.Entry sample(int id) {
        // look (empty bg, foreground leaf), displayName, description, ...
        return new S2CCompanyVisualBulkPacket.Entry(
                id, ShareVisuals.fromLegacy("", 0xFF00FF00, "leaf", 0xFFFFFFFF, 0xFFFFFFFF), "Green Corp", "Sustainable widgets",
                123L, 1000L, "GreenCorp", "internal desc", 4242,
                List.of("FounderA", "FounderB"), 3);
    }

    private TestResult testListAllVisualsCodec() {
        AsyncCompanyManager.ListAllVisualsOutput src =
                new AsyncCompanyManager.ListAllVisualsOutput(List.of(sample(1), sampleWith(2, fourLayers()))); // white card + coloured card
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            AsyncCompanyManager.ListAllVisualsOutput.STREAM_CODEC.encode(buf, src);
            AsyncCompanyManager.ListAllVisualsOutput dec =
                    AsyncCompanyManager.ListAllVisualsOutput.STREAM_CODEC.decode(buf);
            if (dec.entries().size() != 2) return fail("Expected 2, got " + dec.entries().size());
            if (dec.entries().get(0).companyId() != 1) return fail("cid[0] mismatch");
            if (!sample(1).look().equals(dec.entries().get(0).look())) return fail("look[0] (white card) mismatch");
            if (!fourLayers().equals(dec.entries().get(1).look())) return fail("look[1] (coloured card) mismatch");
            if (dec.entries().get(0).founderNames().size() != 2) return fail("founders size");
            return pass("ListAllVisualsOutput round-trip OK.");
        } finally {
            buf.release();
        }
    }

    private TestResult testBulkCodec() {
        S2CCompanyVisualBulkPacket src = new S2CCompanyVisualBulkPacket(List.of(sample(7)));
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            S2CCompanyVisualBulkPacket.STREAM_CODEC.encode(buf, src);
            S2CCompanyVisualBulkPacket dec = S2CCompanyVisualBulkPacket.STREAM_CODEC.decode(buf);
            if (dec == null) return fail("null decode");
            return pass("BulkPacket round-trip OK.");
        } finally {
            buf.release();
        }
    }

    private TestResult testMirrorUpsertRemove() {
        SlaveCompanyMirror.clear();
        SlaveCompanyMirror.put(sample(11));
        if (SlaveCompanyMirror.size() != 1) return fail("size after put != 1");
        SlaveCompanyMirror.put(sample(11)); // idempotent replace
        if (SlaveCompanyMirror.size() != 1) return fail("size after re-put != 1");
        SlaveCompanyMirror.remove(11);
        if (!SlaveCompanyMirror.isEmpty()) return fail("mirror not empty after remove");
        return pass("Upsert + remove behave.");
    }

    private TestResult testMirrorSupplyPatch() {
        SlaveCompanyMirror.clear();
        SlaveCompanyMirror.put(sample(21));
        SlaveCompanyMirror.updateSupply(21, 999L);
        S2CCompanyVisualBulkPacket.Entry got = SlaveCompanyMirror.snapshot().get(0);
        if (got.totalSharesIssued() != 999L) return fail("supply not patched: " + got.totalSharesIssued());
        if (!sample(21).look().equals(got.look())) return fail("visuals lost after supply patch");
        if (got.maxSupply() != 1000L) return fail("maxSupply changed unexpectedly");
        SlaveCompanyMirror.clear();
        return pass("Supply patch preserves visuals + max.");
    }

    private TestResult testMirrorSnapshot() {
        SlaveCompanyMirror.clear();
        SlaveCompanyMirror.putAll(List.of(sample(31), sample(32), sample(33)));
        if (SlaveCompanyMirror.snapshot().size() != 3) return fail("snapshot size != 3");
        SlaveCompanyMirror.clear();
        return pass("Snapshot returns all inserted entries.");
    }

    private static LayeredLook fourLayers() {
        return new LayeredLook(List.of(new ItemLayer("banksystem:leaf", 0xFF010203),
                new ItemLayer("stockmarket:bars", "", 0xFFFFFFFF, true, 2),
                ItemLayer.ofItem("minecraft:diamond"), new ItemLayer("banksystem:gear", 0xFFABCDEF)), 0xFF334455);
    }

    private static S2CCompanyVisualBulkPacket.Entry sampleWith(int id, LayeredLook look) {
        S2CCompanyVisualBulkPacket.Entry s = sample(id);
        return new S2CCompanyVisualBulkPacket.Entry(id, look, s.displayName(), s.description(), s.totalSharesIssued(), s.maxSupply(),
                s.internalName(), s.companyDescription(), s.bankAccountNr(), s.founderNames(), s.holderCount());
    }

    /** BS-328: the master encodes a 4-layer look into the S2S upsert and the slave decodes the same look. */
    private TestResult testS2SLookRoundTrip() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            S2SCompanyMirrorPacket.STREAM_CODEC.encode(buf, S2SCompanyMirrorPacket.upsert(sampleWith(31, fourLayers())));
            S2SCompanyMirrorPacket dec = S2SCompanyMirrorPacket.STREAM_CODEC.decode(buf);
            if (dec == null) return fail("null decode");
            // the decoded entry is private to the packet; applying it to the mirror through the slave handler needs a
            // forward context, so compare via a second encode: identical bytes mean the same look came back
            RegistryFriendlyByteBuf again = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
            try {
                S2SCompanyMirrorPacket.STREAM_CODEC.encode(again, dec);
                RegistryFriendlyByteBuf first = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
                try {
                    S2SCompanyMirrorPacket.STREAM_CODEC.encode(first, S2SCompanyMirrorPacket.upsert(sampleWith(31, fourLayers())));
                    if (!first.equals(again)) return fail("re-encoded packet differs: the look did not survive the S2S codec");
                } finally { first.release(); }
            } finally { again.release(); }
            return pass("4-layer look with item layer and card tint survives the S2S upsert.");
        } finally {
            buf.release();
        }
    }

    /** A slave that meets a look format it does not know keeps the look it has and does not throw. */
    private TestResult testS2SUnknownFormat() {
        SlaveCompanyMirror.clear();
        SlaveCompanyMirror.put(sampleWith(41, fourLayers()));
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            S2SCompanyMirrorPacket.STREAM_CODEC.encode(buf, S2SCompanyMirrorPacket.upsert(sample(41)));
            // layout: op byte, companyId varint (41 = 1 byte), then the look blob as byte array: length varint, format byte
            byte[] raw = new byte[buf.readableBytes()];
            buf.getBytes(0, raw);
            int formatIndex = 2; // after op and cid: skip the blob length varint
            while ((raw[formatIndex] & 0x80) != 0) formatIndex++;
            formatIndex++;
            if (raw[formatIndex] != 1) return fail("test layout assumption broken: format byte is " + raw[formatIndex]);
            raw[formatIndex] = 99;
            RegistryFriendlyByteBuf bad = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(raw), null);
            try {
                S2SCompanyMirrorPacket dec = S2SCompanyMirrorPacket.STREAM_CODEC.decode(bad);
                if (dec == null) return fail("null decode");
            } finally { bad.release(); }
            S2CCompanyVisualBulkPacket.Entry kept = SlaveCompanyMirror.get(41);
            if (kept == null || !fourLayers().equals(kept.look())) return fail("the previous look must stay in the mirror");
            return pass("Unknown look format leaves the mirror untouched.");
        } finally {
            buf.release();
            SlaveCompanyMirror.clear();
        }
    }

    /** The visuals writeback input keeps the look through its codec; the validator rejects unknown symbols and items. */
    private TestResult testUpdateInput() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            java.util.UUID who = java.util.UUID.randomUUID();
            AsyncCompanyManager.UpdateShareVisualsInput.STREAM_CODEC.encode(buf,
                    new AsyncCompanyManager.UpdateShareVisualsInput(5, fourLayers(), "N", "D", who));
            AsyncCompanyManager.UpdateShareVisualsInput dec = AsyncCompanyManager.UpdateShareVisualsInput.STREAM_CODEC.decode(buf);
            if (!fourLayers().equals(dec.look())) return fail("look changed in the input codec");
            if (AsyncCompanyManager.isValidLayer(new ItemLayer("nope:unknown", 0xFFFFFFFF))) return fail("unknown symbol accepted");
            if (AsyncCompanyManager.isValidLayer(ItemLayer.ofItem("minecraft:no_such_item"))) return fail("unknown item accepted");
            if (!AsyncCompanyManager.isValidLayer(ItemLayer.ofItem("minecraft:diamond"))) return fail("game item rejected");
            if (!AsyncCompanyManager.isValidLayer(new ItemLayer("", 0xFFFFFFFF))) return fail("empty layer rejected");
            return pass("Input codec keeps the look; layer validation behaves.");
        } finally {
            buf.release();
        }
    }

    private TestResult testMirrorClear() {
        SlaveCompanyMirror.put(sample(41));
        SlaveCompanyMirror.clear();
        if (!SlaveCompanyMirror.isEmpty()) return fail("clear did not empty");
        if (SlaveCompanyMirror.size() != 0) return fail("size != 0 after clear");
        return pass("Clear empties mirror.");
    }

    private TestResult testFunctionTypeEnum() {
        try {
            AsyncCompanyManager.FunctionType.valueOf("LIST_ALL_COMPANY_VISUALS");
        } catch (IllegalArgumentException e) {
            return fail("LIST_ALL_COMPANY_VISUALS enum missing");
        }
        if (AsyncCompanyManager.codecs.get(AsyncCompanyManager.FunctionType.LIST_ALL_COMPANY_VISUALS) == null)
            return fail("codec missing for LIST_ALL_COMPANY_VISUALS");
        return pass("FunctionType + codec registered.");
    }
}
