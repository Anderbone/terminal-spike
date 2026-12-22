package com.yanjiyu.terminalspike.terminal

import com.yanjiyu.terminalspike.connection.HerdrPaneArea
import com.yanjiyu.terminalspike.terminal.model.TerminalLine
import com.yanjiyu.terminalspike.terminal.selection.TerminalLineGeometry

/** Client-owned navigation in Herdr 0.9.x; API pane coordinates exclude this chrome. */
internal object HerdrNavigationChrome {
    fun outputArea(screen: List<TerminalLine>, columns: Int, rows: Int): HerdrPaneArea? {
        if (screen.size != rows || rows < 3) return null
        val sidebarColumns = sidebarColumns(screen, columns)
            ?: desktopSidebarExpand(screen, columns, rows)?.let { COMPACT_SIDEBAR_COLUMNS }
        if (sidebarColumns != null) {
            val tabRows = tabRows(screen, sidebarColumns, rows)
            if (tabRows.size > 1) return null
            return HerdrPaneArea(sidebarColumns, if (tabRows.singleOrNull() == 0) 1 else 0,
                columns - sidebarColumns, rows - tabRows.size)
        }
        // The two-row mobile header remains present behind its switcher. Only the
        // live Switch affordance permits an overlay; close/× means it is covered.
        val hasTopTabs = hasTabStrip(screen[0], 0)
        for (top in mobileBarTops(rows, hasTopTabs)) {
            val header = screen[top + 1]
            val firstDivider = header.text.indexOf('│')
            if (firstDivider < 0) continue
            val lastDivider = header.text.lastIndexOf('│')
            val rightButton = TerminalLineGeometry.columnAtOffset(header, lastDivider) in
                maxOf(0, columns - 11) until columns &&
                header.text.substring(lastDivider + 1).trim() == "switch"
            val leftButton = TerminalLineGeometry.columnAtOffset(header, firstDivider) in 1..10 &&
                header.text.substring(0, firstDivider).trim() == "switch"
            if (rightButton || leftButton) {
                val tabHeight = if (hasTopTabs) 1 else 0
                return HerdrPaneArea(0, if (top <= 1) top + 2 else tabHeight, columns, rows - 2 - tabHeight)
            }
        }
        return null
    }

    fun desktopSidebarCollapse(
        screen: List<TerminalLine>, columns: Int, rows: Int, sidebarColumns: Int,
    ): Pair<Int, Int>? {
        if (screen.size != rows || rows < 2 || sidebarColumns !in 4 until columns) return null
        val column = sidebarColumns - 1
        return (column to 0).takeIf { hasGlyphAt(screen[0], column, '«') }
    }

    fun desktopSidebarExpand(screen: List<TerminalLine>, columns: Int, rows: Int): Pair<Int, Int>? {
        if (screen.size != rows || rows < 2 || columns <= COMPACT_SIDEBAR_COLUMNS) return null
        // Compact mode reserves the fourth cell for the divider. The button
        // sits at the midpoint of the remaining three cells on the last row.
        val column = (COMPACT_SIDEBAR_COLUMNS - 1) / 2
        if (!hasGlyphAt(screen.last(), column, '»')) return null
        if (screen.any { !hasGlyphAt(it, COMPACT_SIDEBAR_COLUMNS - 1, '│') }) return null
        return column to rows - 1
    }

    private const val COMPACT_SIDEBAR_COLUMNS = 4

    private fun hasGlyphAt(line: TerminalLine, column: Int, glyph: Char): Boolean {
        val position = TerminalLineGeometry.positionAtColumn(line, column)
        return position.column == column && line.text.getOrNull(position.textOffset) == glyph
    }

    fun swipeTarget(
        screen: List<TerminalLine>, columns: Int, rows: Int, startColumn: Int,
        open: Boolean, reportedSidebarColumns: Int?,
    ): Pair<Int, Int>? {
        if (screen.size != rows || rows < 2) return null
        val expand = desktopSidebarExpand(screen, columns, rows)
        if (expand != null) return expand.takeIf { open && startColumn in 0 until columns }
        val sidebar = sidebarColumns(screen, columns) ?: reportedSidebarColumns
        val collapse = sidebar?.let { desktopSidebarCollapse(screen, columns, rows, it) }
        if (collapse != null) return collapse.takeIf { !open && startColumn in 0 until columns }
        return if (open) switcherOpen(screen, columns, rows) else switcherClose(screen, columns, rows)
    }

