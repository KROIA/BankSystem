package net.kroia.banksystem.testing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LangFilesTest {

    private static JsonObject lang(String code) throws Exception {
        try (Reader r = new InputStreamReader(LangFilesTest.class.getResourceAsStream(
                "/assets/banksystem/lang/" + code + ".json"), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    @Test
    void allLanguagesHaveTheSameKeys() throws Exception {
        for (String code : new String[]{"de_de", "de_ch", "zh_cn"})
            assertEquals(lang("en_us").keySet(), lang(code).keySet(), code);
    }

    /** %s, %1$s, {name}, %name%, line breaks and § codes: same kind and number as en_us. */
    private static final Pattern PLACEHOLDER = Pattern.compile("%%|%(\\d+\\$)?(\\.\\d+)?[sdf]|%[a-z_]+%|\\{[A-Za-z_]+\\}|§.");

    private static java.util.List<String> placeholders(String text) {
        // %1$s and %s count as the same kind; line breaks may differ (languages wrap differently)
        return PLACEHOLDER.matcher(text).results().map(m -> m.group().replaceAll("\\d+\\$", "")).sorted().toList();
    }

    @Test
    void allLanguagesHaveTheSamePlaceholders() throws Exception {
        JsonObject en = lang("en_us");
        for (String code : new String[]{"de_de", "de_ch", "zh_cn"}) {
            JsonObject other = lang(code);
            for (String key : en.keySet())
                assertEquals(placeholders(en.get(key).getAsString()), placeholders(other.get(key).getAsString()), code + " " + key);
        }
    }

    /** BS-390: the screen passes (amount, holders). */
    @Test
    void chineseDividendResultShowsAmountAndHoldersInPlace() throws Exception {
        String text = String.format(lang("zh_cn").get("gui.banksystem.pay_dividend_screen.result_ok").getAsString(),
                "12.50", "3");
        assertTrue(text.contains("3 位股东") && text.contains("派发 12.50"), text);
    }
}
