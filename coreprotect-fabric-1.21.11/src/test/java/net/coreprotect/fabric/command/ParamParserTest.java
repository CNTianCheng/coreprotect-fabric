package net.coreprotect.fabric.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import net.coreprotect.fabric.database.Criteria;
import net.coreprotect.fabric.testsupport.TestSupport;
import net.coreprotect.fabric.util.TimeUtil;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link ParamParser} is the only gate between a player-typed string and a destructive query:
 * {@code t:}, {@code r:} and {@code u:} decide what a rollback/restore/purge touches, the
 * explicit-* flags tell the command whether the caller bounded the selection themselves, and an
 * illegal value has to fail the command instead of being silently coerced into "everything".
 */
class ParamParserTest {

    /** {@code CoreProtectConfig.Lookup.defaultTimeSeconds} default, used by the defaultTime path. */
    private static final long CONFIG_DEFAULT_TIME = 604800L;

    @BeforeAll
    static void installInstance() {
        // parse(raw, true) reads CoreProtectFabric.instance().config().lookup.defaultTimeSeconds
        TestSupport.installInstance();
    }

    private static ParamParser.ParseResult ok(String raw) {
        return ok(raw, false, false);
    }

    private static ParamParser.ParseResult ok(String raw, boolean defaultTime, boolean bareAsUser) {
        ParamParser.ParseResult result = ParamParser.parse(raw, defaultTime, bareAsUser);
        assertNull(result.errorKey(), () -> "unexpected error " + result.errorKey() + " for \"" + raw + "\"");
        assertNotNull(result.criteria());
        return result;
    }

    private static ParamParser.ParseResult error(String raw) {
        ParamParser.ParseResult result = ParamParser.parse(raw, false);
        assertNotNull(result.errorKey(), () -> "expected an error for \"" + raw + "\"");
        assertNull(result.criteria());
        assertFalse(result.explicitUser());
        assertFalse(result.explicitTime());
        assertFalse(result.explicitRadius());
        assertTrue(result.notices().isEmpty());
        return result;
    }

    @Test
    @DisplayName("no parameters: block action, page 1, no filters, nothing explicit")
    void defaults() {
        ParamParser.ParseResult result = ok(null);
        Criteria c = result.criteria();
        assertEquals("block", c.action);
        assertEquals(1, c.page);
        assertEquals(0L, c.time);
        assertEquals(0, c.radius);
        assertNull(c.user);
        assertNull(c.block);
        assertNull(c.exclude);
        assertNull(c.center);
        assertNull(c.world);
        assertFalse(result.explicitUser());
        assertFalse(result.explicitTime());
        assertFalse(result.explicitRadius());
        assertTrue(result.notices().isEmpty());
        assertEquals(1, ok("   ").criteria().page);
    }

    @Test
    @DisplayName("a bare number is the page; the last one wins")
    void bareNumberIsPage() {
        assertEquals(3, ok("3").criteria().page);
        assertEquals(7, ok("2 7").criteria().page);
    }

    @Test
    @DisplayName("t: sets the cutoff to now minus the duration and marks the time explicit")
    void tSetsCutoff() {
        ParamParser.ParseResult result = ok("t:2h");
        assertTrue(result.explicitTime());
        long expected = TimeUtil.now() - 7200L;
        assertTrue(Math.abs(result.criteria().time - expected) <= 2L,
                () -> "cutoff " + result.criteria().time + " is not within 2s of " + expected);

        assertEquals(TimeUtil.now() - 9000L, ok("t:2h30m").criteria().time, 2L);
        assertEquals(TimeUtil.now() - 90L, ok("t:90").criteria().time, 2L);
        assertEquals(TimeUtil.now() - 86400L, ok("t:1d").criteria().time, 2L);
        assertEquals(TimeUtil.now() - 604800L, ok("t:1w").criteria().time, 2L);
    }

    @Test
    @DisplayName("defaultTime pre-fills the cutoff but keeps the time non-explicit")
    void defaultTimeIsNotExplicit() {
        ParamParser.ParseResult result = ok(null, true, false);
        assertFalse(result.explicitTime());
        assertEquals(TimeUtil.now() - CONFIG_DEFAULT_TIME, result.criteria().time, 2L);

        // an explicit t: still overrides the pre-filled window and is reported as explicit
        ParamParser.ParseResult explicit = ok("t:1h", true, false);
        assertTrue(explicit.explicitTime());
        assertEquals(TimeUtil.now() - 3600L, explicit.criteria().time, 2L);
    }

    @Test
    @DisplayName("t:0, t: and t:abc are rejected - a zero window would mean 'everything'")
    void invalidTimeIsRejected() {
        assertEquals("coreprotect.error.invalid_time", error("t:0").errorKey());
        assertEquals("coreprotect.error.invalid_time", error("t:").errorKey());
        assertEquals("coreprotect.error.invalid_time", error("t:abc").errorKey());
        assertEquals("coreprotect.error.invalid_time", error("t:1x").errorKey());
        assertArrayEqualsArgs(new Object[]{"abc"}, error("t:abc").errorArgs());
    }

    @Test
    @DisplayName("r: sets the radius and marks it explicit")
    void radiusIsParsed() {
        ParamParser.ParseResult result = ok("r:10");
        assertEquals(10, result.criteria().radius);
        assertTrue(result.explicitRadius());
        assertTrue(result.notices().isEmpty());
        assertFalse(result.explicitTime());
        assertFalse(result.explicitUser());
    }

