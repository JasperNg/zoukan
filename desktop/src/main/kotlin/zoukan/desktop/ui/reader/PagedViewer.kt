package zoukan.desktop.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import zoukan.desktop.app.ReadingModes
import zoukan.desktop.ui.common.LocalReducedMotion
import zoukan.desktop.ui.common.moreActions
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun PagedViewer(
    model: ReaderScreenModel,
    content: ViewerContent,
    actions: ReaderActions,
    fitMode: Int,
    background: Color,
    foreground: Color,
    // ZOUKAN -->
    tapZones: TapZonesOverlayState? = null,
    autoBackground: Boolean = false,
    config: PagedReaderConfig? = null,
    // ZOUKAN <--
) {
    val pages = content.pages
    // ZOUKAN -->
    val cfg = config ?: PagedReaderConfig.collect(model.preferences)
    // Double pages, as Android's page layout: the first page alone (the cover), then pairs
    val windowSize = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val double = PagedPager.isDouble(cfg.pageLayout, windowSize.width, windowSize.height)
    val reduceMotion = LocalReducedMotion.current
    // Wide pages stand alone in double page mode, and split or turn when those settings are on
    val wide = content.widePages
    val spreads: List<Spread> = remember(pages.size, double, wide, cfg.dualPageSplit, content.shiftDoublePages) {
        ReaderSpreads.build(pages.size, double, wide, cfg.dualPageSplit, content.shiftDoublePages)
    }
    fun spreadOf(page: Int) = PagedPager.spreadOf(spreads, page)
    // Pager index 0 and spreads.size + 1 are the chapter transitions. With "Always show chapter
    // transition" off, the one between back-to-back chapters is skipped: turning onto it, or a drag
    // settling on it, opens that chapter, as Android shows its pages there instead
    val showPrevious = ChapterTransitions.shown(cfg.alwaysShowChapterTransition, content.chapter, content.previousChapter, next = false, hasPages = pages.isNotEmpty())
    val showNext = ChapterTransitions.shown(cfg.alwaysShowChapterTransition, content.chapter, content.nextChapter, next = true, hasPages = pages.isNotEmpty())
    val latestShown by rememberUpdatedState(showPrevious to showNext)
    val latestSpreads by rememberUpdatedState(spreads)
    val pagerState = rememberPagerState(initialPage = spreadOf(content.startPage) + 1) { spreads.size + 2 }
    // ZOUKAN <--
    val scope = rememberCoroutineScope()
    val zoomController = remember { PagedZoomController() }
    val rtl = content.readingMode == ReadingModes.RIGHT_TO_LEFT
    val vertical = content.readingMode == ReadingModes.VERTICAL
    var lastTurn by remember { mutableStateOf(0L) }

    fun turn(to: Int) {
        lastTurn = System.currentTimeMillis()
        // ZOUKAN -->
        // Android's "Animate page transitions"
        when (PagedPager.turn(to, spreads.size, showPrevious, showNext, animate = cfg.pageTransitions && !reduceMotion)) {
            PagedPager.Turn.PREVIOUS_CHAPTER -> model.previousChapter(atEnd = true)
            PagedPager.Turn.NEXT_CHAPTER -> model.nextChapter()
            PagedPager.Turn.ANIMATE -> scope.launch { pagerState.animateScrollToPage(to) }
            PagedPager.Turn.JUMP -> scope.launch { pagerState.scrollToPage(to) }
        }
        // ZOUKAN <--
    }

    // ZOUKAN -->
    /**
     * Android's "Pan wide images when tapping": a zoomed or wide page pans in the direction of
     * the tap first, and turns at its edge. [dx] and [dy] are -1, 0 or 1.
     */
    fun panOrTurn(dx: Int, dy: Int, forward: Boolean) {
        if (cfg.navigateToPan && zoomController.current(pagerState.currentPage).panTowards(dx, dy)) return
        if (forward) actions.next() else actions.previous()
    }
    // ZOUKAN <--

    // Set after every successful composition, not during it, so a discarded composition leaves
    // the keys on the last committed one
    SideEffect {
        zoomController.disableZoomIn = cfg.disableZoomIn
        actions.next = { turn(pagerState.currentPage + 1) }
        actions.previous = { turn(pagerState.currentPage - 1) }
        actions.down = {
            if (!zoomController.current(pagerState.currentPage).panVertically(down = true)) actions.next()
        }
        actions.up = {
            if (!zoomController.current(pagerState.currentPage).panVertically(down = false)) actions.previous()
        }
        actions.first = { scope.launch { pagerState.scrollToPage(PagedPager.FIRST_INDEX) } }
        actions.last = { scope.launch { pagerState.scrollToPage(PagedPager.lastIndex(spreads.size)) } }
        actions.goTo = { index -> scope.launch { pagerState.scrollToPage(spreadOf(index) + 1) } }
        actions.zoomIn = { zoomController.zoomIn(pagerState.currentPage) }
        actions.zoomOut = { zoomController.zoomOut(pagerState.currentPage) }
        actions.zoomReset = { zoomController.reset(pagerState.currentPage) }
        actions.zoom = { zoomController.zoomOf(pagerState.currentPage) }
        actions.smoothScroll = null
    }

    // ZOUKAN -->
    // The spreads the pager was last laid out with, to read its position through them.
    // While a relayout is pending (waiting for an in-flight turn to finish and snapping the pager
    // to its new spread index), settledPage handling is suppressed so an old index is never read
    // against the new spreads.
    val laidOut = remember { mutableStateOf<List<Spread>?>(null) }
    val laidOutDouble = remember { booleanArrayOf(double) }
    val pendingRelayout = remember { mutableStateOf(false) }
    SideEffect {
        if (laidOut.value == null) {
            laidOut.value = spreads
            laidOutDouble[0] = double
            pendingRelayout.value = false
        } else {
            pendingRelayout.value = laidOut.value != spreads || laidOutDouble[0] != double
        }
    }
    LaunchedEffect(spreads, double) {
        val old = laidOut.value
        if (old == null) {
            Snapshot.withMutableSnapshot {
                laidOut.value = spreads
                laidOutDouble[0] = double
                pendingRelayout.value = false
            }
            return@LaunchedEffect
        }
        if (old == spreads && laidOutDouble[0] == double) {
            pendingRelayout.value = false
            return@LaunchedEffect
        }
        // Wait for any in-flight turn animation to finish before adjusting the pager index, so
        // a page decoding as wide mid-turn does not snap the animation.
        if (pagerState.isScrollInProgress) {
            snapshotFlow { pagerState.isScrollInProgress }.first { !it }
        }
        val currentOld = laidOut.value!!
        val layoutSwitched = laidOutDouble[0] != double
        val target = PagedPager.relayoutTarget(currentOld, spreads, pagerState.targetPage, layoutSwitched) { model.state.value.currentPage }
        if (target != pagerState.currentPage || target != pagerState.settledPage) pagerState.scrollToPage(target)
        Snapshot.withMutableSnapshot {
            laidOut.value = spreads
            laidOutDouble[0] = double
            pendingRelayout.value = false
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow {
            if (pendingRelayout.value) {
                null
            } else {
                val index = pagerState.settledPage
                index to laidOut.value?.getOrNull(index - 1)
            }
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { (index, _) ->
                // Leaving a page resets its zoom, as on Android
                zoomController.retainOnly(index)
                val (previousShown, nextShown) = latestShown
                val settled = PagedPager.settled(index, latestSpreads, previousShown, nextShown)
                settled.spread?.let { model.onPageChanged(it.last, first = it.first) }
                // A drag onto a skipped transition opens that chapter
                if (settled.openPrevious) model.previousChapter(atEnd = true)
                if (settled.openNext) model.nextChapter()
            }
    }
    // ZOUKAN <--

    // ZOUKAN -->
    // A right-click or long-press opens the shown page's actions; a double page offers both pages
    var secondaryAt by remember { mutableStateOf(0L) }
    // The tap detector lives across compositions, so it reads the spreads and order of the latest one
    val latestLeftFirst by rememberUpdatedState(PagedPager.leftFirst(rtl, cfg.invertDoublePages))
    val latestNav by rememberUpdatedState(Triple(cfg.navigationMode, cfg.navInverted, cfg.smallerTapZone))
    val latestDoubleTap by rememberUpdatedState(cfg.doubleTapZoomEnabled && !cfg.disableZoomIn)
    val latestLongTap by rememberUpdatedState(cfg.readWithLongTap)
    fun openPageActions() {
        val spread = latestSpreads.getOrNull(pagerState.currentPage - 1) ?: return
        model.openPageActions(spread.first, spread.pages.getOrNull(1), leftFirst = latestLeftFirst)
    }
    // ZOUKAN <--

    val pageContent: @Composable (Int) -> Unit = { index ->
        when (index) {
            0 -> ChapterTransition(content.chapter, content.previousChapter, next = false, color = foreground, onGo = { model.previousChapter(atEnd = true) })
            spreads.size + 1 -> ChapterTransition(content.chapter, content.nextChapter, next = true, color = foreground, onGo = { model.nextChapter() })
            else -> {
                val spread = spreads[index - 1]
                if (spread.pages.size == 2) {
                    // The first page of a pair sits on the side the reading starts from
                    val leftFirst = PagedPager.leftFirst(rtl, cfg.invertDoublePages)
                    val (left, right) = if (leftFirst) spread.pages[0] to spread.pages[1] else spread.pages[1] to spread.pages[0]
                    DoublePage(
                        left = pages[left],
                        right = pages[right],
                        zoom = zoomController.current(index),
                        zoomController = zoomController,
                        foreground = foreground,
                        onRetry = { model.loadPage(it, retry = true) },
                        // ZOUKAN -->
                        margin = PagedPager.doubleMargin(cfg.centerMarginType),
                        // ZOUKAN <--
                    )
                } else {
                    // ZOUKAN -->
                    val isWide = spread.first in wide
                    val rotation = PagedPager.rotation(isWide, cfg.dualPageSplit, cfg.dualPageRotateToFit, cfg.dualPageRotateToFitInvert)
                    // ZOUKAN <--
                    ZoomablePage(
                        page = pages[spread.first],
                        zoom = zoomController.current(index),
                        zoomController = zoomController,
                        fitMode = fitMode,
                        foreground = foreground,
                        onRetry = { model.loadPage(spread.first, retry = true) },
                        // ZOUKAN -->
                        part = spread.part,
                        leftFirst = ReaderSpreads.leftHalfFirst(rtl, cfg.dualPageInvert),
                        rotation = rotation,
                        wideMargin = PagedPager.wideMargin(isWide, rotation, spread.part, cfg.centerMarginType),
                        zoomStart = cfg.zoomStart,
                        rtl = rtl,
                        autoBackground = autoBackground,
                        // ZOUKAN <--
                    )
                }
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { model.onViewport(it.width) }
            .onPointerEvent(PointerEventType.Scroll) { event ->
                val change = event.changes.firstOrNull() ?: return@onPointerEvent
                val delta = change.scrollDelta
                val zoom = zoomController.current(pagerState.currentPage)
                val modifiers = event.keyboardModifiers
                if (PagedWheel.zooms(ctrl = modifiers.isCtrlPressed, meta = modifiers.isMetaPressed)) {
                    zoomController.onWheelZoom(pagerState.currentPage, delta.y, change.position)
                    change.consume()
                    return@onPointerEvent
                }
                // A tall or zoomed page scrolls first; the wheel turns the page at its edge
                if (PagedWheel.pan(zoom, delta)) {
                    lastTurn = System.currentTimeMillis()
                    change.consume()
                    return@onPointerEvent
                }
                when (PagedWheel.turn(delta.y, System.currentTimeMillis() - lastTurn)) {
                    1 -> actions.next()
                    -1 -> actions.previous()
                    else -> return@onPointerEvent
                }
                change.consume()
            }
            // ZOUKAN -->
            .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { event ->
                if (event.buttons.isSecondaryPressed) {
                    secondaryAt = System.currentTimeMillis()
                    event.changes.forEach { it.consume() }
                    openPageActions()
                }
            }
            // The right-click's page actions, for screen readers, keyboard users and the button crawl
            .moreActions { openPageActions() }
            // ZOUKAN <--
            .pointerInputTaps(
                onTap = { position, size ->
                    // ZOUKAN -->
                    // The tap that ends a right-click is not a page turn
                    if (System.currentTimeMillis() - secondaryAt < 1000) return@pointerInputTaps
                    // ZOUKAN <--
                    // ZOUKAN -->
                    // Android's tap zones ("Tap zones" and "Invert tap zones")
                    val zones = ReaderNavigation.zones(latestNav.first, vertical, ReaderNavigation.Invert.of(latestNav.second), latestNav.third)
                    val x = position.x / size.width.coerceAtLeast(1)
                    val y = position.y / size.height.coerceAtLeast(1)
                    when (val move = PagedPager.tapMove(ReaderNavigation.regionAt(x, y, zones), vertical, rtl)) {
                        null -> model.toggleMenu()
                        else -> panOrTurn(move.dx, move.dy, forward = move.forward)
                    }
                    // ZOUKAN <--
                },
                onDoubleTap = { position ->
                    // ZOUKAN -->
                    zoomController.onDoubleTap(pagerState.currentPage, position, enabled = latestDoubleTap)
                    // ZOUKAN <--
                },
                // ZOUKAN -->
                // Android's "Show actions on long tap"; a right-click always shows them
                onLongPress = { if (latestLongTap) openPageActions() },
                // ZOUKAN <--
            ),
    ) {
        if (vertical) {
            VerticalPager(pagerState, userScrollEnabled = false, beyondViewportPageCount = 1, key = { it }) { pageContent(it) }
        } else {
            HorizontalPager(
                pagerState,
                reverseLayout = rtl,
                userScrollEnabled = false,
                beyondViewportPageCount = 1,
                key = { it },
            ) { pageContent(it) }
        }
        // ZOUKAN -->
        if (tapZones != null) {
            TapZonesOverlay(tapZones, ReaderNavigation.zones(cfg.navigationMode, vertical, ReaderNavigation.Invert.of(cfg.navInverted), cfg.smallerTapZone), rtl = rtl, vertical = vertical)
        }
        // ZOUKAN <--
    }
}

// ZOUKAN -->
// The tap detector lives across compositions, so it calls the handlers of the latest one: those
// read settings such as "Pan wide images when tapping" and "Disable zoom in"
@Composable
private fun Modifier.pointerInputTaps(
    onTap: (Offset, IntSize) -> Unit,
    onDoubleTap: (Offset) -> Unit,
    onLongPress: (Offset) -> Unit,
): Modifier {
    val latestTap by rememberUpdatedState(onTap)
    val latestDoubleTap by rememberUpdatedState(onDoubleTap)
    val latestLongPress by rememberUpdatedState(onLongPress)
    return this.then(
        Modifier.pointerInput(Unit) {
            detectTapGestures(
                onTap = { latestTap(it, size) },
                onDoubleTap = { latestDoubleTap(it) },
                onLongPress = { latestLongPress(it) },
            )
        },
    )
}
// ZOUKAN <--

@Composable
private fun ZoomablePage(
    page: ReaderPage,
    zoom: PageZoom,
    zoomController: PagedZoomController,
    fitMode: Int,
    foreground: Color,
    onRetry: () -> Unit,
    // ZOUKAN -->
    part: PagePart = PagePart.WHOLE,
    leftFirst: Boolean = true,
    rotation: Int = 0,
    wideMargin: Boolean = false,
    zoomStart: Int = 1,
    rtl: Boolean = false,
    autoBackground: Boolean = false,
    // ZOUKAN <--
) {
    val pageState by page.state.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val density = LocalDensity.current
        val viewport = IntSize(constraints.maxWidth, constraints.maxHeight)
        when (val s = pageState) {
            is ReaderPage.State.Ready -> {
                val image = s.image
                // ZOUKAN -->
                // The size the page shows at: a half when split, turned when rotated, wider with a center margin
                val gap = if (wideMargin) image.height / 30 else 0
                val shown = ReaderSpreads.shownSize(image, part, rotation, gap)
                // Android's Automatic background: the page's own color behind it, in a theme of its own
                if (autoBackground) {
                    image.background?.let { Box(Modifier.fillMaxSize().background(it.brush(viewport.width > viewport.height))) }
                }
                val content = zoomController.computeFittedSize(fitMode, shown, viewport, density.density, zoom.zoom)
                SideEffect {
                    zoomController.attachLayout(zoom, viewport, content, zoomStart = zoomStart, rtl = rtl)
                }
                val pageModifier = Modifier
                    .layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints.fixed(content.width, content.height))
                        layout(viewport.width, viewport.height) {
                            // A new page (pan zero) starts at its top
                            val at = PageZoom.clamp(zoom.pan, viewport, content)
                            placeable.place(at.x.roundToInt(), at.y.roundToInt())
                        }
                    }
                    .pointerInput(zoom) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            zoom.panBy(drag)
                        }
                    }
                if (part == PagePart.WHOLE && rotation == 0 && gap == 0) {
                    PageSlices(image, pageModifier)
                } else {
                    PageContent(image, part, leftFirst, rotation, pageModifier, gap)
                }
                // ZOUKAN <--
            }
            is ReaderPage.State.Error -> PageError(page.index + 1, s.message, foreground, onRetry, Modifier.fillMaxSize())
            else -> PageLoading(page.index + 1, foreground, Modifier.fillMaxSize())
        }
    }
}