    /** Resolve only a visible mobile navigation button, never text inside the pane. */
    fun switcherOpen(screen: List<TerminalLine>, columns: Int, rows: Int): Pair<Int, Int>? {
        val area = outputArea(screen, columns, rows) ?: return null
        if (area.x != 0 || area.rows >= rows - 1) return null
        val hasTopTabs = hasTabStrip(screen[0], 0)
        for (top in mobileBarTops(rows, hasTopTabs)) {
            val header = screen[top + 1]
            val divider = header.text.indexOf('│')
            if (divider < 0) continue
            val lastDivider = header.text.lastIndexOf('│')
            val right = TerminalLineGeometry.columnAtOffset(header, lastDivider)
            if (right in maxOf(0, columns - 11) until columns &&
                header.text.substring(lastDivider + 1).trim() == "switch"
            ) return (right + 1).coerceAtMost(columns - 1) to (top + 1)
            val left = TerminalLineGeometry.columnAtOffset(header, divider)
            if (left in 1..10 && header.text.substring(0, divider).trim() == "switch") {
                return 1 to (top + 1)
            }
        }
        return null
    }

    /** Visible switcher body, excluding its navigation bar and horizontal rule. */
    private fun mobileSwitcherBody(screen: List<TerminalLine>, columns: Int, rows: Int): IntRange? {
        if (screen.size != rows || rows < 4) return null
        val hasTopTabs = hasTabStrip(screen[0], 0)
        for (top in mobileBarTops(rows, hasTopTabs)) {
            val first = screen[top].text.split('│')
            val second = screen[top + 1].text.split('│')
            if (first.size != 2 || second.size != 2) continue
            val titleSide = first.indexOfFirst { it.trim() == "switch" }
            if (titleSide < 0) continue
            val buttonSide = 1 - titleSide
            if (first[buttonSide].trim() != "close" && second[buttonSide].trim() !in listOf("close", "×")) continue
            val divider = TerminalLineGeometry.columnAtOffset(screen[top], screen[top].text.indexOf('│'))
            if (divider !in 1..10 && divider !in maxOf(0, columns - 11) until columns) continue
            val rule = if (top <= 1) top + 2 else top - 1
            val ruleText = screen[rule].text.trim()
            if (ruleText.isEmpty() || ruleText.any { it != '─' }) continue
            return if (top <= 1) top + 3 until rows else (if (hasTopTabs) 1 else 0) until rule
        }
        return null
    }

    private fun mobileBarTops(rows: Int, hasTopTabs: Boolean): List<Int> =
        if (hasTopTabs) listOf(0, 1, rows - 2).distinct() else listOf(0, rows - 2).distinct()

    /** Navigate mode consumes tab clicks until its visible close button is pressed. */
    fun switcherCloseForTabClick(
        screen: List<TerminalLine>, columns: Int, rows: Int, column: Int, row: Int,
    ): Pair<Int, Int>? {
        if (column !in 0 until columns || row != 0 ||
            mobileSwitcherBody(screen, columns, rows) == null ||
            !hasTabStrip(screen[0], 0)
        ) return null
        val addTab = screen[0].runs.firstOrNull {
            it.columnWidth in 1..3 && it.text.trim() == "+"
        } ?: return null
        if (column >= addTab.startColumn + addTab.columnWidth) return null
        return switcherClose(screen, columns, rows)
    }

    /** Close only a verified mobile Switch panel; desktop sidebars stay expanded. */
    fun switcherClose(screen: List<TerminalLine>, columns: Int, rows: Int): Pair<Int, Int>? {
        if (mobileSwitcherBody(screen, columns, rows) == null) return null
        val hasTopTabs = hasTabStrip(screen[0], 0)
        for (top in mobileBarTops(rows, hasTopTabs)) {
            val header = screen[top]
            val divider = header.text.indexOf('│')
            if (divider < 0) continue
            val sides = header.text.split('│')
            if (sides.size != 2 || sides.none { it.trim() == "switch" }) continue
            val dividerColumn = TerminalLineGeometry.columnAtOffset(header, divider)
            return (if (sides[0].trim() == "switch") dividerColumn + 1 else 1) to top
        }
        return null
    }

