package com.yanjiyu.terminalspike.core.model

import com.yanjiyu.terminalspike.settings.SnippetKeyChord

/** A built-in key or a single user-defined chord stored in the existing action-code field. */
sealed interface KeyboardDeckAction : WireCoded {
    data class Chord(val combination: String) : KeyboardDeckAction {
        init {
            require(normalizeChord(combination) == combination) { "Invalid terminal key combination." }
        }

        override val wireCode: String get() = CHORD_PREFIX + combination
        val displayLabel: String get() = combination.split('+').joinToString("+", transform = ::keyLabel)
    }

    companion object {
        const val CHORD_PREFIX = "chord:"
        val chordModifiers: List<String> = listOf("ctrl", "alt", "shift", "meta")

        val chordKeys: List<String> = listOf(
            "enter", "tab", "escape", "space", "backspace", "up", "down", "left", "right",
            "home", "end", "pageup", "pagedown", "insert", "delete",
        ) + ('a'..'z').map(Char::toString) + ('0'..'9').map(Char::toString) +
            (1..12).map { "f$it" } + ('!'..'~')
                .filterNot { it.isLetterOrDigit() || it == '+' || it == ',' }.map(Char::toString) +
            listOf("plus", "comma")

        fun keyLabel(key: String): String = when (key) {
            "plus" -> "+"
            "comma" -> ","
            "up" -> "↑"
            "down" -> "↓"
            "left" -> "←"
            "right" -> "→"
            "pageup" -> "PgUp"
            "pagedown" -> "PgDn"
            else -> if (key.length == 1 || key.startsWith('f')) key.uppercase() else key.replaceFirstChar(Char::uppercaseChar)
        }

        fun chordOrNull(combination: String): Chord? = normalizeChord(combination)?.let(::Chord)

        fun fromWireCode(wireCode: String): KeyboardDeckAction =
            if (wireCode.startsWith(CHORD_PREFIX)) {
                requireNotNull(chordOrNull(wireCode.removePrefix(CHORD_PREFIX))) {
                    "Invalid terminal key combination."
                }
            } else {
                KeyboardAction.fromWireCode(wireCode)
            }

        private fun normalizeChord(combination: String): String? {
            if (combination.length !in 3..40) return null
            val parts = combination.lowercase().split('+')
            val modifiers = parts.dropLast(1)
            if (modifiers.isEmpty() || modifiers.distinct().size != modifiers.size ||
                modifiers.any { it !in chordModifiers }) return null
            val key = when (val value = parts.last()) {
                "," -> "comma"
                "esc" -> "escape"
                else -> value
            }
            if (key !in chordKeys) return null
            val normalized = (chordModifiers.filter { it in modifiers } + key).joinToString("+")
            return normalized.takeIf { SnippetKeyChord.encode(it) != null }
        }
    }
}