/** Two pages side by side, meeting in the middle, each fit into half the screen. Zoom scales both. */
@Composable
private fun DoublePage(
    left: ReaderPage,
    right: ReaderPage,
    zoom: PageZoom,
    zoomController: PagedZoomController,
    foreground: Color,
    onRetry: (Int) -> Unit,
    // ZOUKAN -->
    margin: Boolean = false,
    // ZOUKAN <--
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val viewport = IntSize(constraints.maxWidth, constraints.maxHeight)
        val content = IntSize((viewport.width * zoom.zoom).roundToInt(), (viewport.height * zoom.zoom).roundToInt())
        SideEffect {
            zoomController.attachLayout(zoom, viewport, content)
        }
        androidx.compose.foundation.layout.Row(
            Modifier
                .layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints.fixed(content.width, content.height))
                    layout(viewport.width, viewport.height) {
                        val at = PageZoom.clamp(zoom.pan, viewport, content)
                        placeable.place(at.x.roundToInt(), at.y.roundToInt())
                    }
                }
                .pointerInput(zoom) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        zoom.panBy(drag)
                    }
                },
        ) {
            HalfPage(left, androidx.compose.ui.Alignment.CenterEnd, foreground, onRetry, Modifier.weight(1f))
            // ZOUKAN -->
            // SY's center margin between double pages
            if (margin) androidx.compose.foundation.layout.Spacer(Modifier.width(24.dp))
            // ZOUKAN <--
            HalfPage(right, androidx.compose.ui.Alignment.CenterStart, foreground, onRetry, Modifier.weight(1f))
        }
    }
}

