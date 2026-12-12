package net.coreprotect.fabric.util;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.coreprotect.fabric.testsupport.TestSupport;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.entity.SignText;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Sign payloads in {@link BlockStateUtil}.
 *
 * <p>Both faces are stored: the front as the primary face, the back under {@code other}. Storing only
 * the front lost the back side of every sign that was placed, edited or broken, and a legacy
 * plain-array payload (written before the two-face format existed) still has to be read as the front.
 */
class BlockStateUtilTest {

    @BeforeAll
    static void bootstrap() {
        TestSupport.bootstrap();
    }

    private static SignBlockEntity sign(String[] front, String[] back) {
        SignBlockEntity sign = new SignBlockEntity(new BlockPos(0, 64, 0), Blocks.OAK_SIGN.getDefaultState());
        setFace(sign, true, front);
        setFace(sign, false, back);
        return sign;
    }

    private static void setFace(SignBlockEntity sign, boolean front, String[] lines) {
        SignText text = front ? sign.getFrontText() : sign.getBackText();
        for (int i = 0; i < lines.length && i < 4; i++) {
            text = text.withMessage(i, Text.literal(lines[i] == null ? "" : lines[i]));
        }
        // setText() notifies a world this block entity does not have; the payload only reads the
        // stored text, so writing the field keeps the test headless.
        TestSupport.set(sign, front ? "frontText" : "backText", text);
    }

    private static String[] lines(String... values) {
        return values;
    }

