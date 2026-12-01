package com.aritxonly.bdfun.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aritxonly.teak.common.chrome.rememberManualProgress
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * 简介：折叠时两行 + 省略号，展开时整段显示。
 *
 * 正文始终按完整内容排版，只改外层裁剪高度：展开是从两行长到全文，
 * 收起是从全文缩回两行，两个方向都是同一条高度动画，不会再出现
 * 「文字先瞬间消失、框还在慢慢缩」的跳变。
 */
@Composable
internal fun CollapsibleDescription(
    text: String?,
    expanded: Boolean,
    color: Color,
    onExpandableChange: () -> Unit,
    modifier: Modifier = Modifier,
    slots: VideoMetadataSlots,
    /** 点按正文（非链接）时切换展开/收起。 */
    onTapToggle: () -> Unit,
    /** 和简介共用同一条高度动画的尾部内容（视频标签）；为 null 时保持原简介行为。 */
    trailing: (@Composable () -> Unit)? = null,
) {
    val linkColor = MiuixTheme.colorScheme.primary
    val links = slots.links(text.orEmpty(), linkColor)
    val annotatedText = remember(text, linkColor, links.cacheKey) { links.annotate(text.orEmpty()) }
    val style = TextStyle(
        color = color,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    )
    val density = LocalDensity.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(density) { maxWidth.toPx() }.toInt().coerceAtLeast(1)
        // 只量高度：不再像旧实现那样把正文切成两段分别绘制。
        val measured = remember(annotatedText, style, widthPx, text != null) {
            if (text == null) {
                Triple(0f, 0f, false)
            } else {
                val full = measurer.measure(
                    text = annotatedText, style = style, maxLines = Int.MAX_VALUE,
                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = widthPx),
                )
                val twoLine = measurer.measure(
                    text = annotatedText, style = style, maxLines = 2,
                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = widthPx),
                )
                val fullPx = full.size.height.toFloat()
                val twoPx = if (full.lineCount > 2) twoLine.size.height.toFloat() else fullPx
                Triple(fullPx, twoPx, full.lineCount > 2)
            }
        }
        val fullPx = measured.first
        val twoLinePx = measured.second
        val hasMore = measured.third
        LaunchedEffect(hasMore) { if (hasMore) onExpandableChange() }
        val progress by animateFloatAsState(
            targetValue = if (expanded) 1f else 0f,
            animationSpec = tween(420, easing = FastOutSlowInEasing),
            label = "description_expand",
        )
        if (trailing == null) {
            CollapsibleTextOnly(
                annotatedText = annotatedText,
                style = style,
                showText = text != null,
                twoLinePx = twoLinePx,
                fullPx = fullPx,
                hasMore = hasMore,
                progress = progress,
                onTapToggle = onTapToggle,
            )
        } else {
            // 正文和标签放进同一个裁剪容器：展开时整块高度一起长出来，
            // 标签不再单独 fade，也不会出现“标签先撑开、正文再慢慢收缩”的两套动画。
            CollapsibleDescriptionWithTrailing(
                annotatedText = annotatedText,
                style = style,
                showText = text != null,
                twoLinePx = twoLinePx,
                hasMore = hasMore,
                progress = progress,
                trailing = trailing,
                onTapToggle = onTapToggle,
            )
        }
    }
}

/**
 * 简介正文：可选中复制 + 可点链接跳转。
 *
 * - 用 [SelectionContainer] 包住 Text，长按可常规框选并复制任意片段；
 * - 单指轻点：命中蓝色链接（LinkAnnotation）就放行给 Text 内建链接手势去打开浏览器，
 *   没命中链接则切换展开/收起；长按（≥400ms）留给选择，不触发展开；
 * - 手势只在 Final 阶段观察、且不消费链接命中的事件，避免像旧实现那样在 Initial 阶段
 *   把蓝链点击一起吃掉（这正是之前链接点不开、正文也选不中的原因）。
 */