@Composable
private fun HalfPage(
    page: ReaderPage,
    alignment: androidx.compose.ui.Alignment,
    foreground: Color,
    onRetry: (Int) -> Unit,
    modifier: Modifier,
) {
    val pageState by page.state.collectAsState()
    Box(modifier.fillMaxHeight(), contentAlignment = alignment) {
        when (val s = pageState) {
            is ReaderPage.State.Ready -> {
                val ratio = s.image.aspectRatio
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = alignment) {
                    val fitWidth = maxHeight * ratio <= maxWidth
                    PageSlices(
                        s.image,
                        if (fitWidth) Modifier.fillMaxHeight().aspectRatio(ratio) else Modifier.fillMaxWidth().aspectRatio(ratio),
                    )
                }
            }
            is ReaderPage.State.Error -> PageError(page.index + 1, s.message, foreground, { onRetry(page.index) }, Modifier.fillMaxSize())
            else -> PageLoading(page.index + 1, foreground, Modifier.fillMaxSize())
        }
    }
}

/** What the mouse wheel does in the paged reader, once a tall or zoomed page has scrolled to its edge. */
internal object PagedWheel {
    /** Ctrl (Cmd on macOS) + wheel zooms instead of turning the page. */
    fun zooms(ctrl: Boolean, meta: Boolean): Boolean = ctrl || meta

