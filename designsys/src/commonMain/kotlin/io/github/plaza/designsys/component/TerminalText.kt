package io.github.plaza.designsys.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import io.github.plaza.core.TerminalColumns
import io.github.plaza.core.ansi.AnsiSpan
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The ground a terminal block is drawn on, in both themes.
 *
 * One Dark's background, which is where [rememberTerminalText]'s palette came from too. ANSI has no
 * way to say "and my background is light", so a script that writes white on green assumes a dark
 * ground; put the same escape on a light surface and the white disappears.
 */
val TerminalGround = Color(0xFF282C34)

/**
 * The default ink on [TerminalGround] — One Dark's foreground, the same colour [FOREGROUND]'s
 * unstyled runs fall back to.
 *
 * A block drawn on the ground has to state it: `MaterialTheme.colorScheme.onSurface` is near-black
 * in a light theme, which on this ground is unreadable.
 */
val TerminalInk = Color(0xFFD7DAE0)

/**
 * Paints the colour runs an ANSI decoder recovered back onto the text.
 *
 * A card that reads a report's colours for their *meaning* — a red 高风险 becoming the theme's error
 * colour — is a different job, and belongs to the app that knows what the report says. This is the
 * other one: the output as posted, drawn with the palette a terminal would have used, on
 * [TerminalGround].
 */
@Composable
fun rememberTerminalText(
    text: String,
    spans: List<AnsiSpan>,
): AnnotatedString = remember(text, spans) {
    if (spans.isEmpty()) {
        AnnotatedString(text)
    } else {
        buildAnnotatedString {
            append(text)
            spans.forEach { span ->
                val fill = BACKGROUND.getOrElse(span.bg ?: -1) { Color.Unspecified }
                addStyle(
                    SpanStyle(
                        color = inkFor(span.fg, fill),
                        background = fill,
                        fontWeight = if (span.bold) FontWeight.Bold else null,
                        textDecoration = if (span.underline) TextDecoration.Underline else null,
                    ),
                    start = span.start,
                    end = span.end,
                )
            }
        }
    }
}

/**
 * Draws ANSI terminal output on a true character-cell grid so CJK and ASCII columns stay aligned.
 *
 * Hand-rolled over Compose `Canvas` + [TextMeasurer] instead of a plain `Text(AnnotatedString)`:
 * Android's `FontFamily.Monospace` advances ASCII at ~0.60em while fallback CJK (`Noto Sans CJK`)
 * advances at ~1.00em — 1.67 cells instead of the 2 cells every terminal report pads for — and
 * Braille / box-drawing fallbacks vary by OEM. Every line carrying Chinese labels therefore drifted
 * left proportionally to its CJK count. Drawing each non-ASCII glyph centred inside its exact
 * `TerminalColumns.cellsOf(cp) * cellWidth` slot (and scaling down any symbol wider than its slot)
 * restores true 80-column terminal alignment across Android, Desktop JVM, and iOS without bundling
 * a multi-megabyte CJK monospace font. Revisit if Compose adds native per-grapheme cell-grid
 * justification.
 */
