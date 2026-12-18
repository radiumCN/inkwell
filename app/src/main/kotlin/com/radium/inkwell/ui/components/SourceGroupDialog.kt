package com.radium.inkwell.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
internal fun SourceGroupDialog(onDismiss: () -> Unit, onAssign: (String) -> Unit) {
    var groupName by remember { mutableStateOf("") }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = "设置分组",
        confirmText = "确定",
        closeOnConfirm = true,
        onConfirm = {
            onDismiss()
            onAssign(groupName)
        },
        content = {
            CompactTextField(
                value = groupName,
                onValueChange = { groupName = it },
                placeholder = "分组名，留空则移出",
                onDone = LocalDialogConfirm.current,
            )
        },
    )
}
