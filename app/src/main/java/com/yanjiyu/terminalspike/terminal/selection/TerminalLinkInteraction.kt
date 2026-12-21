package com.yanjiyu.terminalspike.terminal.selection

import com.yanjiyu.terminalspike.terminal.model.TerminalHyperlink
import com.yanjiyu.terminalspike.terminal.model.isSafeTerminalControlText
import com.yanjiyu.terminalspike.terminal.model.TerminalLine
import com.yanjiyu.terminalspike.terminal.model.TerminalRun
import com.yanjiyu.terminalspike.terminal.model.TerminalStyle
import java.net.URI
import java.util.Locale

enum class TerminalLinkSource {
    OSC8,
    PLAIN_TEXT,
}

data class TerminalLinkTarget(
    val uri: String,
    val id: String?,
    val source: TerminalLinkSource,
    val line: TerminalLineAnchor,
    val startColumn: Int,
    val endColumn: Int,
    val endLine: TerminalLineAnchor = line,
)

enum class TerminalLinkAction {
    OPEN,
    COPY,
}

data class TerminalLinkActionRequest(
    val action: TerminalLinkAction,
    val target: TerminalLinkTarget,
)

fun interface TerminalLinkActionCallback {
    fun onLinkAction(request: TerminalLinkActionRequest)
}

/** External-open allowlist. Remote terminal output never bypasses this check. */
object TerminalLinkPolicy {
    // Plain OAuth URLs can be longer than the separately bounded OSC 8 metadata.
    const val MAX_OPEN_URI_LENGTH = 8_192

    fun canOpen(uri: String): Boolean {
        if (uri.isEmpty() || uri.length > MAX_OPEN_URI_LENGTH) return false
        if (uri.any(Char::isWhitespace) || !isSafeTerminalControlText(uri)) return false
        val parsed = runCatching { URI(uri) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return false
        return scheme in ALLOWED_SCHEMES && !parsed.host.isNullOrBlank()
    }

    private val ALLOWED_SCHEMES = setOf("http", "https", "obsidian")
}

object TerminalLinkResolver {
    fun find(
        selectable: TerminalSelectableLine,
        column: Int,
        osc8Enabled: Boolean,
        plainTextUrlsEnabled: Boolean,
    ): TerminalLinkTarget? {
        if (osc8Enabled) findOsc8(selectable, column)?.let { return it }
        if (plainTextUrlsEnabled) return findPlainTextUrl(selectable, column)
        return null
    }

    /** Resolves one logical link across terminal rows joined by soft wrapping. */
    fun find(
        source: TerminalSelectionSource,
        row: Int,
        column: Int,
        osc8Enabled: Boolean,
        plainTextUrlsEnabled: Boolean,
    ): TerminalLinkTarget? {
        if (source.selectionLineAt(row) == null) return null
        if (osc8Enabled) findWrappedOsc8(source, row, column)?.let { return it }
        if (plainTextUrlsEnabled) {
            findPaintedPlainTextUrl(source, row, column)?.let { return it }
            return findWrappedPlainTextUrl(source, row, column)
        }
        return null
    }

    private fun findOsc8(selectable: TerminalSelectableLine, column: Int): TerminalLinkTarget? {
        var fallbackColumn = 0
        selectable.line.runs.forEach { run ->
            val columns = TerminalLineGeometry.runColumns(run, fallbackColumn)
            fallbackColumn = maxOf(fallbackColumn, columns.last + 1)
            val hyperlink = run.hyperlink ?: return@forEach
            if (column in columns) {
                return TerminalLinkTarget(
                    uri = hyperlink.uri,
                    id = hyperlink.id,
                    source = TerminalLinkSource.OSC8,
                    line = selectable.anchor,
                    startColumn = columns.first,
                    endColumn = columns.last + 1,
                )
            }
        }
        return null
    }