    /** The zoom change of a wheel step, scaled proportionally to [deltaY]. */
    fun zoomFactor(deltaY: Float): Float = ReaderZoomMath.wheelZoomFactor(1.15f, deltaY)

    /**
     * Pans [zoom] along overflowing axes for wheel [delta]. Returns true when the page moved by
     * more than half a pixel so edges stop cleanly and horizontal jitter does not turn the page.
     */
    fun pan(zoom: PageZoom, delta: Offset): Boolean {
        if (!zoom.overflowsY && !zoom.overflowsX) return false
        val step = Offset(
            if (zoom.overflowsX) -delta.x * 80f else 0f,
            if (zoom.overflowsY) -delta.y * 80f else 0f,
        )
        return (zoom.panBy(step) - step).getDistance() > 0.5f
    }

    /**
     * The page turn of a wheel step: 1 for the next page, -1 for the previous one, 0 for none (a
     * tiny step, or within 300 ms of the last turn so one flick does not skip pages).
     */
    fun turn(deltaY: Float, sinceLastTurnMs: Long): Int = when {
        sinceLastTurnMs < 300 || abs(deltaY) < 0.1f -> 0
        deltaY > 0 -> 1
        else -> -1
    }
}

// ZOUKAN -->
/**
 * The paged reader's decisions, apart from Compose so tests can call them. Pager index 0 and
 * `spreadCount + 1` are the chapter transitions; the spreads sit at 1..spreadCount.
 */
