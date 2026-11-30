package com.yanjiyu.terminalspike.ui.settings

import com.yanjiyu.terminalspike.core.model.KeyboardAction
import com.yanjiyu.terminalspike.core.model.KeyboardDeckAction
import com.yanjiyu.terminalspike.terminal.view.AccessoryModifierSnapshot
import com.yanjiyu.terminalspike.terminal.view.AccessoryModifierState
import com.yanjiyu.terminalspike.terminal.view.TerminalAccessoryDispatch
import com.yanjiyu.terminalspike.terminal.view.resolve
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardDeckChordTest {
    @Test
    fun newlineAndEnterSendDistinctBytesEvenWithArmedModifiers() {
        val modifiers = AccessoryModifierSnapshot(alt = AccessoryModifierState.ARMED)
        val newline = requireNotNull(toInputAccessoryAction(KeyboardAction.NEWLINE))
        assertArrayEquals(byteArrayOf(10), (newline.resolve(modifiers) as TerminalAccessoryDispatch.Bytes).value)
        assertArrayEquals(byteArrayOf(13), bytes(KeyboardAction.ENTER))
    }

    @Test
    fun savedChordUsesSharedTerminalEncodingAndOwnsTheBytesItSends() {
        val chord = KeyboardDeckAction.fromWireCode("chord:alt+ctrl+up")
        assertEquals("chord:ctrl+alt+up", chord.wireCode)
        assertArrayEquals("\u001b[1;7A".toByteArray(), bytes(chord))
        assertArrayEquals("\u001b[13;2u".toByteArray(), bytes(KeyboardDeckAction.fromWireCode("chord:shift+enter")))

        val shiftTab = KeyboardDeckAction.fromWireCode("chord:shift+tab")
        bytes(shiftTab).fill(0)
        assertArrayEquals("\u001b[Z".toByteArray(), bytes(shiftTab))
    }

    private fun bytes(action: KeyboardDeckAction): ByteArray =
        (requireNotNull(toInputAccessoryAction(action)).resolve() as TerminalAccessoryDispatch.Bytes).value
}
