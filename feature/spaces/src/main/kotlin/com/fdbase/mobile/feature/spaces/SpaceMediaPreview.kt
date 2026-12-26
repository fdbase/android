package com.fdbase.mobile.feature.spaces

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fdbase.mobile.core.network.SpaceFileBinary
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneDivider
import com.fdbase.mobile.core.tone.ToneInlineBanner
import com.fdbase.mobile.core.tone.ToneSemanticTone
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.tabularNums
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.Closeable
import java.util.UUID

internal class PdfPreviewSession(
    private val tempFile: File,
    private val fileDescriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : Closeable {
    val pageCount: Int = renderer.pageCount

    @Volatile
    private var closed: Boolean = false

    fun renderPage(
        pageIndex: Int,
        backgroundArgb: Int,
        maxWidthPx: Int = MAX_PDF_RENDER_WIDTH_PX,
    ): Bitmap? {
        if (closed || pageIndex !in 0 until pageCount) return null
        return runCatching {
            renderer.openPage(pageIndex).use { page ->
                val rawWidth = page.width.coerceAtLeast(1)
                val rawHeight = page.height.coerceAtLeast(1)
                val scale = (maxWidthPx.toFloat() / rawWidth.toFloat()).coerceIn(0.5f, 2.0f)
                val targetWidth = (rawWidth * scale).toInt().coerceAtLeast(1)
                val targetHeight = (rawHeight * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(backgroundArgb)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }.getOrNull()
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { renderer.close() }
        runCatching { fileDescriptor.close() }
        runCatching { tempFile.delete() }
    }

    companion object {
        private const val MAX_PDF_RENDER_WIDTH_PX = 1440

        fun open(cacheDir: File, bytes: ByteArray): PdfPreviewSession? {
            val tempFile = runCatching {
                File(cacheDir, "fdb_pdf_${UUID.randomUUID()}.pdf").apply {
                    writeBytes(bytes)
                }
            }.getOrNull() ?: return null

            val pfd = runCatching {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }.getOrElse {
                runCatching { tempFile.delete() }
                return null
            }

            val renderer = runCatching {
                PdfRenderer(pfd)
            }.getOrElse {
                runCatching { pfd.close() }
                runCatching { tempFile.delete() }
                return null
            }

            return PdfPreviewSession(
                tempFile = tempFile,
                fileDescriptor = pfd,
                renderer = renderer,
            )
        }
    }
}

internal fun decodeSampledImageBitmap(
    bytes: ByteArray,
    maxDimensionPx: Int = 2048,
): ImageBitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sampleSize = SpaceFilePreviewSupport.computeInSampleSize(
            width = bounds.outWidth,
            height = bounds.outHeight,
            maxDimensionPx = maxDimensionPx,
        )
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)?.asImageBitmap()
    }.getOrNull()
}

