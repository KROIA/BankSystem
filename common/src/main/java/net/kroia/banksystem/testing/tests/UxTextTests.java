package net.kroia.banksystem.testing.tests;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.TimeFormat;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** BS-389: date and time forms, and a readable name for every ledger type and actor in all four languages. Offline. */
public class UxTextTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.GUI;
    }

    @Override
    public boolean needsGame() {
        return false;
    }

    @Override
    public void registerTests() {
        addTest("audit_names_in_all_languages", this::auditNames);
        addTest("time_formats", this::timeFormats);
        addTest("german_texts_use_ss_and_firma", this::germanTextsWording);
    }

    private TestResult auditNames() {
        List<String> missing = new ArrayList<>();
        for (String lang : new String[]{"en_us", "de_de", "de_ch", "zh_cn"}) {
            JsonObject json;
            try (InputStream in = UxTextTests.class.getResourceAsStream("/assets/banksystem/lang/" + lang + ".json")) {
                json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (Exception e) {
                return fail("cannot read " + lang + ": " + e);
            }
            List<String> keys = new ArrayList<>();
            for (LedgerType type : LedgerType.values()) keys.add(type.translationKey());
            for (LedgerActor.Source source : LedgerActor.Source.values())
                keys.add("gui.banksystem.audit_screen.actor." + source.name().toLowerCase(Locale.ROOT));
            for (String key : keys)
                if (!json.has(key) || json.get(key).getAsString().isBlank()) missing.add(lang + ": " + key);
        }
        return assertTrue("names missing: " + missing, missing.isEmpty());
    }

    /** German texts are written with "ss", never with the sharp s, and a company is a "Firma", never an "Unternehmen". */
    private TestResult germanTextsWording() {
        List<String> wrong = new ArrayList<>();
        for (String lang : new String[]{"de_de", "de_ch"}) {
            try (InputStream in = UxTextTests.class.getResourceAsStream("/assets/banksystem/lang/" + lang + ".json")) {
                JsonObject json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (String key : json.keySet())
                    if (json.get(key).getAsString().matches("(?is).*([\\u00df\\u1e9e]|unternehme).*")) wrong.add(lang + ": " + key);
            } catch (Exception e) {
                return fail("cannot read " + lang + ": " + e);
            }
        }
        return assertTrue("texts with a sharp s or \"Unternehmen\": " + wrong, wrong.isEmpty());
    }

    private TestResult timeFormats() {
        long t = LocalDateTime.of(2026, 12, 27, 13, 49, 7).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        String got = String.join("|",
                TimeFormat.formatTimestamp(t),
                TimeFormat.formatTimestampSeconds(t),
                String.join(" ", TimeFormat.axisLabels(t, Long.MIN_VALUE, false)),
                String.join(" ", TimeFormat.axisLabels(t, t - 60_000, false)),
                String.join(" ", TimeFormat.axisLabels(t, t - 86_400_000L, false)),
                String.join(" ", TimeFormat.axisLabels(t, Long.MIN_VALUE, true)),
                TimeFormat.formatTickDuration(20L * (86_400 + 2 * 3_600 + 5 * 60)));
        return assertEquals("date, time and span forms",
                "2026-12-27 13:49|2026-12-27 13:49:07|27.12. 13:49|13:49|27.12. 13:49|13:49|1d 2h", got);
    }
}
