package org.melodist.ui.lyrics

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit

internal val LyricLineBreak: LineBreak =
    LineBreak(
        strategy = LineBreak.Strategy.Balanced,
        strictness = LineBreak.Strictness.Normal,
        wordBreak = LineBreak.WordBreak.Phrase,
    )

/**
 * 歌词本地空格优先断行工具。
 *
 * 对包含中文/日文字符且带有显式空格的歌词行，在单行超宽时优先回退到最近空格处折行（将对应空格替换为 `\n`），
 * 避免默认逐字断行将词组拆碎；替换后字符总数与索引保持不变，确保逐字卡拉 OK 时间轴对齐。
 * 韩语与英文等词间自带空格的语言交由系统原生 `LineBreak(Balanced, Phrase)` 处理。
 */
internal object LyricLineBreaker {
    fun needsSpaceAwareWrapping(text: String): Boolean {
        if (text.length < 3) return false
        var hasCjk = false
        var hasBreakableSpace = false
        for (i in text.indices) {
            val ch = text[i]
            if (!hasBreakableSpace && isBreakableSpace(ch) && i > 0 && i < text.lastIndex) {
                hasBreakableSpace = true
            } else if (!hasCjk && isChineseOrJapaneseChar(ch)) {
                hasCjk = true
            }
            if (hasCjk && hasBreakableSpace) return true
        }
        return false
    }

    fun wrapBySpaces(
        text: String,
        maxWidthPx: Int,
        measureWidthPx: (String) -> Int,
    ): String {
        if (maxWidthPx <= 0 || !needsSpaceAwareWrapping(text)) return text
        if (!text.contains('\n') && measureWidthPx(text) <= maxWidthPx) return text

        val chars = text.toCharArray()
        var segStart = 0
        while (segStart <= chars.size) {
            var segEnd = segStart
            while (segEnd < chars.size && chars[segEnd] != '\n') {
                segEnd++
            }
            wrapSegmentInPlace(chars, segStart, segEnd, maxWidthPx, measureWidthPx)
            segStart = segEnd + 1
        }
        return String(chars)
    }

    private fun wrapSegmentInPlace(
        chars: CharArray,
        segStart: Int,
        segEnd: Int,
        maxWidthPx: Int,
        measureWidthPx: (String) -> Int,
    ) {
        if (segEnd - segStart <= 1) return
        val segment = String(chars, segStart, segEnd - segStart)
        if (measureWidthPx(segment) <= maxWidthPx) return

        val capacity = segEnd - segStart
        val tokenStarts = IntArray(capacity)
        val tokenEnds = IntArray(capacity)
        val trailingBreakIdx = IntArray(capacity)
        var tokenCount = 0

        var i = segStart
        while (i < segEnd) {
            while (i < segEnd && isBreakableSpace(chars[i])) {
                i++
            }
            if (i >= segEnd) break
            val tStart = i
            while (i < segEnd && !isBreakableSpace(chars[i])) {
                i++
            }
            val tEnd = i
            var breakIdx = -1
            while (i < segEnd && isBreakableSpace(chars[i])) {
                breakIdx = i
                i++
            }
            tokenStarts[tokenCount] = tStart
            tokenEnds[tokenCount] = tEnd
            trailingBreakIdx[tokenCount] = breakIdx
            tokenCount++
        }

        if (tokenCount <= 1) return

        var lineStart = tokenStarts[0]
        var lineHasContent = false
        var lastBreakIdx = -1
        var lineAlreadyOverflowed = false

        for (t in 0 until tokenCount) {
            val tStart = tokenStarts[t]
            val tEnd = tokenEnds[t]

            if (!lineHasContent) {
                lineStart = tStart
                lineHasContent = true
                lastBreakIdx = trailingBreakIdx[t]
                lineAlreadyOverflowed = measureWidthPx(String(chars, lineStart, tEnd - lineStart)) > maxWidthPx
                continue
            }

            if (lineAlreadyOverflowed) {
                if (lastBreakIdx != -1) {
                    chars[lastBreakIdx] = '\n'
                }
                lineStart = tStart
                lastBreakIdx = trailingBreakIdx[t]
                lineAlreadyOverflowed = measureWidthPx(String(chars, lineStart, tEnd - lineStart)) > maxWidthPx
                continue
            }

            val candidateWidth = measureWidthPx(String(chars, lineStart, tEnd - lineStart))
            if (candidateWidth > maxWidthPx) {
                if (lastBreakIdx != -1) {
                    chars[lastBreakIdx] = '\n'
                }
                lineStart = tStart
                lastBreakIdx = trailingBreakIdx[t]
                lineAlreadyOverflowed = measureWidthPx(String(chars, lineStart, tEnd - lineStart)) > maxWidthPx
            } else {
                lastBreakIdx = trailingBreakIdx[t]
            }
        }
    }

    private fun isBreakableSpace(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\u3000'

    private fun isChineseOrJapaneseChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3040..0x30FF ||
            code in 0x31F0..0x31FF ||
            code in 0x3400..0x4DBF ||
            code in 0x4E00..0x9FFF ||
            code in 0xF900..0xFAFF ||
            code in 0xFF66..0xFF9F
    }
}

@Composable
internal fun rememberResolvedLyricStyle(
    fontSize: TextUnit,
    lineHeight: TextUnit,
    fontWeight: FontWeight,
    textAlign: TextAlign,
): TextStyle {
    val baseStyle = MaterialTheme.typography.titleLarge
    return remember(baseStyle, fontSize, lineHeight, fontWeight, textAlign) {
        baseStyle.copy(
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = fontWeight,
            textAlign = textAlign,
            lineBreak = LyricLineBreak,
        )
    }
}

/**
 * 跨端静态歌词原文渲染组件，与 [ContinuousKaraokeText] 共享空格优先断行与短语平衡换行策略。
 */
@Composable
fun SmartWrappedLyricText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Center,
    fontWeight: FontWeight = FontWeight.Medium,
) {
    val resolvedStyle = rememberResolvedLyricStyle(fontSize, lineHeight, fontWeight, textAlign)
    val needsSpaceWrap = remember(text) { LyricLineBreaker.needsSpaceAwareWrapping(text) }

    if (!needsSpaceWrap) {
        Text(
            text = text,
            color = color,
            style = resolvedStyle,
            modifier = modifier.fillMaxWidth(),
        )
        return
    }

    val textMeasurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val maxWidthPx = constraints.maxWidth
        val displayText =
            remember(text, resolvedStyle, maxWidthPx, textMeasurer) {
                LyricLineBreaker.wrapBySpaces(text, maxWidthPx) { candidate ->
                    textMeasurer
                        .measure(
                            text = candidate,
                            style = resolvedStyle,
                            softWrap = false,
                            maxLines = 1,
                        ).size.width
                }
            }
        Text(
            text = displayText,
            color = color,
            style = resolvedStyle,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