    private fun findWrappedOsc8(
        source: TerminalSelectionSource,
        row: Int,
        column: Int,
    ): TerminalLinkTarget? {
        val hit = source.selectionLineAt(row) ?: return null
        val hitSpan = osc8SpanAt(hit.line, column) ?: return null
        var firstRow = row
        var firstSpan = hitSpan
        var lastRow = row
        var lastSpan = hitSpan

        while (firstRow > 0 && lastRow - firstRow + 1 < MAX_WRAPPED_LINK_ROWS) {
            val previous = source.selectionLineAt(firstRow - 1)?.line ?: break
            if (!previous.softWrappedToNext || firstSpan.startColumn != 0) break
            val previousSpan = osc8EdgeSpan(previous, hitSpan.hyperlink, fromStart = false) ?: break
            if (previousSpan.endColumn != TerminalLineGeometry.columnCount(previous)) break
            firstRow -= 1
            firstSpan = previousSpan
        }
        while (
            lastRow + 1 < source.selectionLineCount &&
            lastRow - firstRow + 1 < MAX_WRAPPED_LINK_ROWS
        ) {
            val current = source.selectionLineAt(lastRow)?.line ?: break
            if (!current.softWrappedToNext || lastSpan.endColumn != TerminalLineGeometry.columnCount(current)) break
            val next = source.selectionLineAt(lastRow + 1)?.line ?: break
            val nextSpan = osc8EdgeSpan(next, hitSpan.hyperlink, fromStart = true) ?: break
            if (nextSpan.startColumn != 0) break
            lastRow += 1
            lastSpan = nextSpan
        }

        val first = source.selectionLineAt(firstRow) ?: return null
        val last = source.selectionLineAt(lastRow) ?: return null
        return TerminalLinkTarget(
            uri = hitSpan.hyperlink.uri,
            id = hitSpan.hyperlink.id,
            source = TerminalLinkSource.OSC8,
            line = first.anchor,
            startColumn = firstSpan.startColumn,
            endColumn = lastSpan.endColumn,
            endLine = last.anchor,
        )
    }

