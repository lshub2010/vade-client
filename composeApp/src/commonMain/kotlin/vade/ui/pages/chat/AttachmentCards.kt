package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.layout.ContentScale
import vade.ui.app.LocalWorkspaceImages
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vade.ui.chat.COMPRESSED_NOTE
import vade.ui.chat.ContentPart
import vade.ui.chat.MockImage
import vade.ui.chat.StagedAttachment
import vade.ui.chat.formatBytes
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/** 缩略图宽度：消息里的图片不做整屏宽（会话列 760dp 时一张图占满会把正文顶走）。 */
private val ThumbWidth = 196.dp

/** 图片缩略图最高占位，超长竖图不把一条消息撑成一屏。 */
private val ThumbMaxHeight = 220.dp

/** FR-8.40: actual locally normalized image, or honest type fallback if not cached. */
@Composable
internal fun previewImage(id: String) = LocalWorkspaceImages.current?.get(id)?.let { bytes ->
    remember(bytes) { runCatching { bytes.decodeToImageBitmap() }.getOrNull() }
}

@Composable
internal fun ImageAttachmentCard(
    image: ContentPart.Image,
    onOpen: (ContentPart.Image) -> Unit,
    modifier: Modifier = Modifier,
    serverThumbnail: ServerThumbnail? = null,
) {
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val bitmap = (serverThumbnail as? ServerThumbnail.Ready)?.bitmap ?: previewImage(image.fileId)
    val demo = LocalWorkspaceImages.current == null
    val ratio = if (image.width > 0 && image.height > 0) {
        image.width.toFloat() / image.height.toFloat()
    } else {
        4f / 3f
    }
    Column(
        modifier = modifier.width(ThumbWidth),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp, max = ThumbMaxHeight)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(VadeDesign.radii.md))
                .border(1.dp, colors.divider, RoundedCornerShape(VadeDesign.radii.md))
                .clickable(enabled = bitmap != null || demo, interactionSource = interaction, indication = null) { onOpen(image) },
            contentAlignment = Alignment.BottomEnd,
        ) {
            when {
                bitmap != null -> Image(bitmap, image.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                demo -> MockImage(Modifier.fillMaxSize())
                else -> VadeIcon(VadeIcons.PageFile, image.mime, size = 28.dp, tint = colors.textSecondary)
            }
            ChatPill(
                text = when {
                    serverThumbnail is ServerThumbnail.Unavailable && bitmap != null -> "本机预览"
                    demo || bitmap != null -> "查看"
                    serverThumbnail is ServerThumbnail.Unavailable -> "服务器缩略图不可用"
                    else -> "此端暂无预览"
                },
                color = colors.onSurface,
                modifier = Modifier.padding(6.dp),
            )
        }
        DsText(
            text = image.name,
            style = VadeDesign.typography.micro,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 行形态 8 · 附件（文件）：图标 + 文件名 + 大小（+ MIME）。
 *
 * 文件不内嵌预览、不自动打开。历史消息行可另渲染已存图片的同设备下载按钮（包括降级为文件的图片）。
 */
@Composable
internal fun FileAttachmentCard(
    file: ContentPart.File,
    modifier: Modifier = Modifier,
) {
    val colors = VadeDesign.colors
    GlassSurface(
        modifier = modifier.width(ThumbWidth),
        shape = RoundedCornerShape(VadeDesign.radii.md),
        tint = colors.surfaceElevated.copy(alpha = 0.55f),
        contentPadding = PaddingValues(
            horizontal = VadeDesign.spacing.space12,
            vertical = VadeDesign.spacing.space8,
        ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VadeIcon(
                vector = VadeIcons.PageFile,
                contentDescription = null,
                size = 20.dp,
                tint = colors.textSecondary,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            Column(Modifier.weight(1f)) {
                DsText(
                    text = file.name,
                    style = VadeDesign.typography.caption,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DsText(
                    text = "${formatBytes(file.size)} · ${file.mime.ifBlank { "未知类型" }}",
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 行形态 9 · 上传进度：文件/图片芯片 + 进度条 + 取消 / 重试。
 *
 * 状态全部读 [StagedAttachment]（`attachment.state` / `progress`），不另立一套上传状态；
 * 进度条是纯布局（`fillMaxWidth(fraction)`），没有内容增长型动画。
 */
@Composable
internal fun UploadProgressRow(
    staged: StagedAttachment,
    onCancel: () -> Unit,
    onRetry: (() -> Unit)?,
    onOpen: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    serverThumbnail: ServerThumbnail? = null,
) {
    val colors = VadeDesign.colors
    val failed = staged.isUploadFailed()
    val progress = staged.attachment.progress.coerceIn(0f, 1f)
    val barColor = when {
        failed -> colors.danger
        staged.isUploaded() -> colors.success
        else -> colors.primary
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(VadeDesign.radii.md))
            .background(colors.surfaceElevated.copy(alpha = 0.55f))
            .border(1.dp, colors.divider, RoundedCornerShape(VadeDesign.radii.md))
            .padding(VadeDesign.spacing.space8),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val isImage = staged.attachment.mime.startsWith("image/")
            if (isImage) {
                val local = if (serverThumbnail == null) previewImage(staged.attachment.fileId) else null
                val thumb = (serverThumbnail as? ServerThumbnail.Ready)?.bitmap ?: local
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    if (thumb != null) Image(thumb, staged.attachment.fileName, Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop)
                    else VadeIcon(VadeIcons.PageFile, "图片文件", size = 24.dp, tint = colors.textSecondary)
                }
            } else VadeIcon(
                vector = VadeIcons.PageFile,
                contentDescription = null,
                size = 18.dp,
                tint = colors.textSecondary,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            Column(Modifier.weight(1f)) {
                DsText(
                    text = staged.attachment.fileName,
                    style = VadeDesign.typography.caption,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DsText(
                    text = when {
                        staged.requiresSelection -> "需重新选择"
                        staged.awaitingVision -> "等待选择 · 尚未上传"
                        failed -> "上传失败 · 可重试"
                        staged.isUploaded() && serverThumbnail is ServerThumbnail.Unavailable -> "已上传 · 服务器缩略图不可用"
                        staged.isUploaded() -> staged.uploadedDetail
                        // 校验阶段还没开始传字节，进度永远是 0% —— 说「上传中 0%」是在骗人。
                        staged.isValidating() -> "正在校验…"
                        else -> "上传中 ${(progress * 100f).toInt()}%"
                    },
                    style = VadeDesign.typography.micro,
                    color = if (failed) colors.danger else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (failed && onRetry != null) {
                ChatIconAction(
                    vector = VadeIcons.Refresh,
                    contentDescription = "重试上传",
                    onClick = onRetry,
                    size = 44.dp,
                    iconSize = 16.dp,
                    tint = colors.danger,
                )
            }
            ChatIconAction(
                    vector = VadeIcons.Close,
                    contentDescription = if (staged.isUploaded() || failed) "移除附件" else "取消上传",
                    onClick = onCancel,
                    size = 44.dp,
                    iconSize = 16.dp,
                    tint = colors.textSecondary,
                )
        }
        if (staged.requiresSelection) return@Column
        // 进度条：槽 + 填充。失败态填满并转为 danger，不假装「0%」。
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(VadeDesign.radii.full))
                .background(colors.divider.copy(alpha = 0.5f)),
        ) {
            val fraction = when {
                failed -> 1f
                staged.isUploaded() -> 1f
                else -> progress
            }
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxSize()
                    .background(barColor),
            )
        }
        if (onOpen != null) {
            DsText(
                text = "点缩略图可查看",
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
            )
        }
    }
}

/**
 * §9 图片查看层：整页层叠里的悬浮卡（不是平台窗口）。
 *
 * 遮罩纯色压暗 40%，卡片 12dp 边距 + `xl` 圆角 + 玻璃底；关闭是图标按钮。关闭的
 * `Esc` / 系统返回由宿主（`ChatPage`）的键盘策略接管，这一层只负责画与点。
 */
@Composable
internal fun ChatImagePreview(
    image: ContentPart.Image,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    serverThumbnail: ServerThumbnail? = null,
) {
    val colors = VadeDesign.colors
    val ratio = if (image.width > 0 && image.height > 0) {
        image.width.toFloat() / image.height.toFloat()
    } else {
        4f / 3f
    }
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.40f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                ),
        )
        GlassSurface(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(VadeDesign.spacing.space12),
            shape = RoundedCornerShape(VadeDesign.radii.xl),
            contentPadding = PaddingValues(VadeDesign.spacing.space16),
        ) {
            Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VadeIcon(
                    vector = VadeIcons.PageFile,
                    contentDescription = null,
                    size = 18.dp,
                    tint = colors.textSecondary,
                )
                Spacer(Modifier.width(VadeDesign.spacing.space8))
                DsText(
                    text = image.name,
                    style = VadeDesign.typography.subtitle,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                GlassIconButton(onClick = onClose, size = 40.dp) {
                    VadeIcon(
                        vector = VadeIcons.Close,
                        contentDescription = "关闭预览",
                        size = 18.dp,
                        tint = colors.onSurface,
                    )
                }
            }
            Spacer(Modifier.height(VadeDesign.spacing.space12))
            val bitmap = (serverThumbnail as? ServerThumbnail.Ready)?.bitmap ?: previewImage(image.fileId)
            val preview = Modifier.fillMaxWidth().heightIn(max = 560.dp).aspectRatio(ratio)
                .clip(RoundedCornerShape(VadeDesign.radii.lg))
            when {
                bitmap != null -> Image(bitmap, image.name, preview, contentScale = ContentScale.Fit)
                LocalWorkspaceImages.current == null -> MockImage(preview)
                else -> {
                    VadeIcon(VadeIcons.PageFile, image.mime, size = 28.dp, tint = colors.textSecondary)
                    DsText(if (serverThumbnail is ServerThumbnail.Unavailable) "服务器缩略图不可用" else "此端暂无预览",
                        color = colors.textSecondary)
                }
            }
            if (serverThumbnail is ServerThumbnail.Unavailable && bitmap != null) {
                DsText("仅显示本机已载入的压缩预览", color = colors.textSecondary)
            }
            Spacer(Modifier.height(VadeDesign.spacing.space8))
            DsText(
                text = "${formatBytes(image.size)} · ${image.width}×${image.height} · $COMPRESSED_NOTE",
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
            )
            }
        }
    }
}

/** 空缩略图占位（图片还没有字节时不做「加载中转圈」——那是假装在解码）。 */
@Composable
internal fun ImagePlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(VadeDesign.radii.sm))
            .background(VadeDesign.colors.surfaceElevated)
            .size(48.dp),
    )
}
