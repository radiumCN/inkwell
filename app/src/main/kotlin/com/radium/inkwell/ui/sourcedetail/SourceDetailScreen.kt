package com.radium.inkwell.ui.sourcedetail

import androidx.activity.compose.BackHandler
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.topBarScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppFormField
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingBlock
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.LoadingState
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.settingsPageColor
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SourceDetailScreen(
    sourceId: String,
    onBack: () -> Unit,
    viewModel: SourceDetailViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = rememberAppSnackbarHostState()
    val repair = state.repair
    var discardRepair by remember { mutableStateOf(false) }
    var showRule by rememberSaveable(sourceId) { mutableStateOf(false) }
    val navigateBack: () -> Unit = {
        when {
            repair == null -> onBack()
            repair.saving -> Unit
            repair.json != state.jsonText -> discardRepair = true
            else -> viewModel.closeRepair()
        }
    }
    BackHandler(repair != null, onBack = navigateBack)
    if (discardRepair) {
        AppAlertDialog(
            onDismissRequest = { discardRepair = false },
            title = "放弃修复草稿？",
            confirmText = "放弃",
            dismissText = "继续编辑",
            closeOnConfirm = true,
            onConfirm = {
                discardRepair = false
                viewModel.closeRepair()
            },
        )
    }

    CollectMessages(viewModel.messages, snackbar)
    val loginBrowser = state.loginBrowser
    if (loginBrowser != null) {
        SourceLoginBrowser(loginBrowser, snackbar, viewModel::closeLoginBrowser, viewModel::finishLoginBrowser)
        return
    }
    state.loginNotice?.let { notice ->
        AppAlertDialog(
            title = "来源提示",
            text = notice,
            confirmText = "知道了",
            dismissText = null,
            closeOnConfirm = true,
            onConfirm = viewModel::dismissLoginNotice,
            onDismissRequest = viewModel::dismissLoginNotice,
        )
    }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    val detailScroll = rememberScrollState()
    val scroll = if (repair == null) detailScroll else rememberScrollState()
    AppScaffold(
        avoidIme = true,
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        topBar = {
            AppTopBar(
                if (repair != null) "修复来源" else state.name.ifBlank { "来源详情" },
                topBarScroll,
                onBack = navigateBack,
                containerColor = pageColor,
            )
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) {
            LoadingState(Modifier.padding(padding))
            return@AppScaffold
        }
        if (state.missing) {
            EmptyState(
                icon = AppIcons.Report,
                title = "来源不存在",
                hint = "它可能已被删除",
                actionLabel = "返回",
                onAction = onBack,
                modifier = Modifier.padding(padding),
            )
            return@AppScaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                // 只让开两侧：顶栏高度垫在滚动内容开头（内容滚到毛玻璃顶栏下面），导航栏高度垫在末尾（见 AppScaffold）
                .padding(padding.horizontalOnly())
                .pageScroll()
                .verticalScroll(scroll, overscrollEffect = null)
                .padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + Dimens.gapXL),
        ) {
            if (repair != null) {
                SourceRepairForm(repair, viewModel)
                return@Column
            }
            if (state.hasLogin) {
                SectionHeader("来源登录")
                SettingGroup {
                    SettingBlock {
                        val form = state.loginForm
                        if (form == null) {
                            SecondaryButton(
                                text = "打开登录",
                                onClick = viewModel::openLogin,
                                enabled = !state.loginBusy,
                                loading = state.loginBusy,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            SourceLoginFields(form, state.loginBusy, viewModel::updateLoginField, viewModel::submitLogin)
                        }
                        state.loginDiagnostic?.let { diagnostic ->
                            Text(
                                diagnostic,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
            // 控件装进卡里（设置类页面的骨架）：输入框的底是卡上的那一档，直接铺在灰底上几乎看不出框
            SectionHeader("测试来源")
            SettingGroup {
                SettingBlock {
                    val focus = LocalFocusManager.current
                    val test: () -> Unit = {
                        focus.clearFocus()
                        viewModel.testSearchChain()
                    }
                    // 一键冒烟：源好不好，跑一遍搜索→详情→目录→正文最直观
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Dimens.gapM),
                    ) {
                        CompactTextField(
                            value = state.testKeyword,
                            onValueChange = viewModel::setTestKeyword,
                            placeholder = if (state.searchable) "测试关键词" else "书的网址",
                            onDone = test,
                            readOnly = state.testing,
                            modifier = Modifier.weight(1f).align(Alignment.CenterVertically),
                        )
                        AppTextButton(
                            text = if (state.testing) "测试中" else "测试",
                            onClick = test,
                            enabled = !state.testing,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                    if (state.testReport.isNotBlank()) {
                        Text(
                            state.testReport,
                            style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }

            val revision = state.revision
            SectionHeader("规则")
            SettingGroup {
                if (revision != null) {
                    SettingRow(
                        title = "修复来源",
                        subtitle = "原生 V1 · 修订 $revision",
                        onClick = if (state.testing) null else viewModel::openRepair,
                        position = SettingGroupPosition.First,
                    )
                }
                SettingRow(
                    title = if (showRule) "收起原始规则" else "查看原始规则",
                    onClick = { showRule = !showRule },
                    position = when {
                        revision == null && !showRule -> SettingGroupPosition.Alone
                        revision == null -> SettingGroupPosition.First
                        showRule -> SettingGroupPosition.Middle
                        else -> SettingGroupPosition.Last
                    },
                )
                if (showRule) SettingBlock {
                    // 只读展示：可选中复制，横向滚动避免长规则折行
                    SelectionContainer {
                        Text(
                            state.jsonText,
                            style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        )
                    }
                }
            }
            if (revision == null) SettingFootnote("规则只读。如需修改，请重新导入或新建来源。")
        }
    }
}

@Composable
private fun SourceRepairForm(state: SourceRepairUiState, viewModel: SourceDetailViewModel) {
    val editable = !state.testing && !state.saving
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    SectionHeader("编辑规则")
    SettingGroup {
        SettingBlock {
            AppFormField(
                value = state.json,
                onValueChange = viewModel::setRepairJson,
                label = "规则 JSON",
                singleLine = false,
                minLines = 8,
                maxLines = 12,
                enabled = editable,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                supportingText = "保留来源 ID。保存时会自动生成下一修订。",
            )
        }
    }
    SectionHeader("试读")
    SettingGroup {
        SettingBlock {
            AppFormField(
                value = state.sample,
                onValueChange = viewModel::setRepairSample,
                label = "试读样书",
                placeholder = "书的网址或搜索关键词",
                enabled = editable,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.gapM)) {
                SecondaryButton(
                    text = "试读草稿",
                    onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        viewModel.testRepair()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = editable && state.sample.isNotBlank(),
                    loading = state.testing,
                )
                PrimaryButton(
                    text = "保存修订",
                    onClick = viewModel::saveRepair,
                    modifier = Modifier.weight(1f),
                    enabled = editable && state.passed,
                    loading = state.saving,
                )
            }
            if (state.report.isNotBlank()) {
                SelectionContainer {
                    Text(state.report, style = MiuixTheme.textStyles.footnote1)
                }
            }
        }
    }
}
