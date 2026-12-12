package net.coreprotect.fabric.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link Criteria} is the shared shape of a parsed query. Most of its contract is enforced by the
 * parser and the query builders, but the defaults are what those builders rely on: a fresh instance
 * must not narrow anything (action {@code null}, page 1, no cutoff, no radius).
 */
class CriteriaTest {

    @Test
    @DisplayName("a fresh instance filters nothing")
    void defaultsNarrowNothing() {
        Criteria c = new Criteria();
        assertNull(c.user);
        assertNull(c.action);
        assertNull(c.block);
        assertNull(c.exclude);
        assertNull(c.center);
        assertNull(c.world);
        assertEquals(0L, c.time);
        assertEquals(0, c.radius);
        assertEquals(1, c.page);
    }

    @Test
    @DisplayName("instances do not share state")
    void instancesAreIndependent() {
        Criteria first = new Criteria();
        Criteria second = new Criteria();
        first.time = 42L;
        first.radius = 5;
        first.user = "Alice";
        first.center = new BlockPos(0, 0, 0);

        assertEquals(0L, second.time);
        assertEquals(0, second.radius);
        assertNull(second.user);
        assertNull(second.center);
        assertNotSame(first, second);
    }

    @Test
    @DisplayName("every field stays assignable - the query builders read them as plain values")
    void fieldsAreMutable() {
        Criteria c = new Criteria();
        c.user = "Bob";
        c.time = 1000L;
        c.action = "container";
        c.radius = 16;
        c.block = "diamond";
        c.exclude = "#fire";
        c.page = 3;
        c.center = new BlockPos(1, 2, 3);
        c.world = "minecraft:overworld";

        assertEquals("Bob", c.user);
        assertEquals(1000L, c.time);
        assertEquals("container", c.action);
        assertEquals(16, c.radius);
        assertEquals("diamond", c.block);
        assertEquals("#fire", c.exclude);
        assertEquals(3, c.page);
        assertEquals(new BlockPos(1, 2, 3), c.center);
        assertEquals("minecraft:overworld", c.world);
    }

    @Test
    @DisplayName("a negative cutoff is representable; the purge decides what to do with it")
    void negativeCutoffStaysAsIs() {
        Criteria c = new Criteria();
        c.time = -1L;
        assertEquals(-1L, c.time);
    }
}
