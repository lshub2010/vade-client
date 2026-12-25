package vade.ui.pages.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import com.hrm.latex.renderer.model.LatexTheme
import com.hrm.latex.renderer.model.systemLatexFontFamilies
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.chat.MdBlock
import vade.ui.chat.MdRun

@Composable
internal fun WorkspaceDocuments(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalWorkspaceDocument provides { s -> RenderWorkspaceDocument(s) }, content = content)
}

@Composable
internal fun RenderWorkspaceDocument(source: String) {
    val model = remember(source) { WorkspaceDocumentModel.parse(source) }
    if (model.blocks.isEmpty()) return
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (part in model.blocks) when (part) {
                is DocumentBlock.Equation -> BoxWithConstraints {
                    // A scrollable display equation stays inside its bubble at narrow widths.
                    Row(Modifier.widthIn(max = maxWidth).horizontalScroll(rememberScrollState())) {
                        EquationLine(model, listOf(MdRun(part.formula.source)), display = part.formula)
                    }
                }
                is DocumentBlock.Table -> Card(insideMargin = PaddingValues(8.dp),
                    colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface,
                        contentColor = MiuixTheme.colorScheme.onSurface)) {
                    Column(Modifier.horizontalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        part.rows.forEachIndexed { rowIndex, row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (cell in row) Box(Modifier.width(140.dp)) {
                                    EquationLine(model, if (rowIndex == 0) cell.map { it.copy(bold = true) } else cell)
                                }
                            }
                        }
                    }
                }
                is DocumentBlock.Literal -> Text(part.source)
                is DocumentBlock.MarkdownBlock -> when (val block = part.block) {
                    is MdBlock.Paragraph -> EquationLine(model, block.runs)
                    is MdBlock.Heading -> EquationLine(model, block.runs, level = block.level)
                    is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        block.items.forEachIndexed { index, item ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(if (block.ordered) (index+1).toString() + "." else "•")
                                EquationLine(model, item)
                            }
                        }
                    }
                    is MdBlock.Code -> Card(
                        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface,
                            contentColor = MiuixTheme.colorScheme.onSurface),
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(block.lang.ifBlank { "代码" }, style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            BasicText(block.code, modifier = Modifier.horizontalScroll(rememberScrollState()),
                                style = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface,
                                    fontFamily = FontFamily.Monospace))
                        }
                    }
                }
            }
        }
    }
}

/** Compose rich text with local premeasured equation placeholders; no WebView, HTML or URI handler. */
@Composable
private fun EquationLine(model: WorkspaceDocumentModel, runs: List<MdRun>, level: Int = 0, display: Formula? = null) {
    val scheme = MiuixTheme.colorScheme
    val base = MiuixTheme.textStyles.body1
    val style = when {
        level > 0 -> base.copy(fontWeight = FontWeight.SemiBold, fontSize = (24 - level * 2).sp)
        display != null -> base.copy(fontSize = 18.sp)
        else -> base
    }.copy(color = scheme.onSurface)
    val spans = remember(model, runs, display) {
        if (display != null) listOf(runs.single() to display)
        else runs.flatMap(model::inlineParts)
    }
    val inline = mutableMapOf<String, InlineTextContent>()
    if (spans.any { it.second != null }) {
        val systemDark = isSystemInDarkTheme()
        val config = remember(style.fontSize, scheme.onSurface) {
            // A fixed Miuix foreground works for manual light/dark, regardless of OS mode.
            // Supplying fonts explicitly prevents the dependency from probing remote assets.
            LatexConfig(fontSize = style.fontSize, theme = LatexTheme.light(color = scheme.onSurface),
                accessibilityEnabled = true, fontFamilies = systemLatexFontFamilies())
        }
        val measurer = rememberLatexMeasurer(config)
        for ((index, span) in spans.withIndex()) {
            val formula = span.second ?: continue
            val measured = remember(measurer, formula, config, systemDark) {
                measurer.inlineContent(formula.tex, config, isDarkTheme = systemDark)
            }
            if (measured != null) inline[index.toString()] = measured
        }
    }
    val text = buildAnnotatedString {
        for ((index, span) in spans.withIndex()) {
            val (run, formula) = span
            if (formula != null && inline.containsKey(index.toString())) {
                appendInlineContent(index.toString(), formula.source)
            } else withStyle(SpanStyle(
                fontWeight = if (run.bold) FontWeight.SemiBold else null,
                fontStyle = if (run.italic) FontStyle.Italic else null,
                fontFamily = if (run.code) FontFamily.Monospace else null,
                background = if (run.code) scheme.surfaceVariant else Color.Unspecified,
            )) {
                // Links are passive labels. Never create URL annotations or load image resources.
                append(run.text)
            }
        }
    }
    BasicText(text, style = style, modifier = if (level > 0) Modifier.semantics { heading() } else Modifier,
        inlineContent = inline)
}
