package io.github.nodyssey.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import io.github.nodyssey.ui.common.rememberShareText
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_close
import io.github.nodyssey.ui.resources.action_load_anyway
import io.github.nodyssey.ui.resources.action_open_in_browser
import io.github.nodyssey.ui.resources.action_retry
import io.github.nodyssey.ui.resources.action_share
import io.github.nodyssey.ui.resources.viewer_deferred_wifi_only
import io.github.nodyssey.ui.resources.viewer_gesture_hint
import io.github.nodyssey.ui.resources.viewer_load_failed
import io.github.nodyssey.ui.resources.viewer_page
import io.github.nodyssey.ui.resources.viewer_save
import io.github.nodyssey.ui.resources.viewer_save_failed
import io.github.nodyssey.ui.resources.viewer_save_no_permission
import io.github.nodyssey.ui.resources.viewer_save_unsupported
import io.github.nodyssey.ui.resources.viewer_saved
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.imageLoadFailureText
import io.github.plaza.designsys.image.ImageLoadFailure
import io.github.plaza.designsys.image.ImagesDeferredException
import io.github.plaza.designsys.image.allowMeteredImage
import io.github.plaza.designsys.image.diagnoseImageFailure
import io.github.plaza.designsys.image.preferDiskCache
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.TABULAR_FIGURES
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.min

/**
 * Full-screen image viewer.
 *
 * Its own screen rather than a dialog: it takes over the window, keeps its own back behaviour, and
 * survives rotation with the page it was on. The background is #0E0E11 rather than pure black — against
 * an OLED's true black a dark screenshot has no visible edge, and the gesture surface stops being legible.
 *
 * Three gestures, in the order they are checked: pinch to zoom, double-tap to toggle 2.5×, and — only
 * while unzoomed — a vertical drag in either direction to dismiss. Paging is disabled while zoomed, or a pan across a
 * magnified screenshot would flick to the next image instead.
 */
@Composable
fun ImageViewerScreen(
    urls: List<String>,
    initialIndex: Int,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenBrowser: (String) -> Unit = {},
    saveOutcome: SaveOutcome? = null,
    onSave: (String) -> Unit = {},
) {
    if (urls.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val shareText = rememberShareText()
    val pagerState = rememberPagerState(initialPage = initialIndex.coerceIn(0, urls.lastIndex)) { urls.size }
    var zoomed by remember { mutableStateOf(false) }

    val notice =
        when (saveOutcome) {
            null -> null
            SaveOutcome.SAVED -> stringResource(Res.string.viewer_saved)
            SaveOutcome.UNSUPPORTED_OS -> stringResource(Res.string.viewer_save_unsupported)
            SaveOutcome.PERMISSION_DENIED -> stringResource(Res.string.viewer_save_no_permission)
            SaveOutcome.FAILED -> stringResource(Res.string.viewer_save_failed)
        }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VIEWER_BACKGROUND),
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !zoomed,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            ZoomableImage(
                url = urls[page],
                onDismiss = onClose,
                onZoomChange = { isZoomed -> if (page == pagerState.currentPage) zoomed = isZoomed },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .align(Alignment.TopCenter),
        ) {
            ViewerTopBar(
                page = pagerState.currentPage + 1,
                total = urls.size,
                onClose = onClose,
                onSave = { onSave(urls[pagerState.currentPage]) },
                // Shares the address rather than the bytes: NodeSeek attachments are hosted URLs,
                // and a link stays a link for the person receiving it.
                onShare = { shareText(urls[pagerState.currentPage], null) },
                onOpenBrowser = { onOpenBrowser(urls[pagerState.currentPage]) },
            )
        }

        // Board 8g: the page dots and one line on how to leave. 保存 and 分享 moved up into the bar
        // beside 用浏览器打开 — three icons in the corner are out of the image's way, where two
        // 48dp pills across the bottom sat on top of the lower third of every picture. A save's
        // outcome takes the hint's place for as long as it is the news.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .systemBarsPadding()
                .padding(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (urls.size > 1) PageDots(count = urls.size, current = pagerState.currentPage)
            Text(
                text = notice ?: stringResource(Res.string.viewer_gesture_hint),
                style = MaterialTheme.typography.labelMedium,
                color = VIEWER_SECONDARY_CONTENT,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ViewerTopBar(
    page: Int,
    total: Int,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onOpenBrowser: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(
                Icons.Default.Close,
                contentDescription = stringResource(Res.string.action_close),
                tint = VIEWER_CONTENT,
            )
        }
        Text(
            text = stringResource(Res.string.viewer_page, page, total),
            style =
            MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = TABULAR_FIGURES,
            ),
            color = VIEWER_CONTENT,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onSave) {
            Icon(PlazaIcons.Download, contentDescription = stringResource(Res.string.viewer_save), tint = VIEWER_CONTENT)
        }
        IconButton(onClick = onShare) {
            Icon(Icons.Default.Share, contentDescription = stringResource(Res.string.action_share), tint = VIEWER_CONTENT)
        }
        IconButton(onClick = onOpenBrowser) {
            Icon(
                PlazaIcons.OpenInNew,
                contentDescription = stringResource(Res.string.action_open_in_browser),
                tint = VIEWER_CONTENT,
            )
        }
    }
}

