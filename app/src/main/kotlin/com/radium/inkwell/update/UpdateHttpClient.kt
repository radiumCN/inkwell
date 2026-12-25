package com.radium.inkwell.update

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

/**
 * 只给 APK 字节下载使用的客户端。
 *
 * 下载器在慢响应时会发起多个 Range 请求。HTTP/2 会把它们复用到同一条
 * TCP 连接上，遇到单连接限速时收益有限。HTTP/1.1 允许 OkHttp 为并发的
 * Range 请求分别建立连接。更新元数据、反馈和其他 API 仍使用共享客户端。
 */
internal fun OkHttpClient.forUpdateDownload(): OkHttpClient =
    newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(Dispatcher().apply {
            maxRequests = 4
            maxRequestsPerHost = 4
        })
        .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
        .build()
