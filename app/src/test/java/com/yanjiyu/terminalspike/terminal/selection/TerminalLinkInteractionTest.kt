package com.yanjiyu.terminalspike.terminal.selection

import com.yanjiyu.terminalspike.terminal.model.TerminalHyperlink
import com.yanjiyu.terminalspike.terminal.model.TerminalLine
import com.yanjiyu.terminalspike.terminal.model.TerminalStyle
import com.yanjiyu.terminalspike.terminal.model.TerminalRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalLinkInteractionTest {
    private val anchor = TerminalLineAnchor(TerminalLineSpace.PRIMARY_HISTORY, 7L)

    @Test
    fun osc8HitTestingUsesRetainedCellGeometry() {
        val line = TerminalLine.styled(
            listOf(
                TerminalRun("prompt ", startColumn = 0, columnWidth = 7),
                TerminalRun(
                    "docs",
                    hyperlink = TerminalHyperlink("https://example.test/docs", "help"),
                    startColumn = 7,
                    columnWidth = 4,
                ),
            ),
        )
        val selectable = TerminalSelectableLine(anchor, line)

        val target = TerminalLinkResolver.find(selectable, 9, osc8Enabled = true, plainTextUrlsEnabled = false)

        assertEquals("https://example.test/docs", target?.uri)
        assertEquals("help", target?.id)
        assertEquals(TerminalLinkSource.OSC8, target?.source)
        assertEquals(7, target?.startColumn)
        assertEquals(11, target?.endColumn)
        assertNull(TerminalLinkResolver.find(selectable, 6, true, false))
        assertNull(TerminalLinkResolver.find(selectable, 9, false, false))
    }

    @Test
    fun boundedPlainHttpDetectionDropsSentencePunctuation() {
        val selectable = TerminalSelectableLine(
            anchor,
            TerminalLine.plain("See https://example.test/path?q=1, then continue"),
        )

        val target = TerminalLinkResolver.find(selectable, 15, osc8Enabled = false, plainTextUrlsEnabled = true)

        assertEquals("https://example.test/path?q=1", target?.uri)
        assertEquals(TerminalLinkSource.PLAIN_TEXT, target?.source)
    }

    @Test
    fun codexParenthesizedPlainUrlExcludesTheOpeningDelimiter() {
        val selectable = TerminalSelectableLine(
            anchor,
            TerminalLine.plain("• Google (https://www.google.com)"),
        )

        val target = TerminalLinkResolver.find(
            selectable,
            column = 20,
            osc8Enabled = false,
            plainTextUrlsEnabled = true,
        )

        assertEquals("https://www.google.com", target?.uri)
        assertEquals(10, target?.startColumn)
        assertEquals(32, target?.endColumn)
    }

    @Test
    fun plainUrlKeepsParenthesesInsideItsPath() {
        val selectable = TerminalSelectableLine(
            anchor,
            TerminalLine.plain("See https://example.test/a(b)c"),
        )

        val target = TerminalLinkResolver.find(
            selectable,
            column = 27,
            osc8Enabled = false,
            plainTextUrlsEnabled = true,
        )

        assertEquals("https://example.test/a(b)c", target?.uri)
    }

    @Test
    fun feedbackUrlStopsBeforeClosingParenthesisAndChineseProse() {
        val uri = "http://localhost:5173/ai/feedback"
        val text = "($uri)，或看完整实测记录和截图"
        val selectable = TerminalSelectableLine(anchor, TerminalLine.plain(text))
        for (column in 1..uri.length) {
            val target = TerminalLinkResolver.find(selectable, column, false, true)
            assertEquals(uri, target?.uri)
            assertEquals(1 + uri.length, target?.endColumn)
        }
        for (column in (1 + uri.length) until text.length) {
            assertNull(TerminalLinkResolver.find(selectable, column, false, true))
        }
        assertEquals(uri, TerminalLinkResolver.find(
            linkSource(TerminalLine.plain("(http://localhost:5173/ai/", softWrappedToNext = true),
                TerminalLine.plain("feedback)，或看完整实测记录和截图")),
            1, 3, false, true,
        )?.uri)
    }

    @Test
    fun urlKeepsBalancedPathParenthesesAndUnicodeButExcludesSurroundingProse() {
        for ((text, expected) in listOf(
            "(https://example.test/a(b))后续文字" to "https://example.test/a(b)",
            "https://example.test/中文，后续文字" to "https://example.test/中文",
            "https://example.test/a%29b" to "https://example.test/a%29b",
        )) {
            assertEquals(expected, TerminalLinkResolver.find(
                TerminalSelectableLine(anchor, TerminalLine.plain(text)), 10, false, true,
            )?.uri)
        }
    }

    @Test
    fun openingPolicyAllowsAbsoluteWebAndObsidianUris() {
        assertTrue(TerminalLinkPolicy.canOpen("https://example.test/a"))
        assertTrue(TerminalLinkPolicy.canOpen("http://127.0.0.1:8080"))
        assertTrue(TerminalLinkPolicy.canOpen("obsidian://open?vault=Obsjiyu&file=note"))
        assertFalse(TerminalLinkPolicy.canOpen("obsidian:///missing-action"))
        assertFalse(TerminalLinkPolicy.canOpen("obsidian://open?file=%B"))
        assertFalse(TerminalLinkPolicy.canOpen("intent://open#Intent;scheme=obsidian;end"))
        assertFalse(TerminalLinkPolicy.canOpen("javascript:alert(1)"))
        assertFalse(TerminalLinkPolicy.canOpen("file:///etc/passwd"))
        assertFalse(TerminalLinkPolicy.canOpen("https:///missing-host"))
        assertFalse(TerminalLinkPolicy.canOpen("https://example.test/a b"))
        assertFalse(TerminalLinkPolicy.canOpen("https://example.test/ab\u202Etxt"))
        assertFalse(TerminalLinkPolicy.canOpen("https://example.test/\uFFFD"))
    }

    @Test
    fun openingPolicyRejectsSupplementaryFormatsInPathsAndQueries() {
        for (format in listOf("\uDB40\uDC01", "\uDB40\uDC20", "\uD834\uDD73")) {
            for (uri in listOf(
                "https://example.test/a${format}b",
                "http://127.0.0.1:8080/?q=a${format}b",
                "obsidian://open?file=a${format}b",
            )) {
                assertFalse(TerminalLinkPolicy.canOpen(uri))
            }
        }
    }

    @Test
    fun openingPolicyRejectsIsolatedUtf16Surrogates() {
        for (surrogate in listOf("\uD800", "\uDC00")) {
            assertFalse(TerminalLinkPolicy.canOpen("https://example.test/a${surrogate}b"))
        }
    }

    @Test
    fun openingPolicyKeepsVisibleSupplementaryAndEncodedInternationalPaths() {
        for (uri in listOf(
            "https://example.test/中文/🚀?q=שלום",
            "http://127.0.0.1:8080/%E4%B8%AD%E6%96%87",
            "obsidian://open?file=notes%2F中文🚀",
        )) {
            assertTrue(TerminalLinkPolicy.canOpen(uri))
        }
    }

    @Test
    fun unsafeOsc8MetadataCanBeCopiedButCannotBeOpened() {
        val target = TerminalLinkResolver.find(
            selectable = TerminalSelectableLine(
                anchor,
                TerminalLine.styled(
                    listOf(
                        TerminalRun(
                            "local",
                            hyperlink = TerminalHyperlink("file:///tmp/output"),
                            startColumn = 0,
                            columnWidth = 5,
                        ),
                    ),
                ),
            ),
            column = 2,
            osc8Enabled = true,
            plainTextUrlsEnabled = false,
        )

        assertEquals("file:///tmp/output", target?.uri)
        assertFalse(TerminalLinkPolicy.canOpen(requireNotNull(target).uri))
    }

    @Test
    fun plainTextUrlResolvesAndSelectsAcrossThreeSoftWrappedRows() {
        val source = linkSource(
            TerminalLine.plain("See https://example.", softWrappedToNext = true),
            TerminalLine.plain("test/a/very/long/", softWrappedToNext = true),
            TerminalLine.plain("path?q=1 now"),
        )

        val target = TerminalLinkResolver.find(
            source = source,
            row = 1,
            column = 5,
            osc8Enabled = false,
            plainTextUrlsEnabled = true,
        )

        assertEquals("https://example.test/a/very/long/path?q=1", target?.uri)
        assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
        assertEquals(4, target?.startColumn)
        assertEquals(source.selectionLineAt(2)?.anchor, target?.endLine)
        assertEquals(8, target?.endColumn)

        val selection = TerminalSelectionModel()
        assertTrue(selection.selectLink(source, requireNotNull(target)))
        assertEquals("https://example.test/a/very/long/path?q=1", selection.selectedText(source))
        assertEquals(listOf(0, 1, 2), selection.segments(source).map { it.row })
    }

    @Test
    fun osc8LinkSpanExpandsAcrossSoftWrappedRowsWithMatchingMetadata() {
        val hyperlink = TerminalHyperlink("https://example.test/a/very/long/path", "wrapped")
        val source = linkSource(
            TerminalLine.styled(
                listOf(
                    TerminalRun("prefix ", startColumn = 0, columnWidth = 7),
                    TerminalRun("https://example.", hyperlink = hyperlink, startColumn = 7, columnWidth = 16),
                ),
                softWrappedToNext = true,
            ),
            TerminalLine.styled(
                listOf(TerminalRun("test/a/very/long/", hyperlink = hyperlink, startColumn = 0, columnWidth = 17)),
                softWrappedToNext = true,
            ),
            TerminalLine.styled(
                listOf(
                    TerminalRun("path", hyperlink = hyperlink, startColumn = 0, columnWidth = 4),
                    TerminalRun(" suffix", startColumn = 4, columnWidth = 7),
                ),
            ),
        )

        val target = TerminalLinkResolver.find(source, 1, 3, osc8Enabled = true, plainTextUrlsEnabled = false)

        assertEquals(hyperlink.uri, target?.uri)
        assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
        assertEquals(7, target?.startColumn)
        assertEquals(source.selectionLineAt(2)?.anchor, target?.endLine)
        assertEquals(4, target?.endColumn)
    }

    @Test
    fun codexPaintedProductUrlResolvesFromEitherRowBesideSidebar() {
        val source = linkSource(
            paintedLink("spaces │    可以打开 (", "http://localhost:5173/products/"),
            paintedLink("main   │    ", "demo_hv_feedback_20261002_cu630_rebuilt/0", "), Feedback 界面"),
        )
        val expected = "http://localhost:5173/products/demo_hv_feedback_20261002_cu630_rebuilt/0"
        for ((row, column) in listOf(0 to 26, 1 to 18)) {
            val target = TerminalLinkResolver.find(source, row, column, true, true)
            assertEquals(expected, target?.uri)
            assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
            assertEquals(source.selectionLineAt(1)?.anchor, target?.endLine)
            assertEquals(53, target?.endColumn)
        }
    }

    @Test
    fun codexPaintedApprovalUrlResolvesFromAllThreeRows() {
        val parts = listOf("http://", "localhost:5173/ai/feedback/changes/6189368c-d28b-4cc0-ae4f-", "bb6ed90d9bad")
        val source = linkSource(
            paintedLink("main │          (", parts[0], "  "),
            paintedLink("     │  ", parts[1]),
            paintedLink("     │  ", parts[2], ")审阅后点击 Approve and apply"),
        )
        for ((row, column) in listOf(0 to 20, 1 to 12, 2 to 12)) {
            assertEquals(parts.joinToString(""), TerminalLinkResolver.find(source, row, column, true, true)?.uri)
        }
        assertNull(TerminalLinkResolver.find(source, 1, 2, true, true))
    }

    @Test
    fun paintedLinksDoNotJoinSeparateUrlsOrOrdinaryFollowingText() {
        val first = paintedLink("  ", "https://example.test/a")
        for (next in listOf(
            paintedLink("  ", "https://other.test/b"),
            TerminalLine.plain("  ordinary-text"),
            paintedLink("  prose before ", "unrelated"),
            TerminalLine.plain(""),
        )) {
            assertEquals("https://example.test/a", TerminalLinkResolver.find(linkSource(first, next), 0, 5, true, true)?.uri)
        }
        val source = linkSource(paintedLink("  ", "https://example.test/a", ")"), paintedLink("  ", "unrelated"))
        assertEquals("https://example.test/a", TerminalLinkResolver.find(source, 0, 5, true, true)?.uri)
        assertNull(TerminalLinkResolver.find(source, 1, 5, true, true))
    }

    @Test
    fun obsidianLinkPreservesEncodedChinesePathAcrossCodexAndHerdrRows() {
        val parts = listOf(
            "obsidian://open?vault=Obsjiyu&file=projects%2FCable-flow%2F",
            "code-review%2Fphase-2%2F%E6%96%87%E4%BB%B6",
            "%E5%9C%B0%E5%9B%BE",
        )
        val uri = parts.joinToString("")
        val plain = TerminalSelectableLine(anchor, TerminalLine.plain("(2026: $uri)"))
        // Codex's Markdown link presentation can place a URL directly after '('.
        val parenthesized = TerminalSelectableLine(anchor, TerminalLine.plain("[note]($uri)"))
        assertEquals(uri, TerminalLinkResolver.find(plain, 20, false, true)?.uri)
        assertEquals(uri, TerminalLinkResolver.find(parenthesized, 20, false, true)?.uri)
        assertTrue(TerminalLinkPolicy.canOpen(uri))
        val wrapped = linkSource(
            TerminalLine.plain(parts[0], softWrappedToNext = true),
            TerminalLine.plain(parts[1], softWrappedToNext = true),
            TerminalLine.plain(parts[2]),
        )
        val painted = linkSource(
            paintedLink("  (", parts[0]),
            paintedLink("  ", parts[1]),
            paintedLink("  ", parts[2], ")"),
        )
        for (source in listOf(wrapped, painted)) {
            for (row in 0..2) {
                val target = TerminalLinkResolver.find(source, row, 8, true, true)
                assertEquals(uri, target?.uri)
                val selection = TerminalSelectionModel()
                assertTrue(selection.selectLink(source, requireNotNull(target)))
                if (source === wrapped) assertEquals(uri, selection.selectedText(source))
                assertEquals(source.selectionLineAt(0)?.anchor, target.line)
                assertEquals(source.selectionLineAt(2)?.anchor, target.endLine)
            }
        }
    }

    @Test
    fun codexPlainAddressKeepsPortFromScreenshotOnEitherRow() {
        val uri = "https://livesync.tail719241.ts.net:18443"
        val source = linkSourceWithWidth(39,
            TerminalLine.plain("  " + uri.dropLast(3)),
            TerminalLine.plain("443"),
        )
        for ((row, column) in listOf(0 to 15, 1 to 1)) {
            val target = TerminalLinkResolver.find(source, row, column, true, true)
            assertEquals(uri, target?.uri)
            assertEquals(2, target?.startColumn)
            assertEquals(3, target?.endColumn)
            assertEquals(source.selectionLineAt(1)?.anchor, target?.endLine)
        }
    }

    @Test
    fun paintedPlainUrlResolvesFromEveryCharacterAcrossArbitraryBreaks() {
        val uri = "https://example.test:18443/long/path(a)/more?q=hello%20world&other=value#section"
        val width = 24
        // Move each part of the URL (including its scheme) across the first row boundary.
        for (firstPartLength in 1..width) {
            val prefix = if (firstPartLength < width) " ".repeat(width - firstPartLength - 1) + "(" else ""
            val lines = (prefix + uri + ")，后续文字").chunked(width).map { TerminalLine.plain(it) }
            val source = linkSourceWithWidth(width, *lines.toTypedArray())
            for (index in uri.indices) {
                val offset = prefix.length + index
                val target = TerminalLinkResolver.find(source, offset / width, offset % width, true, true)
                assertEquals("firstPart=$firstPartLength index=$index", uri, target?.uri)
                assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
                assertEquals(source.selectionLineAt((prefix.length + uri.length - 1) / width)?.anchor, target?.endLine)
            }
        }
    }

    @Test
    fun plainPaintedUrlsDoNotJoinShortLinesBlankRowsIndentedTextOrSeparateLinks() {
        val uri = "https://example.test/abc"
        for (next in listOf("", "  continuation", "https://other.test/")) {
            val source = linkSourceWithWidth(uri.length, TerminalLine.plain(uri), TerminalLine.plain(next))
            assertEquals(uri, TerminalLinkResolver.find(source, 0, 10, true, true)?.uri)
        }
        val source = linkSourceWithWidth(80, TerminalLine.plain(uri), TerminalLine.plain("more"))
        assertEquals(uri, TerminalLinkResolver.find(source, 0, 10, true, true)?.uri)
        assertNull(TerminalLinkResolver.find(source, 1, 1, true, true))
    }

    @Test
    fun indentedLoginUrlResolvesAndCopiesFromEveryPaintedRow() {
        val uri = "https://claude.ai/oauth/authorize?client_id=example&redirect_uri=" +
            "https%3A%2F%2Fconsole.anthropic.com%2Foauth%2Fcode&code_challenge=" +
            "a".repeat(1200) + "&state=keep-exactly&scope=user%3Ainference"
        val parts = uri.chunked(30)
        val source = linkSourceWithWidth(32, *parts.map { TerminalLine.plain("  $it") }.toTypedArray())
        for (row in parts.indices) {
            val target = requireNotNull(TerminalLinkResolver.find(source, row, 3, true, true))
            assertEquals("row=$row", uri, target.uri)
            assertTrue(TerminalLinkPolicy.canOpen(target.uri))
            assertEquals(2, target.startColumn)
            assertEquals(source.selectionLineAt(parts.lastIndex)?.anchor, target.endLine)
            // Copy uses the resolved URI, not the indented, hard-wrapped selection text.
            assertFalse(target.uri.contains('\n'))
        }
    }

    @Test
    fun urlBeyondScanLimitIsNotOpenedAsATruncatedLoginUrl() {
        val uri = "https://example.test/?state=" + "x".repeat(8192)
        assertNull(TerminalLinkResolver.find(
            TerminalSelectableLine(anchor, TerminalLine.plain(uri)), 12, false, true,
        ))
    }

    @Test
    fun agyPlainWrappedUrlsResolveBesideHerdrSidebarWithRightPadding() {
        val zhUrl = "http://100.102.70.20:5173/documentation/zh-CN/app/multi_level_calculation/factor-and-weight-calculation"
        val enUrl = "http://100.102.70.20:5173/documentation/en/app/multi_level_calculation/factor-and-weight-calculation"
        val row0 = "main ↑1 +741 ~280 ?2  │      简体中文版: http://100.102.70.20:5173/documentation/zh-CN/app/multi_level_c"
        val row1 = "• 1 /projects/cable   │      alculation/factor-and-weight-calculation"
        val row2 = "○ 2 Night Feeding     │    •"
        val row3 = "○ 3 Night Batch Code  │      英文原版: http://100.102.70.20:5173/documentation/en/app/multi_level_calcul"
        val row4 = "○ 4 [Image #1]        │      ation/factor-and-weight-calculation"
        val row5 = "○ 5 Documentation     │    • 中文文档首页: http://100.102.70.20:5173/documentation/zh-CN"
        // Simulate 4 columns of right margin inside the pane beyond the wrapped content column.
        val terminalWidth = TerminalLineGeometry.columnCount(TerminalLine.plain(row3)) + 4
        val source = linkSourceWithWidth(
            terminalWidth,
            TerminalLine.plain(row0),
            TerminalLine.plain(row1),
            TerminalLine.plain(row2),
            TerminalLine.plain(row3),
            TerminalLine.plain(row4),
            TerminalLine.plain(row5),
        )

        val zhStartCol = TerminalLineGeometry.columnAtOffset(TerminalLine.plain(row0), row0.indexOf("http://"))
        val enStartCol = TerminalLineGeometry.columnAtOffset(TerminalLine.plain(row3), row3.indexOf("http://"))
        val contCol = TerminalLineGeometry.columnAtOffset(TerminalLine.plain(row4), row4.indexOf("ation/"))

        for ((row, column) in listOf(0 to zhStartCol + 5, 1 to contCol + 4)) {
            val target = TerminalLinkResolver.find(source, row, column, osc8Enabled = true, plainTextUrlsEnabled = true)
            assertEquals("row=$row", zhUrl, target?.uri)
            assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
            assertEquals(source.selectionLineAt(1)?.anchor, target?.endLine)
        }
        for ((row, column) in listOf(3 to enStartCol + 5, 4 to contCol + 4)) {
            val target = TerminalLinkResolver.find(source, row, column, osc8Enabled = true, plainTextUrlsEnabled = true)
            assertEquals("row=$row", enUrl, target?.uri)
            assertEquals(source.selectionLineAt(3)?.anchor, target?.line)
            assertEquals(source.selectionLineAt(4)?.anchor, target?.endLine)
        }
        // Sidebar cells on the same row must not resolve to the pane's URL.
        assertNull(TerminalLinkResolver.find(source, 3, 4, true, true))
    }

    @Test
    fun claudeIndentedLoginUrlResolvesBesideSidebarAndWithRightMargin() {
        val uri = "https://claude.ai/oauth/authorize?client_id=example&redirect_uri=" +
            "https%3A%2F%2Fconsole.anthropic.com%2Foauth%2Fcode&state=keep-exactly"
        val parts = uri.chunked(32)
        val lines = parts.mapIndexed { index, part ->
            val sidebar = "tab$index  │  "
            TerminalLine.plain(sidebar + part)
        }
        val width = TerminalLineGeometry.columnCount(lines.first()) + 3
        val source = linkSourceWithWidth(width, *lines.toTypedArray())

        for (row in parts.indices) {
            val target = TerminalLinkResolver.find(source, row, 12, true, true)
            assertEquals("row=$row", uri, target?.uri)
            assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
            assertEquals(source.selectionLineAt(parts.lastIndex)?.anchor, target?.endLine)
        }
    }

    @Test
    fun plainUrlInsideBorderedBoxResolvesAcrossWrappedRows() {
        val uri = "https://livesync.tail719241.ts.net:18443/api/v1/status"
        val row0 = "│  https://livesync.tail719241.ts.net:18  │"
        val row1 = "│  443/api/v1/status                      │"
        val row2 = "└─────────────────────────────────────────┘"
        val source = linkSourceWithWidth(
            80,
            TerminalLine.plain(row0),
            TerminalLine.plain(row1),
            TerminalLine.plain(row2),
        )

        for ((row, col) in listOf(0 to 10, 1 to 6)) {
            val target = TerminalLinkResolver.find(source, row, col, true, true)
            assertEquals("row=$row", uri, target?.uri)
            assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
            assertEquals(source.selectionLineAt(1)?.anchor, target?.endLine)
        }
    }

    @Test
    fun widePaneFixedWidthMarkdownWrapsPlainUrlCleanly() {
        val uri = "http://100.102.70.20:5173/documentation/en/app/multi_level_calculation/factor-and-weight-calculation"
        val source = linkSourceWithWidth(
            140,
            TerminalLine.plain("This paragraph wraps at column 80 inside a wide foldable screen so the text stay"),
            TerminalLine.plain("s comfortable to read across multiple consecutive lines of markdown output here."),
            TerminalLine.plain("  English: http://100.102.70.20:5173/documentation/en/app/multi_level_calculatio"),
            TerminalLine.plain("  n/factor-and-weight-calculation"),
        )

        for ((row, col) in listOf(2 to 20, 3 to 6)) {
            val target = TerminalLinkResolver.find(source, row, col, true, true)
            assertEquals("row=$row", uri, target?.uri)
            assertEquals(source.selectionLineAt(2)?.anchor, target?.line)
            assertEquals(source.selectionLineAt(3)?.anchor, target?.endLine)
        }
    }

    @Test
    fun paddedRightMarginDoesNotGlueFollowingProseOntoPlainUrl() {
        val cases = listOf(
            "Check out https://example.test/docs/getting-started/guide" to "Then run the build script.",
            "Check out https://example.test/docs/getting-started/guide/" to "Then run the build script.",
            "Check out https://example.test/docs/getting-started/guide" to "然后运行构建脚本检查结果。",
            "Check out https://example.test/docs/getting-started/guide" to "Done.",
        )
        for ((first, second) in cases) {
            val expected = first.substringAfter("Check out ")
            val source = linkSourceWithWidth(
                first.length + 4,
                TerminalLine.plain(first),
                TerminalLine.plain(second),
            )
            val target = TerminalLinkResolver.find(source, 0, 18, true, true)
            assertEquals("second=$second", expected, target?.uri)
            assertEquals(source.selectionLineAt(0)?.anchor, target?.endLine)
        }
    }

    @Test
    fun doubleWrappedObsidianLinkOnNarrowCoverScreenResolvesAcrossAllFiveRows() {
        val uri = "obsidian://open?vault=Obsidian-syncthing&file=projects%2Fcable-flow%2Fplan%2Fqueue%2F" +
            "AI%E8%81%8A%E5%A4%A9%E5%81%9A%E4%B8%80%E4%B8%AA%E9%BB%84%E9%87%91%E6%A0%B7%E4%BE%8B-N2XH-3x95-20261127.plan"
        val row0 = "  结果已写回 黄金样例计划 (obsidian://open?vault=Ob"
        val row1 = "sidian-syncthing&file=projects%2Fcabl"
        val row2 = "  e-flow%2Fplan%2Fqueue%2FAI%E8%81%8A%E5%A4%A9%E5%8"
        val row3 = "1%9A%E4%B8%80%E4%B8%AA%E9%BB%84%E9%87"
        val row4 = "  %91%E6%A0%B7%E4%BE%8B-N2XH-3x95-20261127.plan)。"
        val row5 = "文首有两个问题需要你决定："
        val width = TerminalLineGeometry.columnCount(TerminalLine.plain(row0))

        for (softWrapped in listOf(true, false)) {
            val source = linkSourceWithWidth(
                width,
                TerminalLine.plain(row0, softWrappedToNext = softWrapped),
                TerminalLine.plain(row1),
                TerminalLine.plain(row2, softWrappedToNext = softWrapped),
                TerminalLine.plain(row3),
                TerminalLine.plain(row4),
                TerminalLine.plain(row5),
            )
            val startCol = TerminalLineGeometry.columnAtOffset(TerminalLine.plain(row0), row0.indexOf("obsidian://"))
            for ((row, col) in listOf(0 to startCol + 4, 1 to 10, 2 to 6, 3 to 10, 4 to 8)) {
                val target = TerminalLinkResolver.find(source, row, col, osc8Enabled = true, plainTextUrlsEnabled = true)
                assertEquals("softWrapped=$softWrapped row=$row", uri, target?.uri)
                assertEquals(source.selectionLineAt(0)?.anchor, target?.line)
                assertEquals(source.selectionLineAt(4)?.anchor, target?.endLine)
            }
            assertNull(TerminalLinkResolver.find(source, 5, 4, true, true))
        }
    }

    @Test
    fun overflowedPlainUrlDoesNotGlueFollowingIndentedProse() {
        val uri = "https://example.test/very/long/path/to/the/documentation"
        val row0 = "  Check out https://example.test/very/long/path/t"
        val row1 = "o/the/documentation"
        val row2 = "  Then run the build script to verify it."
        val width = TerminalLineGeometry.columnCount(TerminalLine.plain(row0))
        val source = linkSourceWithWidth(
            width,
            TerminalLine.plain(row0, softWrappedToNext = true),
            TerminalLine.plain(row1),
            TerminalLine.plain(row2),
        )
        val target = TerminalLinkResolver.find(source, 0, 18, true, true)
        assertEquals(uri, target?.uri)
        assertEquals(source.selectionLineAt(1)?.anchor, target?.endLine)
    }

    private fun linkSourceWithWidth(width: Int, vararg lines: TerminalLine): TerminalSelectionSource =
        object : TerminalSelectionSource by linkSource(*lines) {
            override val selectionColumnCount: Int = width
        }

    private fun paintedLink(prefix: String, url: String, suffix: String = ""): TerminalLine =
        TerminalLine.styled(listOf(
            TerminalRun(prefix),
            TerminalRun(url, TerminalStyle(underline = true)),
            TerminalRun(suffix),
        ))

    private fun linkSource(vararg lines: TerminalLine): TerminalSelectionSource =
        object : TerminalSelectionSource {
            override val selectionLineCount: Int = lines.size

            override fun selectionLineAt(index: Int): TerminalSelectableLine? =
                lines.getOrNull(index)?.let { line ->
                    TerminalSelectableLine(
                        TerminalLineAnchor(TerminalLineSpace.PRIMARY_HISTORY, index.toLong()),
                        line,
                    )
                }

            override fun selectionIndexOf(anchor: TerminalLineAnchor): Int? =
                anchor.id.toInt().takeIf {
                    anchor.space == TerminalLineSpace.PRIMARY_HISTORY && it in lines.indices
                }
        }
}
