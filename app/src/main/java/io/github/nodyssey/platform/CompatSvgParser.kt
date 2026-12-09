package io.github.nodyssey.platform

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import coil3.Image
import coil3.annotation.ExperimentalCoilApi
import coil3.request.Options
import coil3.svg.Svg
import coil3.svg.css
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.caverock.androidsvg.SVGExternalFileResolver
import okio.Buffer
import okio.BufferedSource
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Teaches Coil's SVG decoder the four things AndroidSVG never learned, and keeps every decoded SVG
 * as a true vector [Picture] rather than a fixed-size bitmap.
 *
 * Coil renders SVG through AndroidSVG 1.4, which is an SVG 1.1 renderer. The gaps below broke a
 * whole genre of NodeSeek attachments — `Check.Place` reports, `TcpQuality` cards, and modern web
 * SVGs:
 *
 *  * **The CSS `ch` unit does not exist.** `SVG.Unit` is `px|em|ex|in|cm|mm|pt|pc|percent`, and a
 *    length it cannot name is fatal, not ignored: the parser throws `SVGParseException: Invalid
 *    length unit specifier`, so a single `width="74ch"` on the root loses the entire image. `ch` is
 *    on every rect and every text run in these files, so all of them failed to load. See post-881800.
 *
 *  * **`dominant-baseline` is not implemented** — it is absent from the parser's attribute enum, so
 *    the declaration is dropped. These reports centre each row's text in its coloured cell with
 *    `dominant-baseline: central`; without it every line is drawn a third of a line high and the
 *    ANSI background bars sit under the wrong text.
 *
 *  * **A character grid is not a grid in Android's fonts.** The document says its widest line is N
 *    characters and sizes itself `Nch`, which holds in a terminal and in a browser. Android draws
 *    each glyph from whichever fallback font has it, and those disagree with `monospace`: at 14px
 *    where `0` advances 8px, Braille (`⣿`, the sparkline bars in 网络质量) and box drawing advance
 *    10px and `⋮` advances 3px. Lines built from them run past the right edge of the document and
 *    are clipped away. [rewriteForAndroidSvg] therefore sizes the root to the widest line as
 *    *drawn*, never narrower than declared.
 *
 *  * **Modern CSS font stacks fall back to `Typeface.SERIF`.** AndroidSVG's `checkGenericFont`
 *    recognises only lowercase `serif`, `sans-serif`, `monospace`, `cursive`, and `fantasy`; modern
 *    stacks (`system-ui`, `-apple-system`, `PingFang SC`, `Noto Sans SC`, `ui-monospace`) and any
 *    `<text>` carrying `font-weight`/`font-style` with no `font-family` all fall through to
 *    `Typeface.SERIF` instead of the device's system font. [SystemSvgFontResolver] resolves modern
 *    system/UI/monospace font stacks with full weight support, and [rewriteForAndroidSvg] provides a
 *    low-specificity `system-ui` fallback for documents with text.
 *
 *  * **Coil's `SvgImage` omits `RenderOptions.viewPort` when `renderToBitmap = false`.** Calling
 *    `SVG.renderToCanvas(canvas, renderOptions)` with no explicit viewport makes AndroidSVG size the
 *    root to `canvas.width × canvas.height` (the whole window's `RecordingCanvas`) while Compose's
 *    `ImagePainter` also scales the canvas by `drawSize / image.size`. [VectorSvg] instead records a
 *    vector [Picture] at the document's own intrinsic bounds on Coil's decode thread — immutable,
 *    viewport-bounded, cheap to draw on the main thread, and re-rasterised sharply by Skia at any
 *    screen density or viewer zoom level.
 */
@OptIn(ExperimentalCoilApi::class)
class CompatSvgParser(
    private val delegate: Svg.Parser = VectorSvgParser,
) : Svg.Parser {
    override fun parse(source: BufferedSource): Svg {
        SystemSvgFontResolver.ensureRegistered()
        val bytes = source.readByteString()
        val original = { delegate.parse(Buffer().write(bytes)) }
        // `readByteString` then `utf8()` rather than `readUtf8()` so that a document this rewrite
        // declines still reaches the parser as the bytes that arrived. An SVG announcing some other
        // encoding is one we decline: rewriting it means decoding it, and guessing an encoding to
        // fix a layout quirk would trade a fixable image for a mojibake one.
        val text = bytes.utf8()
        if (declaresNonUtf8Encoding(text)) return original()
        val rewritten = rewriteForAndroidSvg(text, PaintMetrics) ?: return original()
        return delegate.parse(Buffer().writeUtf8(rewritten))
    }

    /**
     * The font AndroidSVG will actually draw with, asked directly.
     *
     * Measuring rather than assuming also means [widthOf] sees the same fallback fonts the renderer
     * will reach for, which is the whole point: a glyph `monospace` does not carry is exactly where
     * the character grid stops being one.
     */
    private object PaintMetrics : SvgTextMetrics {
        private const val MEASURE_TEXT_SIZE = 100f

        private val paint by lazy(LazyThreadSafetyMode.NONE) {
            Paint().apply {
                typeface = Typeface.MONOSPACE
                textSize = MEASURE_TEXT_SIZE
            }
        }

        override val chWidthEm: Float get() = paint.measureText("0") / MEASURE_TEXT_SIZE

        override val centralBaselineDyEm: Float
            get() = paint.fontMetrics.let { -(it.ascent + it.descent) / 2f } / MEASURE_TEXT_SIZE

        /**
         * Measured at [MEASURE_TEXT_SIZE] and scaled down rather than measured at [fontSizePx]:
         * glyph advances are hinted to whole pixels at small sizes, and rounding every character up
         * or down would put the answer several characters out over an 80-column line.
         */
        override fun widthOf(text: String, fontSizePx: Float): Float =
            paint.measureText(text) / MEASURE_TEXT_SIZE * fontSizePx
    }

    private companion object {
        private val XML_ENCODING = Regex("""<\?xml[^>]*\bencoding\s*=\s*["']([^"']+)["']""")

        private const val XML_DECLARATION_SEARCH_LENGTH = 200

        fun declaresNonUtf8Encoding(text: String): Boolean =
            XML_ENCODING
                .find(text.take(XML_DECLARATION_SEARCH_LENGTH))
                ?.groupValues
                ?.get(1)
                ?.let { !it.equals("utf-8", ignoreCase = true) && !it.equals("utf8", ignoreCase = true) }
                ?: false
    }
}

/**
 * Parses an SVG into [VectorSvg], whose [asImage] returns a viewport-bounded vector [Picture]
 * instead of Coil's built-in `SvgImage` (which leaves `RenderOptions.viewPort` unset and therefore
 * draws at full window canvas size whenever `renderToBitmap = false`).
 */
@OptIn(ExperimentalCoilApi::class)
internal object VectorSvgParser : Svg.Parser {
    override fun parse(source: BufferedSource): Svg = VectorSvg(SVG.getFromInputStream(source.inputStream()))
}

@OptIn(ExperimentalCoilApi::class)
private class VectorSvg(
    private val svg: SVG,
) : Svg {
    // Captured before Coil's `SvgDecoder` overwrites `width` and `height` to `"100%"`, so the
    // resulting vector image always keeps the document's own intrinsic size instead of adopting
    // whatever thumbnail or column box happened to decode it first.
    private val declaredWidth: Float = svg.documentWidth
    private val declaredHeight: Float = svg.documentHeight
    private val declaredViewBox: RectF? = svg.documentViewBox?.let(::RectF)
    private var renderOptions: RenderOptions? = null

    override var viewBox: Svg.ViewBox?
        get() = svg.documentViewBox?.let { Svg.ViewBox(it.left, it.top, it.right, it.bottom) }
        set(value) {
            if (value == null) throw UnsupportedOperationException()
            svg.setDocumentViewBox(value.left, value.top, value.right - value.left, value.bottom - value.top)
        }

    override val width: Float
        get() = svg.documentWidth

    override val height: Float
        get() = svg.documentHeight

    override fun width(value: String) {
        svg.setDocumentWidth(value)
    }

    override fun height(value: String) {
        svg.setDocumentHeight(value)
    }

    override fun options(options: Options) {
        options.css?.let { css ->
            renderOptions = RenderOptions().css(css)
        }
    }

    override fun asImage(width: Int, height: Int): Image {
        val (intrinsicWidth, intrinsicHeight) = intrinsicDimensions(fallbackWidth = width, fallbackHeight = height)
        val picture = svg.renderToPicture(intrinsicWidth, intrinsicHeight, renderOptions)
        return VectorSvgImage(picture = picture, width = intrinsicWidth, height = intrinsicHeight)
    }

    private fun intrinsicDimensions(fallbackWidth: Int, fallbackHeight: Int): Pair<Int, Int> {
        val w: Float
        val h: Float
        when {
            declaredWidth > 0f && declaredHeight > 0f -> {
                w = declaredWidth
                h = declaredHeight
            }

            declaredViewBox != null && declaredViewBox.width() > 0f && declaredViewBox.height() > 0f -> {
                w = declaredViewBox.width()
                h = declaredViewBox.height()
            }

            else -> {
                return fallbackWidth.coerceAtLeast(1) to fallbackHeight.coerceAtLeast(1)
            }
        }
        return w.roundToInt().coerceAtLeast(1) to h.roundToInt().coerceAtLeast(1)
    }
}

/**
 * A Coil [Image] backed by an immutable Android [Picture] (Skia vector display list).
 *
 * Recording happens once on Coil's background decode thread with an explicit viewport matching
 * [width] × [height]. At draw time Compose scales the canvas to the target bounds (and applies any
 * viewer zoom transform) and replays vector paths and glyphs directly on the GPU canvas without an
 * intermediate fixed-size bitmap.
 */
internal class VectorSvgImage(
    private val picture: Picture,
    override val width: Int,
    override val height: Int,
) : Image {
    override val size: Long = VECTOR_IMAGE_ESTIMATED_BYTES

    override val shareable: Boolean = true

    override fun draw(canvas: Canvas) {
        canvas.drawPicture(picture)
    }

    private companion object {
        // Matches Coil's own `SvgImage.size`: lightweight vector commands rather than a pixel buffer.
        const val VECTOR_IMAGE_ESTIMATED_BYTES = 2048L
    }
}

/**
 * Resolves modern CSS font families to the device's system typefaces instead of letting AndroidSVG
 * fall through every unrecognised name to `Typeface.SERIF`.
 *
 * Unrecognised font names (including `SimHei` at the front of `Check.Place` monospace stacks) return
 * null so AndroidSVG keeps walking the document's own fallback list.
 */
internal object SystemSvgFontResolver : SVGExternalFileResolver() {
    private val registered = AtomicBoolean(false)

    // AndroidSVG does not cache `Typeface` instances returned by `resolveFont`.
    private val cache = ConcurrentHashMap<TypefaceKey, Typeface>()

    fun ensureRegistered() {
        if (registered.compareAndSet(false, true)) {
            SVG.registerExternalFileResolver(this)
        }
    }

    override fun resolveFont(fontFamily: String?, fontWeight: Int, fontStyle: String?): Typeface? {
        val family = fontFamily?.trim()?.lowercase(Locale.ROOT) ?: return null
        val group =
            when {
                family in SYSTEM_UI_FAMILIES -> FontGroup.SYSTEM_DEFAULT
                family in MONOSPACE_FAMILIES -> FontGroup.MONOSPACE
                family in SERIF_FAMILIES -> FontGroup.SERIF
                else -> return null
            }
        val italic =
            fontStyle.equals("Italic", ignoreCase = true) ||
                fontStyle.equals("Oblique", ignoreCase = true)
        val normalizedWeight = fontWeight.coerceIn(1, 1000)
        return cache.computeIfAbsent(TypefaceKey(group, normalizedWeight, italic)) { key ->
            val base =
                when (key.group) {
                    FontGroup.SYSTEM_DEFAULT -> Typeface.DEFAULT
                    FontGroup.MONOSPACE -> Typeface.MONOSPACE
                    FontGroup.SERIF -> Typeface.SERIF
                }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(base, key.weight, key.italic)
            } else {
                val style =
                    when {
                        key.weight > BOLD_WEIGHT_THRESHOLD && key.italic -> Typeface.BOLD_ITALIC
                        key.weight > BOLD_WEIGHT_THRESHOLD -> Typeface.BOLD
                        key.italic -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                Typeface.create(base, style)
            }
        }
    }

    private enum class FontGroup { SYSTEM_DEFAULT, MONOSPACE, SERIF }

    private data class TypefaceKey(
        val group: FontGroup,
        val weight: Int,
        val italic: Boolean,
    )

    private const val BOLD_WEIGHT_THRESHOLD = 500

    private val SYSTEM_UI_FAMILIES =
        setOf(
            "system-ui",
            "-apple-system",
            "blinkmacsystemfont",
            "ui-sans-serif",
            "ui-rounded",
            "sans-serif",
            "roboto",
            "google sans",
            "google sans text",
            "google sans flex",
            "product sans",
            "segoe ui",
            "inter",
            "helvetica neue",
            "helvetica",
            "arial",
            "noto sans",
            "noto sans sc",
            "noto sans tc",
            "noto sans cjk sc",
            "noto sans cjk tc",
            "pingfang sc",
            "pingfang tc",
            "hiragino sans gb",
            "microsoft yahei",
            "source han sans sc",
            "source han sans cn",
            "mi sans",
            "misans",
            "harmonyos sans",
            "harmonyos sans sc",
            "oppo sans",
            "vivo sans",
            "wenquanyi micro hei",
            "droid sans",
        )

    private val MONOSPACE_FAMILIES =
        setOf(
            "ui-monospace",
            "monospace",
            "sf mono",
            "sfmono-regular",
            "menlo",
            "monaco",
            "consolas",
            "dejavu sans mono",
            "liberation mono",
            "jetbrains mono",
            "fira code",
            "cascadia code",
            "cascadia mono",
            "source code pro",
            "roboto mono",
            "ubuntu mono",
            "courier new",
            "courier",
            "droid sans mono",
            "noto sans mono",
        )

    private val SERIF_FAMILIES =
        setOf(
            "ui-serif",
            "serif",
            "georgia",
            "times new roman",
            "times",
            "noto serif",
            "noto serif sc",
            "noto serif cjk sc",
            "songti sc",
            "simsun",
            "source han serif sc",
        )
}

/** What the rewrite needs to know about the font the document will be drawn in. */
internal interface SvgTextMetrics {
    /** The advance of `0`, in em — CSS's definition of `1ch`. */
    val chWidthEm: Float

    /** How far to drop a baseline to centre its line on a given y, in em. */
    val centralBaselineDyEm: Float

    /** The width [text] will occupy when drawn at [fontSizePx], in px. */
    fun widthOf(text: String, fontSizePx: Float): Float
}

/**
 * Rewrites [svg] into the subset of SVG that AndroidSVG understands, or returns null when it already
 * is — a null means "nothing here needs me", and the caller passes the original bytes through.
 */
internal fun rewriteForAndroidSvg(svg: String, metrics: SvgTextMetrics): String? {
    var out = svg

    // `ch` becomes `em` rather than `px` on purpose: em is the one font-relative unit AndroidSVG
    // resolves itself, so the rewrite stays correct whatever font-size the document's CSS turns out
    // to set, and it never has to guess one. Only inside tags — a `<tspan>` may legitimately contain
    // the text "5ch", and mangling what a report says is worse than not drawing it.
    out =
        TAG.replace(out) { tag ->
            CH_LENGTH.replace(tag.value) { length ->
                val value = length.groupValues[1].toFloatOrNull() ?: return@replace length.value
                "${(value * metrics.chWidthEm).svgNumber()}em"
            }
        }

    // The root's own size is the one place the rewrite has to commit to pixels: AndroidSVG reports
    // `getDocumentWidth() == -1` for any font-relative root size, and an SVG with no intrinsic size
    // and no viewBox leaves Coil nothing to scale to. Width is also where the grid has to be made
    // honest — see the class comment — so it is the wider of what the document declares and what its
    // longest line will actually draw as. Everything inside stays relative and stays put.
    ROOT_TAG.find(out)?.let { root ->
        val fontSize = CSS_FONT_SIZE.find(out)?.groupValues?.get(1)?.toFloatOrNull() ?: DEFAULT_FONT_SIZE_PX
        val drawnWidth = widestDrawnLine(out, metrics, fontSize)
        val absolute =
            ROOT_SIZE.replace(root.value) { size ->
                val declared = size.groupValues[2].toFloatOrNull()?.times(fontSize) ?: return@replace size.value
                val px = if (size.groupValues[1] == "width") maxOf(declared, drawnWidth) else declared
                """${size.groupValues[1]}="${px.svgNumber()}px""""
            }
        out = out.replaceRange(root.range, absolute)
    }

    // Emulating `dominant-baseline: central` with an explicit dy is only right for a document that
    // asked for it, so this is gated on the document's own stylesheet saying so. A single dy shifts
    // the whole run, tspans included: it moves the current text position, not one glyph.
    if (CENTRAL_BASELINE.containsMatchIn(out)) {
        out = TEXT_WITHOUT_DY.replace(out) { """<text dy="${metrics.centralBaselineDyEm.svgNumber()}em"""" }
    }

    // AndroidSVG falls back to `Typeface.SERIF` whenever `font-family` is unset on a styled `<text>`
    // (e.g. `<text font-weight="600">`) or when every named family in a stack fails to resolve.
    // Gated on text elements so pure-shape SVGs still take the untouched zero-allocation path.
    if (HAS_TEXT_ELEMENT.containsMatchIn(out)) {
        out = applySystemFontFallback(out)
    }

    return out.takeIf { it != svg }
}

private fun applySystemFontFallback(svg: String): String {
    var out = svg

    // Lowest-specificity default on `<svg>` so any `<style>` rule, inline style, or child
    // `font-family` attribute wins, while `<text font-weight="bold">` without a `font-family`
    // inherits `system-ui` instead of AndroidSVG's hardcoded `serif`.
    ROOT_TAG.find(out)?.let { root ->
        if (!FONT_FAMILY_ATTR.containsMatchIn(root.value)) {
            val withDefaultFont = root.value.replaceFirst(SVG_OPEN_PREFIX, """$1 font-family="system-ui"""")
            out = out.replaceRange(root.range, withDefaultFont)
        }
    }

    // Append `system-ui` to any `font-family` list inside `<style>` that has no generic fallback.
    out =
        STYLE_BLOCK.replace(out) { style ->
            style.groupValues[1] + rewriteCssFontFamilies(style.groupValues[2]) + style.groupValues[3]
        }

    // Same for `font-family="..."` and `style="... font-family: ..."` attributes on elements.
    out =
        TAG.replace(out) { tag ->
            var rewritten = tag.value
            rewritten =
                ATTR_FONT_FAMILY_DQ.replace(rewritten) { m ->
                    m.groupValues[1] + ensureSystemFontFallback(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten =
                ATTR_FONT_FAMILY_SQ.replace(rewritten) { m ->
                    m.groupValues[1] + ensureSystemFontFallback(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten =
                STYLE_ATTR_DQ.replace(rewritten) { m ->
                    m.groupValues[1] + rewriteCssFontFamilies(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten =
                STYLE_ATTR_SQ.replace(rewritten) { m ->
                    m.groupValues[1] + rewriteCssFontFamilies(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten
        }

    return out
}

private fun rewriteCssFontFamilies(css: String): String =
    CSS_FONT_FAMILY.replace(css) { m ->
        m.groupValues[1] + ensureSystemFontFallback(m.groupValues[2])
    }

private fun ensureSystemFontFallback(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return value
    val hasGeneric =
        trimmed.split(',').any { entry ->
            entry.trim().trim('"', '\'').lowercase(Locale.ROOT) in GENERIC_FONT_FAMILIES
        }
    return if (hasGeneric) value else "${value.trimEnd()}, system-ui"
}

/** How far right the longest line reaches once drawn, in px. Lengths here are already in em. */
private fun widestDrawnLine(svg: String, metrics: SvgTextMetrics, fontSizePx: Float): Float =
    TEXT_ELEMENT
        .findAll(svg)
        .maxOfOrNull { line ->
            val start = X_IN_EM.find(line.groupValues[1])?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
            start * fontSizePx + metrics.widthOf(drawnText(line.groupValues[2]), fontSizePx)
        } ?: 0f

/**
 * The characters a `<text>` puts on screen: its `<tspan>` markup removed, its entities resolved.
 *
 * Numeric references matter as much as named ones — these reports separate the mail providers they
 * tested with `&#43;`, and measuring that as five characters rather than one made a 73-column line
 * come out 30 columns too wide, which would have padded the document with empty space.
 */
private fun drawnText(markup: String): String =
    ENTITY.replace(markup.replace(TAG, "")) { entity ->
        val body = entity.groupValues[1]
        when {
            body.startsWith("#x") || body.startsWith("#X") ->
                body.drop(2).toIntOrNull(16)?.toChar()?.toString() ?: entity.value

            body.startsWith("#") -> body.drop(1).toIntOrNull()?.toChar()?.toString() ?: entity.value

            else -> NAMED_ENTITIES[body] ?: entity.value
        }
    }

private val ENTITY = Regex("""&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);""")

private val NAMED_ENTITIES =
    mapOf("lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "amp" to "&")

/**
 * A length the SVG grammar accepts and a reader can still recognise: `Float.toString` would put
 * `0.90000004` in the file. `Locale.ROOT` because a decimal comma is not a number here.
 */
private fun Float.svgNumber(): String =
    "%.4f".format(Locale.ROOT, this).trimEnd('0').trimEnd('.')

private val TAG = Regex("""<[a-zA-Z/][^>]*>""")
private val CH_LENGTH = Regex("""(-?[0-9]*\.?[0-9]+)ch(?=["';\s)])""")
private val ROOT_TAG = Regex("""<svg\b[^>]*>""", RegexOption.IGNORE_CASE)
private val SVG_OPEN_PREFIX = Regex("""^(<svg)\b""", RegexOption.IGNORE_CASE)
private val ROOT_SIZE = Regex("""\b(width|height)="([0-9.]+)em"""")
private val CSS_FONT_SIZE = Regex("""font-size\s*:\s*([0-9.]+)px""")
private val CENTRAL_BASELINE = Regex("""dominant-baseline\s*:\s*(central|middle)""")
private val TEXT_WITHOUT_DY = Regex("""<text\b(?![^>]*\bdy=)""")
private val TEXT_ELEMENT = Regex("""<text\b([^>]*)>(.*?)</text>""", RegexOption.DOT_MATCHES_ALL)
private val X_IN_EM = Regex("""\bx="(-?[0-9.]+)em"""")
private val HAS_TEXT_ELEMENT = Regex("""<(?:text|tspan)\b""", RegexOption.IGNORE_CASE)
private val FONT_FAMILY_ATTR = Regex("""\bfont-family\s*=""", RegexOption.IGNORE_CASE)
private val STYLE_BLOCK = Regex("""(<style\b[^>]*>)(.*?)(</style>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val CSS_FONT_FAMILY = Regex("""(\bfont-family\s*:\s*)([^;{}]+)""", RegexOption.IGNORE_CASE)
private val ATTR_FONT_FAMILY_DQ = Regex("""(\bfont-family\s*=\s*")([^"]+)(")""", RegexOption.IGNORE_CASE)
private val ATTR_FONT_FAMILY_SQ = Regex("""(\bfont-family\s*=\s*')([^']+)(')""", RegexOption.IGNORE_CASE)
private val STYLE_ATTR_DQ = Regex("""(\bstyle\s*=\s*")([^"]+)(")""", RegexOption.IGNORE_CASE)
private val STYLE_ATTR_SQ = Regex("""(\bstyle\s*=\s*')([^']+)(')""", RegexOption.IGNORE_CASE)

private val GENERIC_FONT_FAMILIES =
    setOf(
        "serif",
        "sans-serif",
        "monospace",
        "cursive",
        "fantasy",
        "system-ui",
        "ui-sans-serif",
        "ui-monospace",
        "ui-serif",
        "ui-rounded",
    )

/** CSS's initial `font-size`, used only when the document sets none of its own. */
private const val DEFAULT_FONT_SIZE_PX = 16f
