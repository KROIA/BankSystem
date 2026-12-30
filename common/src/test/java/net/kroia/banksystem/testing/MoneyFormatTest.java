package net.kroia.banksystem.testing;

import net.kroia.banksystem.util.MoneyFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MoneyFormatTest {

    @Test
    void inputBoxTextIsPlain() {
        assertEquals("1500.00", MoneyFormat.plain(150_000L));
        assertEquals("1234567.05", MoneyFormat.plain(123_456_705L));
    }

    @Test
    void parserAcceptsGroupingApostrophes() {
        assertEquals(150_000L, MoneyFormat.parseToRaw("1'500.00"));
        assertEquals(123_456_705L, MoneyFormat.parseToRaw(MoneyFormat.format(123_456_705L)));
    }
}