    /**
     * TUIs repaint wrapped links at explicit coordinates, so VT autowrap is absent.
     *
     * Resolves painted wrapped URLs uniformly across TUI apps (Codex, Claude Code, agy, etc.)
     * inside both full-width terminals and split/sidebar panes:
     * - Detects vertical pane dividers (`│`, `┃`, `║`, or column-aligned `|`) so sidebar content
     *   and adjacent panes stay isolated.
     * - Preserves actual run styling so underlined and color-styled links match continuity cleanly.
     * - For non-underlined plain URLs, joins continuations at the pane's right edge (exact edge,
     *   padded TUI right margin, or inferred wide-pane wrap column) while rejecting unrelated prose.
     *
     * This is bounded hit testing, not work performed by the renderer.
     */
    private fun findPaintedPlainTextUrl(
        source: TerminalSelectionSource,
        row: Int,
        column: Int,
    ): TerminalLinkTarget? {
        val hitLine = source.selectionLineAt(row)?.line ?: return null
        val hit = TerminalLineGeometry.positionAtColumn(hitLine, column).textOffset
        for (startRow in maxOf(0, row - MAX_PAINTED_LINK_ROWS + 1)..row) {
            val first = source.selectionLineAt(startRow) ?: continue
            for (initial in paintedTokens(first.line)) {
                if (!initial.text.hasSupportedSchemeAt(0) && !initial.text.isSupportedSchemePrefix()) continue
                val pane = detectPaneBounds(source, startRow, initial) ?: continue
                val openedWithParen = initial.start > 0 && first.line.text[initial.start - 1] == '('
                val text = StringBuilder(initial.text)
                var last = first
                var token = initial
                var currentRow = startRow
                var maxIndentCol = TerminalLineGeometry.columnAtOffset(first.line, initial.start)
                var logicalLineOverflowed = false
                val slices = arrayListOf(PaintedLineSlice(first, 0, initial.start))
                var combinedHit = if (currentRow == row && hit in token.start until token.end) hit - token.start else -1
                while (currentRow + 1 < source.selectionLineCount &&
                    currentRow - startRow + 1 < MAX_PAINTED_LINK_ROWS &&
                    text.length < MAX_PLAIN_URL_SCAN &&
                    !text.hasUnmatchedClosingParenthesis() &&
                    isTrailingBlankInPane(last.line, token.end, pane)
                ) {
                    val next = source.selectionLineAt(currentRow + 1) ?: break
                    if (!matchesPaneDividers(next.line, pane)) break
                    val continuation = firstTokenInPane(next.line, pane) ?: break
                    val continuationStartCol = TerminalLineGeometry.columnAtOffset(next.line, continuation.start)
                    if (continuation.style != token.style ||
                        continuation.text.hasSupportedSchemeAt(0) ||
                        continuationStartCol > maxIndentCol
                    ) break
                    val isOverflowStep = continuationStartCol == pane.leftColumn && (
                        last.line.softWrappedToNext ||
                            (pane.rightColumn > pane.leftColumn &&
                                TerminalLineGeometry.columnAtOffset(last.line, token.end) >= pane.rightColumn)
                    )
                    if (!initial.style.underline &&
                        !canContinuePlainPaintedUrl(
                            source = source,
                            currentRow = currentRow,
                            lastLine = last.line,
                            token = token,
                            prefixText = text,
                            openedWithParen = openedWithParen,
                            logicalLineOverflowed = logicalLineOverflowed,
                            nextLine = next.line,
                            continuation = continuation,
                            pane = pane,
                        )
                    ) break
                    slices += PaintedLineSlice(next, text.length, continuation.start)
                    if (currentRow + 1 == row && hit in continuation.start until continuation.end) {
                        combinedHit = text.length + hit - continuation.start
                    }
                    text.append(continuation.text)
                    if (isOverflowStep) {
                        logicalLineOverflowed = true
                    } else {
                        logicalLineOverflowed = false
                        maxIndentCol = minOf(maxIndentCol, continuationStartCol)
                    }
                    currentRow += 1
                    last = next
                    token = continuation
                }
                if (currentRow == startRow || combinedHit !in text.indices || text.length > MAX_PLAIN_URL_SCAN ||
                    slices.size == MAX_PAINTED_LINK_ROWS
                ) continue
                val match = plainTextUrlAt(text, combinedHit) ?: continue
                val endSlice = slices.lastOrNull { it.combinedStart < match.endOffset } ?: continue
                val end = WrappedLinePosition(endSlice.selectable, endSlice.tokenStart + match.endOffset - endSlice.combinedStart)
                return TerminalLinkTarget(
                    uri = match.uri,
                    id = null,
                    source = TerminalLinkSource.PLAIN_TEXT,
                    line = first.anchor,
                    startColumn = TerminalLineGeometry.columnAtOffset(first.line, initial.start),
                    endColumn = TerminalLineGeometry.columnAtOffset(
                        end.selectable.line, end.localOffset,
                    ),
                    endLine = end.selectable.anchor,
                )
            }
        }
        return null
    }

    private data class PaneBounds(
        val leftColumn: Int,
        val rightColumn: Int,
        val hasLeftDivider: Boolean,
        val hasRightDivider: Boolean,
        val leftDividerIsAsciiPipe: Boolean = false,
        val rightDividerIsAsciiPipe: Boolean = false,
    )

