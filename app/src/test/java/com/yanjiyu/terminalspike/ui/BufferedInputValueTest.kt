package com.yanjiyu.terminalspike.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferedInputValueTest {
    @Test
    fun newlineReplacesSelectionInDraftAndLeavesCaretAfterIt() {
        var stored = ""
        val draft = BufferedInputDraftState { stored = it }
        draft.update(TextFieldValue("first--second", TextRange(7, 5)), 11L)

        draft.insertNewline(11L)

        assertEquals("first\nsecond", draft.value.text)
        assertEquals(TextRange(6), draft.value.selection)
        assertEquals(draft.value.text, stored)
    }

    @Test
    fun draftSurvivesRecreationAndOnlyAcceptedSendClearsStorage() {
        var stored = ""
        fun reopen() = BufferedInputDraftState(stored) { stored = it }
        val first = reopen()
        first.update(TextFieldValue("未发送\nhello 😀"), 11L)
        val reopened = reopen()
        assertEquals("未发送\nhello 😀", reopened.value.text)
        assertEquals(TextRange(stored.length), reopened.value.selection)
        reopened.dispatch(22L, true) { _, _ -> false }
        assertEquals(reopened.value.text, reopen().value.text)
        reopened.dispatch(22L, true) { _, _ -> true }
        assertEquals("", reopen().value.text)
        reopened.restoreLastSent()
        assertEquals("未发送\nhello 😀", reopen().value.text)
        reopened.update(TextFieldValue(), 22L)
        assertEquals("", reopen().value.text)
    }

    @Test
    fun selectionChangesDoNotRewriteStoredTextAndCompositionRestoresAsPlainText() {
        var stored = ""
        var writes = 0
        val state = BufferedInputDraftState { stored = it; writes++ }
        state.update(TextFieldValue("nihao", composition = TextRange(0, 5)), 1L)
        state.update(TextFieldValue("nihao", selection = TextRange(2)), 1L)
        assertEquals(1, writes)
        val restored = BufferedInputDraftState(stored)
        assertEquals("nihao", restored.value.text)
        assertEquals(null, restored.value.composition)
    }

    @Test
    fun composingDraftCannotSendUntilTheImeCommitsIt() {
        val draftState = BufferedInputDraftState()
        var dispatched: String? = null
        val composing = TextFieldValue(
            text = "nihao",
            selection = TextRange(5),
            composition = TextRange(0, 5),
        )

        draftState.update(composing, activeSessionId = 11L)
        assertFalse(composing.isBufferedSendEligible(sendEnabled = true, validationMessage = null))
        draftState.dispatch(activeSessionId = 11L, sendEnabled = true) { _, text ->
            dispatched = text
            true
        }

        assertEquals(null, dispatched)
        assertEquals(composing, draftState.value)

        val committed = composing.copy(composition = null)
        draftState.update(committed, activeSessionId = 11L)
        assertTrue(committed.isBufferedSendEligible(sendEnabled = true, validationMessage = null))
        draftState.dispatch(activeSessionId = 11L, sendEnabled = true) { _, text ->
            dispatched = text
            true
        }

        assertEquals("nihao", dispatched)
        assertEquals(TextFieldValue(), draftState.value)
        assertTrue(draftState.canRestoreLastSent)

        draftState.restoreLastSent()

        assertEquals(TextFieldValue("nihao", selection = TextRange(5)), draftState.value)
        assertFalse(draftState.canRestoreLastSent)
    }

    @Test
    fun largeDraftSurvivesEditingPersistenceSendAndUndoWithoutTruncation() {
        var stored = ""
        val draftState = BufferedInputDraftState { stored = it }
        val text = "large draft 😀\n".repeat(10_000)
        draftState.update(TextFieldValue(text), activeSessionId = 11L)
        assertEquals(text, stored)
        assertEquals(text, BufferedInputDraftState(stored).value.text)
        draftState.dispatch(activeSessionId = 11L, sendEnabled = true) { _, sent ->
            assertEquals(text, sent)
            true
        }
        assertEquals("", stored)
        draftState.restoreLastSent()
        assertEquals(text, draftState.value.text)
        assertEquals(text, stored)
    }

    @Test
    fun rejectedSendCanRetainTheCompleteDraftValue() {
        val draft = TextFieldValue(
            text = "git status",
            selection = TextRange(4, 10),
        )

        val afterRejectedSend = draft.afterBufferedSend(accepted = false)

        assertEquals(draft, afterRejectedSend)
    }

    @Test
    fun acceptedSendClearsTheVisibleDraft() {
        val draft = TextFieldValue("git status")

        assertEquals(TextFieldValue(), draft.afterBufferedSend(accepted = true))
    }

    @Test
    fun startingANewDraftDiscardsThePreviousRecoveryCopy() {
        val draftState = BufferedInputDraftState()
        draftState.update(TextFieldValue("old words"), activeSessionId = 11L)
        draftState.dispatch(activeSessionId = 11L, sendEnabled = true) { _, _ -> true }

        draftState.update(TextFieldValue("new words"), activeSessionId = 11L)
        draftState.restoreLastSent()

        assertEquals(TextFieldValue("new words"), draftState.value)
        assertFalse(draftState.canRestoreLastSent)
    }

    @Test
    fun onlyDraftsWithLineBreaksRequireMultilineConfirmation() {
        assertFalse("printf 'one line'".requiresMultilineConfirmation())
        assertEquals(true, "printf one\nprintf two".requiresMultilineConfirmation())
        assertEquals(true, "printf one\rprintf two".requiresMultilineConfirmation())
    }

    @Test
    fun draftStateSendsToTheActiveSession() {
        val draftState = BufferedInputDraftState()
        val draft = TextFieldValue(
            text = "git status",
            selection = TextRange(4, 10),
        )
        var sentTargetId: Long? = null

        draftState.update(draft, activeSessionId = 11L)
        draftState.update(draft.copy(selection = TextRange(3)), activeSessionId = 22L)
        draftState.dispatch(activeSessionId = 22L, sendEnabled = true) { targetId, _ ->
            sentTargetId = targetId
            false
        }

        assertEquals(22L, sentTargetId)
        assertEquals(draft.copy(selection = TextRange(3)), draftState.value)

        draftState.dispatch(activeSessionId = 11L, sendEnabled = true) { targetId, _ ->
            sentTargetId = targetId
            true
        }

        assertEquals(11L, sentTargetId)
        assertEquals(TextFieldValue(), draftState.value)
    }

    @Test
    fun targetedSnippetInsertionCanEditANonEmptyDraftFromAnotherSession() {
        val draftState = BufferedInputDraftState()
        val original = TextFieldValue("echo first")
        draftState.update(original, activeSessionId = 11L)

        assertTrue(
            draftState.updateForTarget(
                TextFieldValue("echo firstecho second"),
                targetSessionId = 22L,
            ),
        )
        assertEquals(TextFieldValue("echo firstecho second"), draftState.value)
        assertEquals(
            true,
            draftState.updateForTarget(
                TextFieldValue("echo first && echo second"),
                targetSessionId = 11L,
            ),
        )
    }
}
