package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImagePainter
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.BookCover
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.FloatingGlassBar
import com.radium.inkwell.ui.nav.CoverAnchor
import com.radium.inkwell.ui.nav.CoverSlot
import com.radium.inkwell.ui.nav.rememberCoverAnchor
import com.radium.inkwell.ui.reader.ReaderSpeech
import com.radium.inkwell.ui.reader.SpeechStatus
import com.radium.inkwell.ui.reader.description
import com.radium.inkwell.ui.reader.speechRateLabel
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ShelfSpeechPlayer(
    book: BookEntity,
    speech: ReaderSpeech,
    visible: Boolean,
    onOpen: (CoverAnchor) -> Unit,
    hiddenAnchor: CoverAnchor? = null,
) {
    val state by speech.state.collectAsStateWithLifecycle()
    val progress by speech.chapterProgress.collectAsStateWithLifecycle()
    val cover = rememberCoverAnchor(book.id, book.displayCoverPath, CoverSlot.Speech)
    val show = visible && state.active && state.status != SpeechStatus.COMPLETE
    FloatingGlassBar(visible = show) { contrast ->
        val scheme = MiuixTheme.colorScheme
        val summary = contrast.readable(scheme.onSurfaceVariantSummary)
        val accent = contrast.readable(scheme.primary)
        val playing = state.status == SpeechStatus.PLAYING
        val titleSize = with(LocalDensity.current) { MiuixTheme.textStyles.body2.fontSize.toDp() }
        val tight = maxWidth < Dimens.touchTarget * 2 + Dimens.barButton + titleSize * 7 + Dimens.gapXXL
        Row(
            Modifier.widthIn(max = Dimens.shelfSpeechPlayerMaxWidth).fillMaxWidth()
                .padding(start = if (tight) Dimens.gapXS else Dimens.gapM, end = Dimens.gapXS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppTextButton(
                modifier = Modifier.weight(1f).semantics { contentDescription = "返回阅读《${book.displayTitle}》" },
                enabled = show,
                contentPadding = PaddingValues(end = Dimens.gapXS),
                contentColor = contrast.readable(scheme.onSurface),
                onClick = {
                    speech.service?.let { service ->
                        service.savePlaybackCheckpoint()
                        onOpen(cover)
                    }
                },
            ) {
                BookCover(
                    title = book.displayTitle,
                    coverModel = book.displayCoverPath,
                    modifier = Modifier
                        .size(Dimens.barButton)
                        .graphicsLayer { alpha = if (hiddenAnchor === cover || cover.inFlight) 0f else 1f }
                        .clip(CircleShape)
                        .onGloballyPositioned { cover.coordinates = it },
                    placeholderChars = 1,
                    contentDescription = null,
                    shelfThumbnail = true,
                    onCoverResult = { state ->
                        cover.coverImage = (state as? AsyncImagePainter.State.Success)?.result?.image
                    },
                )
                Column(
                    modifier = Modifier.weight(1f).padding(start = if (tight) Dimens.gapXS else Dimens.gapS),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        book.displayTitle, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${state.description()} · ${state.rate.speechRateLabel()}",
                        style = MiuixTheme.textStyles.footnote1, color = summary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AppIconButton(
                modifier = Modifier.semantics {
                    progress?.let { stateDescription = "本章估算进度 ${(it * 100).roundToInt()}%" }
                },
                onClick = {
                    when (speech.state.value.status) {
                        SpeechStatus.PLAYING -> speech.service?.pause()
                        SpeechStatus.PAUSED -> speech.service?.play()
                        else -> Unit
                    }
                },
                enabled = show && (playing || state.status == SpeechStatus.PAUSED),
                contentColor = accent,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = progress ?: 0f,
                        size = Dimens.barButton,
                        strokeWidth = Dimens.strokeThick,
                        colors = ProgressIndicatorDefaults.progressIndicatorColors(
                            foregroundColor = accent,
                            backgroundColor = scheme.sliderBackground,
                        ),
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                    Icon(
                        if (playing) AppIcons.Pause else AppIcons.Play,
                        contentDescription = if (playing) "暂停朗读" else "继续朗读",
                        modifier = Modifier.size(Dimens.iconSm),
                    )
                }
            }
            AppIconButton(
                onClick = { speech.service?.finishPlayback() },
                enabled = show,
                contentColor = summary,
            ) {
                Icon(AppIcons.Close, contentDescription = "结束朗读", modifier = Modifier.size(Dimens.iconSm))
            }
        }
    }
}
