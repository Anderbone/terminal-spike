package com.yanjiyu.terminalspike.terminal.view

import com.yanjiyu.terminalspike.core.security.InteractionDiagnostics
import com.yanjiyu.terminalspike.core.security.InteractionTraceEvent

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.os.Trace
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.yanjiyu.terminalspike.TerminalSpikeApplication
import com.yanjiyu.terminalspike.BuildConfig
import com.yanjiyu.terminalspike.R
import com.yanjiyu.terminalspike.core.model.CursorStyle
import com.yanjiyu.terminalspike.core.model.TouchScrollMode
import com.yanjiyu.terminalspike.performance.FrameStatsCollector
import com.yanjiyu.terminalspike.terminal.TerminalContentChange
import com.yanjiyu.terminalspike.terminal.TerminalContentListener
import com.yanjiyu.terminalspike.terminal.TerminalController
import com.yanjiyu.terminalspike.terminal.TerminalBellEvent
import com.yanjiyu.terminalspike.terminal.TerminalFindResult
import com.yanjiyu.terminalspike.terminal.TerminalInputContext
import com.yanjiyu.terminalspike.terminal.TerminalInputSink
import com.yanjiyu.terminalspike.terminal.model.TerminalPalette
import com.yanjiyu.terminalspike.terminal.model.TerminalCellWidth
import com.yanjiyu.terminalspike.terminal.model.TerminalLine
import com.yanjiyu.terminalspike.terminal.model.TerminalRendererProfile
import com.yanjiyu.terminalspike.terminal.model.TerminalRun
import com.yanjiyu.terminalspike.terminal.model.TerminalTheme
import com.yanjiyu.terminalspike.terminal.model.TerminalThemes
import com.yanjiyu.terminalspike.terminal.selection.TerminalLinkAction
import com.yanjiyu.terminalspike.terminal.selection.TerminalLinkActionCallback
import com.yanjiyu.terminalspike.terminal.selection.TerminalLinkActionRequest
import com.yanjiyu.terminalspike.terminal.selection.TerminalLinkPolicy
import com.yanjiyu.terminalspike.terminal.selection.TerminalLinkResolver
import com.yanjiyu.terminalspike.terminal.selection.TerminalLinkTarget
import com.yanjiyu.terminalspike.terminal.selection.TerminalSelectionEndpoint
import com.yanjiyu.terminalspike.terminal.selection.terminalTextAsSingleLine
import com.yanjiyu.terminalspike.terminal.selection.widestRow
import com.yanjiyu.terminalspike.terminal.selection.TerminalSelectionSnapshot
import com.yanjiyu.terminalspike.terminal.selection.TerminalSelectionSource
import com.yanjiyu.terminalspike.terminal.model.TerminalViewport
import com.yanjiyu.terminalspike.connection.HerdrPaneHistory
import com.yanjiyu.terminalspike.terminal.selection.TerminalTextExtraction
import com.yanjiyu.terminalspike.terminal.selection.TerminalSelectionModel
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Bounded, text-free evidence for the most recent tmux touch gesture. */
internal data class TmuxScrollGestureDiagnostic(
    val gestureId: Long,
    val destination: TerminalScrollDestination?,
    val reason: TerminalScrollDecisionReason?,
    val firstReason: TerminalScrollDecisionReason?,
    val controllerStateAtDecision: String?,
    val scrollYAtDecision: Float?,
    val localScrollUpdates: Int,
    val remoteWheelReports: Int,
)

class FastTerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : android.view.View(context, attrs), TerminalContentListener {
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fillPaint = Paint()
    private val drawClipBounds = Rect()
    private var resizePicture: TerminalResizeSnapshot? = null
    private var resizePictureHeight = 0
    private var resizeSourceHeight = 0
    private var resizeMotion: TerminalResizeMotion? = null
    private var resizeReveal: TerminalResizeReveal? = null
    private val revealResizedTerminal = Runnable {
        if (imeAnimationActive || (resizeMotion?.remainingMillis(SystemClock.uptimeMillis()) ?: 0L) > 0L) {
            scheduleResizeReveal()
        } else finishResizePresentation()
    }
    private var imeAnimationActive = false
    private var imeTargetHeight = 0
    private val finishMissingImeAnimation = Runnable {
        if (imeAnimationActive) {
            imeAnimationActive = false
            reportTerminalSizeNow()
            scheduleResizeReveal()
        }
    }
    private var normalTypeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    private var boldTypeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private var italicTypeface = Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC)
    private var boldItalicTypeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC)
    private var legacySymbolNormalTypeface: Typeface? = null
    private var legacySymbolBoldTypeface: Typeface? = null
    private var legacySymbolItalicTypeface: Typeface? = null
    private var legacySymbolBoldItalicTypeface: Typeface? = null
    private var unicodeSymbolNormalTypeface: Typeface? = null
    private var unicodeSymbolBoldTypeface: Typeface? = null
    private var unicodeSymbolItalicTypeface: Typeface? = null
    private var unicodeSymbolBoldItalicTypeface: Typeface? = null
    private val scroller = OverScroller(context)
    private val herdrScroll = HerdrNativeScroll(context)
    private var herdrGestureRemote = false
    private var herdrGestureTraceLogged = false
    private var herdrTouchConsumed = false
    private var herdrGestureStartedOnOverlay = false
    private var herdrTouchMode = TouchScrollMode.AUTO
    private var herdrPiPagingContext: TerminalInputContext? = null
    private var herdrPiPageDirection = 0
    private val horizontalPaddingPx = 8f * resources.displayMetrics.density
    // Keep the first terminal row flush with the session chrome above it.
    private val verticalPaddingPx = 0f
    private var fontMetrics = textPaint.fontMetrics
    private var lineHeightPx = 1f
    private var cellWidthPx = 1f
    internal val terminalCellWidthPx: Float get() = cellWidthPx
    private var baselineOffsetPx = 1f
    private val scrollGestureRouter = TerminalScrollGestureRouter()
    private val mouseWheelAccumulator = TerminalMouseWheelAccumulator(MAX_MOUSE_WHEEL_STEPS_PER_EVENT)
    private var tmuxHistoryRefreshRequestedForGesture = false
    private var flingDestination = TerminalScrollDestination.NONE
    private var tmuxGestureId = 0L
    private var tmuxGestureDecision: TerminalScrollDecision? = null
    private var tmuxGestureFirstReason: TerminalScrollDecisionReason? = null
    private var tmuxGestureControllerStateAtDecision: String? = null
    private var tmuxGestureScrollYAtDecision: Float? = null
    private var tmuxGestureLocalScrollUpdates = 0
    private var tmuxGestureRemoteWheelReports = 0
    private var tmuxGestureActive = false
    private var pendingTmuxScrollDistanceY = 0f
    private val selection = TerminalSelectionModel()
    private var terminalController: TerminalController? = null
    private var terminalTheme: TerminalTheme = TerminalThemes.current
    private var appliedRendererProfile: TerminalRendererProfile? = null
    private var cursorStyle = CursorStyle.BLOCK
    private var cursorBlinkEnabled = true
    private var directInputEnabled = true
    private var activeLink: TerminalLinkTarget? = null
    private var findHighlight: NativeFindHighlight? = null
    private var selectionActionMode: ActionMode? = null
    private var lastVisualBellSequence = 0L
    private var visualBellUntilUptimeMillis = 0L
    private var pendingDeadAccent = 0
    private var pinchZoomTargetFontSizeSp = 14f
    private var pinchZoomConsumed = false
    private var activeInputConnection: TerminalInputConnection? = null
    private val defaultClipboardWriter = TerminalClipboardWriter(
        context,
        (context.applicationContext as? TerminalSpikeApplication)
            ?.container
            ?.terminalClipboardClearScheduler,
    )
    private var clipboardActionCallback = TerminalClipboardActionCallback { request ->
        defaultClipboardWriter.write(request) != null
    }
    private var imageContentCallback: TerminalImageContentCallback? = null
    private var linkActionCallback = TerminalLinkActionCallback {
        // Opening is intentionally inert until a surrounding policy callback is installed.
    }
    var sendAccessoryModifiedInput: ((ByteArray) -> Boolean)? = null
    var openHerdrProject: (() -> Boolean)? = null
    private var preImeBackCallback: (() -> Unit)? = null
    private val directInputSink = object : TerminalInputSink {
        override fun send(bytes: ByteArray) {
            if (directInputEnabled) {
                finishResizePresentation()
                sendAccessoryModifiedInput?.invoke(bytes) ?: terminalController?.send(bytes)
            }
        }
    }
    private val gestureActions = TerminalGestureActions(
        stopFling = {
            scrollGestureRouter.onGestureStart()
            stopActiveFling()
        },
        requestFocus = { if (directInputEnabled) requestFocus() },
        scrollBy = { distance, x, y, pointers ->
            if (selectionSnapshot != null) {
                selectionViewport.scrollBy(distance)
                selectionActionMode?.invalidateContentRect()
                invalidate()
            } else handleGestureScroll(distance, x, y, pointers)
        },
        fling = { velocity, x, y -> if (selectionSnapshot == null) startFling(velocity, x, y) },
        showKeyboard = { if (directInputEnabled) showKeyboard() },
        performClick = { performClick() },
        handleTap = ::handleTerminalTap,
        handleLongPress = { x, y -> showHerdrContextMenuAt(x, y) || showTextActionsAt(x, y) },
        selectionHandleAt = ::selectionHandleAt,
        startSelection = ::startSelectionAt,
        dragSelection = ::dragSelection,
        finishSelectionDrag = ::finishSelectionDrag,
        handleDoubleTap = { x, y ->
            val controller = terminalController
            if (controller == null || selection.hasSelection || herdrScroll.reader.snapshot != null ||
                !x.isFinite() || !y.isFinite() || x < horizontalPaddingPx ||
                x >= width - horizontalPaddingPx || y < verticalPaddingPx || y >= height - verticalPaddingPx
            ) false else {
                val contentRow = floor((y - verticalPaddingPx + controller.viewport.scrollY) / lineHeightPx).toInt()
                val row = contentRow - (controller.lineCount() - controller.terminalRows).coerceAtLeast(0)
                controller.closeHerdrNavigationAt(terminalColumnAt(x), row)
            }
        },
        canDoubleTapToType = { x, y ->
            directInputEnabled && terminalController?.isMouseTrackingEnabled() == true &&
                !selection.hasSelection && linkAt(x, y) == null
        },
    )
    private val gestureHandler = TerminalGestureHandler(gestureActions, ::shouldDeferHerdrSpaceTap)
    private val gestureDetector = GestureDetector(
        context,
        gestureHandler,
    )
    private val scaleGestureDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                val controller = terminalController ?: return false
                if (appliedRendererProfile?.pinchZoomEnabled != true) return false
                pinchZoomTargetFontSizeSp = controller.fontSizeSp
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val controller = terminalController ?: return false
                val factor = detector.scaleFactor
                if (!factor.isFinite() || factor <= 0f) return false
                val next = (pinchZoomTargetFontSizeSp * factor).coerceIn(
                    MIN_PINCH_FONT_SIZE_SP,
                    MAX_PINCH_FONT_SIZE_SP,
                )
                if (abs(next - pinchZoomTargetFontSizeSp) < MIN_PINCH_FONT_DELTA_SP) return false
                pinchZoomTargetFontSizeSp = next
                pinchZoomConsumed = true
                controller.fontSizeSp = next
                return true
            }
        },
    )
    private val frameStatsCollector = FrameStatsCollector { timing ->
        val controller = terminalController ?: return@FrameStatsCollector
        controller.reportFrameTiming(timing, controller.viewport.visibleRows(0).count)
    }
    private val publishIdleStats = Runnable { frameStatsCollector.publishIdle() }
    private val publishTerminalSize = Runnable { reportTerminalSizeNow() }
    private val publishCursorBlink = Runnable {
        val cursor = terminalController?.cursor
        val effectiveBlink = cursor?.let {
            TerminalCursorRendering.resolveBlink(it, cursorBlinkEnabled)
        }
        if (cursor?.visible == true && effectiveBlink == true && isAttachedToWindow) {
            invalidateTerminalRow(cursor.row)
            scheduleCursorBlink()
        }
    }
    private val finishVisualBell = Runnable {
        if (SystemClock.uptimeMillis() >= visualBellUntilUptimeMillis) {
            visualBellUntilUptimeMillis = 0L
            postInvalidateOnAnimation()
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isLongClickable = true
        contentDescription = context.getString(R.string.terminal_native_renderer_description)
        textPaint.typeface = normalTypeface
        setBackgroundColor(terminalTheme.background)
    }

    fun attachController(controller: TerminalController) {
        if (terminalController === controller) return
        gestureHandler.cancelPendingTap()
        textActionsDialog?.dismiss()
        textActionsDialog = null
        imeAnimationActive = false
        removeCallbacks(finishMissingImeAnimation)
        finishResizePresentation()
        terminalController?.herdrHistoryReading = false
        herdrScroll.reset()
        resetComposingInput()
        val wasFocused = hasFocus()
        if (wasFocused) terminalController?.reportFocus(false)
        terminalController?.removeListener(this)
        clearSelectionAndLinkActions()
        clearFindResultsInternal()
        removeCallbacks(finishVisualBell)
        visualBellUntilUptimeMillis = 0L
        terminalController = controller
        lastVisualBellSequence = controller.latestBellSequence()
        applyRendererProfile(controller.rendererProfile)
        controller.viewport.updateGeometry(
            heightPx = currentTerminalGrid()?.heightPx ?: 0,
            newLineHeightPx = lineHeightPx,
        )
        controller.viewport.updateContent(controller.lineCount(), controller.oldestLineId())
        scheduleTerminalSizeReport()
        controller.addListener(this)
        postInvalidateOnAnimation()
        if (wasFocused) {
            controller.reportFocus(true)
            restartTerminalInput(showKeyboard = false)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Detach removes the listener to avoid retaining an off-window view. Re-register even when
        // the controller identity is unchanged so route/view reuse resumes renderer invalidation.
        terminalController?.addListener(this)
        scheduleTerminalSizeReport()
    }

    override fun onDetachedFromWindow() {
        gestureHandler.cancelPendingTap()
        textActionsDialog?.dismiss()
        textActionsDialog = null
        imeAnimationActive = false
        removeCallbacks(finishMissingImeAnimation)
        finishResizePresentation()
        terminalController?.herdrHistoryReading = false
        herdrScroll.reset()
        removeCallbacks(publishIdleStats)
        removeCallbacks(publishTerminalSize)
        removeCallbacks(publishCursorBlink)
        removeCallbacks(finishVisualBell)
        visualBellUntilUptimeMillis = 0L
        selectionActionMode?.finish()
        selectionActionMode = null
        terminalController?.removeListener(this)
        super.onDetachedFromWindow()
    }

    override fun onTerminalContentChanged(change: TerminalContentChange) {
        val controller = terminalController ?: return
        if (!controller.viewport.autoFollow || controller.herdrHistoryReading || controller.lineCount() == 0) {
            finishResizePresentation()
        }
        resizeReveal?.let { reveal ->
            val now = SystemClock.uptimeMillis()
            reveal.onOutputPublished(controller.renderedOutputRevision, now,
                controller.renderedSynchronizedOutputRevision == controller.renderedOutputRevision)
            scheduleResizeReveal()
        }
        if (appliedRendererProfile != controller.rendererProfile) {
            finishResizePresentation()
            herdrScroll.reset()
            controller.herdrHistoryReading = false
        }
        if (!controller.herdrHistoryReading && herdrScroll.reader.snapshot != null) herdrScroll.reset()
        herdrScroll.updateSource(controller.herdrHistoryForDisplay().takeIf { controller.isHerdrNativeHistoryVisible() })
        publishHerdrReaderState(controller)
        val previousProfile = appliedRendererProfile
        val previousScrollY = controller.viewport.scrollY
        applyRendererProfile(controller.rendererProfile)
        controller.viewport.updateContent(controller.lineCount(), controller.oldestLineId())
        val prependedPixelHeight = controller.viewport.scrollY - previousScrollY
        if (
            prependedPixelHeight > 0f &&
            flingDestination == TerminalScrollDestination.LOCAL_SCROLLBACK &&
            !scroller.isFinished
        ) {
            val velocity = scroller.currVelocity.toInt().coerceAtLeast(1)
            val continuingVelocity = if (scroller.finalY < scroller.currY) -velocity else velocity
            scroller.fling(
                0,
                controller.viewport.scrollY.toInt(),
                0,
                continuingVelocity,
                0,
                0,
                0,
                controller.viewport.maximumScrollY.toInt(),
            )
        }
        applyPendingTmuxScrollIfReady(controller)
        var overlayChanged = false
        if (selection.hasSelection && !selection.validate(selectionSource() ?: controller)) {
            selectionActionMode?.finish()
            selectionActionMode = null
            overlayChanged = true
        }
        findHighlight?.takeIf { it.result.revision != controller.contentRevision }?.let {
            clearFindResultsInternal()
            overlayChanged = true
        }
        activeLink?.takeIf { selectionSnapshot == null }?.let { link ->
            val row = controller.selectionIndexOf(link.line)
            val current = row?.let { linkRow ->
                TerminalLinkResolver.find(
                    source = controller,
                    row = linkRow,
                    column = link.startColumn,
                    osc8Enabled = controller.rendererProfile.osc8HyperlinksEnabled,
                    plainTextUrlsEnabled = controller.rendererProfile.detectPlainTextUrls,
                )
            }
            if (current != link) activeLink = null
        }
        selectionActionMode?.invalidate()
        if (
            change.fullRedraw || overlayChanged || previousProfile != appliedRendererProfile ||
            previousScrollY != controller.viewport.scrollY
        ) {
            postInvalidateOnAnimation()
        } else {
            invalidateTerminalRows(change.dirtyRows)
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        // Freeze only presentation. Parsing, history ownership and viewport geometry keep running.
        // Record before updating geometry so the first keyboard frame cannot expose a shifted grid.
        if (width == oldWidth && height > 0 && oldHeight > 0) {
            if (!imeAnimationActive) {
                captureResizePresentation(oldHeight)
                resizeReveal = null
                removeCallbacks(revealResizedTerminal)
            }
        } else {
            imeAnimationActive = false
            removeCallbacks(finishMissingImeAnimation)
            finishResizePresentation()
        }
        herdrScroll.reset()
        terminalController?.herdrHistoryReading = false
        terminalController?.viewport?.updateGeometry(
            heightPx = currentTerminalGrid()?.heightPx ?: 0,
            newLineHeightPx = lineHeightPx,
        )
        scheduleTerminalSizeReport()
    }

    @SuppressLint("UseKtx")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        Trace.beginSection(if (resizePicture != null) "Terminal.retainedFrame" else "Terminal.liveFrame")
        try {
            drawTerminalFrame(canvas)
            terminalController?.let { controller ->
                InteractionDiagnostics.record(InteractionTraceEvent.DRAW, System.identityHashCode(controller),
                    controller.renderedOutputRevision, controller.viewport.scrollY.toLong(),
                    if (controller.viewport.autoFollow) 1 else 0,
                    (if (controller.herdrHistoryReading) 1L else 0L) +
                        (if (resizePicture != null) 2L else 0L) + (if (selectionSnapshot != null) 4L else 0L),
                    sampleMillis = 1_000)
            }
        } finally {
            Trace.endSection()
        }
    }

    @SuppressLint("UseKtx")
    private fun drawTerminalFrame(canvas: Canvas) {
        val drawStartNanos = System.nanoTime()
        resizePicture?.let { picture ->
            val now = SystemClock.uptimeMillis()
            canvas.save()
            val offset = resizeMotion?.offset(height, now) ?: (height - resizeSourceHeight).toFloat()
            canvas.translate(0f, resizeSourceHeight - resizePictureHeight + offset)
            picture.draw(canvas)
            canvas.restore()
            if ((resizeMotion?.remainingMillis(now) ?: 0L) > 0L) postInvalidateOnAnimation()
            recordDrawTiming(drawStartNanos)
            return
        }
        val controller = terminalController ?: return
        if (!controller.herdrHistoryReading && herdrScroll.reader.snapshot != null) herdrScroll.reset()
        val frozen = selectionSnapshot.takeIf { selectionPane == null }
        val viewport = if (frozen != null) selectionViewport else controller.viewport
        val rows = viewport.visibleRows(OVERSCAN_ROWS)
        canvas.getClipBounds(drawClipBounds)
        val clipFirstRow = floor(
            (drawClipBounds.top + viewport.scrollY - verticalPaddingPx) / lineHeightPx,
        ).toInt() - 1
        val clipLastRowExclusive = ceil(
            (drawClipBounds.bottom + viewport.scrollY - verticalPaddingPx) / lineHeightPx,
        ).toInt() + 1
        val firstRow = maxOf(rows.first, clipFirstRow)
        val lastRowExclusive = minOf(rows.lastExclusive, clipLastRowExclusive)
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())

        var rowIndex = firstRow
        while (rowIndex < lastRowExclusive) {
            val line = if (frozen != null) frozen.selectionLineAt(rowIndex)?.line else controller.lineAt(rowIndex)
            if (line != null) {
                val rowTop = verticalPaddingPx + rowIndex * lineHeightPx - viewport.scrollY
                drawLine(canvas, line.runs, rowTop + baselineOffsetPx, rowTop)
            }
            rowIndex += 1
        }

        drawFindHighlights(canvas, controller)
        if (selectionSnapshot == null) drawCursor(canvas, controller, viewport.scrollY)
        if (frozen == null) drawHerdrHistory(canvas)
        drawSelection(canvas, controller)
        if (!viewport.autoFollow) drawNewOutputBadge(canvas)
        drawVisualBell(canvas)
        canvas.restore()
        recordDrawTiming(drawStartNanos)
    }

    private fun recordDrawTiming(drawStartNanos: Long) {
        frameStatsCollector.recordDraw(drawStartNanos, System.nanoTime())
        removeCallbacks(publishIdleStats)
        postDelayed(publishIdleStats, FrameStatsCollector.IDLE_DELAY_MS)
    }

    private fun drawHerdrHistory(canvas: Canvas) {
        val snapshot = selectionPane ?: herdrScroll.reader.snapshot ?: return
        val frozen = selectionSnapshot.takeIf { selectionPane != null }
        val viewport = if (frozen != null) selectionViewport else herdrScroll.reader.viewport
        val left = horizontalPaddingPx + snapshot.x * cellWidthPx
        val top = verticalPaddingPx + snapshot.y * lineHeightPx
        canvas.save()
        canvas.clipRect(left, top, left + snapshot.columns * cellWidthPx, top + snapshot.rows * lineHeightPx)
        fillPaint.color = terminalTheme.background
        canvas.drawRect(left, top, left + snapshot.columns * cellWidthPx, top + snapshot.rows * lineHeightPx, fillPaint)
        canvas.translate(snapshot.x * cellWidthPx, snapshot.y * lineHeightPx)
        val visible = viewport.visibleRows(1)
        for (row in visible.first until visible.lastExclusive) {
            val rowTop = verticalPaddingPx + row * lineHeightPx - viewport.scrollY
            drawLine(canvas, (frozen?.selectionLineAt(row)?.line ?: snapshot.lines[row]).runs, rowTop + baselineOffsetPx, rowTop)
        }
        canvas.restore()
    }

    private fun drawLine(canvas: Canvas, runs: List<TerminalRun>, baseline: Float, rowTop: Float) {
        var fallbackX = horizontalPaddingPx
        val rightEdge = width - horizontalPaddingPx
        for (run in runs) {
            val runStartX = TerminalRunRenderGeometry.startX(
                run = run,
                terminalOriginX = horizontalPaddingPx,
                cellWidth = cellWidthPx,
                measuredFallbackX = fallbackX,
            )
            if (runStartX >= rightEdge) break
            applyStyle(run)
            val estimatedCharacters = ceil((rightEdge - runStartX) / cellWidthPx).toInt() + 2
            val text = run.rendering?.text ?: run.text
            var end = run.rendering?.endForColumns(estimatedCharacters) ?: minOf(text.length, estimatedCharacters)
            if (end in 1 until text.length && Character.isHighSurrogate(text[end - 1])) end -= 1
            val measuredTextWidth = if (end > 0) textPaint.measureText(text, 0, end) else 0f
            val runWidth = TerminalRunRenderGeometry.width(
                run = run,
                cellWidth = cellWidthPx,
                measuredTextWidth = measuredTextWidth,
            )
            val runRightX = runStartX + runWidth
            val foreground = terminalTheme.resolveDrawForeground(run.style)
            val background = terminalTheme.resolveDrawBackground(run.style)
            if (background != terminalTheme.background) {
                fillPaint.color = background
                canvas.drawRect(runStartX, rowTop, runRightX, rowTop + lineHeightPx, fillPaint)
            }
            textPaint.color = foreground
            textPaint.alpha = run.style.terminalTextAlpha()
            if (run.style.shouldDrawTerminalText() && end > 0 && runWidth > 0f) {
                if (run.columnWidth >= 0) {
                    canvas.save()
                    canvas.clipRect(runStartX, rowTop, runRightX, rowTop + lineHeightPx)
                    drawRunText(canvas, run, text, end, runStartX, baseline, rowTop)
                    drawLegacySymbolFallback(
                        canvas = canvas,
                        run = run,
                        end = end,
                        runStartX = runStartX,
                        baseline = baseline,
                        rowTop = rowTop,
                        background = background,
                    )
                    canvas.restore()
                } else {
                    drawRunText(canvas, run, text, end, runStartX, baseline, rowTop)
                    drawLegacySymbolFallback(
                        canvas = canvas,
                        run = run,
                        end = end,
                        runStartX = runStartX,
                        baseline = baseline,
                        rowTop = rowTop,
                        background = background,
                    )
                }
            }
            fallbackX = runRightX
            if (end < text.length) break
        }
        textPaint.alpha = OPAQUE_TEXT_ALPHA
    }

    private fun drawRunText(
        canvas: Canvas,
        run: TerminalRun,
        text: String,
        end: Int,
        runStartX: Float,
        baseline: Float,
        rowTop: Float,
    ) {
        val rendering = run.rendering
        if (rendering == null || !rendering.hasGridCells) {
            canvas.drawText(text, 0, end, runStartX, baseline, textPaint)
            return
        }
        // Wide/supplementary/replacement glyph advances need not match the terminal grid. Place
        // those clusters explicitly, retaining contiguous narrow text and its contextual shaping.
        var start = 0
        for (index in 0 until rendering.cellCount) {
            val cellStart = rendering.cellStartOffset(index)
            if (cellStart >= end) break
            if (!rendering.cellNeedsGridPlacement(index)) continue
            if (start < cellStart) {
                canvas.drawText(text, start, cellStart,
                    runStartX + rendering.columnAtOffset(start) * cellWidthPx, baseline, textPaint)
            }
            val cellEnd = minOf(end, rendering.cellEndOffset(index))
            val left = runStartX + rendering.cellStartColumn(index) * cellWidthPx
            canvas.save()
            canvas.clipRect(left, rowTop, left + rendering.cellWidth(index) * cellWidthPx, rowTop + lineHeightPx)
            canvas.drawText(text, cellStart, cellEnd, left, baseline, textPaint)
            canvas.restore()
            start = cellEnd
        }
        if (start < end) {
            canvas.drawText(text, start, end,
                runStartX + rendering.columnAtOffset(start) * cellWidthPx, baseline, textPaint)
        }
    }

    private fun applyStyle(run: TerminalRun) {
        val renderBold = run.style.bold && appliedRendererProfile?.boldRenderingEnabled != false
        textPaint.typeface = when {
            renderBold && run.style.italic -> boldItalicTypeface
            renderBold -> boldTypeface
            run.style.italic -> italicTypeface
            else -> normalTypeface
        }
        textPaint.isUnderlineText = run.style.underline ||
            (appliedRendererProfile?.osc8HyperlinksEnabled != false && run.hyperlink != null)
        textPaint.isStrikeThruText = run.style.strikethrough
    }

    /**
     * API 29+ bundled/custom fonts use a native custom fallback chain; this path keeps API 26-28
     * Nerd/Unicode symbols and API 29+ system-monospace Unicode symbols useful.
     */
    private fun drawLegacySymbolFallback(
        canvas: Canvas,
        run: TerminalRun,
        end: Int,
        runStartX: Float,
        baseline: Float,
        rowTop: Float,
        background: Int,
    ) {
        val renderBold = run.style.bold && appliedRendererProfile?.boldRenderingEnabled != false
        val nerdTypeface = when {
            renderBold && run.style.italic -> legacySymbolBoldItalicTypeface
            renderBold -> legacySymbolBoldTypeface
            run.style.italic -> legacySymbolItalicTypeface
            else -> legacySymbolNormalTypeface
        }
        val unicodeTypeface = when {
            renderBold && run.style.italic -> unicodeSymbolBoldItalicTypeface
            renderBold -> unicodeSymbolBoldTypeface
            run.style.italic -> unicodeSymbolItalicTypeface
            else -> unicodeSymbolNormalTypeface
        }
        if (nerdTypeface == null && unicodeTypeface == null) return
        val previousTypeface = textPaint.typeface
        val text = run.rendering?.text ?: run.text
        var index = 0
        var cellOffset = 0
        while (index < end) {
            val codePoint = text.codePointAt(index)
            val characterCount = Character.charCount(codePoint)
            val cellCount = TerminalCellWidth.of(codePoint).coerceAtLeast(0)
            val fallbackTypeface = when {
                cellCount <= 0 -> null
                nerdTypeface != null && isNerdSymbolCodePoint(codePoint) -> nerdTypeface
                unicodeTypeface != null && isUnicodeSymbolFallbackCodePoint(codePoint) -> unicodeTypeface
                else -> null
            }
            if (fallbackTypeface != null) {
                val left = runStartX + (run.rendering?.columnAtOffset(index) ?: cellOffset) * cellWidthPx
                val right = left + cellCount * cellWidthPx
                fillPaint.color = background
                canvas.drawRect(left, rowTop, right, rowTop + lineHeightPx, fillPaint)
                canvas.save()
                canvas.clipRect(left, rowTop, right, rowTop + lineHeightPx)
                textPaint.typeface = fallbackTypeface
                canvas.drawText(text, index, index + characterCount, left, baseline, textPaint)
                canvas.restore()
            }
            cellOffset += cellCount
            index += characterCount
        }
        textPaint.typeface = previousTypeface
    }

    private fun isNerdSymbolCodePoint(codePoint: Int): Boolean =
        codePoint in 0xE000..0xF8FF ||
            codePoint in 0xF0001..0xF1AF0 ||
            codePoint in 0x23FB..0x23FE ||
            codePoint == 0x2630 ||
            codePoint == 0x2665 ||
            codePoint == 0x26A1 ||
            codePoint in 0x276C..0x2771 ||
            codePoint == 0x2B58

    private fun isUnicodeSymbolFallbackCodePoint(codePoint: Int): Boolean =
        codePoint in 0x23E9..0x23FA

    private fun drawSelection(canvas: Canvas, controller: TerminalController) {
        val segments = selection.segments(selectionSource() ?: controller)
        if (segments.isEmpty()) return
        val scrollY = selectionScrollY
        fillPaint.color = terminalTheme.selection
        fillPaint.alpha = SELECTION_ALPHA
        canvas.save()
        selectionPane?.let { pane ->
            canvas.clipRect(selectionOriginX, selectionOriginY,
                selectionOriginX + pane.columns * cellWidthPx, selectionOriginY + pane.rows * lineHeightPx)
        }
        segments.forEach { segment ->
            val top = selectionOriginY + segment.row * lineHeightPx - scrollY
            if (top + lineHeightPx < 0f || top > height) return@forEach
            val left = selectionOriginX + segment.startColumn * cellWidthPx
            val right = selectionOriginX + segment.endColumn * cellWidthPx
            canvas.drawRect(left, top, maxOf(left + MIN_SELECTION_WIDTH_PX, right), top + lineHeightPx, fillPaint)
        }
        canvas.restore()
        fillPaint.alpha = 255

        selectionHandlePosition(controller, TerminalSelectionEndpoint.START)?.let { position ->
            drawSelectionHandle(canvas, position.first, position.second)
        }
        selectionHandlePosition(controller, TerminalSelectionEndpoint.END)?.let { position ->
            drawSelectionHandle(canvas, position.first, position.second)
        }
    }

    private fun drawFindHighlights(canvas: Canvas, controller: TerminalController) {
        val highlight = findHighlight ?: return
        if (highlight.result.revision != controller.contentRevision) return
        val scrollY = controller.viewport.scrollY
        highlight.result.matches.forEachIndexed { matchIndex, match ->
            fillPaint.color = if (matchIndex == highlight.activeMatchIndex) {
                terminalTheme.cursor
            } else {
                terminalTheme.selection
            }
            fillPaint.alpha = if (matchIndex == highlight.activeMatchIndex) {
                ACTIVE_FIND_ALPHA
            } else {
                FIND_ALPHA
            }
            match.segments.forEach segmentLoop@{ segment ->
                val row = controller.selectionIndexOf(segment.line) ?: return@segmentLoop
                val top = verticalPaddingPx + row * lineHeightPx - scrollY
                if (top + lineHeightPx < 0f || top > height) return@segmentLoop
                val left = horizontalPaddingPx + segment.startColumn * cellWidthPx
                val right = horizontalPaddingPx + segment.endColumnExclusive * cellWidthPx
                canvas.drawRect(
                    left,
                    top,
                    maxOf(left + MIN_SELECTION_WIDTH_PX, right),
                    top + lineHeightPx,
                    fillPaint,
                )
            }
        }
        fillPaint.alpha = 255
    }

    private fun drawVisualBell(canvas: Canvas) {
        if (SystemClock.uptimeMillis() >= visualBellUntilUptimeMillis) return
        fillPaint.color = terminalTheme.foreground
        fillPaint.alpha = VISUAL_BELL_ALPHA
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
        fillPaint.alpha = 255
    }

    private fun drawSelectionHandle(canvas: Canvas, x: Float, y: Float) {
        val radius = SELECTION_HANDLE_RADIUS_DP * resources.displayMetrics.density
        fillPaint.color = terminalTheme.cursor
        val centerY = if (height >= radius * 2f) y.coerceIn(radius, height - radius) else height / 2f
        canvas.drawCircle(x, centerY, radius, fillPaint)
    }

    private fun applyTerminalTheme(theme: TerminalTheme) {
        if (terminalTheme == theme) return
        terminalTheme = theme
        setBackgroundColor(theme.background)
    }

    private fun applyRendererProfile(profile: TerminalRendererProfile) {
        applyTerminalTheme(profile.theme)
        if (appliedRendererProfile == profile) return
        val typefaces = TerminalTypefaceRegistry.resolve(
            context = context,
            fontId = profile.fontId,
            customFontPath = profile.customFontPath,
        ) ?: TerminalTypefaces(
            normal = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL),
            bold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD),
            italic = Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC),
            boldItalic = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC),
            legacySymbolFallback = null,
        )
        normalTypeface = typefaces.normal
        boldTypeface = typefaces.bold
        italicTypeface = typefaces.italic
        boldItalicTypeface = typefaces.boldItalic
        legacySymbolNormalTypeface = typefaces.legacySymbolFallback
        legacySymbolBoldTypeface = typefaces.legacySymbolFallback?.let {
            Typeface.create(it, Typeface.BOLD)
        }
        legacySymbolItalicTypeface = typefaces.legacySymbolFallback?.let {
            Typeface.create(it, Typeface.ITALIC)
        }
        legacySymbolBoldItalicTypeface = typefaces.legacySymbolFallback?.let {
            Typeface.create(it, Typeface.BOLD_ITALIC)
        }
        unicodeSymbolNormalTypeface = typefaces.unicodeSymbolFallback
        unicodeSymbolBoldTypeface = typefaces.unicodeSymbolFallback?.let {
            Typeface.create(it, Typeface.BOLD)
        }
        unicodeSymbolItalicTypeface = typefaces.unicodeSymbolFallback?.let {
            Typeface.create(it, Typeface.ITALIC)
        }
        unicodeSymbolBoldItalicTypeface = typefaces.unicodeSymbolFallback?.let {
            Typeface.create(it, Typeface.BOLD_ITALIC)
        }
        textPaint.typeface = normalTypeface
        textPaint.letterSpacing = profile.letterSpacingEm
        textPaint.fontFeatureSettings = if (profile.ligaturesEnabled) {
            ENABLE_LIGATURE_FEATURES
        } else {
            DISABLE_LIGATURE_FEATURES
        }
        cursorStyle = profile.cursorStyle
        cursorBlinkEnabled = profile.cursorBlinkEnabled
        if (!cursorBlinkEnabled) removeCallbacks(publishCursorBlink)
        setTouchScrollBehavior(
            touchMode = profile.touchScrollMode,
            twoFingerLocalScrollOverride = profile.twoFingerLocalScrollOverride,
        )
        updateTextMetrics(profile.fontSizeSp, profile.lineHeightMultiplier)
        appliedRendererProfile = profile
    }

    private fun drawCursor(
        canvas: Canvas,
        controller: TerminalController,
        scrollY: Float,
        drawingHeight: Int = height,
    ) {
        val cursor = controller.cursor
        if (!cursor.visible || cursor.row !in 0 until controller.lineCount()) return
        val left = horizontalPaddingPx + cursor.column * cellWidthPx
        val top = verticalPaddingPx + cursor.row * lineHeightPx - scrollY
        if (top + lineHeightPx < 0f || top > drawingHeight) return
        val effectiveBlink = TerminalCursorRendering.resolveBlink(cursor, cursorBlinkEnabled)
        if (effectiveBlink) {
            scheduleCursorBlink()
            if ((SystemClock.uptimeMillis() / CURSOR_BLINK_INTERVAL_MS) % 2L != 0L) return
        }
        fillPaint.color = terminalTheme.cursor
        fillPaint.alpha = CURSOR_ALPHA
        val density = resources.displayMetrics.density
        when (TerminalCursorRendering.resolveStyle(cursor, cursorStyle)) {
            CursorStyle.BLOCK -> canvas.drawRect(
                left,
                top,
                left + cellWidthPx,
                top + lineHeightPx,
                fillPaint,
            )
            CursorStyle.UNDERLINE -> {
                val thickness = TerminalCursorRendering.underlineThickness(lineHeightPx, density)
                canvas.drawRect(
                    left,
                    top + lineHeightPx - thickness,
                    left + cellWidthPx,
                    top + lineHeightPx,
                    fillPaint,
                )
            }
            CursorStyle.BEAM -> {
                val thickness = TerminalCursorRendering.beamWidth(cellWidthPx, density)
                canvas.drawRect(left, top, left + thickness, top + lineHeightPx, fillPaint)
            }
        }
        fillPaint.alpha = 255
    }

    private fun scheduleCursorBlink() {
        removeCallbacks(publishCursorBlink)
        val elapsed = SystemClock.uptimeMillis() % CURSOR_BLINK_INTERVAL_MS
        postDelayed(publishCursorBlink, CURSOR_BLINK_INTERVAL_MS - elapsed)
    }

    private fun drawNewOutputBadge(canvas: Canvas) {
        val label = context.getString(R.string.terminal_new_output_badge)
        textPaint.typeface = boldTypeface
        textPaint.isUnderlineText = false
        textPaint.isStrikeThruText = false
        textPaint.alpha = OPAQUE_TEXT_ALPHA
        textPaint.textSize = spToPx(11f)
        val labelWidth = textPaint.measureText(label)
        val right = width - horizontalPaddingPx
        val top = verticalPaddingPx
        fillPaint.color = TerminalPalette.BLUE
        canvas.drawRoundRect(right - labelWidth - 16f, top, right, top + 26f, 7f, 7f, fillPaint)
        textPaint.color = TerminalPalette.WHITE
        canvas.drawText(label, right - labelWidth - 8f, top + 18f, textPaint)
        terminalController?.let { updateTextPaintSize(it.fontSizeSp) }
    }

    internal fun navigationSwipeDirection(startColumn: Int): Int = when {
        selection.hasSelection -> 0
        terminalController?.herdrNavigationSwipeTarget(open = true, startColumn) != null -> 1
        terminalController?.herdrNavigationSwipeTarget(open = false, startColumn) != null -> -1
        else -> 0
    }

    internal fun swipeNavigation(direction: Int, startColumn: Int): Boolean {
        val controller = terminalController ?: return false
        if (selection.hasSelection || !controller.swipeHerdrNavigation(open = direction > 0, startColumn)) return false
        herdrScroll.reset()
        postInvalidateOnAnimation()
        return true
    }

    private var selectionSnapshot: TerminalSelectionSnapshot? = null
    private val selectionViewport = TerminalViewport()
    private var selectionPane: HerdrPaneHistory? = null
    private fun selectionSource(): TerminalSelectionSource? = selectionSnapshot ?: terminalController
    private val selectionOriginX get() = horizontalPaddingPx + (selectionPane?.x ?: 0) * cellWidthPx
    private val selectionOriginY get() = verticalPaddingPx + (selectionPane?.y ?: 0) * lineHeightPx
    private val selectionScrollY get() = if (selectionSnapshot != null) selectionViewport.scrollY
        else terminalController?.viewport?.scrollY ?: 0f
    private var textActionsDialog: android.app.AlertDialog? = null
    private var historyLongPressTracking = false
    // A pinned HERDR reader consumes DOWN before the ordinary gesture detector sees it.
    // Observe this stream locally as well; do not forward clicks, scrolls or wheels.
    private val historyLongPressDetector = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onLongPress(e: MotionEvent) {
                if (showTextActionsAt(e.x, e.y)) herdrScroll.cancelTouch()
            }
        })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            terminalController?.let { controller ->
                InteractionDiagnostics.record(InteractionTraceEvent.TOUCH_DOWN, System.identityHashCode(controller),
                    terminalColumnAt(event.x).toLong(), ((event.y - verticalPaddingPx) / lineHeightPx).toLong(),
                    if (herdrScroll.reader.snapshot != null) 1 else 0,
                    if (selection.hasSelection || selectionSnapshot != null) 1 else 0)
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            historyLongPressTracking = selectionSnapshot == null && herdrScroll.reader.snapshot != null
        }
        if (historyLongPressTracking) {
            historyLongPressDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                historyLongPressTracking = false
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            finishResizePresentation()
            herdrGestureRemote = false
            herdrGestureTraceLogged = false
        }
        val herdrController = terminalController
        val herdrHistoryVisible = herdrController?.isHerdrNativeHistoryVisible() != false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            herdrGestureStartedOnOverlay = !herdrHistoryVisible
            herdrPiPageDirection = 0
            herdrPiPagingContext = herdrController?.inputContext?.value?.takeIf { input ->
                val pane = input.herdrPiScrollPane
                herdrTouchMode == TouchScrollMode.AUTO && herdrHistoryVisible &&
                    herdrController.herdrHistory == null && herdrController.viewport.autoFollow &&
                    pane != null && pane.x + pane.columns <= herdrController.terminalColumns &&
                    pane.y + pane.rows <= herdrController.terminalRows &&
                    pane.contains(terminalColumnAt(event.x), ((event.y - verticalPaddingPx) / lineHeightPx).toInt())
            }
        }
        if (!herdrHistoryVisible || herdrGestureStartedOnOverlay) {
            herdrScroll.reset()
            herdrController?.herdrHistoryReading = false
        }
        val herdrSource = herdrController?.herdrHistoryForDisplay()?.takeIf {
            herdrHistoryVisible && !herdrGestureStartedOnOverlay &&
                it.x + it.columns <= herdrController.terminalColumns &&
                it.y + it.rows <= herdrController.terminalRows &&
                herdrController.viewport.autoFollow && !selection.hasSelection
        }?.let { source ->
            // Mosh's visible frame may lead the bounded SSH snapshot. Join only
            // verified overlapping rows before pinning the first drag, off the
            // draw/fling path. An established reader keeps its exact snapshot.
            if (event.actionMasked == MotionEvent.ACTION_MOVE && herdrScroll.reader.snapshot == null)
                herdrController.herdrHistoryForFirstDrag(source)
            else source
        }
        if (selectionSnapshot == null && herdrTouchMode != TouchScrollMode.REMOTE_MOUSE && !herdrGestureRemote &&
            (herdrSource != null || herdrScroll.reader.snapshot != null || herdrScroll.hasActiveTouch ||
                event.actionMasked == MotionEvent.ACTION_DOWN && herdrController?.herdrSessionActive == true &&
                herdrHistoryVisible && !herdrGestureStartedOnOverlay && !selection.hasSelection)
        ) {
            val consumed = herdrScroll.touch(event, herdrSource, cellWidthPx, lineHeightPx,
                horizontalPaddingPx, verticalPaddingPx, ::handleHerdrHistoryTap)
            if (consumed) {
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
                ) InteractionDiagnostics.record(InteractionTraceEvent.HISTORY_TOUCH,
                    herdrController?.let(System::identityHashCode) ?: 0, event.actionMasked.toLong(),
                    if (herdrController?.herdrHistoryReading == true) 1 else 0,
                    if (herdrController?.herdrHistoryPinned == true) 1 else 0,
                    herdrController?.viewport?.scrollY?.toLong() ?: 0)
                recordHerdrScrollRoute(herdrController, "native", "verified_history")
                if (!herdrTouchConsumed) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    gestureDetector.onTouchEvent(cancel)
                    cancel.recycle()
                    gestureActions.onCancel()
                    stopActiveFling()
                }
                herdrTouchConsumed = event.actionMasked != MotionEvent.ACTION_UP &&
                    event.actionMasked != MotionEvent.ACTION_CANCEL
                herdrController?.let(::publishHerdrReaderState)
                parent?.requestDisallowInterceptTouchEvent(herdrTouchConsumed)
                postInvalidateOnAnimation()
                return true
            }
        }
        // Once native scrolling owns a one-finger gesture, a source invalidation
        // must not send the remaining MOVE/UP events into the remote wheel path.
        if (selectionSnapshot == null && herdrTouchConsumed && event.pointerCount == 1 && event.actionMasked != MotionEvent.ACTION_DOWN) {
            herdrTouchConsumed = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
            parent?.requestDisallowInterceptTouchEvent(herdrTouchConsumed)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) herdrTouchConsumed = false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mouseWheelAccumulator.reset()
                tmuxHistoryRefreshRequestedForGesture = false
                beginTmuxGestureDiagnostic()
                pinchZoomConsumed = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                scrollGestureRouter.observePointerCount(event.pointerCount)
                gestureActions.onMultiPointerGesture()
            }
            MotionEvent.ACTION_CANCEL -> {
                gestureActions.onCancel()
            }
        }
        if (event.pointerCount >= 2) scrollGestureRouter.observePointerCount(event.pointerCount)
        val scaleHandled = if (appliedRendererProfile?.pinchZoomEnabled == true) {
            scaleGestureDetector.onTouchEvent(event)
        } else {
            false
        }
        val gestureHandled = gestureDetector.onTouchEvent(event)
        val handled = scaleHandled || gestureHandled || super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (event.actionMasked == MotionEvent.ACTION_UP) gestureActions.onTouchUp()
            scrollGestureRouter.onGestureEnd()
            tmuxGestureActive = false
            pendingTmuxScrollDistanceY = 0f
            pinchZoomConsumed = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun performLongClick(): Boolean {
        super.performLongClick()
        val x = width / 2f
        val visible = terminalController?.viewport?.visibleRows(0) ?: return false
        val row = visible.first.coerceAtMost((visible.lastExclusive - 1).coerceAtLeast(0))
        val y = terminalRowCenterY(row)
        return showTextActionsAt(x, y)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val controller = terminalController ?: return
        info.className = android.widget.EditText::class.java.name
        info.isEditable = directInputEnabled
        info.isMultiLine = true
        val accessibleViewport = accessibilityViewport(controller)
        info.isScrollable = accessibleViewport.maximumScrollY > 0f
        info.text = selection.selectedText(selectionSource() ?: controller) ?: accessibleVisibleText(controller)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(
                R.id.terminal_action_select_all,
                context.getString(R.string.terminal_action_select_all),
            ),
        )
        if (selection.hasSelection) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_COPY)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.terminal_action_copy_single_line, context.getString(R.string.terminal_copy_single_line),
            ))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.terminal_action_text_tools, context.getString(R.string.terminal_text_tools),
            ))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_SELECTION)
        }
        if (accessibleViewport.scrollY > 0f) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        if (accessibleViewport.scrollY < accessibleViewport.maximumScrollY) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
        activeLink?.let { link ->
            if (TerminalLinkPolicy.canOpen(link.uri)) {
                info.addAction(
                    AccessibilityNodeInfo.AccessibilityAction(
                        R.id.terminal_action_open_link,
                        context.getString(R.string.terminal_action_open_link),
                    ),
                )
            }
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.terminal_action_copy_link,
                    context.getString(R.string.terminal_action_copy_link),
                ),
            )
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        return when (action) {
            AccessibilityNodeInfo.ACTION_COPY -> copySelectionToClipboard()
            R.id.terminal_action_copy_single_line -> copySelectionToClipboard(singleLine = true)
            R.id.terminal_action_select_all -> selectAllOutput()
            R.id.terminal_action_text_tools -> openTextTools()
            AccessibilityNodeInfo.ACTION_CLEAR_SELECTION -> {
                val cleared = selection.hasSelection
                if (cleared) {
                    clearSelectionAndLinkActions()
                    activeLink = null
                    selectionActionMode?.finish()
                    selectionActionMode = null
                    invalidate()
                    sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
                }
                cleared
            }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> performLongClick()
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> pageAccessibilityViewport(-1)
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> pageAccessibilityViewport(1)
            R.id.terminal_action_open_link -> requestActiveLinkAction(TerminalLinkAction.OPEN)
            R.id.terminal_action_copy_link -> requestActiveLinkAction(TerminalLinkAction.COPY)
            else -> super.performAccessibilityAction(action, arguments)
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        terminalController?.reportFocus(gainFocus)
    }

    internal fun herdrVisibleRowsForTesting(): List<String> {
        val snapshot = herdrScroll.reader.snapshot ?: return emptyList()
        val rows = herdrScroll.reader.viewport.visibleRows(0)
        return snapshot.lines.subList(rows.first, rows.lastExclusive).map { it.text }
    }

    private fun publishHerdrReaderState(controller: TerminalController) {
        controller.herdrHistoryReading = herdrScroll.reader.snapshot != null
        controller.herdrHistoryPinned = controller.herdrHistoryReading && !herdrScroll.reader.holdingLatest
    }

    override fun computeScroll() {
        if (herdrScroll.animate()) {
            terminalController?.let(::publishHerdrReaderState)
            postInvalidateOnAnimation()
        }
        if (!scroller.computeScrollOffset()) {
            flingDestination = TerminalScrollDestination.NONE
            return
        }
        val controller = terminalController ?: return
        when (flingDestination) {
            TerminalScrollDestination.LOCAL_SCROLLBACK -> {
                val previous = controller.viewport.autoFollow
                controller.viewport.scrollTo(scroller.currY.toFloat())
                controller.reportViewportStateIfChanged(previous)
                controller.requestOlderTmuxHistoryIfNeeded()
            }
            TerminalScrollDestination.REMOTE_MOUSE -> {
                stopActiveFling()
                return
            }
            TerminalScrollDestination.NONE -> return
        }
        postInvalidateOnAnimation()
    }

    override fun onCheckIsTextEditor(): Boolean = directInputEnabled

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!directInputEnabled) return null
        if (terminalController == null) return null
        TerminalInputConnection.configureEditorInfo(outAttrs)
        return TerminalInputConnection(this, directInputSink) { request ->
            imageContentCallback?.onImageContent(request) ?: false
        }.also { activeInputConnection = it }
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_BACK) return super.onKeyPreIme(keyCode, event)
        // Let the IME consume Back before the surrounding terminal navigation policy.
        if (ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            return super.onKeyPreIme(keyCode, event)
        }
        val callback = preImeBackCallback ?: return super.onKeyPreIme(keyCode, event)
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) callback()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        finishResizePresentation()
        if (!directInputEnabled) return super.onKeyDown(keyCode, event)
        val controller = terminalController ?: return super.onKeyDown(keyCode, event)
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
            resetComposingInput()
        }
        TerminalKeySequences.keypadForKeyCode(keyCode)?.let { sequence ->
            controller.sendKeypad(sequence.normal, sequence.application)
            return true
        }
        TerminalKeySequences.forModifiedKeyCode(
            keyCode = keyCode,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
            ctrl = event.isCtrlPressed,
        )?.let { sequence ->
            pendingDeadAccent = 0
            controller.send(sequence)
            return true
        }
        if (event.isCtrlPressed) {
            TerminalKeySequences.controlByteForKeyCode(keyCode, event.isShiftPressed)?.let { control ->
                pendingDeadAccent = 0
                val bytes = byteArrayOf(control)
                controller.send(if (event.isAltPressed) TerminalKeySequences.ESCAPE + bytes else bytes)
                return true
            }
        }
        val rawUnicode = event.unicodeChar
        if (rawUnicode and KeyCharacterMap.COMBINING_ACCENT != 0) {
            pendingDeadAccent = rawUnicode and KeyCharacterMap.COMBINING_ACCENT_MASK
            return true
        }
        val accent = pendingDeadAccent
        pendingDeadAccent = 0
        val committedText = when {
            rawUnicode <= 0 || Character.isISOControl(rawUnicode) -> null
            accent == 0 -> String(Character.toChars(rawUnicode))
            else -> {
                val combined = KeyCharacterMap.getDeadChar(accent, rawUnicode)
                if (combined != 0) {
                    String(Character.toChars(combined))
                } else {
                    String(Character.toChars(accent)) + String(Character.toChars(rawUnicode))
                }
            }
        }
        if (committedText != null) {
            val bytes = committedText.toByteArray(Charsets.UTF_8)
            controller.send(if (event.isAltPressed) TerminalKeySequences.ESCAPE + bytes else bytes)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    fun pageScroll(direction: Int) {
        scrollViewportBy(direction * terminalController.orEmptyViewportHeight())
    }

    fun setLinkActionCallback(callback: TerminalLinkActionCallback?) {
        linkActionCallback = callback ?: TerminalLinkActionCallback { }
    }

    fun setClipboardActionCallback(callback: TerminalClipboardActionCallback?) {
        clipboardActionCallback = callback ?: TerminalClipboardActionCallback { request ->
            defaultClipboardWriter.write(request) != null
        }
    }

    fun setImageContentCallback(callback: TerminalImageContentCallback?) {
        imageContentCallback = callback
    }

    fun setPreImeBackCallback(callback: (() -> Unit)?) {
        preImeBackCallback = callback
    }

    /**
     * Installs only bounded stable references and reveals the active match in the native viewport.
     * Returns false for a stale result rather than retargeting it to newer terminal content.
     */
    fun showFindResult(result: TerminalFindResult, activeMatchIndex: Int): Boolean {
        val controller = terminalController ?: return false
        if (result.sourceId != controller.contentSourceId || result.revision != controller.contentRevision) {
            clearFindResults()
            return false
        }
        val boundedActiveIndex = if (result.matches.isEmpty()) {
            -1
        } else {
            activeMatchIndex.coerceIn(result.matches.indices)
        }
        if (boundedActiveIndex >= 0) {
            val active = result.matches[boundedActiveIndex]
            val rows = active.segments.mapNotNull { controller.selectionIndexOf(it.line) }
            if (rows.size != active.segments.size || rows.isEmpty()) {
                clearFindResults()
                return false
            }
            val previousAutoFollow = controller.viewport.autoFollow
            val targetRow = rows.first()
            controller.viewport.scrollTo(
                targetRow * lineHeightPx - controller.viewport.viewportHeightPx / 2f + lineHeightPx / 2f,
            )
            controller.reportViewportStateIfChanged(previousAutoFollow)
        }
        findHighlight = NativeFindHighlight(result, boundedActiveIndex)
        postInvalidateOnAnimation()
        return true
    }

    fun clearFindResults(): Boolean {
        val cleared = clearFindResultsInternal()
        if (cleared) postInvalidateOnAnimation()
        return cleared
    }

    /** Starts one short Canvas flash. Repeated/in-flight sequences are coalesced, never extended. */
    fun presentVisualBell(event: TerminalBellEvent): Boolean {
        if (event.sequence == lastVisualBellSequence) return false
        lastVisualBellSequence = event.sequence
        if (!isAttachedToWindow) return false
        val now = SystemClock.uptimeMillis()
        if (now < visualBellUntilUptimeMillis) return false
        visualBellUntilUptimeMillis = now + VISUAL_BELL_DURATION_MS
        removeCallbacks(finishVisualBell)
        postDelayed(finishVisualBell, VISUAL_BELL_DURATION_MS)
        postInvalidateOnAnimation()
        return true
    }

    internal fun textActionsDialogForTesting() = textActionsDialog

    internal fun selectedTextForTesting(): String? =
        selectionSource()?.let(selection::selectedText)

    private fun handleTerminalTap(x: Float, y: Float): Boolean {
        terminalController?.let { controller ->
            InteractionDiagnostics.record(InteractionTraceEvent.TAP, System.identityHashCode(controller),
                terminalColumnAt(x).toLong(), ((y - verticalPaddingPx) / lineHeightPx).toLong(),
                if (controller.viewport.autoFollow) 1 else 0, if (controller.isMouseTrackingEnabled()) 1 else 0)
        }
        if (selectionSnapshot != null) {
            clearSelectionAndLinkActions()
            invalidate()
            return true
        }
        val link = linkAt(x, y)
        if (link != null) {
            activeLink = link
            if (TerminalLinkPolicy.canOpen(link.uri)) {
                linkActionCallback.onLinkAction(
                    TerminalLinkActionRequest(TerminalLinkAction.OPEN, link),
                )
            } else {
                showSelectionActionMode()
                invalidate()
            }
            sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
        if (selection.clear()) {
            activeLink = null
            selectionActionMode?.finish()
            selectionActionMode = null
            invalidate()
            return false
        }
        val controller = terminalController
        // A buffered draft owns keyboard input, but terminal navigation still needs mouse clicks.
        if (controller != null && x.isFinite() && y.isFinite() &&
            x >= horizontalPaddingPx && x < width - horizontalPaddingPx &&
            y >= verticalPaddingPx && y < height - verticalPaddingPx
        ) {
            val contentRow = floor((y - verticalPaddingPx + controller.viewport.scrollY) / lineHeightPx).toInt()
            val liveRow = contentRow - (controller.lineCount() - controller.terminalRows).coerceAtLeast(0)
            if (controller.showHerdrProjectPickerAt(terminalColumnAt(x), liveRow)) return true
            if (controller.isMouseTrackingEnabled()) {
                controller.sendMouseClick(column = terminalColumnAt(x), row = liveRow)
                return true
            }
        }
        // Ordinary shells remain tap-to-type; mouse apps use double-tap or the keyboard button.
        return false
    }

    private fun handleHerdrHistoryTap(x: Float, y: Float) {
        val link = linkAt(x, y) ?: return
        if (TerminalLinkPolicy.canOpen(link.uri)) {
            linkActionCallback.onLinkAction(TerminalLinkActionRequest(TerminalLinkAction.OPEN, link))
            sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
        }
    }

    private fun shouldDeferHerdrSpaceTap(x: Float, y: Float): Boolean {
        val controller = terminalController ?: return false
        if (selection.hasSelection || selectionSnapshot != null || herdrScroll.reader.snapshot != null ||
            !x.isFinite() || !y.isFinite() || x < horizontalPaddingPx || x >= width - horizontalPaddingPx ||
            y < verticalPaddingPx || y >= height - verticalPaddingPx
        ) return false
        val contentRow = floor((y - verticalPaddingPx + controller.viewport.scrollY) / lineHeightPx).toInt()
        val row = contentRow - (controller.lineCount() - controller.terminalRows).coerceAtLeast(0)
        return controller.isHerdrSpaceCell(terminalColumnAt(x), row)
    }

    private fun showHerdrContextMenuAt(x: Float, y: Float): Boolean {
        val controller = terminalController ?: return false
        // Buffered typing owns the IME, not Herdr's navigation context menus.
        if (!x.isFinite() || !y.isFinite() ||
            x < horizontalPaddingPx || x >= width - horizontalPaddingPx ||
            y < verticalPaddingPx || y >= height - verticalPaddingPx ||
            herdrScroll.reader.snapshot != null
        ) return false
        val column = terminalColumnAt(x)
        val contentRow = floor((y - verticalPaddingPx + controller.viewport.scrollY) / lineHeightPx).toInt()
        val row = contentRow - (controller.lineCount() - controller.terminalRows).coerceAtLeast(0)
        val handled = if (controller.isHerdrNewWorkspaceCell(column, row)) {
            // Holding New keeps Herdr's original primary-click action; tapping opens our picker.
            controller.sendMouseClick(column, row)
        } else {
            controller.isHerdrContextMenuCell(column, row) && controller.sendMouseClick(column, row, secondary = true)
        }
        if (!handled) return false
        selection.clear()
        activeLink = null
        selectionActionMode?.finish()
        selectionActionMode = null
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        invalidate()
        return true
    }

    private fun showTextActionsAt(x: Float, y: Float): Boolean {
        val controller = terminalController ?: return false
        if (!x.isFinite() || !y.isFinite()) return false
        textActionsDialog?.dismiss()
        selectionActionMode?.finish()
        clearSelectionAndLinkActions()
        val reader = herdrScroll.reader
        val pane = reader.snapshot
        val source: TerminalSelectionSource = if (pane != null) reader else controller
        val row: Int
        val column: Int
        if (pane != null) {
            val left = horizontalPaddingPx + pane.x * cellWidthPx
            val top = verticalPaddingPx + pane.y * lineHeightPx
            if (x < left || x >= left + pane.columns * cellWidthPx ||
                y < top || y >= top + pane.rows * lineHeightPx) return false
            row = floor((y - top + reader.viewport.scrollY) / lineHeightPx).toInt()
            column = floor((x - left) / cellWidthPx).toInt()
        } else {
            row = terminalRowAt(y) ?: return false
            column = terminalColumnAt(x)
        }
        val link = linkAt(x, y)
        val frozen = TerminalSelectionSnapshot.capture(source, row) ?: return false
        selectionSnapshot = frozen
        selectionPane = pane
        selectionViewport.updateGeometry(
            if (pane == null) controller.viewport.viewportHeightPx else reader.viewport.viewportHeightPx, lineHeightPx,
        )
        selectionViewport.updateContent(frozen.selectionLineCount, null)
        selectionViewport.scrollTo((if (pane == null) controller.viewport.scrollY else reader.viewport.scrollY) -
            frozen.firstSourceRow * lineHeightPx)
        if (link != null) selection.selectLink(frozen, link)
        else selection.beginWord(frozen, row - frozen.firstSourceRow, column)
        activeLink = link
        requestFocus()
        hideSoftwareKeyboard()
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        showSelectionActionMode()
        invalidate()
        return true
    }

    internal fun openTextTools(): Boolean {
        val source = selectionSource() ?: return false
        val contextRows = ceil((if (selectionSnapshot != null) selectionViewport.viewportHeightPx
            else height).toFloat() / lineHeightPx).toInt().coerceIn(8, 256)
        val extraction = TerminalTextExtraction.capture(source, selection, surroundingRows = contextRows) ?: return false
        val link = activeLink
        textActionsDialog = showTerminalTextActions(context, extraction, link,
            copy = { text, kind -> clipboardActionCallback.onCopyRequested(TerminalClipboardRequest(
                context.getString(if (kind == TerminalClipboardContentKind.LINK)
                    R.string.terminal_clipboard_link_label else R.string.terminal_clipboard_selection_label), text, kind,
            )) },
            openLink = { target -> linkActionCallback.onLinkAction(TerminalLinkActionRequest(TerminalLinkAction.OPEN, target)) },
        ).also { dialog ->
            dialog.setOnDismissListener {
                clearSelectionAndLinkActions()
                if (textActionsDialog === dialog) textActionsDialog = null
                invalidate()
            }
        }
        selectionActionMode?.finish()
        return true
    }

    private fun startSelectionAt(x: Float, y: Float): Boolean {
        val controller = terminalController ?: return false
        val row = terminalRowAt(y) ?: return false
        val column = terminalColumnAt(x)
        if (!selection.beginWord(controller, row, column)) return false
        // Selection is a local terminal-output action, not text entry. Hiding the IME leaves the
        // floating Copy/Select all toolbar and both drag handles unobstructed on a phone.
        hideSoftwareKeyboard()
        activeLink = TerminalLinkResolver.find(
            source = controller,
            row = row,
            column = column,
            osc8Enabled = controller.rendererProfile.osc8HyperlinksEnabled,
            plainTextUrlsEnabled = controller.rendererProfile.detectPlainTextUrls,
        )
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        showSelectionActionMode()
        invalidate()
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        return true
    }

    private fun dragSelection(endpoint: TerminalSelectionEndpoint, x: Float, y: Float) {
        val source = selectionSource() ?: return
        val edge = SELECTION_AUTOSCROLL_EDGE_DP * resources.displayMetrics.density
        val bottom = selectionOriginY + (selectionPane?.rows?.times(lineHeightPx) ?: height.toFloat())
        if (selectionSnapshot != null) {
            if (y < selectionOriginY + edge) selectionViewport.scrollBy(-lineHeightPx)
            else if (y > bottom - edge) selectionViewport.scrollBy(lineHeightPx)
        } else {
            if (y < edge) scrollViewportBy(-lineHeightPx)
            else if (y > height - edge) scrollViewportBy(lineHeightPx)
        }
        val row = floor((y - selectionOriginY + selectionScrollY) / lineHeightPx).toInt()
            .coerceIn(0, (source.selectionLineCount - 1).coerceAtLeast(0))
        val column = floor((x - selectionOriginX) / cellWidthPx).toInt().coerceAtLeast(0)
        if (selection.updateEndpoint(source, endpoint, row, column)) {
            activeLink = null
            selectionActionMode?.invalidate()
            invalidate()
        }
    }

    private fun finishSelectionDrag(committed: Boolean) {
        selectionActionMode?.invalidate()
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        if (committed && appliedRendererProfile?.copyOnSelection == true) copySelectionToClipboard()
    }

    private fun selectionHandleAt(x: Float, y: Float): TerminalSelectionEndpoint? {
        val controller = terminalController ?: return null
        val hitRadius = SELECTION_HANDLE_HIT_RADIUS_DP * resources.displayMetrics.density
        return TerminalSelectionEndpoint.entries.firstOrNull { endpoint ->
            val position = selectionHandlePosition(controller, endpoint) ?: return@firstOrNull false
            hypot((x - position.first).toDouble(), (y - position.second).toDouble()) <= hitRadius
        }
    }

    private fun selectionHandlePosition(
        controller: TerminalController,
        endpoint: TerminalSelectionEndpoint,
    ): Pair<Float, Float>? {
        val range = selection.normalizedRange(selectionSource() ?: controller) ?: return null
        val position = if (endpoint == TerminalSelectionEndpoint.START) range.start else range.end
        val row = (selectionSource() ?: controller).selectionIndexOf(position.line) ?: return null
        val x = selectionOriginX + position.column * cellWidthPx
        val y = selectionOriginY + (row + 1) * lineHeightPx - selectionScrollY
        val radius = SELECTION_HANDLE_HIT_RADIUS_DP * resources.displayMetrics.density
        if (x < -radius || x > width + radius || y < -radius || y > height + radius) return null
        return x to y
    }

    private fun linkAt(x: Float, y: Float): TerminalLinkTarget? {
        val controller = terminalController ?: return null
        if (herdrScroll.reader.snapshot != null) return herdrScroll.reader.linkAt(
            x, y, cellWidthPx, lineHeightPx, horizontalPaddingPx, verticalPaddingPx,
            controller.rendererProfile.osc8HyperlinksEnabled, controller.rendererProfile.detectPlainTextUrls,
        )
        val row = terminalRowAt(y) ?: return null
        if (controller.selectionLineAt(row) == null) return null
        return TerminalLinkResolver.find(
            source = controller,
            row = row,
            column = terminalColumnAt(x),
            osc8Enabled = controller.rendererProfile.osc8HyperlinksEnabled,
            plainTextUrlsEnabled = controller.rendererProfile.detectPlainTextUrls,
        )
    }

    private fun terminalRowAt(y: Float): Int? {
        val controller = terminalController ?: return null
        if (controller.lineCount() <= 0 || !y.isFinite()) return null
        val contentY = y - verticalPaddingPx + controller.viewport.scrollY
        return floor(contentY / lineHeightPx).toInt().coerceIn(0, controller.lineCount() - 1)
    }

    internal fun terminalColumnAt(x: Float): Int =
        floor((x - horizontalPaddingPx) / cellWidthPx).toInt().coerceAtLeast(0)

    private fun terminalRowCenterY(row: Int): Float {
        val scrollY = terminalController?.viewport?.scrollY ?: 0f
        return verticalPaddingPx + (row + 0.5f) * lineHeightPx - scrollY
    }

    private fun showSelectionActionMode() {
        selectionActionMode?.invalidate()
        if (selectionActionMode != null) return
        selectionActionMode = startActionMode(selectionActionModeCallback, ActionMode.TYPE_FLOATING)
    }

    private val selectionActionModeCallback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            populateSelectionMenu(menu)
            return menu.size() > 0
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.clear()
            populateSelectionMenu(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = when (item.itemId) {
            android.R.id.copy -> (if (activeLink != null) requestActiveLinkAction(TerminalLinkAction.COPY)
                else copySelectionToClipboard()).also { if (it) mode.finish() }
            R.id.terminal_action_copy_single_line -> copySelectionToClipboard(singleLine = true)
                .also { if (it) mode.finish() }
            android.R.id.selectAll -> selectAllOutput()
            MENU_OPEN_LINK -> requestActiveLinkAction(TerminalLinkAction.OPEN).also { if (it) mode.finish() }
            MENU_COPY_LINK -> requestActiveLinkAction(TerminalLinkAction.COPY).also { if (it) mode.finish() }
            R.id.terminal_action_text_tools -> openTextTools()
            else -> false
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (selectionActionMode === mode) {
                selectionActionMode = null
                clearSelectionAndLinkActions()
                invalidate()
            }
        }

        override fun onGetContentRect(mode: ActionMode, view: android.view.View, outRect: Rect) {
            val controller = terminalController
            val range = selectionSource()?.let(selection::normalizedRange)
            val startRow = if (controller == null || range == null) {
                null
            } else {
                (selectionSource() ?: controller).selectionIndexOf(range.start.line)
            }
            val endRow = if (controller == null || range == null) {
                null
            } else {
                (selectionSource() ?: controller).selectionIndexOf(range.end.line)
            }
            if (controller == null || range == null || startRow == null || endRow == null) {
                outRect.set(0, 0, width, minOf(height, lineHeightPx.toInt().coerceAtLeast(1)))
                return
            }
            val top = (selectionOriginY + startRow * lineHeightPx - selectionScrollY)
                .toInt().coerceIn(0, height)
            val bottom = (selectionOriginY + (endRow + 1) * lineHeightPx - selectionScrollY)
                .toInt().coerceIn(top, height)
            outRect.set(0, top, width, bottom)
        }
    }

    private fun populateSelectionMenu(menu: Menu) {
        if (selection.hasSelection) {
            menu.add(Menu.NONE, android.R.id.copy, 0, R.string.terminal_action_copy)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            // Always offered: a wrapped path may resolve as a link or sit on one logical row.
            menu.add(Menu.NONE, R.id.terminal_action_copy_single_line, 1, R.string.terminal_copy_single_line)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(Menu.NONE, android.R.id.selectAll, 2, R.string.terminal_action_select_all)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        if (selection.hasSelection) menu.add(Menu.NONE, R.id.terminal_action_text_tools, 4, R.string.terminal_text_tools)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        activeLink?.let { link ->
            if (TerminalLinkPolicy.canOpen(link.uri)) {
                menu.add(Menu.NONE, MENU_OPEN_LINK, 2, R.string.terminal_action_open_link)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            }
        }
    }

    private fun copySelectionToClipboard(singleLine: Boolean = false): Boolean {
        if (activeLink != null && !singleLine) return requestActiveLinkAction(TerminalLinkAction.COPY)
        val controller = terminalController ?: return false
        val source = selectionSource() ?: controller
        val original = selection.selectedText(source) ?: return false
        val text = if (singleLine) terminalTextAsSingleLine(
            original, selectedRowWidth(source), selection.normalizedRange(source)?.start?.column ?: 0,
        ) else original
        if (text.isEmpty()) return false
        if (
            !clipboardActionCallback.onCopyRequested(
                TerminalClipboardRequest(
                    label = context.getString(R.string.terminal_clipboard_selection_label),
                    text = text,
                    kind = TerminalClipboardContentKind.SELECTION,
                ),
            )
        ) {
            return false
        }
        announceTerminalAccessibility(context.getString(R.string.terminal_selection_copied))
        return true
    }

    /** Widest physical row touched by the selection, so partial edge rows do not shrink it. */
    private fun selectedRowWidth(source: TerminalSelectionSource): Int {
        val range = selection.normalizedRange(source) ?: return 0
        val first = source.selectionIndexOf(range.start.line) ?: return 0
        val last = source.selectionIndexOf(range.end.line) ?: return 0
        val widest = (first..last).maxOfOrNull { row ->
            source.selectionLineAt(row)?.line?.text?.let(::widestRow) ?: 0
        } ?: 0
        val columns = source.selectionColumnCount
        return if (columns > 0) minOf(widest, columns) else widest
    }

    private fun selectAllOutput(): Boolean {
        val controller = terminalController ?: return false
        if (!selection.selectAll(selectionSource() ?: controller)) return false
        activeLink = null
        selectionActionMode?.invalidate()
        invalidate()
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        return true
    }

    private fun requestActiveLinkAction(action: TerminalLinkAction): Boolean {
        val link = activeLink ?: return false
        if (action == TerminalLinkAction.OPEN && !TerminalLinkPolicy.canOpen(link.uri)) return false
        if (action == TerminalLinkAction.OPEN) {
            linkActionCallback.onLinkAction(TerminalLinkActionRequest(action, link))
            return true
        }
        val copied = clipboardActionCallback.onCopyRequested(
            TerminalClipboardRequest(
                label = context.getString(R.string.terminal_clipboard_link_label),
                text = link.uri,
                kind = TerminalClipboardContentKind.LINK,
            ),
        )
        if (copied) announceTerminalAccessibility(context.getString(R.string.terminal_link_copied))
        return copied
    }

    private fun announceTerminalAccessibility(message: CharSequence) {
        val accessibilityManager = context.getSystemService(AccessibilityManager::class.java)
        dispatchTerminalAccessibilityAnnouncement(accessibilityManager?.isEnabled == true) {
            sendAccessibilityEventUnchecked(
                AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT).apply {
                    className = FastTerminalView::class.java.name
                    packageName = context.packageName
                    text.add(message)
                },
            )
        }
    }

    private fun clearSelectionAndLinkActions() {
        selectionSnapshot = null
        selectionPane = null
        selection.clear()
        activeLink = null
        selectionActionMode?.finish()
        selectionActionMode = null
    }

    private fun clearFindResultsInternal(): Boolean {
        if (findHighlight == null) return false
        findHighlight = null
        return true
    }

    private fun accessibilityReaderSnapshot(controller: TerminalController): HerdrPaneHistory? =
        herdrScroll.reader.snapshot.takeIf { controller.herdrHistoryReading }

    private fun accessibilityViewport(controller: TerminalController): TerminalViewport = when {
        selectionSnapshot != null -> selectionViewport
        accessibilityReaderSnapshot(controller) != null -> herdrScroll.reader.viewport
        else -> controller.viewport
    }

    private fun pageAccessibilityViewport(direction: Int): Boolean {
        val controller = terminalController ?: return false
        val capture = controller.captureHerdrHistoryState()
        val readerOwned = capture.reading && herdrScroll.reader.snapshot != null
        val viewport = when {
            selectionSnapshot != null -> selectionViewport
            readerOwned -> herdrScroll.reader.viewport
            else -> controller.viewport
        }
        val distance = direction * viewport.viewportHeightPx.toFloat()
        when {
            selectionSnapshot != null -> {
                selectionViewport.scrollBy(distance)
                selectionActionMode?.invalidateContentRect()
                invalidate()
            }
            readerOwned -> {
                herdrScroll.cancelTouch()
                herdrScroll.reader.scrollBy(distance)
                val reading = herdrScroll.reader.snapshot != null
                // Background navigation can invalidate after the ownership capture. Both flags
                // publish under the same generation lock; rejection leaves that invalidation intact.
                controller.tryPublishHerdrReaderState(capture.generation, reading,
                    reading && !herdrScroll.reader.holdingLatest)
                invalidate()
            }
            else -> scrollViewportBy(distance)
        }
        return true
    }

    private fun accessibleVisibleText(controller: TerminalController): String {
        accessibilityReaderSnapshot(controller)?.let { pane ->
            return composeTerminalAccessibilityText(
                liveLineCount = controller.lineCount(),
                liveLineAt = controller::lineAt,
                liveScrollY = controller.viewport.scrollY,
                columns = controller.terminalColumns,
                lineHeight = lineHeightPx,
                viewportHeight = (height - verticalPaddingPx).coerceAtLeast(0f),
                pane = TerminalAccessibilityPane(pane.x, pane.y, pane.columns, pane.rows,
                    herdrScroll.reader.viewport.scrollY, pane.lines),
                maxCharacters = MAX_ACCESSIBLE_CHARACTERS,
            )
        }
        val visible = controller.viewport.visibleRows(0)
        val result = StringBuilder()
        for (row in visible.first until visible.lastExclusive) {
            val line = controller.lineAt(row) ?: continue
            val remaining = MAX_ACCESSIBLE_CHARACTERS - result.length
            if (remaining <= 0) break
            var end = minOf(line.text.length, remaining)
            if (end in 1 until line.text.length && Character.isHighSurrogate(line.text[end - 1])) end--
            result.append(line.text, 0, end)
            if (end < line.text.length) break
            if (result.length >= MAX_ACCESSIBLE_CHARACTERS) break
            if (row + 1 < visible.lastExclusive && !line.softWrappedToNext) result.append('\n')
        }
        return result.toString()
    }

    /** Applies the active terminal profile's touch routing without recreating the native view. */
    fun setTouchScrollBehavior(
        touchMode: TouchScrollMode,
        twoFingerLocalScrollOverride: Boolean = true,
    ) {
        if (herdrTouchMode != touchMode) {
            herdrScroll.reset()
            terminalController?.herdrHistoryReading = false
        }
        herdrTouchMode = touchMode
        if (!scrollGestureRouter.updateConfiguration(touchMode, twoFingerLocalScrollOverride)) return
        mouseWheelAccumulator.reset()
        stopActiveFling()
    }

    internal fun tmuxScrollGestureDiagnostic(): TmuxScrollGestureDiagnostic =
        TmuxScrollGestureDiagnostic(
            gestureId = tmuxGestureId,
            destination = tmuxGestureDecision?.destination,
            reason = tmuxGestureDecision?.reason,
            firstReason = tmuxGestureFirstReason,
            controllerStateAtDecision = tmuxGestureControllerStateAtDecision,
            scrollYAtDecision = tmuxGestureScrollYAtDecision,
            localScrollUpdates = tmuxGestureLocalScrollUpdates,
            remoteWheelReports = tmuxGestureRemoteWheelReports,
        )

    private fun beginTmuxGestureDiagnostic() {
        tmuxGestureId += 1L
        tmuxGestureDecision = null
        tmuxGestureFirstReason = null
        tmuxGestureControllerStateAtDecision = null
        tmuxGestureScrollYAtDecision = null
        tmuxGestureLocalScrollUpdates = 0
        tmuxGestureRemoteWheelReports = 0
        tmuxGestureActive = true
        pendingTmuxScrollDistanceY = 0f
    }

    private fun recordTmuxGestureDecision(
        controller: TerminalController,
        decision: TerminalScrollDecision,
    ) {
        if (!controller.isTmuxSession()) return
        if (tmuxGestureFirstReason == null) {
            tmuxGestureFirstReason = decision.reason
            tmuxGestureControllerStateAtDecision = controller.tmuxScrollDiagnostic()
            tmuxGestureScrollYAtDecision = controller.viewport.scrollY
        }
        if (
            tmuxGestureDecision == null ||
            tmuxGestureDecision?.destination == TerminalScrollDestination.NONE &&
            decision.destination != TerminalScrollDestination.NONE
        ) {
            tmuxGestureDecision = decision
        }
    }

    private fun applyPendingTmuxScrollIfReady(controller: TerminalController) {
        if (
            !tmuxGestureActive || pendingTmuxScrollDistanceY == 0f ||
            !controller.isTmuxLocalScrollAvailable()
        ) {
            return
        }
        val decision = scrollGestureRouter.decision(
            remoteMouseTrackingEnabled = controller.isMouseTrackingEnabled(),
            confirmedTmuxSession = true,
            tmuxLocalScrollAvailable = true,
        )
        recordTmuxGestureDecision(controller, decision)
        if (decision.destination != TerminalScrollDestination.LOCAL_SCROLLBACK) return
        val distanceY = pendingTmuxScrollDistanceY
        pendingTmuxScrollDistanceY = 0f
        tmuxGestureLocalScrollUpdates += 1
        scrollViewportBy(distanceY)
    }

    private fun scrollViewportBy(distanceY: Float) {
        val controller = terminalController ?: return
        val previous = controller.viewport.autoFollow
        controller.viewport.scrollBy(distanceY)
        controller.reportViewportStateIfChanged(previous)
        controller.requestOlderTmuxHistoryIfNeeded()
        postInvalidateOnAnimation()
    }

    private fun invalidateTerminalRows(rows: IntArray) {
        if (rows.isEmpty()) return
        if (width <= 0 || height <= 0 || lineHeightPx <= 0f) {
            postInvalidateOnAnimation()
            return
        }
        var firstRow = rows[0]
        var lastRow = firstRow
        for (index in 1 until rows.size) {
            val row = rows[index]
            if (row <= lastRow + 1) {
                lastRow = maxOf(lastRow, row)
            } else {
                invalidateTerminalRowRange(firstRow, lastRow)
                firstRow = row
                lastRow = row
            }
        }
        invalidateTerminalRowRange(firstRow, lastRow)
    }

    private fun invalidateTerminalRow(row: Int) {
        if (width <= 0 || height <= 0 || lineHeightPx <= 0f) {
            postInvalidateOnAnimation()
        } else {
            invalidateTerminalRowRange(row, row)
        }
    }

    private fun invalidateTerminalRowRange(firstRow: Int, lastRow: Int) {
        val scrollY = terminalController?.viewport?.scrollY ?: return
        val top = floor(verticalPaddingPx + firstRow * lineHeightPx - scrollY).toInt() - 1
        val bottom = ceil(verticalPaddingPx + (lastRow + 1) * lineHeightPx - scrollY).toInt() + 1
        if (bottom <= 0 || top >= height) return
        postInvalidateOnAnimation(
            0,
            top.coerceAtLeast(0),
            width,
            bottom.coerceAtMost(height),
        )
    }

    /** Debug-only, once per gesture; never includes terminal text or connection secrets. */
    private fun recordHerdrScrollRoute(controller: TerminalController?, route: String, reason: String) {
        if (!BuildConfig.DEBUG || controller?.herdrSessionActive != true || herdrGestureTraceLogged) return
        herdrGestureTraceLogged = true
        val source = controller.herdrHistory
        val projected = controller.herdrHistoryForDisplay()
        android.util.Log.d("HerdrScrollRoute", "route=$route reason=$reason mode=$herdrTouchMode" +
            " grid=${controller.terminalColumns}x${controller.terminalRows}" +
            " source=${source?.columns}x${source?.rows} rows=${source?.lines?.size ?: 0}" +
            " offset=${source?.offsetFromBottom} projected=${projected != null}" +
            " chrome=${controller.herdrChromeAreaForDiagnostics()} surface=${source?.surface}" +
            " reader=${controller.herdrHistoryReading} pane=${source?.identity?.hashCode()}")
    }

    private fun handleGestureScroll(distanceY: Float, x: Float, y: Float, pointerCount: Int) {
        val controller = terminalController ?: return
        if (pinchZoomConsumed) return
        scrollGestureRouter.observePointerCount(pointerCount)
        if (controller.isTmuxSession() && !tmuxHistoryRefreshRequestedForGesture) {
            tmuxHistoryRefreshRequestedForGesture = true
            controller.requestTmuxHistoryRefresh()
        }
        val decision = scrollGestureRouter.decision(
            remoteMouseTrackingEnabled = controller.isMouseTrackingEnabled(),
            confirmedTmuxSession = controller.isTmuxSession(),
            tmuxLocalScrollAvailable = controller.isTmuxLocalScrollAvailable(),
            tmuxPaneInMode = controller.isTmuxPaneInMode(),
        )
        recordTmuxGestureDecision(controller, decision)
        val piContext = herdrPiPagingContext
        if (pointerCount == 1 && piContext != null && controller.inputContext.value == piContext &&
            decision.reason != TerminalScrollDecisionReason.TWO_FINGER_LOCAL_OVERRIDE &&
            controller.isHerdrNativeHistoryVisible() && !selection.hasSelection
        ) {
            mouseWheelAccumulator.reset()
            val direction = if (distanceY < 0f) -1 else if (distanceY > 0f) 1 else 0
            if (direction != 0 && direction != herdrPiPageDirection) {
                if (controller.sendWithAcceptance((if (direction < 0) "\u001B[5~" else "\u001B[6~").toByteArray())) {
                    herdrPiPageDirection = direction
                }
            }
            return
        }
        when (decision.destination) {
            TerminalScrollDestination.LOCAL_SCROLLBACK -> {
                mouseWheelAccumulator.reset()
                if (controller.isTmuxSession()) tmuxGestureLocalScrollUpdates += 1
                val pendingDistance = pendingTmuxScrollDistanceY
                pendingTmuxScrollDistanceY = 0f
                scrollViewportBy(distanceY + pendingDistance)
            }
            TerminalScrollDestination.REMOTE_MOUSE -> {
                // Do not switch half of an already classified remote gesture to a
                // newly arrived native snapshot. Its next DOWN can choose native.
                herdrGestureRemote = true
                herdrScroll.cancelTouch()
                recordHerdrScrollRoute(controller, "remote", decision.reason.name)
                sendRemoteMouseWheel(distanceY, x, y)
            }
            TerminalScrollDestination.NONE -> {
                mouseWheelAccumulator.reset()
                if (
                    controller.isTmuxSession() &&
                    (
                        decision.reason == TerminalScrollDecisionReason.AUTO_TMUX_LOCAL_PENDING ||
                            decision.reason ==
                            TerminalScrollDecisionReason.AUTO_TMUX_COPY_MODE_LOCAL_PENDING
                    )
                ) {
                    pendingTmuxScrollDistanceY += distanceY
                }
            }
        }
    }

    private fun startFling(velocityY: Float, x: Float, y: Float) {
        val controller = terminalController ?: return
        if (pinchZoomConsumed || herdrPiPageDirection != 0) return
        val decision = scrollGestureRouter.decision(
            remoteMouseTrackingEnabled = controller.isMouseTrackingEnabled(),
            confirmedTmuxSession = controller.isTmuxSession(),
            tmuxLocalScrollAvailable = controller.isTmuxLocalScrollAvailable(),
            tmuxPaneInMode = controller.isTmuxPaneInMode(),
        )
        recordTmuxGestureDecision(controller, decision)
        flingDestination = decision.destination
        when (flingDestination) {
            TerminalScrollDestination.LOCAL_SCROLLBACK -> scroller.fling(
                0,
                controller.viewport.scrollY.toInt(),
                0,
                -velocityY.toInt(),
                0,
                0,
                0,
                controller.viewport.maximumScrollY.toInt(),
            )
            TerminalScrollDestination.REMOTE_MOUSE -> {
                mouseWheelAccumulator.reset()
                // Remote mouse applications such as tmux already translate each wheel report into
                // line scrolling. A synthetic pixel fling floods the PTY with reports and can make
                // tmux discard intermediate copy-mode redraws, leaving the client screen corrupted.
                flingDestination = TerminalScrollDestination.NONE
                return
            }
            TerminalScrollDestination.NONE -> return
        }
        postInvalidateOnAnimation()
    }

    private fun sendRemoteMouseWheel(distanceY: Float, x: Float, y: Float) {
        val controller = terminalController ?: return
        val wheelSteps = mouseWheelAccumulator.consume(
            distanceY = distanceY,
            stepPx = lineHeightPx * MOUSE_WHEEL_LINES_PER_STEP,
        )
        repeat(abs(wheelSteps)) {
            val sent = controller.sendMouseWheel(
                up = wheelSteps < 0,
                column = ((x - horizontalPaddingPx) / cellWidthPx).toInt(),
                row = ((y - verticalPaddingPx) / lineHeightPx).toInt(),
            )
            if (sent && controller.isTmuxSession()) tmuxGestureRemoteWheelReports += 1
        }
    }

    private fun stopActiveFling() {
        scroller.forceFinished(true)
        flingDestination = TerminalScrollDestination.NONE
        mouseWheelAccumulator.reset()
    }

    private fun showKeyboard() {
        val inputMethodManager = context.getSystemService(InputMethodManager::class.java)
        inputMethodManager?.showSoftInput(this, 0)
    }

    fun requestTerminalInputFocus(showKeyboard: Boolean = true) {
        if (!directInputEnabled || !isAttachedToWindow || !requestFocus()) return
        restartTerminalInput(showKeyboard = showKeyboard)
    }

    fun toggleSoftwareKeyboard() {
        if (ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) != true) {
            requestTerminalInputFocus()
            return
        }
        hideSoftwareKeyboard()
    }

    private fun hideSoftwareKeyboard() {
        val targetWindowToken = windowToken ?: rootView.windowToken ?: return
        val inputMethodManager = context.getSystemService(InputMethodManager::class.java)
        inputMethodManager?.hideSoftInputFromWindow(targetWindowToken, 0)
    }

    fun setDirectInputEnabled(enabled: Boolean) {
        if (directInputEnabled == enabled) return
        if (!enabled) resetComposingInput()
        directInputEnabled = enabled
        isFocusable = enabled
        isFocusableInTouchMode = enabled
        if (!enabled && hasFocus()) clearFocus()
    }

    private fun restartTerminalInput(showKeyboard: Boolean) {
        post {
            if (!hasFocus()) return@post
            val inputMethodManager = context.getSystemService(InputMethodManager::class.java)
            inputMethodManager?.restartInput(this)
            if (showKeyboard) inputMethodManager?.showSoftInput(this, 0)
        }
    }

    fun resetComposingInput() {
        activeInputConnection?.resetComposingInput()
    }

    private fun updateTextMetrics(fontSizeSp: Float, lineHeightMultiplier: Float) {
        finishResizePresentation()
        updateTextPaintSize(fontSizeSp)
        fontMetrics = textPaint.fontMetrics
        val naturalLineHeight = fontMetrics.descent - fontMetrics.ascent +
            resources.displayMetrics.density
        lineHeightPx = ceil(naturalLineHeight * lineHeightMultiplier).coerceAtLeast(1f)
        // Pixel-align the font baseline, while keeping viewport movement fractional.
        // Old HWUI otherwise changes thin glyphs when the retained frame translates.
        baselineOffsetPx = (-fontMetrics.ascent + (lineHeightPx - naturalLineHeight) / 2f).roundToInt().toFloat()
        cellWidthPx = TerminalRunRenderGeometry.cellAdvance(
            singleGlyphWidth = textPaint.measureText(CELL_METRIC_GLYPH),
            repeatedGlyphWidth = textPaint.measureText(CELL_METRIC_GLYPH.repeat(2)),
        )
        (parent as? HerdrTerminalContainer)?.requestLayout()
        terminalController?.viewport?.updateGeometry(
            heightPx = currentTerminalGrid()?.heightPx ?: 0,
            newLineHeightPx = lineHeightPx,
        )
        scheduleTerminalSizeReport()
    }

    private fun updateTextPaintSize(fontSizeSp: Float) {
        textPaint.textSize = spToPx(fontSizeSp)
    }

    private fun scheduleTerminalSizeReport() {
        removeCallbacks(publishTerminalSize)
        if (imeAnimationActive) reportTerminalSizeNow()
        else postDelayed(publishTerminalSize, TERMINAL_RESIZE_SETTLE_MS)
    }

    /** Called after Compose's IME-padding layout, so current insets and measured height agree. */
    internal fun onImeAnimationLayout(currentBottom: Int, targetBottom: Int, navigationBottom: Int) {
        if (currentBottom != targetBottom) {
            if (!imeAnimationActive) captureResizePresentation(height)
            imeAnimationActive = true
            imeTargetHeight = height + maxOf(currentBottom, navigationBottom) -
                maxOf(targetBottom, navigationBottom)
            removeCallbacks(publishTerminalSize)
            removeCallbacks(revealResizedTerminal)
            removeCallbacks(finishMissingImeAnimation)
            postDelayed(finishMissingImeAnimation, 1_000L)
            reportTerminalSizeNow()
        } else if (imeAnimationActive) {
            imeAnimationActive = false
            removeCallbacks(finishMissingImeAnimation)
            reportTerminalSizeNow()
            scheduleResizeReveal()
        }
    }

    private fun scheduleResizeReveal() {
        removeCallbacks(revealResizedTerminal)
        if (imeAnimationActive || resizePicture == null) return
        val now = SystemClock.uptimeMillis()
        postDelayed(revealResizedTerminal, maxOf(
            resizeReveal?.delayMillis(now) ?: 0L, resizeMotion?.remainingMillis(now) ?: 0L,
        ))
    }

    private fun reportTerminalSizeNow() {
        val grid = terminalGridGeometry(
            width, if (imeAnimationActive) imeTargetHeight else height,
            horizontalPaddingPx, verticalPaddingPx, cellWidthPx, lineHeightPx,
        ) ?: return finishResizePresentation()
        val controller = terminalController ?: return
        resizeMotion?.retarget(height, if (imeAnimationActive) imeTargetHeight else height,
            grid.heightPx, SystemClock.uptimeMillis())
        if (resizePicture != null) {
            if (grid.columns == controller.terminalColumns && grid.rows == controller.terminalRows) {
                if (!imeAnimationActive && resizeReveal == null) scheduleResizeReveal()
            } else {
                val now = SystemClock.uptimeMillis()
                resizeReveal = TerminalResizeReveal(now, controller.renderedOutputRevision).also {
                    removeCallbacks(revealResizedTerminal)
                }
                scheduleResizeReveal()
            }
        }
        controller.reportTerminalSize(grid.columns, grid.rows)
    }

    private fun captureResizePresentation(oldHeight: Int) {
        if (resizePicture != null) return
        val controller = terminalController ?: return
        if (!controller.viewport.autoFollow || controller.herdrHistoryReading || selection.hasSelection ||
            findHighlight != null || controller.lineCount() == 0 || controller.viewport.viewportHeightPx <= 0
        ) return
        Trace.beginSection("Terminal.captureResize")
        try {
            recordResizePresentation(controller, oldHeight)
        } finally {
            Trace.endSection()
        }
    }

    private fun recordResizePresentation(controller: TerminalController, oldHeight: Int) {
        resizeSourceHeight = oldHeight
        val sourceGrid = controller.viewport.viewportHeightPx
        val responsiveUi = controller.herdrSessionActive || controller.inputContext.value.agent ||
            controller.isMouseTrackingEnabled() || controller.liveScreenIsAlternate || controller.liveScreenHasFixedFooter
        val anchor = when {
            responsiveUi -> TerminalResizeMotion.Anchor.BOTTOM
            controller.liveScreenRows != null -> TerminalResizeMotion.Anchor.CURSOR
            else -> TerminalResizeMotion.Anchor.CONTENT
        }
        val anchorPixels = if (anchor == TerminalResizeMotion.Anchor.CURSOR) {
            verticalPaddingPx + (controller.cursor.row + 1) * lineHeightPx - controller.viewport.scrollY
        } else controller.lineCount() * lineHeightPx
        resizeMotion = TerminalResizeMotion(oldHeight, sourceGrid, anchor, anchorPixels, controller.viewport.scrollY)
        // Include rows above the old viewport so hiding the IME reveals retained text, not a blank
        // strip. Bound recording to one display, independent of scrollback size. Never scale glyphs.
        resizePictureHeight = maxOf(resources.displayMetrics.heightPixels, oldHeight, height)
        val scrollY = controller.viewport.scrollY - (resizePictureHeight - oldHeight)
        val first = floor((scrollY - verticalPaddingPx) / lineHeightPx).toInt().coerceAtLeast(0)
        val last = ceil((scrollY + resizePictureHeight) / lineHeightPx).toInt()
            .coerceAtMost(controller.lineCount())
        val picture = Picture()
        val recording = picture.beginRecording(width, resizePictureHeight)
        for (row in first until last) {
            val line = controller.lineAt(row) ?: continue
            val top = verticalPaddingPx + row * lineHeightPx - scrollY
            drawLine(recording, line.runs, top + baselineOffsetPx, top)
        }
        drawCursor(recording, controller, scrollY, drawingHeight = resizePictureHeight)
        picture.endRecording()
        resizePicture = TerminalResizeSnapshot(picture, width, resizePictureHeight)
    }

    private fun finishResizePresentation() {
        removeCallbacks(revealResizedTerminal)
        resizeReveal = null
        resizeMotion = null
        if (resizePicture == null) return
        resizePicture = null
        postInvalidateOnAnimation()
    }

    private fun currentTerminalGrid(): TerminalGridGeometry? = terminalGridGeometry(
        width, height, horizontalPaddingPx, verticalPaddingPx, cellWidthPx, lineHeightPx,
    )

    private fun spToPx(sp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        sp,
        resources.displayMetrics,
    )

    private fun TerminalController?.orEmptyViewportHeight(): Float =
        this?.viewport?.viewportHeightPx?.toFloat() ?: 0f

    companion object {
        private const val OVERSCAN_ROWS = 2
        private const val CELL_METRIC_GLYPH = "M"
        private const val CURSOR_ALPHA = 150
        private const val SELECTION_ALPHA = 142
        private const val FIND_ALPHA = 92
        private const val ACTIVE_FIND_ALPHA = 154
        private const val VISUAL_BELL_ALPHA = 38
        private const val VISUAL_BELL_DURATION_MS = 120L
        private const val MIN_SELECTION_WIDTH_PX = 1f
        private const val SELECTION_HANDLE_RADIUS_DP = 6f
        private const val SELECTION_HANDLE_HIT_RADIUS_DP = 24f
        private const val SELECTION_AUTOSCROLL_EDGE_DP = 28f
        private const val MAX_ACCESSIBLE_CHARACTERS = 16_384
        private const val MOUSE_WHEEL_LINES_PER_STEP = 1.5f
        // Remote applications perform their own line acceleration. Never burst several protocol
        // reports from one touch event: tmux may coalesce or discard the resulting copy-mode frames.
        private const val MAX_MOUSE_WHEEL_STEPS_PER_EVENT = 1
        private const val MIN_PINCH_FONT_SIZE_SP = 8f
        private const val MAX_PINCH_FONT_SIZE_SP = 72f
        private const val MIN_PINCH_FONT_DELTA_SP = 0.05f
        private const val TERMINAL_RESIZE_SETTLE_MS = 120L
        private const val CURSOR_BLINK_INTERVAL_MS = 500L
        private const val MENU_OPEN_LINK = 3
        private const val MENU_COPY_LINK = 4
        private const val ENABLE_LIGATURE_FEATURES = "'liga' 1, 'calt' 1"
        private const val DISABLE_LIGATURE_FEATURES = "'liga' 0, 'calt' 0"
    }

    private data class NativeFindHighlight(
        val result: TerminalFindResult,
        val activeMatchIndex: Int,
    )
}

internal inline fun dispatchTerminalAccessibilityAnnouncement(
    accessibilityEnabled: Boolean,
    announce: () -> Unit,
): Boolean {
    if (!accessibilityEnabled) return false
    announce()
    return true
}