    private fun detectPaneBounds(
        source: TerminalSelectionSource,
        startRow: Int,
        initial: PaintedToken,
    ): PaneBounds? {
        val firstLine = source.selectionLineAt(startRow)?.line ?: return null
        val nextLine = source.selectionLineAt(startRow + 1)?.line

        var leftColumn = 0
        var hasLeftDivider = false
        var leftIsAsciiPipe = false
        for (i in initial.start - 1 downTo 0) {
            val ch = firstLine.text[i]
            if (ch in BOX_DIVIDERS) {
                leftColumn = TerminalLineGeometry.columnAtOffset(firstLine, i) + 1
                hasLeftDivider = true
                break
            } else if (ch == '|' && nextLine != null) {
                val col = TerminalLineGeometry.columnAtOffset(firstLine, i)
                if (hasDividerAtColumn(nextLine, col, asciiPipeOnly = true)) {
                    leftColumn = col + 1
                    hasLeftDivider = true
                    leftIsAsciiPipe = true
                    break
                }
            }
        }

        var rightColumn = source.selectionColumnCount
        var hasRightDivider = false
        var rightIsAsciiPipe = false
        var i = initial.end
        while (i < firstLine.text.length && firstLine.text[i].isWhitespace()) i += 1
        if (i < firstLine.text.length) {
            val ch = firstLine.text[i]
            if (ch in BOX_DIVIDERS) {
                rightColumn = TerminalLineGeometry.columnAtOffset(firstLine, i)
                hasRightDivider = true
            } else if (ch == '|' && nextLine != null) {
                val col = TerminalLineGeometry.columnAtOffset(firstLine, i)
                if (hasDividerAtColumn(nextLine, col, asciiPipeOnly = true)) {
                    rightColumn = col
                    hasRightDivider = true
                    rightIsAsciiPipe = true
                } else {
                    return null
                }
            } else {
                // Non-blank text follows the URL on the same pane row, so it did not wrap.
                return null
            }
        }

        return PaneBounds(
            leftColumn = leftColumn,
            rightColumn = rightColumn,
            hasLeftDivider = hasLeftDivider,
            hasRightDivider = hasRightDivider,
            leftDividerIsAsciiPipe = leftIsAsciiPipe,
            rightDividerIsAsciiPipe = rightIsAsciiPipe,
        )
    }

    private fun dividerOffset(line: TerminalLine, column: Int, asciiPipeOnly: Boolean): Int? {
        val pos = TerminalLineGeometry.positionAtColumn(line, column)
        if (pos.column != column || pos.textOffset >= line.text.length) return null
        val ch = line.text[pos.textOffset]
        val matches = if (asciiPipeOnly) ch == '|' else ch in BOX_DIVIDERS
        return if (matches) pos.textOffset else null
    }

    private fun hasDividerAtColumn(line: TerminalLine, column: Int, asciiPipeOnly: Boolean): Boolean =
        dividerOffset(line, column, asciiPipeOnly) != null

    private fun matchesPaneDividers(line: TerminalLine, pane: PaneBounds): Boolean {
        if (pane.hasLeftDivider && !hasDividerAtColumn(line, pane.leftColumn - 1, pane.leftDividerIsAsciiPipe)) {
            return false
        }
        if (pane.hasRightDivider && !hasDividerAtColumn(line, pane.rightColumn, pane.rightDividerIsAsciiPipe)) {
            return false
        }
        return true
    }

    private fun isTrailingBlankInPane(line: TerminalLine, afterOffset: Int, pane: PaneBounds): Boolean {
        val endOffset = paneEndOffset(line, pane) ?: return false
        return afterOffset <= endOffset && line.text.substring(afterOffset, endOffset).isBlank()
    }

    private fun paneEndOffset(line: TerminalLine, pane: PaneBounds): Int? =
        if (pane.hasRightDivider) dividerOffset(line, pane.rightColumn, pane.rightDividerIsAsciiPipe)
        else line.text.length

    private fun firstTokenInPane(line: TerminalLine, pane: PaneBounds): PaintedToken? {
        val startOffset = TerminalLineGeometry.positionAtColumn(line, pane.leftColumn).textOffset
        val endOffset = paneEndOffset(line, pane) ?: return null
        val candidate = paintedTokens(line).firstOrNull { token ->
            token.start >= startOffset && token.end <= endOffset
        } ?: return null
        if (!line.text.substring(startOffset, candidate.start).isBlank()) return null
        return candidate
    }

    private fun canContinuePlainPaintedUrl(
        source: TerminalSelectionSource,
        currentRow: Int,
        lastLine: TerminalLine,
        token: PaintedToken,
        prefixText: CharSequence,
        openedWithParen: Boolean,
        logicalLineOverflowed: Boolean,
        nextLine: TerminalLine,
        continuation: PaintedToken,
        pane: PaneBounds,
    ): Boolean {
        if (lastLine.softWrappedToNext &&
            TerminalLineGeometry.columnAtOffset(nextLine, continuation.start) == pane.leftColumn
        ) return true
        if (pane.rightColumn <= pane.leftColumn) return false
        val tokenEndCol = TerminalLineGeometry.columnAtOffset(lastLine, token.end)
        val effectiveRight = effectiveWrapRight(source, currentRow, pane, tokenEndCol)
        val gap = effectiveRight - tokenEndCol
        if (gap <= 0) return true
        if (gap > MAX_PADDED_WRAP_GAP && !logicalLineOverflowed) return false
        return looksLikeWrappedUrlContinuation(prefixText, openedWithParen, nextLine, continuation, pane)
    }

