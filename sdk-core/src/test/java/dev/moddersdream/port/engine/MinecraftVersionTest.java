package dev.moddersdream.port.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinecraftVersionTest {
    @Test
    void ordersSupportedReleaseVersionsNumerically() {
        assertTrue(MinecraftVersion.parse("1.12.2").compareTo(MinecraftVersion.parse("1.13.2")) < 0);
        assertTrue(MinecraftVersion.parse("1.13.2").compareTo(MinecraftVersion.parse("1.16.5")) < 0);
        assertTrue(MinecraftVersion.parse("1.20.5").compareTo(MinecraftVersion.parse("1.21.1")) < 0);
    }

    @Test
    void parsesSnapshotsAndCustomVersionTagsDeterministically() {
        assertTrue(MinecraftVersion.parse("24w14a").compareTo(MinecraftVersion.parse("24w14b")) < 0);
        assertTrue(MinecraftVersion.parse("1.20.5").compareTo(MinecraftVersion.parse("1.20.5-rc1")) > 0);
        assertEquals("fabric-test", MinecraftVersion.parse("fabric-test").value());
    }
}
