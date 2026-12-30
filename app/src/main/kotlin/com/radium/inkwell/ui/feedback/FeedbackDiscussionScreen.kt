package com.radium.inkwell.ui.feedback

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import com.radium.inkwell.data.prefs.FeedbackReceipt
import com.radium.inkwell.data.repo.FeedbackComment
import com.radium.inkwell.data.repo.FeedbackLogUploadResult
import com.radium.inkwell.data.repo.FeedbackReplyResult
import com.radium.inkwell.data.repo.FeedbackRepository
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.AppSnackbarHostState
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.CompactTextArea
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.NO_BROWSER_MESSAGE
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingBlock
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupPosition
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.rememberExternalLinkOpener
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.topBarScroll
import com.radium.inkwell.util.RunLogRecorder
import com.radium.inkwell.util.LogSnapshotTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID

@Composable
internal fun FeedbackHistoryScreen(
    receipts: List<FeedbackReceipt>,
    onSelect: (FeedbackReceipt) -> Unit,
    onBack: () -> Unit,
) {
    FeedbackPage("反馈记录", onBack) { padding ->
        val largeText = LocalDensity.current.fontScale >= 1.3f
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding.horizontalOnly())
                .pageScroll(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + Dimens.gapS,
                bottom = padding.calculateBottomPadding() + Dimens.gapXL,
            ),
            overscrollEffect = null,
        ) {
            if (receipts.isEmpty()) {
                item { SettingFootnote("暂无本机反馈记录。新的反馈提交成功后会显示在这里。") }
            } else {
                itemsIndexed(receipts, key = { _, receipt -> receipt.url }) { index, receipt ->
                    val number: @Composable () -> Unit = {
                        Text("#${receipt.issue}", style = ContentListDefaults.supportingStyle)
                    }
                    ContentListItem(
                        onClick = { onSelect(receipt) },
                        modifier = Modifier.groupedCardItem(index, receipts.size),
                        supportingContent = if (largeText) number else null,
                        trailingContent = if (largeText) null else number,
                    ) {
                        Text(receipt.title, style = ContentListDefaults.titleStyle)
                    }
                }
            }
        }
    }
}

private val commentTimeFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")

