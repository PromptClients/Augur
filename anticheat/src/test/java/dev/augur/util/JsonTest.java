package dev.augur.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Random;
import org.junit.jupiter.api.Test;

class JsonTest {
    private static String fast(double v, int d) {
        StringBuilder sb = new StringBuilder();
        Json.appendNumber(sb, v, d);
        return sb.toString();
    }

    @Test
    void fixedPointMatchesFormatAwayFromHalves() {
        Random r = new Random(9);
        for (int i = 0; i < 200_000; i++) {
            int d = r.nextInt(7);
            double v = (r.nextDouble() - 0.5) * Math.pow(10, r.nextInt(8));
            // Skip values within a hair of a rounding boundary (binary vs decimal halves).
            double scaled = Math.abs(v) * Math.pow(10, d);
            if (Math.abs(scaled - Math.floor(scaled) - 0.5) < 1e-6) {
                continue;
            }
            String expected = new BigDecimal(v).setScale(d, RoundingMode.HALF_UP).toPlainString();
            if (expected.startsWith("-") && new BigDecimal(expected).signum() == 0) {
                expected = expected.substring(1);
            }
            assertEquals(expected, fast(v, d), "value " + v + " decimals " + d);
        }
    }

    @Test
    void edgeCases() {
        assertEquals("null", fast(Double.NaN, 2));
        assertEquals("0.000", fast(-0.0001, 3));
        assertEquals("3.050", fast(3.05, 3));
        assertEquals("12", fast(12.4, 0));
        assertEquals(String.format(Locale.ROOT, "%.2f", 1.0E12), fast(1.0E12, 2));
    }
}