@Composable
fun TerminalGridText(
    text: String,
    spans: List<AnsiSpan>,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = TerminalInk,
) {
    val coloured = rememberTerminalText(text, spans)
    val model = remember(text, spans, color) { buildTerminalGrid(text, spans, color) }
    val textMeasurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current

    val layout =
        remember(model, style, density, textMeasurer) {
            measureTerminalGrid(model, style, textMeasurer)
        }

    val widthDp = with(density) { layout.widthPx.toDp() }
    val heightDp = with(density) { layout.heightPx.toDp() }

    Canvas(
        modifier = modifier
            .size(width = widthDp, height = heightDp)
            .semantics { this.text = coloured },
    ) {
        val cellWidth = layout.cellWidth
        val lineHeight = layout.lineHeight

        for (bg in model.bgRuns) {
            drawRect(
                color = bg.color,
                topLeft = Offset(bg.startCol * cellWidth, bg.row * lineHeight),
                size = Size((bg.endCol - bg.startCol) * cellWidth, lineHeight),
            )
        }

        for (run in layout.measuredRuns) {
            val slotLeft = run.col * cellWidth
            val slotWidth = run.cellCount * cellWidth
            val rowTop = run.row * lineHeight
            val firstBaseline = run.layoutResult.firstBaseline
            val y = if (firstBaseline.isFinite()) rowTop + (layout.baseline - firstBaseline) else rowTop
            val glyphWidth = run.glyphWidth

            if (run.isAsciiRun) {
                if (glyphWidth > 0f && abs(glyphWidth - slotWidth) > ASCII_DRIFT_TOLERANCE_PX) {
                    val scaleX = slotWidth / glyphWidth
                    withTransform({ scale(scaleX = scaleX, scaleY = 1f, pivot = Offset(slotLeft, rowTop)) }) {
                        drawText(textLayoutResult = run.layoutResult, color = run.color, topLeft = Offset(slotLeft, y))
                    }
                } else {
                    drawText(textLayoutResult = run.layoutResult, color = run.color, topLeft = Offset(slotLeft, y))
                }
            } else if (glyphWidth > slotWidth && glyphWidth > 0f) {
                val scaleX = slotWidth / glyphWidth
                withTransform({ scale(scaleX = scaleX, scaleY = 1f, pivot = Offset(slotLeft, rowTop)) }) {
                    drawText(textLayoutResult = run.layoutResult, color = run.color, topLeft = Offset(slotLeft, y))
                }
            } else {
                val x = slotLeft + (slotWidth - glyphWidth) / 2f
                drawText(textLayoutResult = run.layoutResult, color = run.color, topLeft = Offset(x, y))
            }
        }
    }
}

internal data class TerminalBgRun(
    val row: Int,
    val startCol: Int,
    val endCol: Int,
    val color: Color,
)

internal data class TerminalTextRun(
    val row: Int,
    val col: Int,
    val cellCount: Int,
    val text: String,
    val color: Color,
    val bold: Boolean,
    val underline: Boolean,
    val isAsciiRun: Boolean,
)

internal data class TerminalGridModel(
    val lineCount: Int,
    val columns: Int,
    val bgRuns: List<TerminalBgRun>,
    val textRuns: List<TerminalTextRun>,
)

private data class ResolvedSpan(
    val start: Int,
    val end: Int,
    val color: Color,
    val background: Color,
    val bold: Boolean,
    val underline: Boolean,
)

private data class GlyphCacheKey(
    val text: String,
    val bold: Boolean,
    val underline: Boolean,
)

private data class MeasuredTerminalRun(
    val row: Int,
    val col: Int,
    val cellCount: Int,
    val color: Color,
    val isAsciiRun: Boolean,
    val layoutResult: TextLayoutResult,
    val glyphWidth: Float,
)

private data class TerminalGridLayout(
    val cellWidth: Float,
    val lineHeight: Float,
    val baseline: Float,
    val widthPx: Int,
    val heightPx: Int,
    val measuredRuns: List<MeasuredTerminalRun>,
)