internal fun feedbackCommentTime(raw: String, zone: ZoneId): String? {
    if (raw.isBlank()) return null
    return try {
        commentTimeFormat.format(Instant.parse(raw).atZone(zone))
    } catch (_: DateTimeParseException) {
        raw
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedbackDiscussionScreen(
    receipt: FeedbackReceipt,
    repo: FeedbackRepository,
    recorder: RunLogRecorder,
    onBack: () -> Unit,
) {
    var status by remember(receipt.url) { mutableStateOf<String?>(null) }
    var comments by remember(receipt.url) { mutableStateOf(emptyList<FeedbackComment>()) }
    var nextCursor by remember(receipt.url) { mutableStateOf<String?>(null) }
    var loading by remember(receipt.url) { mutableStateOf(true) }
    var loadFailed by remember(receipt.url) { mutableStateOf(false) }
    var sending by remember(receipt.url) { mutableStateOf(false) }
    var draft by rememberSaveable(receipt.url) { mutableStateOf("") }
    var attachments by remember(receipt.url) { mutableStateOf(emptyList<FeedbackAttachment>()) }
    var readingAttachments by remember(receipt.url) { mutableStateOf(false) }
    var replyRequestId by rememberSaveable(receipt.url) { mutableStateOf<String?>(null) }
    var confirmLogUpload by rememberSaveable(receipt.url) { mutableStateOf(false) }
    var uploadingLogs by remember(receipt.url) { mutableStateOf(false) }
    var logUploadId by rememberSaveable(receipt.url) { mutableStateOf<String?>(null) }
    val replyAttempts = remember(receipt.url) { FeedbackAttempts("reply") }
    val logAttempts = remember(receipt.url) { FeedbackAttempts("append") }
    val hasReplyToken = !receipt.replyToken.isNullOrBlank()
    val discussionBusy = loading || sending || uploadingLogs || readingAttachments
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val messages = remember { MessageBus() }
    val snackbar = rememberAppSnackbarHostState()
    val links = rememberExternalLinkOpener { messages.emit(NO_BROWSER_MESSAGE) }
    CollectMessages(messages, snackbar)

    val pickAttachments = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty() || sending || readingAttachments) return@rememberLauncherForActivityResult
        readingAttachments = true
        scope.launch {
            try {
                val selected = context.addFeedbackAttachments(attachments, uris, reply = true)
                if (selected != attachments) {
                    attachments = selected
                    replyRequestId = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: TooManyFeedbackFiles) {
                messages.emit("最多添加 $MAX_FEEDBACK_FILES 个附件")
            } catch (_: FeedbackFilesTooLarge) {
                messages.emit("附件合计最多 $MAX_FEEDBACK_FILE_MIB MiB")
            } catch (_: Exception) {
                messages.emit("无法读取所选附件，请重新选择")
            } finally {
                readingAttachments = false
            }
        }
    }

    var editorFocused by remember { mutableStateOf(false) }
    val composer = remember { BringIntoViewRequester() }
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val density = LocalDensity.current
    val keyboardOpen = ime.getBottom(density) > 0
    LaunchedEffect(editorFocused, keyboardOpen, attachments.size) {
        if (editorFocused && keyboardOpen) {
            snapshotFlow {
                val bottom = ime.getBottom(density)
                bottom > 0 && bottom >= imeTarget.getBottom(density)
            }.first { it }
            withFrameNanos { }
            composer.bringIntoView()
        }
    }

    fun sendReply() {
        val body = draft.trim()
        val files = attachments
        if (sending || discussionBusy || (body.isEmpty() && files.isEmpty()) || body.length > FeedbackRepository.MAX_CONTENT_LENGTH) return
        sending = true
        val requestId = if (files.isEmpty()) null else replyRequestId ?: UUID.randomUUID().toString().also { replyRequestId = it }
        scope.launch {
            var archive: File? = null
            val trace = replyAttempts.begin(requestId, files.size)
            try {
                if (files.isNotEmpty()) withContext(Dispatchers.IO) {
                    archive = trace.archiveStep("pack") { context.packFeedbackAttachments(files) }
                }
                trace.stage = "reply"
                val result = repo.reply(receipt, body, archive, requestId)
                trace.outcome = result.diagnosticOutcome()
                when (result) {
                    is FeedbackReplyResult.Sent -> {
                        comments = (comments + result.comment).distinctBy { it.id }
                        draft = ""
                        attachments = emptyList()
                        replyRequestId = null
                        focusManager.clearFocus()
                    }
                    FeedbackReplyResult.Forbidden -> messages.emit("反馈凭证已失效，无法发送回复")
                    FeedbackReplyResult.InvalidAttachment -> messages.emit("服务端无法接收附件，请检查后重试")
                    FeedbackReplyResult.AttachmentTooLarge -> messages.emit("附件合计最多 $MAX_FEEDBACK_FILE_MIB MiB")
                    FeedbackReplyResult.RateLimited -> messages.emit("回复过于频繁，请稍后再试")
                    FeedbackReplyResult.Unconfirmed -> messages.emit("回复未确认，请刷新讨论后再试")
                }
            } catch (e: CancellationException) {
                trace.outcome = "cancelled"
                throw e
            } catch (e: FeedbackFilesTooLarge) {
                trace.fail(feedbackFailure(e))
                messages.emit("附件合计最多 $MAX_FEEDBACK_FILE_MIB MiB")
            } catch (e: Exception) {
                trace.fail(feedbackFailure(e))
                messages.emit("无法读取附件，请移除后重新选择")
            } finally {
                trace.finish()
                archive?.delete()
                sending = false
            }
        }
    }

    suspend fun load(cursor: String? = null) {
        loading = true
        loadFailed = false
        try {
            val result = repo.discussion(receipt, cursor)
            if (result == null) {
                loadFailed = true
            } else {
                status = result.status?.label
                comments = (if (cursor == null) result.comments else comments + result.comments).distinctBy { it.id }
                nextCursor = result.nextCursor
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(receipt.url) { load() }

    FeedbackPage("处理进展", onBack, snackbar, avoidIme = true) { padding ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding.horizontalOnly())
                .pageScroll(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + Dimens.gapXL,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapS),
            overscrollEffect = null,
        ) {
            item {
                SectionHeader(receipt.title, trailing = {
                    AppTextButton("刷新", enabled = !discussionBusy, onClick = { scope.launch { load() } })
                })
                val rowCount = if (hasReplyToken) 3 else 2
                SettingGroup {
                    SettingRow(
                        title = "公开状态",
                        value = status ?: if (loading) "正在查询" else "暂时无法读取",
                        position = groupPosition(0, rowCount),
                    )
                    SettingRow(
                        title = "在 GitHub 查看讨论",
                        position = groupPosition(1, rowCount),
                        onClick = { links.open(receipt.url) },
                    )
                    if (hasReplyToken) {
                        SettingRow(
                            title = "追加应用日志",
                            value = if (uploadingLogs) "正在上传…" else null,
                            position = groupPosition(2, rowCount),
                            onClick = if (discussionBusy) null else ({ confirmLogUpload = true }),
                        )
                    }
                }
                SectionHeader("讨论")
            }
            items(comments, key = { it.id }) { comment ->
                SettingGroup {
                    SettingBlock {
                        Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                            val time = remember(comment.createdAt) {
                                feedbackCommentTime(comment.createdAt, ZoneId.systemDefault())
                            }
                            Text(
                                listOfNotNull(comment.authorLabel, time).joinToString(" · "),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            SelectionContainer {
                                Text(comment.message, style = MiuixTheme.textStyles.body1)
                            }
                        }
                    }
                }
            }
            if (loading || loadFailed || comments.isEmpty()) {
                item {
                    SettingFootnote(
                        when {
                            loading -> "正在加载讨论…"
                            loadFailed -> "暂时无法加载讨论，请稍后刷新。"
                            else -> "暂无讨论。"
                        },
                    )
                }
            }
            nextCursor?.let { cursor ->
                item {
                    SecondaryButton(
                        text = "加载更多",
                        enabled = !discussionBusy,
                        onClick = { scope.launch { load(cursor) } },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = cardMargin()),
                    )
                }
            }
            item {
                if (!hasReplyToken) {
                    SettingFootnote("这条反馈没有应用内回复凭证，可在 GitHub 讨论中回复。")
                } else {
                    Column(Modifier.bringIntoViewRequester(composer).padding(bottom = Dimens.gapS)) {
                        SectionHeader("回复")
                        SettingGroup {
                            SettingBlock {
                                CompactTextArea(
                                    value = draft,
                                    onValueChange = {
                                        draft = it
                                        replyRequestId = null
                                    },
                                    placeholder = "补充复现步骤或回复开发者",
                                    isError = draft.length > FeedbackRepository.MAX_CONTENT_LENGTH,
                                    readOnly = sending,
                                    minHeight = Dimens.replyTextAreaMinHeight,
                                    maxLines = 4,
                                    onFocusChange = { editorFocused = it },
                                )
                            }
                            ReplyAttachmentRows(
                                attachments = attachments,
                                canEdit = !discussionBusy,
                                reading = readingAttachments,
                                onAdd = { pickAttachments.launch(arrayOf("*/*")) },
                                onRemove = { attachment ->
                                    attachments = attachments - attachment
                                    replyRequestId = null
                                },
                            )
                        }
                        SettingFootnote(
                            "最多 $MAX_FEEDBACK_FILES 个，合计不超过 $MAX_FEEDBACK_FILE_MIB MiB。正文公开，附件仅供开发者排查，保存 30 天。",
                        )
                        PrimaryButton(
                            text = "发送回复",
                            enabled = !discussionBusy && (draft.isNotBlank() || attachments.isNotEmpty()) &&
                                draft.length <= FeedbackRepository.MAX_CONTENT_LENGTH,
                            loading = sending,
                            onClick = ::sendReply,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = cardMargin()),
                        )
                    }
                }
            }
        }
    }

    if (hasReplyToken && confirmLogUpload) {
        AppAlertDialog(
            onDismissRequest = { confirmLogUpload = false },
            title = "追加应用日志？",
            text = "将上传最近的操作记录和可获取的系统日志。日志经过基础脱敏，可能仍包含书名等信息。" +
                "仅供开发者排查，私下保存 30 天。",
            confirmText = "上传日志",
            closeOnConfirm = true,
            onConfirm = {
                confirmLogUpload = false
                uploadingLogs = true
                val uploadId = logUploadId ?: UUID.randomUUID().toString().also { logUploadId = it }
                scope.launch {
                    var logs: File? = null
                    val trace = logAttempts.begin(uploadId)
                    try {
                        val archive = withContext(Dispatchers.IO) {
                            trace.archiveStep("collect") { recorder.exportForFeedback() }.also { logs = it }
                        }
                        trace.stage = "upload"
                        val result = repo.appendLogs(receipt, uploadId, archive)
                        trace.outcome = result.name.lowercase()
                        if (result == FeedbackLogUploadResult.SUCCESS) {
                            logUploadId = null
                            load()
                        }
                        messages.emit(when (result) {
                            FeedbackLogUploadResult.SUCCESS -> "应用日志已追加"
                            FeedbackLogUploadResult.FORBIDDEN -> "反馈凭证已失效，无法追加日志"
                            FeedbackLogUploadResult.TOO_LARGE -> "应用日志超过上传大小限制"
                            FeedbackLogUploadResult.RATE_LIMITED -> "日志上传过于频繁，请稍后再试"
                            FeedbackLogUploadResult.UNCONFIRMED -> "日志上传未确认，请稍后重试"
                        })
                    } catch (e: CancellationException) {
                        trace.outcome = "cancelled"
                        throw e
                    } catch (e: Exception) {
                        val timeout = e is LogSnapshotTimeout
                        trace.fail(feedbackFailure(e))
                        trace.outcome = when {
                            timeout -> "timeout"
                            logs == null -> "export_failed"
                            else -> "upload_failed"
                        }
                        messages.emit(if (timeout) "应用日志收集超时，请重试" else "应用日志追加失败，请重试")
                    } finally {
                        trace.finish()
                        logs?.delete()
                        uploadingLogs = false
                    }
                }
            },
        )
    }
}