@Composable
private fun PageDots(
    count: Int,
    current: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        repeat(count) { index ->
            val active = index == current
            Box(
                Modifier
                    .width(if (active) 20.dp else 8.dp)
                    .height(8.dp)
                    .clip(CircleShape)
                    .background(if (active) VIEWER_CONTENT else VIEWER_INACTIVE_DOT),
            )
        }
    }
}

/**
 * One page: the image, its gestures, and the failure state that replaces it.
 *
 * A failed load keeps the filename and offers 重试. A blank black screen would leave the user unable to
 * tell a broken link from a slow one, and unable to do anything about either.
 */
@Composable
private fun ZoomableImage(
    url: String,
    onDismiss: () -> Unit,
    onZoomChange: (Boolean) -> Unit,
) {
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var dragY by remember(url) { mutableFloatStateOf(0f) }
    var viewportSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var imageBoxSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var retryToken by remember(url) { mutableIntStateOf(0) }
    // Opening the viewer is already a deliberate act, but a skipped image is skipped here too — the
    // user has to say so once, and only then does this one image get to use mobile data.
    var allowMetered by remember(url) { mutableStateOf(false) }
    val context = LocalPlatformContext.current
    val request =
        remember(url, allowMetered, retryToken) {
            ImageRequest
                .Builder(context)
                .data(url)
                // Show whatever the post already decoded on frame 0 — zero black flash while a
                // downsampled inline image upgrades to `Size.ORIGINAL` (or while interceptors
                // complete on a memory-cache hit).
                .placeholderMemoryCacheKey(MemoryCache.Key(url))
                // Re-use the disk cache written by the inline view without revalidating on the
                // network, unless the reader explicitly tapped 重试.
                .preferDiskCache(retryToken == 0)
                .allowMeteredImage(allowMetered)
                .build()
        }
    val painter = key(retryToken, allowMetered) { rememberAsyncImagePainter(model = request) }
    val state by painter.state.collectAsState()
    val dismissDragThresholdPx = with(LocalDensity.current) { DISMISS_DRAG_THRESHOLD.toPx() }
    val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val coroutineScope = rememberCoroutineScope()
    var animationJob by remember(url) { mutableStateOf<Job?>(null) }

    val currentPainter by rememberUpdatedState(painter)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnZoomChange by rememberUpdatedState(onZoomChange)
    val currentSpatialSpec by rememberUpdatedState(spatialSpec)

    // Re-clamp pan offset whenever layout bounds or decoded intrinsic size change (e.g. rotation
    // or upgrade from placeholder to full-resolution image).
    LaunchedEffect(viewportSize, imageBoxSize, painter.intrinsicSize) {
        if (scale > 1f) {
            val fitted = computeFittedImageSize(imageBoxSize.toSize(), painter.intrinsicSize)
            offset = clampZoomOffset(offset, scale, viewportSize.toSize(), fitted)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .pointerInput(url) {
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        animationJob?.cancel()
                        val startScale = scale
                        val startOffset = offset
                        val fitted = computeFittedImageSize(imageBoxSize.toSize(), currentPainter.intrinsicSize)
                        val (targetScale, targetOffset) =
                            doubleTapTarget(
                                currentScale = startScale,
                                tapOffset = tapOffset,
                                containerSize = viewportSize.toSize(),
                                fittedSize = fitted,
                            )
                        currentOnZoomChange(targetScale > 1f)
                        animationJob =
                            coroutineScope.launch {
                                animate(
                                    initialValue = 0f,
                                    targetValue = 1f,
                                    animationSpec = currentSpatialSpec,
                                ) { progress, _ ->
                                    scale = lerp(startScale, targetScale, progress)
                                    offset = lerp(startOffset, targetOffset, progress)
                                }
                            }
                    },
                )
            }
            /*
             * Hand-rolled over `awaitEachGesture` instead of `Modifier.transformable` +
             * `detectVerticalDragGestures`. Both official modifiers were tried first: when unzoomed
             * (`scale == 1f`), `transformable(canPan = { false })` leaves events unconsumed until
             * pinch spread passes `touchSlop`, so staggered two-finger touches or slight drift before
             * spreading get hijacked by `detectVerticalDragGestures` or the parent `HorizontalPager`.
             * A single gesture loop claims any multi-touch (`pressedCount >= 2`) immediately, cancels
             * any in-flight vertical dismiss, tracks live scale/offset synchronously around the pinch
             * centroid (no spring lag while fingers are down), and leaves unzoomed single-finger
             * horizontal swipes unconsumed for the pager. Revisit if `Modifier.transformable` gains a
             * multi-touch immediate-claim mode that coordinates with vertical dismiss and pagers.
             */
            .pointerInput(url) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    animationJob?.cancel()

                    var mode = ViewerGestureMode.Undecided
                    var hadMultiTouch = false
                    var accumulatedPan = Offset.Zero
                    val touchSlop = viewConfiguration.touchSlop

                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        val anyConsumed = event.changes.any { it.isConsumed }

                        if (pressedCount >= 2) {
                            if (mode == ViewerGestureMode.Pager && anyConsumed) continue
                            if (mode != ViewerGestureMode.Transform) {
                                mode = ViewerGestureMode.Transform
                                hadMultiTouch = true
                                dragY = 0f
                            }
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid.isSpecified && (zoomChange != 1f || panChange != Offset.Zero)) {
                                val fitted =
                                    computeFittedImageSize(imageBoxSize.toSize(), currentPainter.intrinsicSize)
                                val (nextScale, nextOffset) =
                                    applyZoomTransform(
                                        currentScale = scale,
                                        currentOffset = offset,
                                        centroid = centroid,
                                        zoomChange = zoomChange,
                                        panChange = panChange,
                                        containerSize = viewportSize.toSize(),
                                        fittedSize = fitted,
                                    )
                                scale = nextScale
                                offset = nextOffset
                                currentOnZoomChange(nextScale > 1f)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (pressedCount == 1) {
                            if (anyConsumed && mode != ViewerGestureMode.Transform && mode != ViewerGestureMode.VerticalDismiss) {
                                mode = ViewerGestureMode.Pager
                                continue
                            }
                            when (mode) {
                                ViewerGestureMode.Transform -> {
                                    if (scale > 1f) {
                                        val panChange = event.calculatePan()
                                        if (panChange != Offset.Zero) {
                                            val fitted =
                                                computeFittedImageSize(
                                                    imageBoxSize.toSize(),
                                                    currentPainter.intrinsicSize,
                                                )
                                            offset =
                                                clampZoomOffset(
                                                    offset = offset + panChange,
                                                    scale = scale,
                                                    containerSize = viewportSize.toSize(),
                                                    fittedSize = fitted,
                                                )
                                        }
                                    }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }

                                ViewerGestureMode.VerticalDismiss -> {
                                    val panChange = event.calculatePan()
                                    dragY += panChange.y
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }

                                ViewerGestureMode.Pager -> Unit

                                ViewerGestureMode.Undecided -> {
                                    val panChange = event.calculatePan()
                                    accumulatedPan += panChange
                                    if (accumulatedPan.getDistance() > touchSlop) {
                                        if (scale > 1f) {
                                            mode = ViewerGestureMode.Transform
                                            val fitted =
                                                computeFittedImageSize(
                                                    imageBoxSize.toSize(),
                                                    currentPainter.intrinsicSize,
                                                )
                                            offset =
                                                clampZoomOffset(
                                                    offset = offset + accumulatedPan,
                                                    scale = scale,
                                                    containerSize = viewportSize.toSize(),
                                                    fittedSize = fitted,
                                                )
                                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                                        } else if (!hadMultiTouch && abs(accumulatedPan.y) > abs(accumulatedPan.x)) {
                                            mode = ViewerGestureMode.VerticalDismiss
                                            dragY += accumulatedPan.y
                                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                                        } else {
                                            mode = ViewerGestureMode.Pager
                                        }
                                    }
                                }
                            }
                        }
                    } while (pressedCount > 0)

                    if (mode == ViewerGestureMode.VerticalDismiss) {
                        if (abs(dragY) > dismissDragThresholdPx) {
                            currentOnDismiss()
                        } else {
                            val startDragY = dragY
                            animationJob =
                                coroutineScope.launch {
                                    animate(
                                        initialValue = startDragY,
                                        targetValue = 0f,
                                        animationSpec = currentSpatialSpec,
                                    ) { value, _ -> dragY = value }
                                }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            is AsyncImagePainter.State.Error -> {
                // Not a failure at all when the app declined on purpose — see
                // [ImagesDeferredException]. Naming the switch is what helps, and the action
                // then has to be one that works: fetching it anyway, not retrying a request the
                // app will decline again.
                val throwable = (state as AsyncImagePainter.State.Error).result.throwable
                val deferred = throwable is ImagesDeferredException
                ImageFailure(
                    url = url,
                    deferred = deferred,
                    // A skipped image has a reason already, and it is the sentence above.
                    failure = if (deferred) null else diagnoseImageFailure(throwable),
                    onRetry = { if (deferred) allowMetered = true else retryToken++ },
                )
            }

            else ->
                Image(
                    painter = painter,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = Spacing.sm)
                        .onSizeChanged { imageBoxSize = it }
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y + dragY,
                        ),
                )
        }
    }
}

