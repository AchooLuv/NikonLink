package com.achooluv.nikonlink.cloud

import org.json.JSONException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal const val CLOUD_OFFLINE_MESSAGE =
    "无法获取云创滤镜：云创服务需要联网，使用相机 Wi-Fi 时请切换到可上网的 Wi-Fi 后重试。"
internal const val CLOUD_UNAVAILABLE_MESSAGE =
    "尼康云创服务暂时不可用，可能正在维护，请稍后重试。"
internal const val CLOUD_BAD_RESPONSE_MESSAGE = "云创服务返回异常，请稍后重试。"
internal const val CLOUD_UNKNOWN_MESSAGE = "云创滤镜加载失败，请稍后重试。"

/** A cloud response that was reachable but not usable (maintenance page, HTTP error, bad JSON). */
internal class CloudServiceException(message: String) : IOException(message)

/** Maps transport/server failures to short user-facing text; never expose raw exception messages. */
internal fun cloudErrorMessage(e: Throwable): String = when (e) {
    is CloudServiceException -> e.message ?: CLOUD_UNAVAILABLE_MESSAGE
    is UnknownHostException, is ConnectException, is SocketTimeoutException, is NoRouteToHostException ->
        CLOUD_OFFLINE_MESSAGE
    is IOException -> CLOUD_OFFLINE_MESSAGE
    is JSONException -> CLOUD_BAD_RESPONSE_MESSAGE
    else -> CLOUD_UNKNOWN_MESSAGE
}
