package com.radium.inkwell.ui.polls

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.radium.inkwell.data.repo.PollInvitation
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.radium.inkwell.ui.components.*
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

// A composed row may still be below the fold in About or in an outgoing navigation entry.
@Composable
internal fun Modifier.recordPollExposure(vm: ReaderPollViewModel, id: Long): Modifier {
    var inViewport by remember(id) { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, id, inViewport) {
        if (inViewport) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.shown(id) }
    }
    return onGloballyPositioned { inViewport = !it.boundsInWindow().isEmpty }
}

@Composable
internal fun ReaderPollToolbarButton(
    vm: ReaderPollViewModel, invite: PollInvitation, toolbarWidth: Int,
    explore: Boolean, rss: Boolean, progressText: String?,
) {
    val id = invite.poll?.id ?: return
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val title = measure.measure("书架", MiuixTheme.textStyles.title3).size.width
    val progress = progressText?.let { measure.measure(it, MiuixTheme.textStyles.footnote2).size.width } ?: 0
    val slots = 4 + (if (explore) 1 else 0) + (if (rss) 1 else 0)
    val buttonsAndPadding = with(density) {
        (Dimens.touchTarget * slots + Dimens.gapXS + TopAppBarDefaults.NavigationIconPadding +
            TopAppBarDefaults.ActionIconPadding).roundToPx()
    }
    val availableWidth = toolbarWidth - insets.getLeft(density, direction) - insets.getRight(density, direction)
    if (availableWidth < buttonsAndPadding + maxOf(title, progress)) return
    AppIconButton(
        onClick = { vm.open(id) },
        contentColor = if (invite.opened) Color.Unspecified else MiuixTheme.colorScheme.primary,
        modifier = Modifier.recordPollExposure(vm, id).semantics {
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
            Text("请选择一项", modifier = inset.padding(top = Dimens.gapXS),
                style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            SettingGroup(Modifier.selectableGroup()) {
                poll.options.forEach { item ->
                    val checked = vm.option == item.id
                    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.listItemMinHeight)
                        .selectable(checked, enabled = !vm.busy && !vm.pending, role = Role.RadioButton) { vm.option = item.id }
                        .padding(Dimens.gapL), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.label, Modifier.weight(1f), style = MiuixTheme.textStyles.body1)
                        RadioButton(checked, null, Modifier.clearAndSetSemantics {})
                    }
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
