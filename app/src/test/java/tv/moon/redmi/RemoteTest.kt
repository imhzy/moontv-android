package tv.moon.redmi

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test

class RemoteTest {
    @Test fun onlyConfirmKeysActivateControls() {
        for (key in listOf(KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER, KEYCODE_BUTTON_A, KEYCODE_BUTTON_SELECT))
            assertTrue(confirmKey(key))
        for (key in listOf(KEYCODE_BACK, KEYCODE_ESCAPE, KEYCODE_BUTTON_B, KEYCODE_MENU, KEYCODE_SEARCH,
                KEYCODE_VOLUME_UP, KEYCODE_VOLUME_DOWN, KEYCODE_POWER, KEYCODE_HOME, KEYCODE_ASSIST, KEYCODE_VOICE_ASSIST,
                KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT))
            assertFalse(confirmKey(key))
    }

    @Test fun quickSeparatePressesAndReversalsAreNotFiltered() {
        val gate = RepeatGate()
        assertTrue(gate.allow(KEYCODE_DPAD_LEFT, 0, 1000, 66))
        assertTrue(gate.allow(KEYCODE_DPAD_LEFT, 0, 1030, 66))
        assertFalse(gate.allow(KEYCODE_DPAD_LEFT, 1, 1060, 66))
        assertTrue(gate.allow(KEYCODE_DPAD_RIGHT, 1, 1061, 66))
        assertTrue(gate.allow(KEYCODE_DPAD_LEFT, 0, 1070, 66))
    }

    @Test fun repeatRateIsBoundedAndRecovers() {
        for (limit in listOf(66L, 170L, 450L)) {
            val gate = RepeatGate()
            assertTrue(gate.allow(1, 0, 1000, limit))
            for (i in 1L until limit) assertFalse(gate.allow(1, i.toInt(), 1000 + i, limit))
            assertTrue(gate.allow(1, 42, 1000 + limit, limit))
            assertFalse(gate.allow(1, 43, 1000 + limit + 1, limit))
            assertTrue(gate.allow(1, 44, 2100 + limit, limit))
        }
    }
}