    private fun effectiveWrapRight(
        source: TerminalSelectionSource,
        row: Int,
        pane: PaneBounds,
        tokenEndCol: Int,
    ): Int {
        val paneRight = pane.rightColumn
        if (paneRight <= pane.leftColumn || paneRight - tokenEndCol <= MAX_PADDED_WRAP_GAP) return paneRight
        val paneWidth = paneRight - pane.leftColumn
        val contentWidth = tokenEndCol - pane.leftColumn
        if (paneWidth < MIN_WIDE_PANE_WIDTH || contentWidth < MIN_INFERRED_WRAP_WIDTH) return paneRight

        // Wide pane with a narrower TUI content width (e.g. 80-col markdown in a 140-col pane):
        // confirm that neighboring rows in the same pane wrap at the same right column.
        var alignedNeighbors = 0
        var maxAlignedCol = tokenEndCol
        val firstScan = maxOf(0, row - WRAP_WIDTH_SCAN_RADIUS)
        val lastScan = minOf(source.selectionLineCount - 1, row + WRAP_WIDTH_SCAN_RADIUS)
        for (scanRow in firstScan..lastScan) {
            if (scanRow == row) continue
            val line = source.selectionLineAt(scanRow)?.line ?: continue
            if (!matchesPaneDividers(line, pane)) continue
            val rightCol = paneContentRightColumn(line, pane) ?: continue
            if (kotlin.math.abs(scanRow - row) <= 3 && rightCol > tokenEndCol + 4) return paneRight
            if (rightCol in (tokenEndCol - 2)..(tokenEndCol + 2)) {
                alignedNeighbors += 1
                maxAlignedCol = maxOf(maxAlignedCol, rightCol)
            }
        }
        return if (alignedNeighbors >= 2) maxAlignedCol else paneRight
    }

    private fun paneContentRightColumn(line: TerminalLine, pane: PaneBounds): Int? {
        val startOffset = TerminalLineGeometry.positionAtColumn(line, pane.leftColumn).textOffset
        val endOffset = paneEndOffset(line, pane) ?: return null
        var lastNonBlank = endOffset - 1
        while (lastNonBlank >= startOffset && line.text[lastNonBlank].isWhitespace()) lastNonBlank -= 1
        if (lastNonBlank < startOffset) return null
        return TerminalLineGeometry.columnAtOffset(line, lastNonBlank + 1)
    }

    private fun looksLikeWrappedUrlContinuation(
        prefixText: CharSequence,
        openedWithParen: Boolean,
        nextLine: TerminalLine,
        continuation: PaintedToken,
        pane: PaneBounds,
    ): Boolean {
        val openParens = unclosedParenthesisDepth(prefixText) + if (openedWithParen) 1 else 0
        if (openParens > 0 && continuation.text.any { it.code < 0x80 }) return true
        if (prefixText.isNotEmpty() && prefixText[prefixText.length - 1] in INCOMPLETE_URL_END_CHARS &&
            continuation.text.any { it.code < 0x80 }
        ) {
            return true
        }

        val candidate = continuationUrlPrefix(continuation.text, openParens)
        if (candidate.isEmpty() || !candidate.all { it.code in 0x21..0x7E }) return false

        if (candidate.any { it in URL_STRUCTURAL_CHARS }) return true

        if (isSoleTokenInPane(nextLine, continuation, pane)) {
            val endsWithSentencePunct = continuation.text.last() in ".!?"
            val startsUppercaseWord = candidate.length >= 2 &&
                candidate[0].isUpperCase() &&
                candidate.drop(1).all(Char::isLowerCase)
            if (!(endsWithSentencePunct && startsUppercaseWord)) return true
        }
        return false
    }