@Composable
internal fun NativeImagePreviewCard(
    binary: SpaceFileBinary,
    sizeLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    var decodedBitmap by remember(binary) { mutableStateOf<ImageBitmap?>(null) }
    var decodeFailed by remember(binary) { mutableStateOf(false) }
    var scale by remember(binary) { mutableFloatStateOf(1f) }
    var offset by remember(binary) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(binary) {
        decodeFailed = false
        val image = withContext(Dispatchers.Default) {
            decodeSampledImageBitmap(binary.bytes)
        }
        decodedBitmap = image
        decodeFailed = image == null
    }

    ToneCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToneBadge(label = "图片预览", tone = ToneSemanticTone.Neutral)
                    if (scale > 1.05f) {
                        ToneButton(
                            label = "还原缩放",
                            onClick = {
                                scale = 1f
                                offset = Offset.Zero
                            },
                            variant = ToneButtonVariant.Ghost,
                        )
                    }
                }
                if (binary.sizeBytes > 0L) {
                    ToneText(
                        text = sizeLabel,
                        color = colors.inkFaint,
                        style = ToneTheme.typography.xs.tabularNums(),
                    )
                }
            }

            ToneDivider(subtle = true)

            when {
                decodeFailed -> {
                    ToneInlineBanner(
                        title = "图片暂时无法显示",
                        message = "该图片格式暂不支持或文件已损坏，请在桌面端查看。",
                        tone = ToneSemanticTone.Warning,
                    )
                }

                decodedBitmap != null -> {
                    val bitmap = decodedBitmap
                    if (bitmap != null) {
                        val ratio = (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat())
                            .coerceIn(0.5f, 2.5f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 220.dp, max = 480.dp)
                                .aspectRatio(ratio, matchHeightConstraintsFirst = false)
                                .clip(ToneTheme.shapes.md)
                                .background(colors.bgSubtle)
                                .clipToBounds()
                                .pointerInput(binary) {
                                    detectTapGestures(
                                        onDoubleTap = {
                                            if (scale > 1.05f) {
                                                scale = 1f
                                                offset = Offset.Zero
                                            } else {
                                                scale = 2f
                                            }
                                        },
                                    )
                                }
                                .pointerInput(binary) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                        scale = nextScale
                                        offset = if (nextScale <= 1.01f) {
                                            Offset.Zero
                                        } else {
                                            Offset(
                                                x = (offset.x + pan.x).coerceIn(-600f, 600f),
                                                y = (offset.y + pan.y).coerceIn(-600f, 600f),
                                            )
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = binary.name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        translationX = offset.x
                                        translationY = offset.y
                                    },
                            )
                        }
                        ToneText(
                            text = "支持双指缩放查看细节，双击可快速还原。",
                            color = colors.inkMuted,
                            style = ToneTheme.typography.xs,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun NativePdfPreviewCard(
    binary: SpaceFileBinary,
    sizeLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val context = LocalContext.current
    val pageBgArgb = colors.bgSurface.toArgb()

    var session by remember(binary) { mutableStateOf<PdfPreviewSession?>(null) }
    var openFailed by remember(binary) { mutableStateOf(false) }
    var currentPage by remember(binary) { mutableIntStateOf(0) }
    var renderedPageBitmap by remember(binary) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(binary) {
        val opened = PdfPreviewSession.open(context.cacheDir, binary.bytes)
        session = opened
        openFailed = opened == null || opened.pageCount <= 0
        currentPage = 0
        onDispose {
            renderedPageBitmap = null
            opened?.close()
            session = null
        }
    }

    LaunchedEffect(session, currentPage, pageBgArgb) {
        val activeSession = session ?: return@LaunchedEffect
        if (activeSession.pageCount <= 0) return@LaunchedEffect
        val bitmap = withContext(Dispatchers.IO) {
            activeSession.renderPage(
                pageIndex = currentPage,
                backgroundArgb = pageBgArgb,
            )?.asImageBitmap()
        }
        renderedPageBitmap = bitmap
    }

    ToneCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToneBadge(label = "PDF 只读预览", tone = ToneSemanticTone.Neutral)
                val totalPages = session?.pageCount ?: 0
                if (totalPages > 0) {
                    ToneText(
                        text = "第 ${currentPage + 1} / $totalPages 页",
                        color = colors.inkMuted,
                        style = ToneTheme.typography.xs.tabularNums(),
                    )
                } else if (binary.sizeBytes > 0L) {
                    ToneText(
                        text = sizeLabel,
                        color = colors.inkFaint,
                        style = ToneTheme.typography.xs.tabularNums(),
                    )
                }
            }

            ToneDivider(subtle = true)

            when {
                openFailed -> {
                    ToneInlineBanner(
                        title = "无法打开此 PDF 文件",
                        message = "文件可能受密码保护或格式异常，请在桌面端打开查看。",
                        tone = ToneSemanticTone.Warning,
                    )
                }

                renderedPageBitmap != null -> {
                    val bitmap = renderedPageBitmap
                    if (bitmap != null) {
                        val ratio = (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat())
                            .coerceIn(0.45f, 2.0f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio)
                                .clip(ToneTheme.shapes.md)
                                .background(colors.bgSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = "${binary.name} 第 ${currentPage + 1} 页",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    val totalPages = session?.pageCount ?: 0
                    if (totalPages > 1) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToneButton(
                                label = "上一页",
                                onClick = { if (currentPage > 0) currentPage -= 1 },
                                variant = ToneButtonVariant.Secondary,
                                enabled = currentPage > 0,
                            )
                            ToneText(
                                text = "${currentPage + 1} / $totalPages",
                                color = colors.inkSecondary,
                                style = ToneTheme.typography.sm.tabularNums(),
                            )
                            ToneButton(
                                label = "下一页",
                                onClick = { if (currentPage + 1 < totalPages) currentPage += 1 },
                                variant = ToneButtonVariant.Secondary,
                                enabled = currentPage + 1 < totalPages,
                            )
                        }
                    }
                }
            }
        }
    }
}
