package tv.moon.redmi

import org.junit.Assert.assertEquals
import org.junit.Test

class BufferModeTest {
    @Test fun defaultsAndSavedModes() {
        assertEquals(BufferMode.AGGRESSIVE, BufferMode.from(null))
        assertEquals(BufferMode.AGGRESSIVE, BufferMode.from("unknown"))
        for (mode in BufferMode.entries) assertEquals(mode, BufferMode.from(mode.name))
    }

    @Test fun vodTargets() {
        assertEquals(BufferTarget(120, 180, 96), BufferMode.AGGRESSIVE.target(false, true, 256))
        assertEquals(BufferTarget(120, 180, 48), BufferMode.AGGRESSIVE.target(false, true, 128))
        assertEquals(BufferTarget(45, 90, 48), BufferMode.BALANCED.target(false, false, 256))
        assertEquals(BufferTarget(10, 24, 22), BufferMode.ORIGINAL.target(false, true, 256))
        assertEquals(BufferTarget(10, 40, 48), BufferMode.ORIGINAL.target(false, false, 256))
    }

    @Test fun liveIgnoresVodMode() {
        for (mode in BufferMode.entries) {
            assertEquals(BufferTarget(4, 12, 22), mode.target(true, true, 256))
            assertEquals(BufferTarget(4, 12, 48), mode.target(true, false, 256))
        }
    }
}
