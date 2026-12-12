package net.coreprotect.fabric.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link TimeUtil#parseSeconds(String)} is what {@code t:} is parsed with, and every rollout window
 * and purge cutoff depends on it: a duration that silently parses to the wrong number of seconds
 * deletes the wrong rows.
 */
class TimeUtilTest {

    @Test
    @DisplayName("a plain number is a number of seconds")
    void plainNumberIsSeconds() {
        assertEquals(90L, TimeUtil.parseSeconds("90"));
        assertEquals(0L, TimeUtil.parseSeconds("0"));
        assertEquals(123456789L, TimeUtil.parseSeconds("123456789"));
    }

    @Test
    @DisplayName("single units: s, m, h, d, w")
    void singleUnits() {
        assertEquals(30L, TimeUtil.parseSeconds("30s"));
        assertEquals(300L, TimeUtil.parseSeconds("5m"));
        assertEquals(7200L, TimeUtil.parseSeconds("2h"));
        assertEquals(86400L, TimeUtil.parseSeconds("1d"));
        assertEquals(604800L, TimeUtil.parseSeconds("1w"));
    }

    @Test
    @DisplayName("several units add up")
    void severalUnitsAddUp() {
        assertEquals(9000L, TimeUtil.parseSeconds("2h30m"));
        assertEquals(604800L + 172800L + 10800L + 240L + 5L, TimeUtil.parseSeconds("1w2d3h4m5s"));
    }

    @Test
    @DisplayName("the unit letters are case-insensitive and surrounding blanks are ignored")
    void caseAndWhitespaceAreIgnored() {
        assertEquals(7200L, TimeUtil.parseSeconds("2H"));
        assertEquals(9000L, TimeUtil.parseSeconds("  2h30M  "));
    }

    @Test
    @DisplayName("null, empty and nonsense input is rejected instead of becoming 0")
    void invalidInputIsNull() {
        assertNull(TimeUtil.parseSeconds(null));
        assertNull(TimeUtil.parseSeconds(""));
        assertNull(TimeUtil.parseSeconds("   "));
        assertNull(TimeUtil.parseSeconds("abc"));
        assertNull(TimeUtil.parseSeconds("h"));
        assertNull(TimeUtil.parseSeconds("1x"));
        assertNull(TimeUtil.parseSeconds("2h30"));
        assertNull(TimeUtil.parseSeconds("-5"));
        assertNull(TimeUtil.parseSeconds("1.5h"));
    }

    @Test
    @DisplayName("an overflowing duration is rejected instead of wrapping into a negative value")
    void overflowIsRejected() {
        assertNull(TimeUtil.parseSeconds("99999999999999999w"));
        assertNull(TimeUtil.parseSeconds("9223372036854775807w"));
        assertNull(TimeUtil.parseSeconds("9223372036854775807m"));
    }

    @Test
    @DisplayName("now() is the current unix time in seconds")
    void nowIsUnixSeconds() {
        long before = System.currentTimeMillis() / 1000L;
        long now = TimeUtil.now();
        long after = System.currentTimeMillis() / 1000L;
        assertTrue(now >= before && now <= after, () -> "now()=" + now + " not in [" + before + ", " + after + "]");
    }

    @Test
    @DisplayName("clock() renders an absolute timestamp")
    void clockRendersTimestamp() {
        String rendered = TimeUtil.clock(TimeUtil.now());
        assertTrue(rendered.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"), rendered);
    }
}