internal fun buildTerminalGrid(
    text: String,
    spans: List<AnsiSpan>,
    defaultColor: Color = TerminalInk,
): TerminalGridModel {
    val resolvedSpans =
        (if (spans.size <= 1) spans else spans.sortedBy { it.start }).map { span ->
            val fill = BACKGROUND.getOrElse(span.bg ?: -1) { Color.Unspecified }
            val ink = inkFor(span.fg, fill).takeIf { it.isSpecified } ?: defaultColor
            ResolvedSpan(
                start = span.start,
                end = span.end,
                color = ink,
                background = fill,
                bold = span.bold,
                underline = span.underline,
            )
        }

    val bgRuns = mutableListOf<TerminalBgRun>()
    val textRuns = mutableListOf<TerminalTextRun>()

    var openBgRow = -1
    var openBgStartCol = 0
    var openBgEndCol = 0
    var openBgColor = Color.Unspecified

    fun flushBg() {
        if (openBgRow >= 0 && openBgEndCol > openBgStartCol && openBgColor.isSpecified) {
            bgRuns += TerminalBgRun(openBgRow, openBgStartCol, openBgEndCol, openBgColor)
        }
        openBgRow = -1
        openBgColor = Color.Unspecified
    }

    val asciiBuffer = StringBuilder()
    var asciiRow = -1
    var asciiStartCol = 0
    var asciiEndCol = 0
    var asciiColor = defaultColor
    var asciiBold = false
    var asciiUnderline = false

    fun flushAscii() {
        if (asciiBuffer.isEmpty()) return
        val content = if (asciiUnderline) asciiBuffer.toString() else asciiBuffer.toString().trimEnd(' ')
        if (content.isNotEmpty()) {
            textRuns +=
                TerminalTextRun(
                    row = asciiRow,
                    col = asciiStartCol,
                    cellCount = content.length,
                    text = content,
                    color = asciiColor,
                    bold = asciiBold,
                    underline = asciiUnderline,
                    isAsciiRun = true,
                )
        }
        asciiBuffer.setLength(0)
        asciiRow = -1
    }

    var row = 0
    var col = 0
    var maxCol = 0
    var spanIndex = 0
    var index = 0

    while (index < text.length) {
        while (spanIndex < resolvedSpans.size && resolvedSpans[spanIndex].end <= index) {
            spanIndex++
        }
        val active = resolvedSpans.getOrNull(spanIndex)?.takeIf { index in it.start until it.end }
        val ink = active?.color ?: defaultColor
        val fill = active?.background ?: Color.Unspecified
        val bold = active?.bold ?: false
        val underline = active?.underline ?: false

        val codePoint = TerminalColumns.codePointAt(text, index)
        val step = TerminalColumns.charCount(codePoint)

        if (codePoint == '\n'.code) {
            flushAscii()
            flushBg()
            maxCol = maxOf(maxCol, col)
            row++
            col = 0
            index += step
            continue
        }

        val cells = TerminalColumns.cellsOf(codePoint)

        if (fill.isSpecified) {
            if (openBgRow == row && openBgEndCol == col && openBgColor == fill) {
                openBgEndCol += cells
            } else {
                flushBg()
                openBgRow = row
                openBgStartCol = col
                openBgEndCol = col + cells
                openBgColor = fill
            }
        } else {
            flushBg()
        }

        if (codePoint in ASCII_PRINTABLE_START..ASCII_PRINTABLE_END) {
            if (codePoint == ' '.code && !underline) {
                flushAscii()
                col += cells
                index += step
                continue
            }
            val canExtend =
                asciiBuffer.isNotEmpty() &&
                    asciiRow == row &&
                    asciiEndCol == col &&
                    asciiColor == ink &&
                    asciiBold == bold &&
                    asciiUnderline == underline
            if (!canExtend) {
                flushAscii()
                asciiRow = row
                asciiStartCol = col
                asciiEndCol = col
                asciiColor = ink
                asciiBold = bold
                asciiUnderline = underline
            }
            asciiBuffer.append(codePoint.toChar())
            asciiEndCol += cells
            col += cells
            index += step
        } else {
            flushAscii()
            var endIdx = index + step
            while (endIdx < text.length) {
                val nextCp = TerminalColumns.codePointAt(text, endIdx)
                if (isCombiningOrVariationSelector(nextCp)) {
                    endIdx += TerminalColumns.charCount(nextCp)
                } else {
                    break
                }
            }
            textRuns +=
                TerminalTextRun(
                    row = row,
                    col = col,
                    cellCount = cells,
                    text = text.substring(index, endIdx),
                    color = ink,
                    bold = bold,
                    underline = underline,
                    isAsciiRun = false,
                )
            col += cells
            index = endIdx
        }
    }

    flushAscii()
    flushBg()
    maxCol = maxOf(maxCol, col)

    return TerminalGridModel(
        lineCount = row + 1,
        columns = maxCol,
        bgRuns = bgRuns,
        textRuns = textRuns,
    )
}