internal object PagedPager {
    /** Android's page layout: 1 double pages, 2 automatic (double in a window wider than tall), else single. */
    fun isDouble(layout: Int, width: Int, height: Int): Boolean = layout == 1 || (layout == 2 && width > height)

    /** The spread that holds [page]: the first one (the first half of a split page), or 0 for a page in none. */
    fun spreadOf(spreads: List<Spread>, page: Int): Int = spreads.indexOfFirst { page in it.pages }.coerceAtLeast(0)

    /** The pager index of "first page" (Home). */
    const val FIRST_INDEX = 1

    /** The pager index of "last page" (End). */
    fun lastIndex(spreadCount: Int): Int = spreadCount

    enum class Turn { PREVIOUS_CHAPTER, NEXT_CHAPTER, ANIMATE, JUMP }

    /**
     * What a turn to pager index [to] does: past either end, or onto a transition that is not
     * shown, it opens that chapter; otherwise the pager moves, animated when [animate].
     */
    fun turn(to: Int, spreadCount: Int, showPrevious: Boolean, showNext: Boolean, animate: Boolean): Turn = when {
        to < 0 -> Turn.PREVIOUS_CHAPTER
        to > spreadCount + 1 -> Turn.NEXT_CHAPTER
        to == 0 && !showPrevious -> Turn.PREVIOUS_CHAPTER
        to == spreadCount + 1 && !showNext -> Turn.NEXT_CHAPTER
        animate -> Turn.ANIMATE
        else -> Turn.JUMP
    }

