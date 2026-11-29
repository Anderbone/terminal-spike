package com.yanjiyu.terminalspike.settings

import com.yanjiyu.terminalspike.core.data.settings.AppSettingsSerializer
import com.yanjiyu.terminalspike.core.data.settings.AppSettingsValidator
import com.yanjiyu.terminalspike.core.data.settings.InvalidAppSettingsException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AiAgentsTest {
    @Test
    fun untouchedInstallHasFiveAgentsAndAlwaysShowsPicker() {
        val agents = AiAgents.from(AppSettingsSerializer.defaultValue)
        assertEquals(listOf("Codex", "Claude", "pi", "OpenCode", "Antigravity"), agents.entries.map { it.name })
        assertEquals("agy --dangerously-skip-permissions", agents.entries.last().command)
        assertEquals("codex --yolo", agents.entries.first().command)
        assertNull(agents.defaultAgent)
        assertTrue(agents.isValid())
    }

    @Test
    fun editedCommandsDefaultAndIntentionallyEmptyListSurviveSerialization() = runTest {
        val custom = AiAgent("custom", "My agent", "my-agent --resume 'my project'")
        for (agents in listOf(
            AiAgents(listOf(custom), custom.id), AiAgents(listOf(custom)), AiAgents(emptyList()),
        )) {
            val settings = AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(agents.toProto()).build()
            val bytes = ByteArrayOutputStream().also { AppSettingsSerializer.writeTo(settings, it) }.toByteArray()
            assertEquals(agents, AiAgents.from(AppSettingsSerializer.readFrom(ByteArrayInputStream(bytes))))
        }
    }

    @Test
    fun listSavedBeforeAntigravityGainsItOnceAndKeepsItDeletedAfterwards() {
        val legacy = com.yanjiyu.terminalspike.core.data.settings.AiAgentConfiguration.newBuilder()
            .setDefaultId("claude")
            .addEntries(
                com.yanjiyu.terminalspike.core.data.settings.AiAgentCommand.newBuilder()
                    .setId("claude").setName("Claude").setCommand("claude").build(),
            ).build()
        val upgraded = AiAgents.from(AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(legacy).build())
        assertEquals(listOf("claude", "agy"), upgraded.entries.map { it.id })
        assertEquals("claude", upgraded.defaultAgent?.id)

        val deleted = upgraded.without("agy")
        val saved = AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(deleted.toProto()).build()
        assertEquals(listOf("claude"), AiAgents.from(saved).entries.map { it.id })
    }

    @Test
    fun savedBareAntigravityCommandGainsSkipPermissionsButEditedCommandsStay() {
        fun load(command: String) = AiAgents.from(
            AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(
                com.yanjiyu.terminalspike.core.data.settings.AiAgentConfiguration.newBuilder().addEntries(
                    com.yanjiyu.terminalspike.core.data.settings.AiAgentCommand.newBuilder()
                        .setId("agy").setName("Antigravity").setCommand(command).build(),
                ).build(),
            ).build(),
        ).entries.first { it.id == "agy" }.command
        assertEquals("agy --dangerously-skip-permissions", load("agy"))
        assertEquals("agy --sandbox", load("agy --sandbox"))
    }

    @Test
    fun disabledAgentsStaySavedButLeaveTheRunListAndDefaultGesture() = runTest {
        val agents = AiAgents(defaultId = "claude").let { all ->
            all.copy(entries = all.entries.map { if (it.id == "claude" || it.id == "pi") it.copy(enabled = false) else it })
        }
        assertTrue(agents.isValid())
        assertEquals(listOf("codex", "opencode", "agy"), agents.enabledEntries.map { it.id })
        assertNull(agents.tapAgent)
        val settings = AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(agents.toProto()).build()
        val bytes = ByteArrayOutputStream().also { AppSettingsSerializer.writeTo(settings, it) }.toByteArray()
        assertEquals(agents, AiAgents.from(AppSettingsSerializer.readFrom(ByteArrayInputStream(bytes))))
    }

    @Test
    fun movingAnAgentReordersWithinBoundsAndSurvivesSerialization() = runTest {
        val agents = AiAgents(defaultId = "claude")
        val moved = agents.moved("agy", -4)
        assertEquals(listOf("agy", "codex", "claude", "pi", "opencode"), moved.entries.map { it.id })
        assertEquals(moved, moved.moved("agy", -1))
        assertEquals(listOf("codex", "claude", "pi", "opencode", "agy"), moved.moved("agy", 99).entries.map { it.id })
        assertEquals("claude", moved.defaultAgent?.id)
        val settings = AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(moved.toProto()).build()
        val bytes = ByteArrayOutputStream().also { AppSettingsSerializer.writeTo(settings, it) }.toByteArray()
        assertEquals(moved, AiAgents.from(AppSettingsSerializer.readFrom(ByteArrayInputStream(bytes))))
    }

    @Test
    fun providerFollowsTheInvokedProgram() {
        assertEquals(AiProvider.OPENAI, AiAgent("x", "X", "codex --yolo").provider)
        assertEquals(AiProvider.ANTHROPIC, AiAgent("x", "X", "/usr/local/bin/claude").provider)
        assertEquals(AiProvider.GOOGLE, AiAgent("x", "X", "agy").provider)
        assertEquals(AiProvider.PI, AiAgent("pi", "pi", "./run-pi.sh").provider)
        assertEquals(AiProvider.OTHER, AiAgent("mine", "Mine", "my-agent").provider)
    }

    @Test
    fun tapRunsTheDefaultAndOtherwiseShowsTheList() {
        assertNull(AiAgents().tapAgent)
        assertEquals("claude", AiAgents(defaultId = "claude").tapAgent?.id)
    }

    @Test
    fun deletingDefaultClearsItAndDeletingOtherAgentsPreservesIt() {
        val agents = AiAgents(defaultId = "codex")
        assertEquals("codex", agents.without("pi").defaultAgent?.id)
        assertNull(agents.without("codex").defaultAgent)
        assertTrue(agents.without("codex").isValid())
    }

    @Test
    fun invalidCommandsDuplicatesAndDanglingDefaultsAreRejected() {
        val entry = AiAgent("custom", "Agent", "agent")
        for (invalid in listOf(
            AiAgents(listOf(entry.copy(command = "agent\nexit"))),
            AiAgents(listOf(entry.copy(command = "agent\r"))),
            AiAgents(listOf(entry.copy(command = "agent\u0000"))),
            AiAgents(listOf(entry.copy(command = " "))),
            AiAgents(listOf(entry.copy(name = ""))),
            AiAgents(listOf(entry, entry)),
            AiAgents(listOf(entry), "missing"),
        )) assertFalse(invalid.isValid())
        val invalidProto = AiAgents().toProto().toBuilder().setDefaultId("missing").build()
        assertThrows(InvalidAppSettingsException::class.java) {
            AppSettingsValidator.requireValidCurrent(
                AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(invalidProto).build(),
            )
        }
    }
    @Test
    fun launchOverridesAreQuotedAndDefaultsLeaveTheOriginalCommandUntouched() {
        val codex = AiAgents.defaultEntries.first()
        assertEquals("codex --yolo", codex.launchCommand)
        assertEquals(
            "codex --yolo --model 'gpt-6.1-sol' -c 'model_reasoning_effort=\"high\"'",
            codex.copy(model = "gpt-6.1-sol", effort = "high").launchCommand,
        )
        assertEquals("claude --model 'opus' --effort 'low'",
            AiAgent("claude", "Claude", "claude", "opus", "low").launchCommand)
        assertEquals("codex --yolo --model 'model'\"'\"'; touch /tmp/nope'",
            codex.copy(model = "model'; touch /tmp/nope").launchCommand)
        assertEquals("codex --yolo -c 'model_reasoning_effort=\"low\"'",
            codex.copy(effort = "low").launchCommand)
    }

    @Test
    fun wrappersKeepTheirCommandsAndLegacyHaikuDoesNotInheritUnsupportedEffort() {
        for (command in listOf("pi", "opencode", "codex && echo done", "ssh host codex", "echo codex", "codex --model fixed", "claude --effort high", "codex # comment", "codex 'prompt'")) {
            val agent = AiAgent("custom", "Custom", command, model = "example")
            assertNull(agent.cli)
            assertEquals(command, agent.launchCommand)
        }
        assertEquals("codex", AiAgent("custom", "Custom", "/usr/local/bin/codex --yolo").cli)
        assertTrue(AiAgent("claude", "Claude", "claude", "claude-haiku-4-5").effortPresets.isEmpty())
        for (agent in listOf(
            AiAgent("codex", "Codex", "codex", effort = "high; exit"),
            AiAgent("codex", "Codex", "codex", model = "bad\nmodel"),
            AiAgent("claude", "Claude", "claude", model = "claude-haiku-4-5", effort = "high"),
        )) assertFalse(AiAgents(listOf(agent)).isValid())
    }

    @Test
    fun selectedModelsAndEffortsSurviveSettingsAndLegacyEntriesInheritCliDefaults() = runTest {
        val agents = AiAgents(listOf(
            AiAgent("codex", "Codex", "codex --yolo", "gpt-6.1-terra", "high"),
            AiAgent("claude", "Claude", "claude", "opus", "low"),
        ), defaultId = "codex")
        val settings = AppSettingsSerializer.defaultValue.toBuilder().setAiAgents(agents.toProto()).build()
        val bytes = ByteArrayOutputStream().also { AppSettingsSerializer.writeTo(settings, it) }.toByteArray()
        assertEquals(agents, AiAgents.from(AppSettingsSerializer.readFrom(ByteArrayInputStream(bytes))))
        val legacy = agents.toProto().toBuilder().clearEntries().addEntries(
            com.yanjiyu.terminalspike.core.data.settings.AiAgentCommand.newBuilder()
                .setId("codex").setName("Codex").setCommand("codex --yolo"),
        ).build()
        val restored = AiAgents.from(settings.toBuilder().setAiAgents(legacy).build()).defaultAgent!!
        assertEquals("", restored.model)
        assertEquals("", restored.effort)
        assertEquals("codex --yolo", restored.launchCommand)
    }

}