    private fun continuationUrlPrefix(text: String, openParens: Int): String {
        var depth = openParens
        var end = 0
        while (end < text.length && !isUrlBoundary(text[end])) {
            when (text[end]) {
                '(' -> depth += 1
                ')' -> if (depth == 0) break else depth -= 1
            }
            end += 1
        }
        while (end > 0 && text[end - 1] in TRAILING_PUNCTUATION) end -= 1
        return text.substring(0, end)
    }

    private fun isSoleTokenInPane(line: TerminalLine, token: PaintedToken, pane: PaneBounds): Boolean {
        val endOffset = paneEndOffset(line, pane) ?: return false
        if (token.end > endOffset) return false
        val trailing = line.text.substring(token.end, endOffset).trim()
        return trailing.isEmpty() || trailing.all { it in URL_BOUNDARIES }
    }

    private fun unclosedParenthesisDepth(text: CharSequence): Int {
        var depth = 0
        for (character in text) {
            if (character == '(') depth += 1
            else if (character == ')' && depth > 0) depth -= 1
        }
        return depth
    }

    private data class PaintedLineSlice(
        val selectable: TerminalSelectableLine,
        val combinedStart: Int,
        val tokenStart: Int,
    )

    private data class PaintedToken(
        val start: Int,
        val end: Int,
        val text: String,
        val style: TerminalStyle,
    )

    private fun paintedTokens(line: TerminalLine): List<PaintedToken> {
        val result = ArrayList<PaintedToken>()
        var offset = 0
        for (run in line.runs) {
            if (run.hyperlink == null) {
                var local = 0
                while (local < run.text.length) {
                    if (isUrlBoundary(run.text[local]) ||
                        (run.text[local] == '(' &&
                            (run.text.hasSupportedSchemeAt(local + 1) ||
                                run.text.substring(local + 1).isSupportedSchemePrefix()))
                    ) {
                        local += 1
                        continue
                    }
                    val start = local
                    while (local < run.text.length && !isUrlBoundary(run.text[local])) local += 1
                    val previous = result.lastOrNull()
                    if (previous != null && previous.end == offset + start && previous.style == run.style) {
                        result[result.lastIndex] = previous.copy(
                            end = offset + local, text = previous.text + run.text.substring(start, local),
                        )
                    } else {
                        result += PaintedToken(offset + start, offset + local, run.text.substring(start, local), run.style)
                    }
                }
            }
            offset += run.text.length
        }
        return result
    }

    private fun findPlainTextUrl(
        selectable: TerminalSelectableLine,
        column: Int,
    ): TerminalLinkTarget? {
        val line = selectable.line
        val hit = TerminalLineGeometry.positionAtColumn(line, column).textOffset
            .coerceIn(0, line.text.length)
        val match = plainTextUrlAt(line.text, hit) ?: return null
        return TerminalLinkTarget(
            uri = match.uri,
            id = null,
            source = TerminalLinkSource.PLAIN_TEXT,
            line = selectable.anchor,
            startColumn = TerminalLineGeometry.columnAtOffset(line, match.startOffset),
            endColumn = TerminalLineGeometry.columnAtOffset(line, match.endOffset),
        )
    }

