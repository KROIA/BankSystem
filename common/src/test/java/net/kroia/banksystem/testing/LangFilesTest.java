package net.kroia.banksystem.testing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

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

    /** BS-390: the screen passes (amount, holders). */
    @Test
    void chineseDividendResultShowsAmountAndHoldersInPlace() throws Exception {
        String text = String.format(lang("zh_cn").get("gui.banksystem.pay_dividend_screen.result_ok").getAsString(),
                "12.50", "3");
        assertTrue(text.contains("3 位股东") && text.contains("派发 12.50"), text);
    }
}
