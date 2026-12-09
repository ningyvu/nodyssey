package io.github.plaza.designsys.component

import io.github.plaza.core.ansi.AnsiDecoder
import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalGridTest {
    @Test
    fun `cjk and ascii labels place their values at the same terminal column`() {
        val sample =
            """
            自治系统号：            AS53340
            组织：                  VegasNAP
            使用地：                [US]美国
            Tor:                    NO
            """.trimIndent()

        val grid = buildTerminalGrid(sample, emptyList())

        val valueCols =
            listOf("AS53340", "VegasNAP", "[US]", "NO").map { token ->
                grid.textRuns.first { it.text.startsWith(token) }.col
            }
        assertEquals(listOf(24, 24, 24, 24), valueCols)
    }

    @Test
    fun `contiguous background spans merge across spaces and cjk and stop at newlines`() {
        val decoded =
            AnsiDecoder.decode(
                "\u001B[42m 极低 \u001B[43m 中等 \u001B[0m\n\u001B[41m 机房 \u001B[0m.",
            )
        val grid = buildTerminalGrid(decoded.text, decoded.spans)

        assertEquals(2, grid.lineCount)
        assertEquals(3, grid.bgRuns.size)
        // Row 0: " 极低 " -> 1 + 2 + 2 + 1 = 6 cells [0..6), " 中等 " -> 6 cells [6..12)
        assertEquals(0, grid.bgRuns[0].row)
        assertEquals(0, grid.bgRuns[0].startCol)
        assertEquals(6, grid.bgRuns[0].endCol)
        assertEquals(0, grid.bgRuns[1].row)
        assertEquals(6, grid.bgRuns[1].startCol)
        assertEquals(12, grid.bgRuns[1].endCol)
        // Row 1: " 机房 " -> 6 cells [0..6)
        assertEquals(1, grid.bgRuns[2].row)
        assertEquals(0, grid.bgRuns[2].startCol)
        assertEquals(6, grid.bgRuns[2].endCol)
    }

    @Test
    fun `cjk verdict row aligns each badge under its ascii provider header`() {
        val sample =
            """
            服务商：  TikTok   Disney+  Netflix Youtube  AmazonPV  Reddit   ChatGPT
            状态：     解锁     解锁     解锁     解锁     解锁     解锁     解锁
            """.trimIndent()

        val grid = buildTerminalGrid(sample, emptyList())

        val chatGptCol = grid.textRuns.first { it.text.contains("ChatGPT") }.let { run ->
            run.col + run.text.indexOf("ChatGPT")
        }
        val lastBadgeStartCol = grid.textRuns.filter { it.row == 1 && it.text == "解" }.last().col
        // "ChatGPT" starts at col 64, "解锁" starts at col 65 (centred under the 7-cell header).
        assertEquals(chatGptCol + 1, lastBadgeStartCol)
    }
}