    private fun findWrappedPlainTextUrl(
        source: TerminalSelectionSource,
        row: Int,
        column: Int,
    ): TerminalLinkTarget? {
        val hitLine = source.selectionLineAt(row)?.line ?: return null
        val localHit = TerminalLineGeometry.positionAtColumn(hitLine, column).textOffset
            .coerceIn(0, hitLine.text.length)

        var firstRow = row
        var charactersBeforeHit = localHit
        while (
            firstRow > 0 && charactersBeforeHit <= MAX_PLAIN_URL_SCAN &&
            row - firstRow + 1 < MAX_WRAPPED_LINK_ROWS
        ) {
            val previous = source.selectionLineAt(firstRow - 1)?.line ?: break
            if (!previous.softWrappedToNext) break
            firstRow -= 1
            charactersBeforeHit += previous.text.length
        }

        val slices = ArrayList<WrappedLineSlice>()
        val text = StringBuilder()
        var currentRow = firstRow
        var hit = -1
        while (
            currentRow < source.selectionLineCount &&
            slices.size < MAX_WRAPPED_LINK_ROWS
        ) {
            val selectable = source.selectionLineAt(currentRow) ?: break
            val combinedStart = text.length
            slices += WrappedLineSlice(selectable, combinedStart)
            text.append(selectable.line.text)
            if (currentRow == row) hit = combinedStart + localHit
            val scannedAfterHit = if (hit >= 0) text.length - hit else 0
            if (!selectable.line.softWrappedToNext || scannedAfterHit > MAX_PLAIN_URL_SCAN) break
            currentRow += 1
        }
        if (hit < 0 || text.isEmpty()) return null
        val match = plainTextUrlAt(text, hit) ?: return null

        val startPosition = positionAtCombinedOffset(
            slices,
            match.startOffset,
            preferNextAtBoundary = true,
        ) ?: return null
        val endPosition = positionAtCombinedOffset(
            slices,
            match.endOffset,
            preferNextAtBoundary = false,
        ) ?: return null
        return TerminalLinkTarget(
            uri = match.uri,
            id = null,
            source = TerminalLinkSource.PLAIN_TEXT,
            line = startPosition.selectable.anchor,
            startColumn = TerminalLineGeometry.columnAtOffset(
                startPosition.selectable.line,
                startPosition.localOffset,
            ),
            endColumn = TerminalLineGeometry.columnAtOffset(
                endPosition.selectable.line,
                endPosition.localOffset,
            ),
            endLine = endPosition.selectable.anchor,
        )
    }

    private fun plainTextUrlAt(text: CharSequence, hit: Int): PlainTextUrlMatch? {
        if (text.isEmpty()) return null
        val pivot = if (hit == text.length) hit - 1 else hit
        if (pivot < 0 || isUrlBoundary(text[pivot])) return null
        var start = pivot
        while (
            start > 0 && pivot - start < MAX_PLAIN_URL_SCAN &&
            !isUrlLeadingBoundary(text, start - 1)
        ) {
            start -= 1
        }
        var end = start
        var parentheses = 0
        while (
            end < text.length && end - start < MAX_PLAIN_URL_SCAN &&
            !isUrlBoundary(text[end])
        ) {
            when (text[end]) {
                '(' -> parentheses += 1
                ')' -> if (parentheses == 0) break else parentheses -= 1
            }
            end += 1
        }
        // Never return a valid-looking prefix when a login URL exceeds the scan budget.
        if (end - start == MAX_PLAIN_URL_SCAN && end < text.length && !isUrlBoundary(text[end])) return null
        while (end > start && text[end - 1] in TRAILING_PUNCTUATION) end -= 1
        if (end <= start || pivot !in start until end) return null
        val candidate = text.subSequence(start, end).toString()
        if (!TerminalLinkPolicy.canOpen(candidate)) return null
        return PlainTextUrlMatch(candidate, start, end)
    }

    private fun osc8SpanAt(line: TerminalLine, column: Int): Osc8LineSpan? {
        val runs = measuredRuns(line)
        val hitIndex = runs.indexOfFirst { run -> run.hyperlink != null && column in run.columns }
        if (hitIndex < 0) return null
        return expandOsc8Span(runs, hitIndex)
    }

    private fun osc8EdgeSpan(
        line: TerminalLine,
        hyperlink: TerminalHyperlink,
        fromStart: Boolean,
    ): Osc8LineSpan? {
        val runs = measuredRuns(line)
        val index = if (fromStart) {
            runs.indexOfFirst { it.hyperlink == hyperlink && it.columns.first == 0 }
        } else {
            val lineEnd = TerminalLineGeometry.columnCount(line)
            runs.indexOfLast { it.hyperlink == hyperlink && it.columns.last + 1 == lineEnd }
        }
        if (index < 0) return null
        return expandOsc8Span(runs, index)
    }

    private fun measuredRuns(line: TerminalLine): List<MeasuredLinkRun> {
        var fallbackColumn = 0
        return line.runs.map { run ->
            val columns = TerminalLineGeometry.runColumns(run, fallbackColumn)
            fallbackColumn = maxOf(fallbackColumn, columns.last + 1)
            MeasuredLinkRun(run.hyperlink, columns)
        }
    }