    /**
     * The pager index to show after the spreads change from [old] to [spreads] while the pager
     * shows or turns to [heading]. The first layout opens at [currentPage]; a transition stays a
     * transition; a switch between single and double pages ([layoutSwitched]) keeps the last page
     * of the spread, any other change its first page.
     */
    fun relayoutTarget(old: List<Spread>?, spreads: List<Spread>, heading: Int, layoutSwitched: Boolean, currentPage: () -> Int): Int = when {
        old == null -> spreadOf(spreads, currentPage()) + 1
        heading <= 0 -> 0
        heading > old.size -> spreads.size + 1
        layoutSwitched -> spreadOf(spreads, old[heading - 1].last) + 1
        else -> spreadOf(spreads, old[heading - 1].first) + 1
    }

    /** What settling on pager index [index] does: [spread] is read now, or a skipped transition opens its chapter. */
    data class Settled(val spread: Spread?, val openPrevious: Boolean, val openNext: Boolean)

    fun settled(index: Int, spreads: List<Spread>, previousShown: Boolean, nextShown: Boolean): Settled = Settled(
        spread = if (index in 1..spreads.size) spreads[index - 1] else null,
        openPrevious = index == 0 && !previousShown,
        openNext = index == spreads.size + 1 && !nextShown,
    )

