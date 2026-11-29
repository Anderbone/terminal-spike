package com.yanjiyu.terminalspike.settings

import com.yanjiyu.terminalspike.core.data.settings.AiAgentCommand
import com.yanjiyu.terminalspike.core.data.settings.AiAgentConfiguration
import com.yanjiyu.terminalspike.core.data.settings.AppSettings

data class AiAgent(
    val id: String,
    val name: String,
    val command: String,
    val model: String = "",
    val effort: String = "",
    val enabled: Boolean = true,
) {
    // Only append arguments to direct invocations. Shell scripts and wrappers keep their exact command.
    val cli: String? get() {
        if (command.any { it in ";|&<>`$\\\n\r\"'#()" }) return null
        if (Regex("(?:^|\\s)(?:--model|-m|--effort|-c|--config|--)(?:\\s|=|$)").containsMatchIn(command)) return null
        return Regex("^\\s*(?:[A-Za-z0-9_./~-]+/)?(codex|claude)(?:\\s|$)")
            .find(command)?.groupValues?.get(1)
    }

    /** The provider whose badge identifies this entry, from the invoked program or the entry id. */
    val provider: AiProvider get() {
        val program = command.trim().substringBefore(' ').substringAfterLast('/').lowercase()
        return AiProvider.forProgram(program) ?: AiProvider.forProgram(id.lowercase()) ?: AiProvider.OTHER
    }

    val modelPresets: List<String> get() = when (cli) {
        "codex" -> listOf("gpt-6.1-sol", "gpt-6.1-terra", "gpt-6-astra", "gpt-6-luna")
        "claude" -> listOf("sonnet", "opus", "haiku")
        else -> emptyList()
    }

    val effortPresets: List<String> get() = when {
        cli == "codex" -> listOf("low", "medium", "high", "xhigh", "max")
        cli == "claude" && !model.startsWith("claude-haiku-4-5", ignoreCase = true) ->
            listOf("low", "medium", "high", "xhigh", "max")
        else -> emptyList()
    }

    val launchCommand: String get() = buildString {
        append(command)
        if (cli != null && model.isNotEmpty()) append(" --model ${shellArgument(model)}")
        if (effort.isNotEmpty() && effort in effortPresets) {
            if (cli == "codex") append(" -c ${shellArgument("model_reasoning_effort=\"$effort\"")}")
            else append(" --effort ${shellArgument(effort)}")
        }
    }

    fun launchOptionsAreValid(): Boolean = model.length <= 200 && model.none(Char::isISOControl) &&
        (model.isEmpty() || model.isNotBlank()) &&
        (effort.isEmpty() || effort in effortPresets)

    private fun shellArgument(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}

data class AiAgents(
    val entries: List<AiAgent> = defaultEntries,
    val defaultId: String = "",
) {
    val defaultAgent: AiAgent? get() = entries.firstOrNull { it.id == defaultId }

    /** The entries the AI key's run list offers. */
    val enabledEntries: List<AiAgent> get() = entries.filter { it.enabled }

    /** The agent a tap runs directly; null means the tap shows the run list. */
    val tapAgent: AiAgent? get() = defaultAgent?.takeIf { it.enabled }

    fun isValid(): Boolean = entries.size <= MAX_ENTRIES &&
        entries.map { it.id }.distinct().size == entries.size &&
        entries.all {
            it.id.isNotBlank() && it.id.length <= 128 &&
                it.name.isNotBlank() && it.name.length <= 64 &&
                it.command.isNotBlank() && it.command.length <= 4096 &&
                it.name.none(Char::isISOControl) && it.command.none(Char::isISOControl) &&
                it.launchOptionsAreValid()
        } && (defaultId.isEmpty() || defaultAgent != null)

    /** Moves [id] by [offset] positions, clamped to the list. */
    fun moved(id: String, offset: Int): AiAgents {
        val from = entries.indexOfFirst { it.id == id }
        if (from < 0) return this
        val to = (from + offset).coerceIn(0, entries.lastIndex)
        if (to == from) return this
        return copy(entries = entries.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun without(id: String): AiAgents = copy(
        entries = entries.filterNot { it.id == id },
        defaultId = defaultId.takeUnless { it == id }.orEmpty(),
    )

    fun toProto(): AiAgentConfiguration {
        require(isValid())
        return AiAgentConfiguration.newBuilder().setDefaultId(defaultId)
            .addAllOfferedDefaultIds(defaultEntries.map { it.id })
            .addAllEntries(entries.map {
                AiAgentCommand.newBuilder().setId(it.id).setName(it.name).setCommand(it.command)
                    .setModel(it.model).setEffort(it.effort).setDisabled(!it.enabled).build()
            }).build()
    }

    companion object {
        const val MAX_ENTRIES = 100
        val defaultEntries = listOf(
            AiAgent("codex", "Codex", "codex --yolo"),
            AiAgent("claude", "Claude", "claude"),
            AiAgent("pi", "pi", "pi"),
            AiAgent("opencode", "OpenCode", "opencode"),
            AiAgent("agy", "Antigravity", "agy --dangerously-skip-permissions"),
        )

        /** Built-ins that every list saved before `offered_default_ids` had already been offered. */
        private val legacyOfferedDefaultIds = listOf("codex", "claude", "pi", "opencode")

        fun from(settings: AppSettings): AiAgents = if (!settings.hasAiAgents()) AiAgents() else {
            val saved = settings.aiAgents.entriesList.map {
                // The built-in Antigravity entry first shipped as bare `agy`; upgrade that untouched command.
                val command = if (it.id == "agy" && it.command == "agy") defaultEntries.last().command else it.command
                AiAgent(it.id, it.name, command, it.model, it.effort, !it.disabled)
            }
            val offered = settings.aiAgents.offeredDefaultIdsList.ifEmpty { legacyOfferedDefaultIds }.toSet()
            val added = defaultEntries.filter { it.id !in offered && saved.none { entry -> entry.id == it.id } }
            AiAgents(
                (saved + added).take(maxOf(saved.size, MAX_ENTRIES)),
                settings.aiAgents.defaultId,
            )
        }
    }
}

enum class AiProvider {
    OPENAI, ANTHROPIC, GOOGLE, PI, OPENCODE, OTHER;

    companion object {
        fun forProgram(program: String): AiProvider? = when (program) {
            "codex" -> OPENAI
            "claude" -> ANTHROPIC
            "agy", "antigravity", "gemini" -> GOOGLE
            "pi" -> PI
            "opencode" -> OPENCODE
            else -> null
        }
    }
}