@Composable
private fun DescriptionBodyText(
    annotatedText: AnnotatedString,
    style: TextStyle,
    onTapToggle: () -> Unit,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    modifier: Modifier = Modifier,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    // 渲染用：去掉链接的点击注解、只保留颜色 SpanStyle，避免 Text 内建链接手势抢触摸；
    // 轻点/长按统一由下面 pointerInput + SelectionContainer 处理（长按=选择复制，轻点链接=打开）。
    val linkColor = MiuixTheme.colorScheme.primary
    val visualText = remember(annotatedText) {
        val linkRanges = annotatedText.getLinkAnnotations(0, annotatedText.length)
        val spans = if (linkRanges.isEmpty()) {
            annotatedText.spanStyles
        } else {
            annotatedText.spanStyles + linkRanges.map {
                AnnotatedString.Range(SpanStyle(color = linkColor), it.start, it.end)
            }
        }
        AnnotatedString(annotatedText.text, spans, annotatedText.paragraphStyles)
    }
    SelectionContainer {
        Text(
            text = visualText,
            style = style,
            maxLines = maxLines,
            overflow = overflow,
            onTextLayout = { layout = it },
            modifier = modifier.pointerInput(annotatedText) {
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    val start = down.position
                    val startedAt = System.currentTimeMillis()
                    var moved = false
                    var released = false
                    var upPos = start
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        upPos = change.position
                        if ((change.position - start).getDistance() > viewConfiguration.touchSlop) {
                            moved = true
                        }
                        if (!change.pressed) {
                            released = true
                            break
                        }
                    }
                    if (!released || moved) return@awaitEachGesture
                    // 长按（选择文字）不当作点按，交给 SelectionContainer。
                    if (System.currentTimeMillis() - startedAt >= 400L) return@awaitEachGesture
                    val offset = layout?.getOffsetForPosition(upPos)
                    val link = if (offset != null && offset in 0 until annotatedText.length) {
                        annotatedText.getLinkAnnotations(
                            offset,
                            (offset + 1).coerceAtMost(annotatedText.length),
                        ).firstOrNull()?.item as? LinkAnnotation.Clickable
                    } else {
                        null
                    }
                    // 轻点链接 → 打开（外链浏览器 / 站内视频）；轻点空白 → 展开/收起。
                    // 长按（选择复制）已在上面早退，交给 SelectionContainer，不会和点按冲突。
                    if (link != null) {
                        link.linkInteractionListener?.onClick(link)
                    } else {
                        onTapToggle()
                    }
                }
            },
        )
    }
}

/** 只有正文时的原简介动画：两行与全文之间插值高度并裁剪。 */
@Composable
private fun CollapsibleTextOnly(
    annotatedText: AnnotatedString,
    style: TextStyle,
    showText: Boolean,
    twoLinePx: Float,
    fullPx: Float,
    hasMore: Boolean,
    progress: Float,
    onTapToggle: () -> Unit,
) {
    val density = LocalDensity.current
    val shownPx = twoLinePx + (fullPx - twoLinePx) * progress
    // 折叠到底时用「两行 + 省略号」，且就是同一层可交互正文（可选字复制、可点链接）；
    // 展开过程中换成整段并按高度裁剪，长文平滑长出来。
    // 关键修复：不再额外叠一层“省略号 Text”。旧实现那层盖在正文上面，会抢走触摸，
    // 导致收起状态既复制不了、蓝色链接也点不动（展开时没有这层遮挡，所以是好的）。
    val collapsed = progress <= 0.001f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(with(density) { shownPx.toDp() })
            .clipToBounds(),
    ) {
        if (showText) {
            DescriptionBodyText(
                annotatedText = annotatedText,
                style = style,
                onTapToggle = onTapToggle,
                maxLines = if (hasMore && collapsed) 2 else Int.MAX_VALUE,
                overflow = if (hasMore && collapsed) TextOverflow.Ellipsis else TextOverflow.Clip,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.Top, unbounded = true),
            )
        }
    }
}

/**
 * 正文 + 尾部内容（标签）共用一次高度动画。
 *
 * 标签是流式布局，高度要到测量阶段才知道，所以在 [SubcomposeLayout] 里按实际宽度
 * 量出整块内容高度，再在「两行正文高度」和「全部内容高度」之间插值并裁剪。
 */
@Composable
private fun CollapsibleDescriptionWithTrailing(
    annotatedText: AnnotatedString,
    style: TextStyle,
    showText: Boolean,
    twoLinePx: Float,
    hasMore: Boolean,
    progress: Float,
    trailing: @Composable () -> Unit,
    onTapToggle: () -> Unit,
) {
    SubcomposeLayout(Modifier.fillMaxWidth().clipToBounds()) { constraints ->
        val width = constraints.maxWidth
        val collapsed = progress <= 0.001f
        val content = subcompose("description_content") {
            Column(Modifier.fillMaxWidth()) {
                if (showText) {
                    DescriptionBodyText(
                        annotatedText = annotatedText,
                        style = style,
                        onTapToggle = onTapToggle,
                        maxLines = if (hasMore && collapsed) 2 else Int.MAX_VALUE,
                        overflow = if (hasMore && collapsed) TextOverflow.Ellipsis else TextOverflow.Clip,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                trailing()
            }
        }.first().measure(Constraints(maxWidth = width))
        val fullContentPx = content.height.toFloat()
        val shownPx = twoLinePx + (fullContentPx - twoLinePx) * progress
        val shownHeight = shownPx.roundToInt().coerceAtLeast(0)
        // 省略号由正文自身在两行折叠时给出（同一层可交互），不再叠一层会抢触摸的 Text。
        layout(width, shownHeight) {
            content.place(0, 0)
        }
    }
}

/** 和简介一样的展开箭头：展开/收回都旋转，带补间动画。 */
@Composable
fun ExpandChevron(expanded: Boolean) {
    val colors = MiuixTheme.colorScheme
    val progress = rememberManualProgress(if (expanded) 1f else 0f, 300f)
    Box(
        modifier = Modifier.size(width = 24.dp, height = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        com.aritxonly.teak.common.icons.AppGlyph(
            com.aritxonly.teak.common.icons.LucideIcons.ChevronDown,
            tint = colors.onBackgroundVariant,
            modifier = Modifier.graphicsLayer { rotationZ = 180f * progress },
            size = 14.dp,
        )
    }
}
