package com.radium.inkwell.ui.polls

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.radium.inkwell.data.repo.PollInvitation
import com.radium.inkwell.ui.components.*
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.preference.RadioButtonLocation
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ReaderPollToolbarButton(
    vm: ReaderPollViewModel, invite: PollInvitation, toolbarWidth: Int,
    rss: Boolean, progressText: String?,
) {
    val id = invite.poll?.id ?: return
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val title = measure.measure("书架", MiuixTheme.textStyles.title3).size.width
    val progress = progressText?.let { measure.measure(it, MiuixTheme.textStyles.footnote2).size.width } ?: 0
    val slots = 4 + (if (rss) 1 else 0)
    val buttonsAndPadding = with(density) {
        (Dimens.touchTarget * slots + Dimens.gapXS + TopAppBarDefaults.NavigationIconPadding +
            TopAppBarDefaults.ActionIconPadding).roundToPx()
    }
    val availableWidth = toolbarWidth - insets.getLeft(density, direction) - insets.getRight(density, direction)
    if (availableWidth < buttonsAndPadding + maxOf(title, progress)) return
    AppIconButton(
        onClick = { vm.open(id) },
        contentColor = if (invite.opened) Color.Unspecified else MiuixTheme.colorScheme.primary,
        modifier = Modifier.semantics {
            if (!invite.opened) stateDescription = "有一项新投票"
        },
    ) {
        Icon(AppIcons.Poll, "读者投票", Modifier.size(Dimens.iconMd))
    }
}

@Composable
internal fun ReaderPollHost(vm: ReaderPollViewModel, visible: Boolean, snackbar: SnackbarHostState) {
    val owner = LocalLifecycleOwner.current
    val invitation by vm.invitation.collectAsStateWithLifecycle()
    LaunchedEffect(owner, visible, invitation.enabled) {
        if (visible && invitation.enabled) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.refreshWhileVisible()
        }
    }
    LifecycleResumeEffect(visible) {
        onPauseOrDispose { vm.leaveScreen() }
    }
    CollectMessages(vm.messages, snackbar)
    LaunchedEffect(owner, visible) {
        if (visible) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { invitation.unconfirmedNotice && !vm.busy && vm.panel == null }.collect { ready ->
                if (ready) vm.notifyUnconfirmedVote()
            }
        }
    }
    val poll = vm.panel ?: return
    if (!visible || !invitation.enabled) return
    var expanded by remember(poll.id) { mutableStateOf(vm.note.isNotEmpty()) }
    AppBottomSheet(onDismissRequest = vm::dismiss, title = "读者投票") {
        LaunchedEffect(vm.closeRequested) { if (vm.closeRequested) dismiss() }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val inset = Modifier.padding(horizontal = cardMargin())
            Text(poll.question, modifier = inset, style = MiuixTheme.textStyles.title3)
            val canSelect = !vm.busy && !vm.pending
            val selectionHint = if (vm.pending) "已保留本次选择" else "点选一项，提交前可更改"
            Text(selectionHint, modifier = inset.padding(top = Dimens.gapXS),
                style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            SettingGroup(Modifier.selectableGroup()) {
                poll.options.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = Dimens.listHorizontal))
                    val checked = vm.option == item.id
                    val select = { vm.option = item.id }
                    RadioButtonPreference(
                        title = item.label,
                        selected = checked,
                        onClick = select,
                        enabled = canSelect,
                        radioButtonLocation = RadioButtonLocation.End,
                        modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.listItemMinHeight)
                            .clearAndSetSemantics {
                                role = Role.RadioButton
                                contentDescription = item.label
                                selected = checked
                                if (canSelect) {
                                    onClick {
                                        select()
                                        true
                                    }
                                } else {
                                    disabled()
                                }
                            },
                    )
                }
            }
            if (poll.allowNote) {
                if (expanded) {
                    CompactTextArea(vm.note, { if (it.codePointCount(0, it.length) <= 120) vm.note = it },
                        placeholder = "补充原因（选填）", modifier = inset, readOnly = vm.pending || vm.busy)
                } else {
                    AppTextButton("补充原因（选填）", { expanded = true }, modifier = inset)
                }
            }
            if (vm.error.isNotEmpty()) Text(vm.error, modifier = inset, color = MiuixTheme.colorScheme.error,
                style = MiuixTheme.textStyles.footnote1)
            Row(inset.padding(vertical = Dimens.gapL), horizontalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
                SecondaryButton("跳过本次", vm::skip, Modifier.weight(1f), enabled = !vm.busy)
                PrimaryButton(if (vm.pending && !vm.busy) "重试提交" else "提交投票", vm::submit,
                    Modifier.weight(1f), enabled = vm.option != null, loading = vm.busy)
            }
        }
    }
}