    private static JsonObject payload(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static List<String> jsonLines(JsonObject payload, String key) {
        JsonElement element = payload.get(key);
        if (element == null || !element.isJsonArray()) return null;
        List<String> out = new ArrayList<>();
        for (JsonElement line : element.getAsJsonArray()) {
            out.add(line.getAsString());
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Serialization
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a block entity that is not a sign, or null, has no sign payload")
    void notASignHasNoPayload() {
        assertNull(BlockStateUtil.signTextToJson(null));
        ChestBlockEntity chest = new ChestBlockEntity(new BlockPos(1, 2, 3), Blocks.CHEST.getDefaultState());
        assertNull(BlockStateUtil.signTextToJson(chest));
    }

    @Test
    @DisplayName("a sign without any text stores nothing")
    void blankSignStoresNothing() {
        assertNull(BlockStateUtil.signTextToJson(sign(lines("", "", "", ""), lines("", "", "", ""))));
        assertNull(BlockStateUtil.signTextToJson(sign(lines(), lines())));
    }

    @Test
    @DisplayName("a front-only sign keeps the legacy plain-array format")
    void frontOnlySignUsesLegacyArray() {
        String json = BlockStateUtil.signTextToJson(sign(lines("Hello", "", "", ""), lines()));
        assertNotNull(json);
        assertTrue(json.startsWith("["), json);
        assertEquals(List.of("Hello", "", "", ""), BlockStateUtil.signLines(json));
        assertFalse(BlockStateUtil.signIsBack(json));
    }

    @Test
    @DisplayName("a two-faced sign stores the front, the back and the side marker")
    void twoFacedSignStoresBothFaces() {
        String json = BlockStateUtil.signTextToJson(sign(
                lines("Front line", "", "", ""),
                lines("Back line", "second", "", "")));
        assertNotNull(json);
        JsonObject payload = payload(json);
        assertEquals("front", payload.get("side").getAsString());
        assertEquals(List.of("Front line", "", "", ""), jsonLines(payload, "lines"));
        assertEquals(List.of("Back line", "second", "", ""), jsonLines(payload, "other"));
        assertEquals(List.of("Front line", "", "", ""), BlockStateUtil.signLines(json));
        assertFalse(BlockStateUtil.signIsBack(json));
    }

    @Test
    @DisplayName("a back-only sign becomes the primary face and is marked as the back")
    void backOnlySignBecomesPrimary() {
        String json = BlockStateUtil.signTextToJson(sign(lines(), lines("Back only", "", "", "")));
        assertNotNull(json);
        JsonObject payload = payload(json);
        assertEquals("back", payload.get("side").getAsString());
        assertEquals(List.of("Back only", "", "", ""), jsonLines(payload, "lines"));
        assertEquals(List.of("", "", "", ""), jsonLines(payload, "other"));
        assertTrue(BlockStateUtil.signIsBack(json));
        assertEquals(List.of("Back only", "", "", ""), BlockStateUtil.signLines(json));
    }

    @Test
    @DisplayName("signLinesToJson stores the edited face and nothing when it stays blank")
    void signLinesToJson() {
        String front = BlockStateUtil.signLinesToJson(lines("a", "b", "c", "d"), true);
        assertEquals("front", payload(front).get("side").getAsString());
        assertEquals(List.of("a", "b", "c", "d"), BlockStateUtil.signLines(front));
        assertFalse(BlockStateUtil.signIsBack(front));

        String back = BlockStateUtil.signLinesToJson(lines("x", null, "", ""), false);
        assertEquals("back", payload(back).get("side").getAsString());
        assertEquals(List.of("x", "", "", ""), BlockStateUtil.signLines(back));
        assertTrue(BlockStateUtil.signIsBack(back));

        assertNull(BlockStateUtil.signLinesToJson(null, true));
        assertNull(BlockStateUtil.signLinesToJson(lines("", " ", "", ""), true));
        assertNull(BlockStateUtil.signLinesToJson(lines(null, null, null, null), false));
    }

    // ------------------------------------------------------------------
    // Parsing
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a legacy plain array is read as the front face")
    void legacyArrayIsRead() {
        String json = "[\"a\",\"b\",\"c\",\"d\"]";
        assertEquals(List.of("a", "b", "c", "d"), BlockStateUtil.signLines(json));
        assertFalse(BlockStateUtil.signIsBack(json));
        assertFalse(BlockStateUtil.signIsBack(null));
        assertFalse(BlockStateUtil.signIsBack("{\"side\":\"front\",\"lines\":[\"a\"]}"));
        assertTrue(BlockStateUtil.signIsBack("{\"side\":\"back\",\"lines\":[\"a\"]}"));
    }

    @Test
    @DisplayName("unusable sign metadata is reported as null instead of throwing")
    void unusableMetadataIsNull() {
        assertNull(BlockStateUtil.signLines(null));
        assertNull(BlockStateUtil.signLines(""));
        assertNull(BlockStateUtil.signLines("   "));
        assertNull(BlockStateUtil.signLines("not json"));
        assertNull(BlockStateUtil.signLines("{}"));
        assertNull(BlockStateUtil.signLines("{\"side\":\"front\"}"));
        assertNull(BlockStateUtil.signLines("[[\"nested\"]]"));
    }

    @Test
    @DisplayName("replaceSignText() reads the payload and reports null when it cannot be applied")
    void replaceSignTextHandlesThePayload() {
        BlockPos pos = new BlockPos(0, 64, 0);
        String json = BlockStateUtil.signLinesToJson(lines("a", "b", "", ""), true);

        assertNull(BlockStateUtil.replaceSignText(null, pos, null));
        assertNull(BlockStateUtil.replaceSignText(null, pos, "   "));
        assertNull(BlockStateUtil.replaceSignText(null, pos, "not json"));
        // parsing succeeds but there is no world to apply it to: null, never an exception
        assertDoesNotThrow(() -> BlockStateUtil.replaceSignText(null, pos, json));
        assertNull(BlockStateUtil.replaceSignText(null, pos, json));
        assertDoesNotThrow(() -> BlockStateUtil.applySignText(null, pos, json));
    }

    // ------------------------------------------------------------------
    // Block states
    // ------------------------------------------------------------------

    @Test
    @DisplayName("a block state round trips through its string form")
    void blockStateRoundTrip() {
        String stone = BlockStateUtil.stringify(Blocks.STONE.getDefaultState());
        assertEquals("minecraft:stone", stone);
        String stairs = BlockStateUtil.stringify(Blocks.OAK_STAIRS.getDefaultState());
        assertNotNull(stairs);
        assertTrue(stairs.startsWith("minecraft:oak_stairs"), stairs);
        assertNull(BlockStateUtil.stringify(null));
    }

    @Test
    @DisplayName("parseOrNull() refuses to turn an unusable value into air")
    void parseOrNullRefusesBadValues() {
        assertNull(BlockStateUtil.parseOrNull(null, "minecraft:stone"));
        assertNull(BlockStateUtil.parseOrNull(null, null));
        assertNull(BlockStateUtil.parseOrNull(null, ""));
        // without a server registry nothing can be parsed, and the lenient variant falls back to air
        assertSame(Blocks.AIR.getDefaultState(), BlockStateUtil.parse(null, "minecraft:stone"));
        assertSame(Blocks.AIR.getDefaultState(), BlockStateUtil.parse(null, "not:a:block"));
    }

    @Test
    @DisplayName("displayName() only strips the vanilla namespace")
    void displayName() {
        assertEquals("stone", BlockStateUtil.displayName("minecraft:stone"));
        assertEquals("mod:block", BlockStateUtil.displayName("mod:block"));
        assertEquals("?", BlockStateUtil.displayName(null));
    }
}