@Composable
private fun ReplyAttachmentRows(
    attachments: List<FeedbackAttachment>,
    canEdit: Boolean,
    reading: Boolean,
    onAdd: () -> Unit,
    onRemove: (FeedbackAttachment) -> Unit,
) {
    val context = LocalContext.current
    val canAdd = canEdit && attachments.size < MAX_FEEDBACK_FILES
    val colors = MiuixTheme.colorScheme
    val addColor = if (canAdd) colors.primary else colors.onSurfaceVariantSummary
    ContentListItem(
        onClick = onAdd,
        enabled = canAdd,
        leadingContent = { Icon(AppIcons.Add, null, Modifier.size(Dimens.iconMd), tint = addColor) },
        trailingContent = { Text("${attachments.size} / $MAX_FEEDBACK_FILES", style = ContentListDefaults.supportingStyle) },
        contentPadding = ContentListDefaults.MediaPadding,
    ) {
        Text(if (reading) "正在读取附件" else "添加图片或文件", style = ContentListDefaults.titleStyle, color = addColor)
    }
    attachments.forEachIndexed { index, attachment ->
        SettingRow(
            title = attachment.name,
            subtitle = attachment.sizeBytes?.let { Formatter.formatShortFileSize(context, it) },
            icon = AppIcons.Folder,
            trailing = {
                AppIconButton(onClick = { onRemove(attachment) }, enabled = canEdit) {
                    Icon(AppIcons.Close, "移除 ${attachment.name}", Modifier.size(Dimens.iconSm))
                }
            },
            position = groupPosition(index + 1, attachments.size + 1),
        )
    }
}

@Composable
private fun FeedbackPage(
    title: String,
    onBack: () -> Unit,
    snackbar: AppSnackbarHostState? = null,
    avoidIme: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        avoidIme = avoidIme,
        topBar = {
            AppTopBar(title, topBarScroll, onBack = onBack, containerColor = pageColor)
        },
        snackbarHost = { if (snackbar != null) AppSnackbarHost(snackbar) },
        content = content,
    )
}