private enum class ViewerGestureMode {
    Undecided,
    Transform,
    VerticalDismiss,
    Pager,
}

/**
 * Returns the rendered bounds of an image laid out with [ContentScale.Fit] inside [containerSize].
 * Falls back to [containerSize] while the painter has no intrinsic dimensions yet.
 */
internal fun computeFittedImageSize(
    containerSize: Size,
    intrinsicSize: Size,
): Size {
    if (containerSize.width <= 0f || containerSize.height <= 0f) return Size.Zero
    if (!intrinsicSize.isSpecified || intrinsicSize.width <= 0f || intrinsicSize.height <= 0f) {
        return containerSize
    }
    val fitScale = min(containerSize.width / intrinsicSize.width, containerSize.height / intrinsicSize.height)
    return Size(intrinsicSize.width * fitScale, intrinsicSize.height * fitScale)
}

/**
 * Keeps the scaled image within [containerSize]: no empty black margin opens along an axis where
 * the scaled image fills the viewport, and an axis shorter than the viewport stays centred.
 */
internal fun clampZoomOffset(
    offset: Offset,
    scale: Float,
    containerSize: Size,
    fittedSize: Size,
): Offset {
    if (scale <= 1f || containerSize.width <= 0f || containerSize.height <= 0f) return Offset.Zero
    val effectiveFitted = if (fittedSize.width > 0f && fittedSize.height > 0f) fittedSize else containerSize
    val maxX = ((effectiveFitted.width * scale - containerSize.width) / 2f).coerceAtLeast(0f)
    val maxY = ((effectiveFitted.height * scale - containerSize.height) / 2f).coerceAtLeast(0f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY),
    )
}

