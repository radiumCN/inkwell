package com.radium.inkwell.ui.settings

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import com.radium.inkwell.R
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.theme.AppShapes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.squircle.squircleClip

@Composable
internal fun RewardCodeDialog(onDismiss: () -> Unit, onSave: () -> Unit) {
    val window = LocalWindowInfo.current.containerDpSize
    val size = Dimens.rewardCodeSize
    // 横屏把标题的空间让给整张码。两枚操作按钮各占半行，大字号时用短文案。
    val compact = window.width / LocalDensity.current.fontScale < Dimens.rewardCodeMinWidth
    AppAlertDialog(
        title = if (window.height < size * 2) null else "微信赞赏码",
        onDismissRequest = onDismiss,
        dismissText = "关闭",
        confirmText = if (compact) "保存" else "保存到相册",
        scrollable = false,
        closeOnConfirm = true,
        onConfirm = onSave,
    ) {
        Image(
            painter = painterResource(R.drawable.wechat_reward_code),
            contentDescription = "用微信扫一扫识别赞赏码",
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .sizeIn(maxWidth = size, maxHeight = size)
                .aspectRatio(1f)
                .squircleClip(AppShapes.radiusLarge),
        )
    }
}

/** 直接复制内置的白底 PNG，不把弹窗、主题色或屏幕缩放带入相册。 */
internal suspend fun saveRewardCodeToGallery(context: Context): Boolean = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Inkwell-微信赞赏码.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Inkwell")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    var pending: Uri? = null
    try {
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext false
        pending = uri
        // openRawResource 也能直接读取 drawable-nodpi 中的 PNG，展示与保存共用一份原图。
        @SuppressLint("ResourceType")
        val png = context.resources.openRawResource(R.drawable.wechat_reward_code)
        png.use { source ->
            checkNotNull(resolver.openOutputStream(uri)).use { target -> source.copyTo(target) }
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
        true
    } catch (e: Exception) {
        pending?.let { runCatching { resolver.delete(it, null, null) } }
        if (e is CancellationException) throw e
        false
    }
}
