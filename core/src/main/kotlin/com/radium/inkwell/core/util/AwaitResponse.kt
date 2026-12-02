package com.radium.inkwell.core.util

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** 等待响应头时，协程取消会立即中断请求。收到响应后由调用方关闭。 */
internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            // 取消与恢复同时发生时，调用方拿不到响应，由这里释放连接。
            cont.resume(response) { _, undelivered, _ -> undelivered.close() }
        }
    })
}