private fun measureTerminalGrid(
    model: TerminalGridModel,
    style: TextStyle,
    textMeasurer: TextMeasurer,
): TerminalGridLayout {
    val regularStyle =
        style.copy(
            color = Color.Unspecified,
            fontWeight = FontWeight.Normal,
            textDecoration = TextDecoration.None,
        )
    val boldStyle = regularStyle.copy(fontWeight = FontWeight.Bold)
    val underlineStyle = regularStyle.copy(textDecoration = TextDecoration.Underline)
    val boldUnderlineStyle = boldStyle.copy(textDecoration = TextDecoration.Underline)

    val sample = textMeasurer.measure(CELL_MEASURE_SAMPLE, regularStyle, softWrap = false, maxLines = 1)
    val cellWidth = ((sample.getLineRight(0) - sample.getLineLeft(0)) / CELL_MEASURE_SAMPLE.length).coerceAtLeast(1f)
    val lineHeight = sample.size.height.toFloat().coerceAtLeast(1f)
    val baseline = sample.firstBaseline

    val cache = HashMap<GlyphCacheKey, TextLayoutResult>()
    val measured =
        model.textRuns.map { run ->
            val runStyle =
                when {
                    run.bold && run.underline -> boldUnderlineStyle
                    run.bold -> boldStyle
                    run.underline -> underlineStyle
                    else -> regularStyle
                }
            val layoutResult =
                cache.getOrPut(GlyphCacheKey(run.text, run.bold, run.underline)) {
                    textMeasurer.measure(run.text, runStyle, softWrap = false, maxLines = 1)
                }
            MeasuredTerminalRun(
                row = run.row,
                col = run.col,
                cellCount = run.cellCount,
                color = run.color,
                isAsciiRun = run.isAsciiRun,
                layoutResult = layoutResult,
                glyphWidth = (layoutResult.getLineRight(0) - layoutResult.getLineLeft(0)).coerceAtLeast(0f),
            )
        }

    return TerminalGridLayout(
        cellWidth = cellWidth,
        lineHeight = lineHeight,
        baseline = baseline,
        widthPx = ceil(model.columns * cellWidth).roundToInt().coerceAtLeast(1),
        heightPx = ceil(model.lineCount * lineHeight).roundToInt().coerceAtLeast(1),
        measuredRuns = measured,
    )
}

private fun isCombiningOrVariationSelector(codePoint: Int): Boolean =
    codePoint in 0x0300..0x036F ||
        codePoint == 0xFE0E ||
        codePoint == 0xFE0F

private const val ASCII_PRINTABLE_START = 0x20
private const val ASCII_PRINTABLE_END = 0x7E
private const val ASCII_DRIFT_TOLERANCE_PX = 1.5f
private const val CELL_MEASURE_SAMPLE = "00000000000000000000"

/**
 * The colour a run is drawn in, decided against the fill it sits on rather than looked up on its own.
 *
 * [FOREGROUND] and [BACKGROUND] each solve for the case they were written for, and the two answers
 * contradict each other where the scripts put them together. `hardware.sh` heads its CPU, memory and
 * disk lines with `ESC[47m ESC[30m` — black on white, the inverse-video bar a terminal draws as the
 * loudest thing on the screen, and what the site shows as 白底黑字. Looked up separately that became
 * `#5C6370` on `#6C7380`: black lifted off a ground it was never going to sit on, white darkened for
 * an ink that was never going to be light. 1.27:1, which is not a bar, it is a smudge.
 *
 * So a light fill decides its own ink. It is only ever set to carry something dark — that is the
 * whole reason a script asks for one — and on it black means black again rather than the grey
 * [FOREGROUND] lifts it to. Dark fills keep their ink exactly as it was: they are read against the
 * ground, and that is the case [FOREGROUND] already answers.
 */