    private fun expandOsc8Span(runs: List<MeasuredLinkRun>, hitIndex: Int): Osc8LineSpan {
        val hyperlink = requireNotNull(runs[hitIndex].hyperlink)
        var first = hitIndex
        var last = hitIndex
        while (
            first > 0 && runs[first - 1].hyperlink == hyperlink &&
            runs[first - 1].columns.last + 1 == runs[first].columns.first
        ) {
            first -= 1
        }
        while (
            last + 1 < runs.size && runs[last + 1].hyperlink == hyperlink &&
            runs[last].columns.last + 1 == runs[last + 1].columns.first
        ) {
            last += 1
        }
        return Osc8LineSpan(
            hyperlink = hyperlink,
            startColumn = runs[first].columns.first,
            endColumn = runs[last].columns.last + 1,
        )
    }

    private fun positionAtCombinedOffset(
        slices: List<WrappedLineSlice>,
        offset: Int,
        preferNextAtBoundary: Boolean,
    ): WrappedLinePosition? {
        slices.forEachIndexed { index, slice ->
            val end = slice.combinedStart + slice.selectable.line.text.length
            val ownsBoundary = !preferNextAtBoundary || index == slices.lastIndex
            if (offset < end || (offset == end && ownsBoundary)) {
                return WrappedLinePosition(slice.selectable, offset - slice.combinedStart)
            }
        }
        return null
    }

    private fun isUrlBoundary(character: Char): Boolean =
        character.isWhitespace() || character.isISOControl() || character in URL_BOUNDARIES

    private fun isUrlLeadingBoundary(text: CharSequence, index: Int): Boolean {
        val character = text[index]
        return isUrlBoundary(character) ||
            character == '(' && text.hasSupportedSchemeAt(index + 1)
    }

    private fun CharSequence.hasSupportedSchemeAt(index: Int): Boolean =
        regionMatches(index, "http://", 0, 7, ignoreCase = true) ||
            regionMatches(index, "https://", 0, 8, ignoreCase = true) ||
            regionMatches(index, "obsidian://", 0, 11, ignoreCase = true)

    private fun CharSequence.hasUnmatchedClosingParenthesis(): Boolean {
        var depth = 0
        for (character in this) {
            if (character == '(') depth += 1
            if (character == ')' && --depth < 0) return true
        }
        return false
    }

    private fun String.isSupportedSchemePrefix(): Boolean =
        isNotEmpty() && listOf("http://", "https://", "obsidian://").any {
            it.startsWith(this, ignoreCase = true)
        }

    private const val MAX_PAINTED_LINK_ROWS = 256
    private const val MAX_PADDED_WRAP_GAP = 8
    private const val MIN_WIDE_PANE_WIDTH = 60
    private const val MIN_INFERRED_WRAP_WIDTH = 48
    private const val WRAP_WIDTH_SCAN_RADIUS = 8
    private const val MAX_PLAIN_URL_SCAN = TerminalLinkPolicy.MAX_OPEN_URI_LENGTH
    private const val MAX_WRAPPED_LINK_ROWS = 4_096
    private const val BOX_DIVIDERS = "│┃║"
    private const val INCOMPLETE_URL_END_CHARS = "?&=%#:"
    private const val URL_STRUCTURAL_CHARS = "/?&=%#_-:~@+"
    private const val URL_BOUNDARIES = "\"'<>[]{}，。；：！？、（）【】《》“”‘’│┃║"
    private const val TRAILING_PUNCTUATION = ".,;:!?]}"
}

private data class MeasuredLinkRun(
    val hyperlink: TerminalHyperlink?,
    val columns: IntRange,
)

private data class Osc8LineSpan(
    val hyperlink: TerminalHyperlink,
    val startColumn: Int,
    val endColumn: Int,
)

private data class WrappedLineSlice(
    val selectable: TerminalSelectableLine,
    val combinedStart: Int,
)

private data class WrappedLinePosition(
    val selectable: TerminalSelectableLine,
    val localOffset: Int,
)

private data class PlainTextUrlMatch(
    val uri: String,
    val startOffset: Int,
    val endOffset: Int,
)