/**
 * Applies a pinch/pan delta around [centroid] (in viewport coordinates, matching the previous frame's
 * centroid when combined with [panChange]) so the pixel under the user's fingers stays anchored.
 */
internal fun applyZoomTransform(
    currentScale: Float,
    currentOffset: Offset,
    centroid: Offset,
    zoomChange: Float,
    panChange: Offset,
    containerSize: Size,
    fittedSize: Size,
    minScale: Float = 1f,
    maxScale: Float = MAX_SCALE,
): Pair<Float, Offset> {
    val nextScale = (currentScale * zoomChange).coerceIn(minScale, maxScale)
    if (nextScale <= minScale) return minScale to Offset.Zero
    val scaleFactor = nextScale / currentScale
    val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
    val focalOffset = centroid - center
    val rawOffset = (currentOffset - focalOffset) * scaleFactor + focalOffset + panChange
    return nextScale to clampZoomOffset(rawOffset, nextScale, containerSize, fittedSize)
}

/**
 * Computes the double-tap target `(scale, offset)`: resets to 1× centred when already zoomed, or
 * zooms to [doubleTapScale] anchored at [tapOffset] (clamped to image bounds).
 */
internal fun doubleTapTarget(
    currentScale: Float,
    tapOffset: Offset,
    containerSize: Size,
    fittedSize: Size,
    doubleTapScale: Float = DOUBLE_TAP_SCALE,
): Pair<Float, Offset> =
    if (currentScale > DOUBLE_TAP_RESET_THRESHOLD) {
        1f to Offset.Zero
    } else {
        applyZoomTransform(
            currentScale = 1f,
            currentOffset = Offset.Zero,
            centroid = tapOffset,
            zoomChange = doubleTapScale,
            panChange = Offset.Zero,
            containerSize = containerSize,
            fittedSize = fittedSize,
        )
    }