    /** A tap's pan direction ([dx], [dy] are -1, 0 or 1) and whether it turns forward. */
    data class TapMove(val dx: Int, val dy: Int, val forward: Boolean)

    /** What a tap in [region] does; null for the menu region. */
    fun tapMove(region: ReaderNavigation.Region, vertical: Boolean, rtl: Boolean): TapMove? = when (region) {
        ReaderNavigation.Region.NEXT -> TapMove(
            if (vertical) {
                0
            } else if (rtl) {
                -1
            } else {
                1
            },
            if (vertical) 1 else 0,
            forward = true,
        )
        ReaderNavigation.Region.PREV -> TapMove(
            if (vertical) {
                0
            } else if (rtl) {
                1
            } else {
                -1
            },
            if (vertical) -1 else 0,
            forward = false,
        )
        ReaderNavigation.Region.RIGHT -> TapMove(1, 0, forward = vertical || !rtl)
        ReaderNavigation.Region.LEFT -> TapMove(-1, 0, forward = !vertical && rtl)
        ReaderNavigation.Region.MENU -> null
    }

    /** Whether the first page of a pair sits on the left. */
    fun leftFirst(rtl: Boolean, invertDouble: Boolean): Boolean = !rtl != invertDouble

    /** SY's center margin between double pages: types 1 and 3. */
    fun doubleMargin(centerMargin: Int): Boolean = centerMargin == 1 || centerMargin == 3

    /** The turn of a page in degrees: a wide page, unsplit, turns to fit when "Rotate wide pages" is on. */
    fun rotation(isWide: Boolean, split: Boolean, rotateWide: Boolean, rotateInvert: Boolean): Int = when {
        !isWide || split || !rotateWide -> 0
        rotateInvert -> -90
        else -> 90
    }

    /** SY's center margin in a wide page shown whole and unturned: types 2 and 3. */
    fun wideMargin(isWide: Boolean, rotation: Int, part: PagePart, centerMargin: Int): Boolean =
        isWide && rotation == 0 && part == PagePart.WHOLE && centerMargin >= 2

    /**
     * Android's "Zoom start position" for a page wider than the window: the first horizontal pan,
     * or null when the page fits (it is then centered). 2 left, 3 right, 4 center, else automatic
     * (the side the reading starts from).
     */
    fun startPanX(zoomStart: Int, rtl: Boolean, viewportWidth: Int, contentWidth: Int): Float? {
        if (contentWidth <= viewportWidth + 1) return null
        val right = (viewportWidth - contentWidth).toFloat()
        return when (zoomStart) {
            2 -> 0f
            3 -> right
            4 -> right / 2f
            else -> if (rtl) right else 0f
        }
    }
}
// ZOUKAN <--
