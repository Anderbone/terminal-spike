package com.yanjiyu.terminalspike.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.ContextThemeWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.yanjiyu.terminalspike.R

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import com.yanjiyu.terminalspike.ui.CompactPrimaryNavigationTestTag
import com.yanjiyu.terminalspike.ui.ExpandedPrimaryNavigationTestTag
import com.yanjiyu.terminalspike.connection.mosh.MoshExtensionStatus
import com.yanjiyu.terminalspike.core.backup.BackupContentSummary
import com.yanjiyu.terminalspike.core.backup.BackupImportResult
import com.yanjiyu.terminalspike.core.backup.BackupImportStrategy
import com.yanjiyu.terminalspike.core.backup.BackupMode
import com.yanjiyu.terminalspike.core.model.BellSettings
import com.yanjiyu.terminalspike.core.model.CursorStyle
import com.yanjiyu.terminalspike.core.model.CustomTerminalTheme
import com.yanjiyu.terminalspike.core.model.KeyboardAction
import com.yanjiyu.terminalspike.core.model.KeyboardDeckAction
import com.yanjiyu.terminalspike.core.model.KeyboardProfile
import com.yanjiyu.terminalspike.core.model.LinkBehavior
import com.yanjiyu.terminalspike.core.model.ScrollBehavior
import com.yanjiyu.terminalspike.core.model.TerminalProfile
import com.yanjiyu.terminalspike.ui.toUiState
import com.yanjiyu.terminalspike.ui.theme.AppThemeMode
import com.yanjiyu.terminalspike.ui.theme.TerminalSpikeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsScreenTest {
    // These component fixtures assert English copy. Real MainActivity tests use its current locale.
    private val englishContext = InstrumentationRegistry.getInstrumentation().targetContext
        .englishSettingsContext()

    private fun setContent(content: @Composable () -> Unit) {
        composeRule.setContent {
            val host = LocalContext.current
            val english = remember(host) { host.englishSettingsContext() }
            CompositionLocalProvider(
                LocalContext provides english,
                LocalConfiguration provides english.resources.configuration,
            ) { content() }
        }
    }

    @Test
    fun visualInputEditorAddsReplacesRemovesAndSavesTheVisibleLayout() {
        var saved: String? = null
        setContent {
            MaterialTheme { InputKeyboardEditor("", false, {}, { saved = it }) }
        }
        composeRule.onNodeWithTag("input-keyboard-preview").assertIsDisplayed()
        composeRule.onNodeWithTag("input-keyboard-add-right").performClick()
        composeRule.onNodeWithTag("input-keyboard-choice-tab").performScrollTo().performClick()
        composeRule.onNodeWithTag("input-keyboard-item-0").performScrollTo().performClick()
        composeRule.onNodeWithTag("input-keyboard-choice-escape").performScrollTo().performClick()
        composeRule.onNodeWithTag("input-keyboard-item-0").performScrollTo().performClick()
        composeRule.onNodeWithTag("input-keyboard-remove").performScrollTo().performClick()
        composeRule.onNodeWithTag("input-keyboard-item-0").performScrollTo().performClick()
        composeRule.onNodeWithTag("input-keyboard-remove").assertIsNotEnabled()
        composeRule.runOnIdle { assertEquals(null, saved) }
        composeRule.onNodeWithText("Save", useUnmergedTree = false).performClick()
        composeRule.runOnIdle { assertEquals("toggle,input,tab", saved) }
    }

    @Test
    fun visualInputEditorDragsAKeyAcrossTheField() {
        var tokens by mutableStateOf(listOf("enter", "toggle", "input"))
        setContent {
            MaterialTheme {
                InputKeyboardPreview(tokens, null, onSelect = {}, onMove = { from, to ->
                    tokens = tokens.toMutableList().apply { add(to, removeAt(from)) }
                })
            }
        }
        val preview = composeRule.onNodeWithTag("input-keyboard-preview").fetchSemanticsNode().boundsInRoot
        val start = composeRule.onNodeWithTag("input-keyboard-item-0").fetchSemanticsNode().boundsInRoot.center - preview.topLeft
        val end = composeRule.onNodeWithTag("input-keyboard-item-2").fetchSemanticsNode().boundsInRoot.center - preview.topLeft
        composeRule.onNodeWithTag("input-keyboard-preview").performTouchInput {
            down(start); advanceEventTime(700); moveTo(end, delayMillis = 300)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("input-keyboard-preview").performTouchInput {
            moveTo(end + androidx.compose.ui.geometry.Offset(2f, 0f), delayMillis = 50); up()
        }
        composeRule.runOnIdle { assertEquals(listOf("toggle", "input", "enter"), tokens) }
    }

    @Test
    fun languageMenuSharesTheCompactSearchRowAndUsesRecognizableEndonyms() {
        setContent {
            MaterialTheme { TestSettingsScreen(Modifier.requiredSize(360.dp, 720.dp)) }
        }
        val language = composeRule.onNodeWithTag("settings-language-menu")
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("settings-category-title").assertDoesNotExist()
        val menu = language.fetchSemanticsNode().boundsInRoot
        val search = composeRule.onNodeWithTag(SettingsSearchTestTag).fetchSemanticsNode().boundsInRoot
        assertTrue(menu.left >= search.right)
        assertEquals(menu.center.y, search.center.y, 1f)
        language.performClick()
        composeRule.onNodeWithTag("app-language-system").assertIsDisplayed()
        composeRule.onNodeWithText("简体中文").assertIsDisplayed()
        composeRule.onNodeWithText("English").assertIsDisplayed()
    }

    @Test
    fun communityAndSupportLinksShareOneRowWhileLanguageStaysVisible() {
        setContent {
            MaterialTheme { TestSettingsScreen(Modifier.requiredSize(360.dp, 720.dp)) }
        }
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
            .performScrollToNode(hasTestTag("settings-coffee"))
        composeRule.onNodeWithTag("settings-coffee").assertIsDisplayed()
        val discord = composeRule.onNodeWithTag("settings-discord")
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val coffee = composeRule.onNodeWithTag("settings-coffee")
            .assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertEquals(discord.top, coffee.top, 1f)
        assertEquals(discord.bottom, coffee.bottom, 1f)
        assertTrue(discord.right < coffee.left)
        composeRule.onNodeWithTag("settings-language-menu").assertIsDisplayed()
    }

    @Test
    fun userGuideIsSearchableAndOpensTheTourFromSettings() {
        setContent {
            MaterialTheme { TestSettingsScreen() }
        }
        composeRule.onNodeWithTag(SettingsSearchTestTag).performTextInput("guide")
        composeRule.onNodeWithText("User guide").performClick()
        composeRule.onNodeWithTag("user-guide-index").assertIsDisplayed()
        composeRule.onNodeWithTag("user-guide-index").performScrollToNode(hasText("Start guide"))
        composeRule.onNodeWithText("Start guide").performClick()
        composeRule.onNodeWithTag("guide-title-0").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        composeRule.onNodeWithTag("user-guide-index").assertIsDisplayed()
    }

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun returningFromSettingsDetailRestoresTheCategoryReadingPosition() {
        setContent {
            TerminalSpikeTheme(updateSystemBarIcons = false) {
                TestSettingsScreen(Modifier.requiredSize(360.dp, 500.dp))
            }
        }
        composeRule.onNodeWithContentDescription(englishContext.getString(R.string.settings_category_list_description))
            .performScrollToNode(hasText("About"))
        val position = composeRule.onNodeWithText("About").fetchSemanticsNode().boundsInRoot.top
        composeRule.onNodeWithText("About").performClick()
        composeRule.onNodeWithText("About Terminal Spike").performScrollTo().assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        composeRule.onNodeWithText("About").assertIsDisplayed()
        assertEquals(position, composeRule.onNodeWithText("About").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun settingsRetainExpectedSurfacePolarityInLightAndDarkThemes() {
        val themeMode = mutableStateOf(AppThemeMode.LIGHT)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                TerminalSpikeTheme(themeMode = themeMode.value, updateSystemBarIcons = false) {
                    Box(
                        Modifier
                            .requiredSize(599.dp, 900.dp)
                            .background(MaterialTheme.colorScheme.background)
                            .testTag("settings-visual-root"),
                    ) {
                        TestSettingsScreen(Modifier.requiredSize(599.dp, 900.dp))
                    }
                }
            }
        }

        val light = settingsRootLuminance()
        composeRule.runOnIdle { themeMode.value = AppThemeMode.DARK }
        val dark = settingsRootLuminance()

        assertTrue("Expected light Settings background, was $light", light > 0.5f)
        assertTrue("Expected dark Settings background, was $dark", dark < 0.5f)
    }

    @Test
    fun expandedSettingsKeepNavigationCategoryListAndDetailVisible() {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                TerminalSpikeTheme(themeMode = AppThemeMode.LIGHT, updateSystemBarIcons = false) {
                    Box(Modifier.requiredSize(700.dp, 900.dp)) {
                        TestSettingsScreen(Modifier.requiredSize(700.dp, 900.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithTag(ExpandedPrimaryNavigationTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(ExpandedSettingsCategoryListTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(ExpandedSettingsDetailTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(AppearanceSettingsTestTag).assertIsDisplayed()
    }

    @Test
    fun searchOpensConcreteHerdrOptionAndScrollsToOffscreenPowerOption() {
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 700.dp)) {
                    SettingsScreen(
                        state = completeState(), initialCategory = null,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions(),
                        onForgetKnownHost = { _, _ -> }, onRefreshMoshExtension = {},
                        onOpenRendererLab = {}, onNavigateBack = {}, onOpenWorkspace = {},
                        onOpenTerminal = {}, onOpenSettings = {}, onDismissMessage = {},
                    )
                }
            }
        }
        composeRule.onNodeWithTag(SettingsSearchTestTag).performTextInput("herdr")
        composeRule.onNodeWithTag("settings-search-result-${R.string.settings_auto_attach_herdr}")
            .assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("settings-search-target").assertIsDisplayed()
        composeRule.onNodeWithText("Automatically enter a single herdr session").assertIsDisplayed()
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        // IME hide is asynchronous on Android 8. Wait for the actual window
        // inset before sending the single Back that tests page navigation.
        composeRule.waitUntil(5000) {
            var imeHidden = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
                imeHidden = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == false
            }
            imeHidden
        }
        androidx.test.espresso.Espresso.pressBack()
        composeRule.onNodeWithTag("settings-search-results").assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsSearchTestTag).assertTextEquals("herdr")
        composeRule.onNodeWithTag(SettingsSearchTestTag).performTextReplacement("keep screen")
        composeRule.onNodeWithTag("settings-search-result-${R.string.settings_keep_screen_on}")
            .assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("settings-search-target").assertIsDisplayed()
        composeRule.onNodeWithText(
            englishContext.getString(R.string.settings_keep_screen_on),
        ).assertIsDisplayed()
    }

    @Test
    fun clearingSettingsSearchRestoresTheFullCategoryHierarchy() {
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = null,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions(),
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("settings-category-title").assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsSearchTestTag).performTextInput("keyboard keys")
        composeRule.onNodeWithText("Appearance").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Clear settings search").performClick()
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()
        composeRule.onNodeWithText("Keyboard").assertIsDisplayed()
    }

    @Test
    fun compactSplitScreenAtLargeTextKeepsSettingsHierarchyReachable() {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                MaterialTheme {
                    Box(Modifier.requiredSize(320.dp, 360.dp)) {
                        SettingsScreen(
                            state = completeState(),
                            initialCategory = null,
                            knownHosts = emptyList(),
                            moshExtension = MoshExtensionStatus.Absent.toUiState(),
                            actions = noOpActions(),
                            onForgetKnownHost = { _, _ -> },
                            onRefreshMoshExtension = {},
                            onOpenRendererLab = {},
                            onNavigateBack = {},
                            onOpenWorkspace = {},
                            onOpenTerminal = {},
                            onOpenSettings = {},
                            onDismissMessage = {},
                            safeContentInsets = WindowInsets(0),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag(CompactPrimaryNavigationTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsSearchTestTag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription(englishContext.getString(R.string.settings_category_list_description))
            .performScrollToNode(hasText("About"))
        composeRule.onNodeWithText("About").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("About Terminal Spike")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun searchableHierarchyOpensKeyboardProfileWithVisibleChordKeys() {
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = null,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions(),
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(SettingsSearchTestTag).performTextInput("keyboard keys")
        composeRule.onNodeWithText("Appearance").assertDoesNotExist()
        composeRule.onNodeWithText("Keyboard").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(KeyboardPreviewTestTag).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("^C").assertIsDisplayed()
        // The shipped deck maps the Ctrl-W slot to the expanded-keyboard control.
        composeRule.onNodeWithContentDescription(
            englishContext.getString(R.string.terminal_more_keys_description),
        ).assertIsDisplayed()
    }

    @Test
    fun appearanceAndKeyboardChoicesDispatchRealPersistentModelChanges() {
        var selectedMode: AppearanceMode? = null
        var selectedPreset: String? = null
        var voiceInputEnabled: Boolean? = null
        val actions = noOpActions().copy(
            onAppearanceMode = { selectedMode = it },
            onKeyboardPreset = { selectedPreset = it },
            onVoiceInputEnabled = { voiceInputEnabled = it },
        )
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = SettingsCategory.APPEARANCE,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = actions,
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Dark").performScrollTo().performClick()
        assertEquals(AppearanceMode.DARK, selectedMode)
        composeRule.onNodeWithContentDescription("Open settings").performClick()
        composeRule.onNodeWithText("Keyboard").performScrollTo().performClick()
        composeRule.onNodeWithText("Vim").performScrollTo().performClick()
        assertEquals("vim", selectedPreset)
        val voiceLabel = englishContext.getString(R.string.settings_voice_input_enabled)
        composeRule.onNodeWithTag(KeyboardSettingsTestTag).performScrollToNode(hasText(voiceLabel))
        composeRule.onNodeWithText(voiceLabel).assertIsDisplayed().performClick()
        assertEquals(!completeState().preferences.voiceInputEnabled, voiceInputEnabled)
    }

    @Test
    fun keyboardSettingsMakesChordCreationDirectAndKeepsChoicesEven() {
        var savedActions: List<KeyboardDeckAction>? = null
        val state = completeState()
        setContent {
            MaterialTheme {
                KeyboardSettings(state, noOpActions().copy(onKeyboardActions = { savedActions = it }))
            }
        }

        val general = composeRule.onNodeWithText("General terminal").fetchSemanticsNode().boundsInRoot
        val vim = composeRule.onNodeWithText("Vim").fetchSemanticsNode().boundsInRoot
        assertEquals(general.width, vim.width, 1f)
        assertEquals(general.height, vim.height, 1f)

        val newChord = composeRule.onNodeWithText("New key combination")
        composeRule.onNodeWithTag(KeyboardSettingsTestTag)
            .performScrollToNode(hasText("New key combination"))
        newChord.assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Shift").performClick()
        composeRule.onNodeWithText("Enter").performClick()
        composeRule.onNodeWithText("Save").performClick()

        composeRule.runOnIdle {
            val before = requireNotNull(state.keyboardProfile).toRuntimeAccessoryActionsOrNull()
            val expected = com.yanjiyu.terminalspike.ui.editableAccessoryKeyboardActions(requireNotNull(before))
            val chord = KeyboardDeckAction.fromWireCode("chord:shift+enter")
            assertEquals(expected + chord, savedActions)
        }
    }

    @Test
    fun tappingAKeyboardPreviewKeyReplacesThatExactPosition() {
        var replacement: List<KeyboardDeckAction>? = null
        val actions = noOpActions().copy(onKeyboardActions = { replacement = it })
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = SettingsCategory.KEYBOARD,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = actions,
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        // The settings preview includes the live fixed input rail and default-deck controls.
        composeRule.onNodeWithTag("terminal_typing_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_toggle_pinned_snippets").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Shift Left").assertIsDisplayed()

        val visible = visibleGeneralKeyboardActions()
        val escapeIndex = visible.indexOf(KeyboardAction.ESCAPE)
        composeRule.onNodeWithTag("$KeyboardPreviewKeyTestTagPrefix$escapeIndex")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithText("Replace Esc").assertIsDisplayed()
        composeRule.onNodeWithTag(KeyboardReplacementGridTestTag).assertIsDisplayed()
        composeRule.onNodeWithText("Find a key").performTextInput("F1")
        composeRule.onNodeWithContentDescription("Replace with F1")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.runOnIdle {
            val updated = requireNotNull(replacement)
            assertEquals(visible.toMutableList().apply { this[escapeIndex] = KeyboardAction.F1 }, updated)
        }
    }

    @Test
    fun accessoryKeyEditorShowsConfiguredRowsAndDefersReplacementUntilSave() {
        var savedActions: List<KeyboardDeckAction>? = null
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = SettingsCategory.KEYBOARD,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions().copy(onKeyboardActions = { savedActions = it }),
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(KeyboardSettingsTestTag)
            .performScrollToNode(hasText("Edit accessory keys"))
        composeRule.onNodeWithText("Edit accessory keys").performClick()

        composeRule.onNodeWithTag(KeyboardEditorDeckTestTag).assertIsDisplayed()
        val visible = visibleGeneralKeyboardActions()
        val escapeIndex = visible.indexOf(KeyboardAction.ESCAPE)
        visible.indices.forEach { index ->
            composeRule.onNodeWithTag("$KeyboardEditorKeyTestTagPrefix$index").assertIsDisplayed()
        }
        composeRule.onNodeWithTag("$KeyboardEditorRowTestTagPrefix${0}").assertIsDisplayed()
        composeRule.onNodeWithTag("$KeyboardEditorRowTestTagPrefix${1}").assertIsDisplayed()
        composeRule.onNodeWithTag("$KeyboardEditorKeyTestTagPrefix$escapeIndex")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithText("Replace Esc").assertIsDisplayed()
        composeRule.onNodeWithText("Find a key").performTextInput("F1")
        composeRule.onNodeWithContentDescription("Replace with F1").performClick()

        composeRule.runOnIdle { assertEquals(null, savedActions) }
        composeRule.onNodeWithText("Save").performClick()
        composeRule.runOnIdle {
            val saved = requireNotNull(savedActions)
            assertEquals(visible.toMutableList().apply { this[escapeIndex] = KeyboardAction.F1 }, saved)
        }
    }

    private fun visibleGeneralKeyboardActions(): List<KeyboardDeckAction> =
        com.yanjiyu.terminalspike.ui.editableAccessoryKeyboardActions(
            requireNotNull(completeState().keyboardProfile?.toRuntimeAccessoryActionsOrNull()),
        )

    @Test
    fun customThemeEditorPreviewsAndSavesAllPaletteFields() {
        val theme = customTheme()
        var saved: CustomTerminalThemeDraft? = null
        val state = completeState().copy(
            terminalProfile = completeState().terminalProfile?.copy(themeId = theme.id),
            customTerminalThemes = listOf(theme),
        )
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = state,
                        initialCategory = SettingsCategory.APPEARANCE,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions().copy(onSaveCustomTheme = { saved = it }),
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Edit custom theme").performScrollTo().performClick()
        composeRule.onNodeWithTag(CustomThemeEditorTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(CustomThemePreviewTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag("$CustomThemeColourTestTagPrefix${1}")
            .performTextReplacement("#123456")
        composeRule.onNodeWithTag(CustomThemeSaveTestTag).assertIsEnabled().performClick()

        composeRule.runOnIdle {
            assertEquals(theme.id, saved?.id)
            assertEquals(0xff123456.toInt(), saved?.backgroundArgb)
            assertEquals(16, saved?.ansi16Argb?.size)
        }
    }

    @Test
    fun bundledFontAndRendererPolicyChoicesDispatchTheSelectedProfileChanges() {
        var selectedFont: String? = null
        var boldRendering: Boolean? = null
        var ligatures: Boolean? = null
        var pinchZoom: Boolean? = null
        val actions = noOpActions().copy(
            onTerminalFont = { selectedFont = it },
            onBoldRendering = { boldRendering = it },
            onLigatures = { ligatures = it },
            onPinchZoom = { pinchZoom = it },
        )
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = SettingsCategory.APPEARANCE,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = actions,
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        val appearance = composeRule.onNodeWithTag(AppearanceSettingsTestTag)
        appearance.performScrollToNode(hasText("Source Code Pro"))
        composeRule.onNodeWithText("Source Code Pro").performClick()
        appearance.performScrollToNode(hasText("Bold rendering"))
        composeRule.onNodeWithText("Bold rendering").performClick()
        appearance.performScrollToNode(hasText("Programming ligatures"))
        composeRule.onNodeWithText("Programming ligatures").performClick()
        appearance.performScrollToNode(hasText("Pinch to zoom"))
        composeRule.onNodeWithText("Pinch to zoom").performClick()

        composeRule.runOnIdle {
            assertEquals("source_code_pro", selectedFont)
            assertFalse(requireNotNull(boldRendering))
            assertTrue(requireNotNull(ligatures))
            assertFalse(requireNotNull(pinchZoom))
        }
    }

    @Test
    fun copyOnSelectionDispatchesThroughTheTerminalProfileLinkPolicy() {
        var updatedLinks: LinkBehavior? = null
        val actions = noOpActions().copy(
            onLinks = { transform -> updatedLinks = transform(LinkBehavior()) },
        )
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = SettingsCategory.TERMINAL,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = actions,
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(TerminalSettingsTestTag)
            .performScrollToNode(hasText("Copy on selection"))
        composeRule.onNodeWithText("Copy on selection").performClick()
        composeRule.runOnIdle { assertTrue(requireNotNull(updatedLinks).copyOnSelection) }
    }

    @Test
    fun backupActionsUseTheRequiredRealDocumentPickerLabels() {
        var exportStarted = false
        var restoreStarted = false
        val backupActions = BackupSettingsActions.NONE.copy(
            onBeginExport = { exportStarted = true },
            onBeginRestore = { restoreStarted = true },
        )
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(412.dp, 900.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = SettingsCategory.BACKUP_RESTORE,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions(),
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onDismissMessage = {},
                        backupActions = backupActions,
                    )
                }
            }
        }

        composeRule.onNodeWithText("Save backup to Drive or device").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Restore from Drive or device").assertIsDisplayed().performClick()
        assertEquals(true, exportStarted)
        assertEquals(true, restoreStarted)
    }

    @Test
    fun exportSetupDoesNotShowModeOrPassphrasePrompts() {
        setContent {
            MaterialTheme {
                BackupWorkflowDialogs(
                    state = BackupWorkflowUiState(step = BackupWorkflowStep.EXPORT_SETUP),
                    actions = BackupSettingsActions.NONE,
                )
            }
        }
        composeRule.onNodeWithTag(BackupPassphraseTestTag).assertDoesNotExist()
        composeRule.onNodeWithText("Standard backup").assertDoesNotExist()
        composeRule.onNodeWithText("Full encrypted backup").assertDoesNotExist()
    }

    @Test
    fun restoreDoesNotShowAPassphrasePrompt() {
        setContent {
            MaterialTheme {
                BackupWorkflowDialogs(
                    state = BackupWorkflowUiState(step = BackupWorkflowStep.PASSPHRASE_REQUIRED),
                    actions = BackupSettingsActions.NONE,
                )
            }
        }
        composeRule.onNodeWithTag(BackupPassphraseTestTag).assertDoesNotExist()
        composeRule.onNodeWithText("Unlock").assertDoesNotExist()
    }

    @Test
    fun backupPreviewAndResultExposePortableCustomThemeCounts() {
        var state by mutableStateOf(
            BackupWorkflowUiState(
                step = BackupWorkflowStep.COMPLETED,
                completionKind = BackupCompletionKind.EXPORT,
                exportResult = BackupExportUiResult(
                    mode = BackupMode.FULL,
                    bytesWritten = 1024,
                    content = BackupContentSummary(
                        hosts = 0,
                        credentials = 0,
                        sshKeys = 0,
                        knownHosts = 0,
                        snippets = 0,
                        terminalProfiles = 1,
                        terminalThemes = 2,
                        keyboardProfiles = 3,
                        portableCredentialSecrets = 2,
                        portablePrivateKeys = 2,
                        customFonts = 4,
                    ),
                ),
                archive = BackupArchiveUiSummary(
                    header = BackupHeaderUiSummary(
                        mode = BackupMode.STANDARD,
                        createdAtEpochMillis = 1L,
                        appVersionName = "test",
                        payloadSchemaVersion = 1,
                    ),
                    content = BackupContentSummary(
                        hosts = 0,
                        credentials = 0,
                        sshKeys = 0,
                        knownHosts = 0,
                        snippets = 0,
                        terminalProfiles = 1,
                        terminalThemes = 2,
                        keyboardProfiles = 3,
                        portableCredentialSecrets = 2,
                        portablePrivateKeys = 2,
                        customFonts = 4,
                    ),
                    incompatibleRecords = 0,
                    skippedRecords = 0,
                    unresolvedReferences = 0,
                ),
            ),
        )
        setContent {
            MaterialTheme { BackupWorkflowDialogs(state, BackupSettingsActions.NONE) }
        }

        composeRule.onNodeWithText(
            "1 terminal profiles · 2 terminal themes · 3 keyboard profiles · 4 portable secrets · 4 custom fonts",
        ).assertIsDisplayed()

        composeRule.runOnIdle {
            state = BackupWorkflowUiState(
                step = BackupWorkflowStep.COMPLETED,
                completionKind = BackupCompletionKind.IMPORT,
                importResult = BackupImportResult(
                    strategy = BackupImportStrategy.MERGE,
                    hostsApplied = 0,
                    credentialsApplied = 0,
                    sshKeysApplied = 0,
                    knownHostsApplied = 0,
                    snippetsApplied = 0,
                    terminalProfilesApplied = 1,
                    terminalThemesApplied = 2,
                    keyboardProfilesApplied = 3,
                    unavailableSecretPlaceholders = 0,
                    skippedRecords = 0,
                    incompatibleRecords = 0,
                    recoveryMarkerRemoved = true,
                    customFontsApplied = 4,
                ),
            )
        }
        composeRule.onNodeWithText(
            "Applied 1 terminal profiles, 2 terminal themes, 3 keyboard profiles and 4 custom fonts.",
        ).assertIsDisplayed()
    }

    @Test
    fun dataManagersUseSettingsDetailsWhileAdvancedSecurityStaysHidden() {
        var sshKeysOpened = false
        var snippetsOpened = false
        setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(360.dp, 600.dp)) {
                    SettingsScreen(
                        state = completeState(),
                        initialCategory = null,
                        knownHosts = emptyList(),
                        moshExtension = MoshExtensionStatus.Absent.toUiState(),
                        actions = noOpActions(),
                        onForgetKnownHost = { _, _ -> },
                        onRefreshMoshExtension = {},
                        onOpenRendererLab = {},
                        onNavigateBack = {},
                        onOpenWorkspace = {},
                        onOpenTerminal = {},
                        onOpenSettings = {},
                        onOpenSshKeys = { sshKeysOpened = true },
                        keysContent = { query -> androidx.compose.material3.Text("Key list: $query") },
                        onOpenSnippets = { snippetsOpened = true },
                        onDismissMessage = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Security & privacy").assertDoesNotExist()
        composeRule.onNodeWithText("SSH keys").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Manage SSH keys").assertDoesNotExist()
        composeRule.runOnIdle { assertFalse(sshKeysOpened) }
        composeRule.onNodeWithContentDescription("Search keys").performTextInput("Deploy")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        composeRule.onNodeWithText("Key list: Deploy").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Clear settings search").performClick()

        composeRule.onNodeWithContentDescription("Open settings").performClick()
        composeRule.onNodeWithText("Snippets").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Manage snippets").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertTrue(snippetsOpened) }
    }

    private fun settingsRootLuminance(): Float = composeRule.onNodeWithTag("settings-visual-root")
        .captureToImage()
        .toPixelMap()[1, 1]
        .luminance()
}

@Composable
private fun TestSettingsScreen(modifier: Modifier = Modifier) {
    Box(modifier) {
        SettingsScreen(
            state = completeState(),
            initialCategory = null,
            knownHosts = emptyList(),
            moshExtension = MoshExtensionStatus.Absent.toUiState(),
            actions = noOpActions(),
            onForgetKnownHost = { _, _ -> },
            onRefreshMoshExtension = {},
            onOpenRendererLab = {},
            onNavigateBack = {},
            onOpenWorkspace = {},
            onOpenTerminal = {},
            onOpenSettings = {},
            onDismissMessage = {},
            safeContentInsets = WindowInsets(0),
        )
    }
}

private fun completeState(): SettingsUiState {
    val keyboardPreset = KeyboardPresets.general
    return SettingsUiState(
        terminalProfile = TerminalProfile(
            id = "df558cdb-05fb-50f3-baf9-e7dd6e911ce5",
            name = "Default terminal",
            themeId = "current",
            fontId = SettingsViewModel.SYSTEM_MONOSPACE_FONT_ID,
            fontSizeSp = 14f,
            lineHeightMultiplier = 1f,
            letterSpacingEm = 0f,
            cursorStyle = CursorStyle.BLOCK,
            scrollbackLines = 20_000,
            bell = BellSettings(),
            scroll = ScrollBehavior(),
            links = LinkBehavior(),
            createdAtEpochMillis = 1L,
            updatedAtEpochMillis = 1L,
        ),
        keyboardProfile = KeyboardProfile(
            id = "f23f85fd-3122-5f8b-b28a-d0320f402866",
            name = "Default keyboard",
            orderedActions = keyboardPreset.actions,
            layout = keyboardPreset.layout,
            modifierBehavior = keyboardPreset.modifierBehavior,
            hapticFeedbackEnabled = keyboardPreset.hapticFeedbackEnabled,
            keyRepeatEnabled = keyboardPreset.keyRepeatEnabled,
            inputMode = keyboardPreset.inputMode,
            tmuxPrefix = keyboardPreset.tmuxPrefix,
            createdAtEpochMillis = 1L,
            updatedAtEpochMillis = 1L,
        ),
        profilesLoading = false,
    )
}

private fun noOpActions() = SettingsActions(
    onAppearanceMode = {},
    onDynamicColor = {},
    onAccent = {},
    onTerminalTheme = {},
    onTerminalFont = {},
    onImportFont = {},
    onFontSize = {},
    onLineHeight = {},
    onLetterSpacing = {},
    onResetAppearance = {},
    onScrollback = {},
    onCursorStyle = {},
    onCursorBlink = {},
    onBell = {},
    onLinks = {},
    onScrollBehavior = {},
    onTermValue = {},
    onAlternateHistory = {},
    onMultilinePasteConfirmation = {},
    onResetTerminal = {},
    onKeyboardPreset = {},
    onKeyboardActions = {},
    onKeyboardLayout = {},
    onModifierBehavior = {},
    onKeyboardHaptics = {},
    onKeyRepeat = {},
    onInputMode = {},
    onTmuxPrefix = {},
    onResetKeyboard = {},
    onKeepScreenOn = {},
    onAppLockMode = {},
    onAppLockDelay = {},
    onScreenshotBlocking = {},
)

private fun customTheme() = CustomTerminalTheme(
    id = "10000000-0000-4000-8000-000000000001",
    name = "Ocean",
    foregroundArgb = 0xffeeeeee.toInt(),
    backgroundArgb = 0xff101820.toInt(),
    cursorArgb = 0xffffffff.toInt(),
    selectionArgb = 0xff304050.toInt(),
    ansi16Argb = List(16) { index -> 0xff000000.toInt() or index },
    boldUsesBrightColours = false,
    createdAtEpochMillis = 1,
    updatedAtEpochMillis = 2,
)

private fun Context.englishSettingsContext(): Context {
    val english = Configuration(resources.configuration).apply {
        setLocales(LocaleList.forLanguageTags("en"))
    }
    // Keep the Activity in the ContextWrapper chain for ActivityResultRegistryOwner lookup.
    return ContextThemeWrapper(this, 0).apply { applyOverrideConfiguration(english) }
}