    @Test
    @DisplayName("an illegal radius is rejected, an oversized one is clamped and reported")
    void radiusIsValidatedAndClamped() {
        assertEquals("coreprotect.error.invalid_radius", error("r:abc").errorKey());
        assertEquals("coreprotect.error.invalid_radius", error("r:0").errorKey());
        assertEquals("coreprotect.error.invalid_radius", error("r:-5").errorKey());

        ParamParser.ParseResult clamped = ok("r:5000");
        assertEquals(ParamParser.MAX_RADIUS, clamped.criteria().radius);
        assertTrue(clamped.explicitRadius());
        assertEquals(1, clamped.notices().size());
        ParamParser.Notice notice = clamped.notices().get(0);
        assertEquals("coreprotect.notice.radius_clamped", notice.key());
        assertEquals(5000, notice.args()[0]);
        assertEquals(ParamParser.MAX_RADIUS, notice.args()[1]);
    }

    @Test
    @DisplayName("p: picks the page, is validated and clamped to the OFFSET bound")
    void pageIsParsedAndClamped() {
        assertEquals(2, ok("p:2").criteria().page);
        assertEquals("coreprotect.error.invalid_page", error("p:0").errorKey());
        assertEquals("coreprotect.error.invalid_page", error("p:abc").errorKey());

        ParamParser.ParseResult clamped = ok("p:5000");
        assertEquals(ParamParser.MAX_PAGE, clamped.criteria().page);
        assertEquals(1, clamped.notices().size());
        assertEquals("coreprotect.notice.page_clamped", clamped.notices().get(0).key());
        assertEquals(5000, clamped.notices().get(0).args()[0]);
        assertEquals(ParamParser.MAX_PAGE, clamped.notices().get(0).args()[1]);
    }

    @Test
    @DisplayName("u: keeps the name as typed and marks the user explicit")
    void userIsParsed() {
        ParamParser.ParseResult result = ok("u:Steve");
        assertEquals("Steve", result.criteria().user);
        assertTrue(result.explicitUser());
        assertFalse(result.explicitTime());
        assertFalse(result.explicitRadius());
    }

    @Test
    @DisplayName("a: is lower-cased so a:#TNT and a:#tnt select the same rows")
    void actionIsLowerCased() {
        assertEquals("container", ok("a:CONTAINER").criteria().action);
        assertEquals("#tnt", ok("a:#TNT").criteria().action);
        assertEquals("-block", ok("a:-Block").criteria().action);
    }

    @Test
    @DisplayName("b: and e: are lower-cased and stored verbatim otherwise")
    void blockAndExcludeAreParsed() {
        assertEquals("minecraft:stone", ok("b:Minecraft:Stone").criteria().block);
        assertEquals("#fire", ok("e:#Fire").criteria().exclude);
    }

    @Test
    @DisplayName("the keys are case-insensitive")
    void keysAreCaseInsensitive() {
        ParamParser.ParseResult result = ok("U:Alex T:1H R:4 P:2 B:stone E:#FIRE A:container");
        Criteria c = result.criteria();
        assertEquals("Alex", c.user);
        assertEquals(3600L, TimeUtil.now() - c.time, 2L);
        assertEquals(4, c.radius);
        assertEquals(2, c.page);
        assertEquals("stone", c.block);
        assertEquals("#fire", c.exclude);
        assertEquals("container", c.action);
        assertTrue(result.explicitUser());
        assertTrue(result.explicitTime());
        assertTrue(result.explicitRadius());
    }

    @Test
    @DisplayName("an unknown key or a non-numeric bare token fails the whole parse")
    void unknownParameterIsRejected() {
        assertEquals("coreprotect.error.invalid_param", error("x:1").errorKey());
        assertEquals("coreprotect.error.invalid_param", error("foo").errorKey());
        assertEquals("coreprotect.error.invalid_param", error(":").errorKey());
        assertArrayEqualsArgs(new Object[]{"x:1"}, error("x:1").errorArgs());
        // a valid prefix followed by a broken token still fails (nothing is half applied)
        assertEquals("coreprotect.error.invalid_param", error("u:Alex nope").errorKey());
    }

    @Test
    @DisplayName("bareAsUser turns a colon-less token into the player name, numeric tokens stay pages")
    void bareAsUserIsUser() {
        ParamParser.ParseResult result = ok("Steve", false, true);
        assertEquals("Steve", result.criteria().user);
        assertTrue(result.explicitUser());

        ParamParser.ParseResult numeric = ok("5", false, true);
        assertEquals(5, numeric.criteria().page);
        assertNull(numeric.criteria().user);
        assertFalse(numeric.explicitUser());
    }

    @Test
    @DisplayName("a realistic mixed parameter string fills every field")
    void mixedParameters() {
        ParamParser.ParseResult result = ok("u:Alice t:1d2h r:8 a:-block b:diamond e:#fire p:3");
        Criteria c = result.criteria();
        assertEquals("Alice", c.user);
        assertEquals(TimeUtil.now() - 93600L, c.time, 2L);
        assertEquals(8, c.radius);
        assertEquals("-block", c.action);
        assertEquals("diamond", c.block);
        assertEquals("#fire", c.exclude);
        assertEquals(3, c.page);
        assertTrue(result.explicitUser());
        assertTrue(result.explicitTime());
        assertTrue(result.explicitRadius());
        assertTrue(result.notices().isEmpty());
    }

    @Test
    @DisplayName("notices are only produced when a value had to be adjusted")
    void noticesOnlyWhenAdjusted() {
        List<ParamParser.Notice> notices = ok("r:10 p:2").notices();
        assertTrue(notices.isEmpty());
        assertEquals(2, ok("r:5000 p:5000").notices().size());
    }

    private static void assertArrayEqualsArgs(Object[] expected, Object[] actual) {
        assertNotNull(actual);
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i]);
        }
    }
}