@Composable
private fun ImageFailure(
    url: String,
    deferred: Boolean,
    failure: ImageLoadFailure?,
    onRetry: () -> Unit,
) {
    val reason = imageLoadFailureText(failure)
    Surface(
        color = VIEWER_ACTION_CONTAINER,
        contentColor = VIEWER_CONTENT,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.padding(horizontal = Spacing.lg),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = VIEWER_WARNING,
                modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(
                        if (deferred) Res.string.viewer_deferred_wifi_only else Res.string.viewer_load_failed,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
                // Why it failed, above which file failed: 重试 is on this card and the reason is what
                // says whether it is worth pressing — a Cloudflare challenge will refuse it again, and
                // 用浏览器打开 in the bar above is the way through.
                if (reason != null) {
                    Text(
                        reason,
                        style = MaterialTheme.typography.labelSmall,
                        color = VIEWER_SECONDARY_CONTENT,
                    )
                }
                Text(
                    url.toFileName(),
                    style = MaterialTheme.typography.labelSmall,
                    color = VIEWER_SECONDARY_CONTENT,
                )
            }
            Surface(
                onClick = onRetry,
                color = VIEWER_RETRY_CONTAINER,
                contentColor = VIEWER_CONTENT,
                shape = CircleShape,
            ) {
                Text(
                    stringResource(
                        if (deferred) Res.string.action_load_anyway else Res.string.action_retry,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/*
 * Fixed colours rather than theme roles: this screen is the same near-black in light and dark mode,
 * because it is a lightbox — the image is the content and everything else steps out of its way.
 */
private val VIEWER_BACKGROUND = Color(0xFF0E0E11)
private val VIEWER_CONTENT = Color(0xFFE9E9EE)
private val VIEWER_SECONDARY_CONTENT = Color(0xFFC9C9D2)
private val VIEWER_INACTIVE_DOT = Color(0xFF5A5A64)
private val VIEWER_ACTION_CONTAINER = Color(0x1AFFFFFF)
private val VIEWER_RETRY_CONTAINER = Color(0x24FFFFFF)
private val VIEWER_WARNING = Color(0xFFF2B8B5)

private const val DOUBLE_TAP_SCALE = 2.5f
private const val DOUBLE_TAP_RESET_THRESHOLD = 1.01f
private const val MAX_SCALE = 5f
private val DISMISS_DRAG_THRESHOLD = 120.dp

@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "8h 图片查看器")
@Composable
private fun ImageViewerPreview() {
    ImageViewerScreen(
        urls = listOf("https://www.nodeseek.com/static/nft-list-ruleset.png"),
        initialIndex = 0,
        onClose = {},
    )
}