    fun isContextMenuCell(
        screen: List<TerminalLine>,
        columns: Int,
        rows: Int,
        column: Int,
        row: Int,
    ): Boolean {
        if (screen.size != rows || column !in 0 until columns || row !in 0 until rows) return false
        mobileSwitcherBody(screen, columns, rows)?.let { return row in it }
        val sidebarColumns = sidebarColumns(screen, columns) ?: return isTabCell(screen, columns, rows, column, row)
        if (column < sidebarColumns) return true
        if (row != 0 && row != rows - 1) return false
        return tabRows(screen, sidebarColumns, rows).singleOrNull() == row
    }

    /** Existing tabs in verified desktop or mobile chrome, excluding the new-tab control. */
    fun isTabCell(screen: List<TerminalLine>, columns: Int, rows: Int, column: Int, row: Int): Boolean {
        if (screen.size != rows || column !in 0 until columns || row !in 0 until rows) return false
        val sidebar = sidebarColumns(screen, columns) ?: run {
            if (row != 0 || outputArea(screen, columns, rows) == null) return false
            0
        }
        if (column < sidebar || tabRows(screen, sidebar, rows).singleOrNull() != row) return false
        val addTab = screen[row].runs.firstOrNull {
            it.startColumn >= sidebar && it.columnWidth in 1..3 && it.text.trim() == "+"
        } ?: return false
        return column < addTab.startColumn
    }

    /** New workspace actions only: menu, existing spaces and pane output retain their own actions. */
    fun isNewSpaceCell(screen: List<TerminalLine>, columns: Int, rows: Int, column: Int, row: Int): Boolean {
        if (screen.size != rows || row !in 0 until rows || column < 0) return false
        val sidebar = sidebarColumns(screen, columns)
        if (sidebar == null) {
            // Herdr's mobile switcher is a full-screen list, not a desktop sidebar.
            // Require its own header and divider before recognizing the action;
            // identical words in terminal output must remain selectable.
            if (column >= columns || row !in (mobileSwitcherBody(screen, columns, rows) ?: return false)) return false
            return isNewWorkspaceActionCell(screen[row], column, columns)
        }
        if (column >= sidebar - 1) return false
        // The grouped desktop sidebar shares the mobile list, without a Switch
        // header or the legacy Spaces footer. sidebarColumns verified its
        // collapse control and tab strip; crop away the independent pane text.
        if (hasGlyphAt(screen[0], sidebar - 1, '«')) {
            return isNewWorkspaceActionCell(screen[row], column, sidebar - 1)
        }
        if (screen[0].text.substringBefore('│').trim() != "spaces") return false
        val label = screen[row].text.substringBefore('│')
        val start = label.indexOf("new")
        return label.trim().let { it.startsWith("new ") && it.endsWith("menu") } &&
            column in maxOf(0, start - 1) until minOf(start + 4, sidebar - 1)
    }

    private const val NEW_WORKSPACE_TAP_SLOP = 2

    private fun isNewWorkspaceActionCell(line: TerminalLine, column: Int, endColumn: Int): Boolean {
        // Match within verified workspace chrome, independent of row or indentation.
        // A scrollbar can occupy column zero; it is never part of the action.
        val endOffset = TerminalLineGeometry.positionAtColumn(line, endColumn).textOffset
        val visible = line.text.take(endOffset)
        val label = if (visible.firstOrNull() in listOf('┃', '│', '▌')) visible.drop(1) else visible
        val action = label.trim()
        if (action != "+ new workspace" && action != "+") return false
        val start = TerminalLineGeometry.columnAtOffset(line, visible.indexOf(action))
        // A bare "+" is one cell wide; a slightly missed tap must not fall through
        // to Herdr's direct create. Column zero stays reserved for a scrollbar.
        val slop = if (action == "+") NEW_WORKSPACE_TAP_SLOP else 0
        val low = if (start == 0) 0 else maxOf(1, start - slop)
        val high = minOf(endColumn, start + action.length + slop)
        return column in low until high
    }

    /** Workspace headings only; task rows, section headings and actions stay untouched. */
    fun isSpaceCell(screen: List<TerminalLine>, columns: Int, rows: Int, column: Int, row: Int): Boolean {
        if (screen.size != rows || row !in 0 until rows || column < 0) return false
        val sidebar = sidebarColumns(screen, columns)
        if (sidebar == null) {
            if (row !in (mobileSwitcherBody(screen, columns, rows) ?: return false)) return false
            return isGroupedSpaceHeading(screen[row], column, columns)
        }
        if (column >= sidebar - 1) return false
        if (hasGlyphAt(screen[0], sidebar - 1, '«')) {
            return isGroupedSpaceHeading(screen[row], column, sidebar - 1)
        }
        if (row == 0 || screen[0].text.substringBefore('│').trim() != "spaces") return false
        fun label(index: Int) = screen[index].text.substringBefore('│').trim()
        val footer = (1 until rows).firstOrNull {
            val text = label(it)
            text.startsWith("new ") && text.endsWith("menu")
        } ?: return false
        return row < footer && label(row).any { it.isLetterOrDigit() }
    }

