package net.coreprotect.fabric.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.coreprotect.fabric.testsupport.TestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link Translator} without a mod container: the language maps are injected directly, so the
 * resolution chain (locale -> language -> configured default -> en_us), the placeholder formatting
 * and the missing-key fallback are testable on the JVM.
 */
class TranslatorTest {

    private static Translator translator(String defaultLanguage, Map<String, Map<String, String>> languages) {
        Translator translator = new Translator();
        languageMap(translator).putAll(languages);
        TestSupport.set(translator, "defaultLanguage", defaultLanguage);
        return translator;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> languageMap(Translator translator) {
        return (Map<String, Map<String, String>>) TestSupport.get(translator, "languages");
    }

    private static Map<String, String> map(String... keyValuePairs) {
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i + 1 < keyValuePairs.length; i += 2) {
            out.put(keyValuePairs[i], keyValuePairs[i + 1]);
        }
        return out;
    }

    @Test
    @DisplayName("placeholders are replaced with the given arguments")
    void placeholdersAreReplaced() {
        Translator t = translator("en_us", Map.of("en_us",
                map("greet", "Hello {0}, you changed {1} blocks")));
        assertEquals("Hello Steve, you changed 5 blocks", t.get("greet", "Steve", 5));
    }

    @Test
    @DisplayName("without arguments the raw pattern is returned (no MessageFormat pass)")
    void withoutArgumentsThePatternIsRaw() {
        Translator t = translator("en_us", Map.of("en_us", map("greet", "Hello {0}")));
        assertEquals("Hello {0}", t.get("greet"));
    }

    @Test
    @DisplayName("a key missing in the requested language falls back to the default language file")
    void fallsBackToTheDefaultLanguage() {
        Translator t = translator("de_de", Map.of(
                "en_us", map("only.en", "English text"),
                "de_de", map("greet", "Hallo {0}")));

        assertEquals("English text", t.get("only.en"));
        assertEquals("Hallo Steve", t.get("greet", "Steve"));
        assertEquals("de_de", t.defaultLanguage());
    }

    @Test
    @DisplayName("a regional locale falls back to its base language before the default")
    void regionalLocaleFallsBackToBaseLanguage() {
        Translator t = translator("zh_cn", Map.of(
                "en_us", map("only.en", "English text"),
                "zh", map("base.only", "只有中文")));

        assertEquals("只有中文", t.get("base.only"));
        assertEquals("English text", t.get("only.en"));
    }

    @Test
    @DisplayName("a key nobody has is reported as the key itself")
    void missingKeyReturnsTheKey() {
        Translator t = translator("en_us", Map.of("en_us", map("greet", "Hello")));
        assertEquals("coreprotect.this.key.does.not.exist", t.get("coreprotect.this.key.does.not.exist"));
        assertEquals("coreprotect.this.key.does.not.exist", t.get("coreprotect.this.key.does.not.exist", "arg"));
    }

    @Test
    @DisplayName("an apostrophe in a translation does not swallow the placeholder")
    void apostrophesDoNotBreakFormatting() {
        Translator t = translator("en_us", Map.of("en_us",
                map("done", "player's {0} change was undone", "it", "it''s {0} o''clock")));

        assertEquals("player's Steve change was undone", t.get("done", "Steve"));
        assertEquals("it's 5 o'clock", t.get("it", 5));
    }

    @Test
    @DisplayName("non-ASCII keys and values work unchanged")
    void nonAsciiKeysWork() {
        Translator t = translator("zh_cn", Map.of("zh_cn",
                map("核心.问候", "你好，{0}", "核心.仅中文", "只有中文")));

        assertEquals("你好，史蒂夫", t.get("核心.问候", "史蒂夫"));
        assertEquals("只有中文", t.get("核心.仅中文"));
    }

    @Test
    @DisplayName("a pattern that cannot be formatted falls back to the en_us text")
    void brokenPatternFallsBackToEnglish() {
        Translator t = translator("de_de", Map.of(
                "de_de", map("greet", "Hallo {0"),
                "en_us", map("greet", "Hello {0}")));

        assertEquals("Hello Steve", t.get("greet", "Steve"));
    }

    @Test
    @DisplayName("a broken pattern without an English replacement is returned as stored")
    void brokenPatternWithoutEnglishTextIsReturned() {
        Translator t = translator("de_de", Map.of("de_de", map("kaputt", "Kaputt {0")));
        assertEquals("Kaputt {0", t.get("kaputt", "x"));
    }

    @Test
    @DisplayName("available languages and the per-name language cache")
    void availableLanguagesAndUserCache() {
        Translator t = translator("en_us", Map.of("en_us", map("a", "A"), "de_de", map("a", "A")));
        @SuppressWarnings("unchecked")
        List<String> available = (List<String>) TestSupport.get(t, "available");
        available.addAll(List.of("de_de", "en_us"));

        assertTrue(t.isAvailable("de_de"));
        assertFalse(t.isAvailable("fr_fr"));
        assertEquals(List.of("de_de", "en_us"), t.available());

        assertNull(t.cachedUserLanguage("Steve"));
        assertNull(t.cachedUserLanguage(null));
        t.cacheUserLanguage("Steve", "de_de");
        assertEquals("de_de", t.cachedUserLanguage("Steve"));
        t.cacheUserLanguage("Steve", null);
        assertNull(t.cachedUserLanguage("Steve"));
        t.cacheUserLanguage(null, "de_de"); // must not throw
    }
}