private fun inkFor(fg: Int?, fill: Color): Color {
    val onGround = FOREGROUND.getOrElse(fg ?: -1) { Color.Unspecified }
    if (!fill.isSpecified || fill.luminance() <= LIGHT_FILL) return onGround
    // Unset means the terminal's default ink, which is light, and would vanish here.
    if (fg == null || fg == BLACK || fg == BRIGHT_BLACK) return ChipInk
    return if (contrastOf(onGround, fill) >= MIN_INK_CONTRAST) onGround else ChipInk
}

/** WCAG's ratio, which is the only part of the standard that is a number rather than a judgement. */
private fun contrastOf(a: Color, b: Color): Float {
    val (hi, lo) = maxOf(a.luminance(), b.luminance()) to minOf(a.luminance(), b.luminance())
    return (hi + CONTRAST_OFFSET) / (lo + CONTRAST_OFFSET)
}

/** Ink for a light fill: the ground's own near-black, so a chip reads as ink on paper. */
private val ChipInk = Color(0xFF1B1F27)

private const val BLACK = 0
private const val BRIGHT_BLACK = 8
private const val LIGHT_FILL = 0.5f
private const val MIN_INK_CONTRAST = 4.5f
private const val CONTRAST_OFFSET = 0.05f

/**
 * The sixteen colours, as text on [TerminalGround].
 *
 * One Dark's palette, which is where the ground itself came from. Index 0 is grey rather than black:
 * a terminal's own black is its background, so `ESC[30m` drawn literally would be invisible, and the
 * scripts do use it — as the ink inside a coloured badge, where it survives here as a legible dark
 * grey.
 */
private val FOREGROUND = listOf(
    Color(0xFF5C6370),
    Color(0xFFE06C75),
    Color(0xFF98C379),
    Color(0xFFE5C07B),
    Color(0xFF61AFEF),
    Color(0xFFC678DD),
    Color(0xFF56B6C2),
    Color(0xFFABB2BF),
    Color(0xFF6B7280),
    Color(0xFFFF8A94),
    Color(0xFFB5DF9A),
    Color(0xFFF0D08C),
    Color(0xFF83CBFF),
    Color(0xFFDA9BF0),
    Color(0xFF6FD3DF),
    Color(0xFFD7DAE0),
)

/**
 * The same sixteen as a fill, darkened — except the two whites, which are not.
 *
 * A terminal palette is one set of colours used for both roles, which works on a CRT and not here:
 * the scripts write their verdict chips as white on colour, and Compose antialiases 12sp CJK against
 * whatever is behind it. `#E06C75` under `#ABB2BF` is two mid tones with nothing between them. These
 * are the same hues taken far enough down that the report's own foregrounds stay readable on them.
 *
 * White is the exception because it is the one fill a script never asks for in order to put light ink
 * on it. `ESC[47m` is how a report shouts — the bar across a CPU line, the header of a table — and
 * darkening it turns the shout into the same grey as everything else. It stays paper, and [inkFor]
 * gives it ink to match.
 */
private val BACKGROUND = listOf(
    Color(0xFF21252B),
    Color(0xFF8C2F38),
    Color(0xFF3E6B33),
    Color(0xFF7A5C15),
    Color(0xFF2A5C8A),
    Color(0xFF6B3080),
    Color(0xFF2A6570),
    Color(0xFFD7DAE0),
    Color(0xFF3A3F4B),
    Color(0xFFA33B45),
    Color(0xFF4C7F3E),
    Color(0xFF8F6D1A),
    Color(0xFF336FA3),
    Color(0xFF7E3A96),
    Color(0xFF337885),
    Color(0xFFF1F3F6),
)
