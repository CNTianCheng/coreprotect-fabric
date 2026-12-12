package net.coreprotect.fabric.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.coreprotect.fabric.testsupport.TestSupport;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.text.Text;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * SNBT round trips of {@link ItemStackCodec}.
 *
 * <p>{@code encodeIdentity} deliberately drops the count (two stacks of the same item differ by
 * their components, not by their size) and {@code decode} restores a count of one, so a rollback
 * cannot turn a swapped enchanted sword into a stack of plain ones. The identity has to be stable,
 * otherwise every container access of an unchanged item would be logged as a change.
 */
class ItemStackCodecTest {

    private static RegistryWrapper.WrapperLookup registries;

    @BeforeAll
    static void setUp() {
        registries = TestSupport.registries();
    }

    @Test
    @DisplayName("a plain stack round trips to the same item")
    void plainStackRoundTrip() {
        String snbt = ItemStackCodec.encodeIdentity(new ItemStack(Items.STONE), registries);
        assertNotNull(snbt);
        assertTrue(snbt.contains("minecraft:stone"), snbt);

        ItemStack restored = ItemStackCodec.decode(snbt, registries);
        assertNotNull(restored);
        assertEquals(Items.STONE, restored.getItem());
        assertEquals(1, restored.getCount());
    }

    @Test
    @DisplayName("an empty or missing stack has no identity")
    void emptyStackHasNoIdentity() {
        assertNull(ItemStackCodec.encodeIdentity(null, registries));
        assertNull(ItemStackCodec.encodeIdentity(ItemStack.EMPTY, registries));
        assertNull(ItemStackCodec.encodeIdentity(new ItemStack(Items.STONE), null));
    }

    @Test
    @DisplayName("the count is not part of the identity, so a resize does not create a new one")
    void countIsNotPartOfIdentity() {
        ItemStack one = new ItemStack(Items.DIAMOND_SWORD);
        ItemStack many = one.copyWithCount(5);

        String identityOne = ItemStackCodec.encodeIdentity(one, registries);
        String identityMany = ItemStackCodec.encodeIdentity(many, registries);
        assertNotNull(identityOne);
        assertEquals(identityOne, identityMany);
        assertFalse(identityOne.contains("count"), identityOne);
    }

    @Test
    @DisplayName("data components travel with the identity (custom name, damage)")
    void componentsAreEncodedAndRestored() {
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.set(DataComponentTypes.CUSTOM_NAME, Text.literal("Excalibur"));
        sword.set(DataComponentTypes.DAMAGE, 7);

        String snbt = ItemStackCodec.encodeIdentity(sword, registries);
        assertNotNull(snbt);
        assertTrue(snbt.contains("minecraft:custom_name"), snbt);
        assertTrue(snbt.contains("Excalibur"), snbt);

        ItemStack restored = ItemStackCodec.decode(snbt, registries);
        assertNotNull(restored);
        assertEquals(Items.DIAMOND_SWORD, restored.getItem());
        assertEquals("Excalibur", restored.get(DataComponentTypes.CUSTOM_NAME).getString());
        assertEquals(7, restored.get(DataComponentTypes.DAMAGE));
    }

    @Test
    @DisplayName("two stacks that differ only by a component have different identities")
    void differentComponentsGiveDifferentIdentities() {
        ItemStack plain = new ItemStack(Items.IRON_SWORD);
        ItemStack named = new ItemStack(Items.IRON_SWORD);
        named.set(DataComponentTypes.CUSTOM_NAME, Text.literal("The Pointy One"));

        assertNotEquals(ItemStackCodec.encodeIdentity(plain, registries),
                ItemStackCodec.encodeIdentity(named, registries));
    }

    @Test
    @DisplayName("encoding the same stack twice gives exactly the same text")
    void identityIsStable() {
        ItemStack stack = new ItemStack(Items.SHULKER_BOX);
        stack.set(DataComponentTypes.CUSTOM_NAME, Text.literal("Storage"));

        String first = ItemStackCodec.encodeIdentity(stack, registries);
        String second = ItemStackCodec.encodeIdentity(stack.copyWithCount(3), registries);
        assertNotNull(first);
        assertEquals(first, second);
    }

    @Test
    @DisplayName("decode honours a stored count and still accepts an uncounted payload")
    void decodeHonoursCount() {
        ItemStack counted = ItemStackCodec.decode("{id:\"minecraft:stone\",count:7}", registries);
        assertNotNull(counted);
        assertEquals(7, counted.getCount());

        ItemStack uncounted = ItemStackCodec.decode("{id:\"minecraft:stone\"}", registries);
        assertNotNull(uncounted);
        assertEquals(1, uncounted.getCount());
    }

    @Test
    @DisplayName("missing, blank or unparsable SNBT decodes to null instead of throwing")
    void brokenInputDecodesToNull() {
        assertNull(ItemStackCodec.decode(null, registries));
        assertNull(ItemStackCodec.decode("", registries));
        assertNull(ItemStackCodec.decode("{id:\"minecraft:stone\"}", null));
        assertNull(ItemStackCodec.decode("not snbt at all", registries));
        assertNull(ItemStackCodec.decode("{id:\"minecraft:not_a_real_item\"}", registries));
        assertNull(ItemStackCodec.decode("{id:\"minecraft:stone\"", registries));
    }

    @Test
    @DisplayName("a non-zero count survives decode even when it is also part of a legacy payload")
    void largerStackRoundTrip() {
        ItemStack stack = new ItemStack(Items.APPLE, 32);
        String counted = "{id:\"minecraft:apple\",count:32}";
        ItemStack decoded = ItemStackCodec.decode(counted, registries);
        assertNotNull(decoded);
        assertEquals(32, decoded.getCount());
        // the identity of a 32 apple stack is the same as of a single apple
        assertEquals(ItemStackCodec.encodeIdentity(stack, registries),
                ItemStackCodec.encodeIdentity(new ItemStack(Items.APPLE), registries));
    }
}
