package io.github.nodyssey.ui.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.decode.DataSource
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.plaza.designsys.image.PreferDiskCache
import io.github.plaza.designsys.theme.PlazaTheme
import okio.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xhdpi")
class ImageViewerScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun resetImageLoader() {
        SingletonImageLoader.reset()
    }

    @Test
    fun `viewer reuses memory placeholder and disk cache on open and bypasses disk shortcut on retry`() {
        val url = "https://img.example.invalid/photo.png"
        val requests = mutableListOf<ImageRequest>()
        val recorder =
            Interceptor { chain ->
                requests += chain.request
                ErrorResult(
                    image = null,
                    request = chain.request,
                    throwable = IOException("offline"),
                )
            }

        compose.setContent {
            setSingletonImageLoaderFactory { context ->
                ImageLoader.Builder(context).components { add(recorder) }.build()
            }
            PlazaTheme {
                ImageViewerScreen(
                    urls = listOf(url),
                    initialIndex = 0,
                    onClose = {},
                )
            }
        }
        compose.waitForIdle()

        assertEquals(1, requests.size)
        assertEquals(MemoryCache.Key(url), requests[0].placeholderMemoryCacheKey)
        assertTrue(requests[0].getExtra(PreferDiskCache))

        compose.onNodeWithText("重试").performClick()
        compose.waitForIdle()

        assertEquals(2, requests.size)
        assertEquals(MemoryCache.Key(url), requests[1].placeholderMemoryCacheKey)
        assertFalse(requests[1].getExtra(PreferDiskCache))
    }

    @Test
    fun `pinching around an off-center focal point keeps that pixel anchored under the fingers`() {
        val container = Size(1000f, 1000f)
        val center = Offset(500f, 500f)
        val initialScale = 1.5f
        val initialOffset = Offset(40f, -60f)
        val prevCentroid = Offset(620f, 380f)
        val panChange = Offset(-25f, 15f)
        val zoomChange = 1.6f

        // Image point under `prevCentroid` before the frame.
        val imagePoint = (prevCentroid - center - initialOffset) / initialScale

        val (nextScale, nextOffset) =
            applyZoomTransform(
                currentScale = initialScale,
                currentOffset = initialOffset,
                centroid = prevCentroid,
                zoomChange = zoomChange,
                panChange = panChange,
                containerSize = container,
                fittedSize = container,
            )

        val renderedAfter = center + nextOffset + imagePoint * nextScale
        val expected = prevCentroid + panChange
        assertEquals(expected.x, renderedAfter.x, 0.01f)
        assertEquals(expected.y, renderedAfter.y, 0.01f)
    }

    @Test
    fun `panning is clamped to the scaled fitted image bounds and stays centered on shorter axes`() {
        val container = Size(360f, 800f)
        // Tall 1:3 image fitted into 360x800 occupies 266.67 x 800.
        val fitted = computeFittedImageSize(container, Size(400f, 1200f))
        assertEquals(266.67f, fitted.width, 0.1f)
        assertEquals(800f, fitted.height, 0.1f)

        // At 1.2x, width is 320px (< 360px viewport), so horizontal pan must stay locked at 0
        // while vertical pan clamps at (960 - 800) / 2 = 80px.
        val clampedSmall = clampZoomOffset(Offset(200f, 500f), scale = 1.2f, containerSize = container, fittedSize = fitted)
        assertEquals(0f, clampedSmall.x, 0.01f)
        assertEquals(80f, clampedSmall.y, 0.01f)

        // At 2.0x, width is 533.33px -> maxX = (533.33 - 360) / 2 = 86.67px, maxY = 400px.
        val clampedLarge = clampZoomOffset(Offset(-300f, -900f), scale = 2.0f, containerSize = container, fittedSize = fitted)
        assertEquals(-86.67f, clampedLarge.x, 0.1f)
        assertEquals(-400f, clampedLarge.y, 0.01f)
    }

    @Test
    fun `double-tap zooms into the tapped corner and resets to 1x centered when already zoomed`() {
        val container = Size(400f, 800f)
        val (zoomScale, zoomOffset) =
            doubleTapTarget(
                currentScale = 1f,
                tapOffset = Offset(100f, 200f),
                containerSize = container,
                fittedSize = container,
            )
        assertEquals(2.5f, zoomScale, 0.001f)
        // Tapping top-left pulls the image down-right (positive x, positive y) so that corner stays under the finger.
        assertEquals(150f, zoomOffset.x, 0.01f)
        assertEquals(300f, zoomOffset.y, 0.01f)

        val (resetScale, resetOffset) =
            doubleTapTarget(
                currentScale = zoomScale,
                tapOffset = Offset(100f, 200f),
                containerSize = container,
                fittedSize = container,
            )
        assertEquals(1f, resetScale, 0.001f)
        assertEquals(Offset.Zero, resetOffset)
    }

    @Test
    fun `staggered two-finger pinch with drift zooms instead of turning page or dismissing`() {
        val urls = listOf("https://img.example.invalid/a.png", "https://img.example.invalid/b.png")
        var dismissed = false
        setUpViewer(urls = urls, onClose = { dismissed = true })

        compose.onRoot().performTouchInput {
            // Realistic pinch: finger 0 lands slightly before finger 1, then both spread apart
            // while drifting horizontally and vertically enough to exceed pager/dismiss thresholds.
            down(0, Offset(centerX - 60f, centerY))
            advanceEventTime(20)
            moveTo(0, Offset(centerX - 64f, centerY + 4f))
            down(1, Offset(centerX + 60f, centerY))
            advanceEventTime(16)
            for (step in 1..6) {
                val spread = step * 18f
                val driftX = -step * 24f
                val driftY = step * 35f
                updatePointerTo(0, Offset(centerX - 64f - spread + driftX, centerY + 4f + driftY))
                updatePointerTo(1, Offset(centerX + 60f + spread + driftX, centerY + driftY))
                move()
                advanceEventTime(16)
            }
            up(0)
            up(1)
        }
        compose.waitForIdle()

        assertFalse("pinching must not trigger vertical dismiss", dismissed)
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
    }

    @Test
    fun `single-finger horizontal swipe on unzoomed viewer turns to next page`() {
        val urls = listOf("https://img.example.invalid/a.png", "https://img.example.invalid/b.png")
        setUpViewer(urls = urls, onClose = {})

        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()

        compose.onNodeWithText("2 / 2").assertIsDisplayed()
    }

    @Test
    fun `single-finger vertical drag beyond threshold dismisses unzoomed viewer`() {
        val urls = listOf("https://img.example.invalid/a.png", "https://img.example.invalid/b.png")
        var dismissed = false
        setUpViewer(urls = urls, onClose = { dismissed = true })

        compose.onRoot().performTouchInput {
            swipeDown(startY = centerY - 200f, endY = centerY + 350f)
        }
        compose.waitForIdle()

        assertTrue("unzoomed vertical drag beyond threshold should dismiss", dismissed)
    }

    private fun setUpViewer(
        urls: List<String>,
        onClose: () -> Unit,
    ) {
        val stub =
            Interceptor { chain ->
                SuccessResult(
                    image = ColorImage(width = 800, height = 1000),
                    request = chain.request,
                    dataSource = DataSource.MEMORY,
                )
            }
        compose.setContent {
            setSingletonImageLoaderFactory { context ->
                ImageLoader.Builder(context).components { add(stub) }.build()
            }
            PlazaTheme {
                ImageViewerScreen(
                    urls = urls,
                    initialIndex = 0,
                    onClose = onClose,
                )
            }
        }
        compose.waitForIdle()
    }
}