    private fun isGroupedSpaceHeading(line: TerminalLine, column: Int, endColumn: Int): Boolean {
        if (column !in 1 until endColumn) return false
        // Herdr's shared mobile/grouped renderer reserves column zero for the
        // scrollbar. Workspace names (including worktree connectors) start in
        // bold; sections are also underlined, tasks start with a plain status
        // marker, and New actions start with '+'. Do not infer targets by name.
        val content = TerminalLineGeometry.sliceColumns(line, 1, endColumn) ?: return false
        val first = content.runs.firstOrNull { run -> run.text.any { !it.isWhitespace() } } ?: return false
        return first.style.bold && !first.style.underline && !first.style.conceal &&
            !content.text.trimStart().startsWith('+')
    }

    private fun sidebarColumns(screen: List<TerminalLine>, columns: Int): Int? {
        val header = screen.firstOrNull() ?: return null
        // Herdr's grouped sidebar has a single collapse control and no vertical
        // rule. Adjacent dim sidebar cells can share the collapse glyph's style
        // and merge into one TerminalRun, so locate '«' by run/cell column and
        // verify the independent tab strip before assigning a pane rectangle.
        var fallbackColumn = 0
        for (run in header.runs) {
            val bounds = TerminalLineGeometry.runColumns(run, fallbackColumn)
            fallbackColumn = maxOf(fallbackColumn, bounds.last + 1)
            var localOffset = run.text.indexOf('«')
            while (localOffset >= 0) {
                val singleRunLine = TerminalLine.styled(
                    listOf(run.copy(startColumn = bounds.first, columnWidth = bounds.last - bounds.first + 1)),
                )
                val collapseColumn = TerminalLineGeometry.columnAtOffset(singleRunLine, localOffset)
                if (collapseColumn in 3 until minOf(200, columns - 1) &&
                    hasGlyphAt(header, collapseColumn, '«') &&
                    tabRows(screen, collapseColumn + 1, screen.size).size == 1
                ) {
                    return collapseColumn + 1
                }
                localOffset = run.text.indexOf('«', localOffset + 1)
            }
        }
        val dividerOffset = header.text.indexOf('│')
        if (dividerOffset < 0 || header.text.take(dividerOffset).trim() !in listOf("spaces", "machines")) return null
        val dividerColumn = TerminalLineGeometry.columnAtOffset(header, dividerOffset)
        if (dividerColumn !in 3 until minOf(200, columns - 1)) return null
        // A header label alone is not evidence of chrome. Require its continuous
        // outer boundary in the live frame, including after a multi-client resize.
        if (screen.any { line ->
                val offset = TerminalLineGeometry.positionAtColumn(line, dividerColumn).textOffset
                line.text.getOrNull(offset) != '│'
            }
        ) return null
        return dividerColumn + 1
    }

    private fun hasTabStrip(line: TerminalLine, sidebarColumns: Int, exactPadded: Boolean = false): Boolean =
        line.runs.any { run ->
            run.startColumn >= sidebarColumns && if (exactPadded) {
                run.columnWidth == 3 && run.text == " + "
            } else {
                run.columnWidth in 1..3 && run.text.trim() == "+"
            }
        }

    private fun tabRows(screen: List<TerminalLine>, sidebarColumns: Int, rows: Int): List<Int> {
        // The client renders the new-tab control as a separate three-cell run (" + ").
        // A tab label can be arbitrary; pane output containing '+' stays selectable.
        val candidates = listOf(0, rows - 1).filter { hasTabStrip(screen[it], sidebarColumns) }
        if (candidates.size <= 1) return candidates
        // Pane footers or diffs on the opposite edge can emit a single-cell '+'.
        // Prefer the unique exact three-cell new-tab control when both rows match.
        val exact = candidates.filter { hasTabStrip(screen[it], sidebarColumns, exactPadded = true) }
        return if (exact.size == 1) exact else candidates
    }
}
