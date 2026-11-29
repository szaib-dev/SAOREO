package com.codetic.saoreo

import okhttp3.ResponseBody
import java.io.IOException

internal const val TOGETHER_JSON_LIMIT = 8L * 1024 * 1024

internal fun ResponseBody.readTogetherText(limit: Long = TOGETHER_JSON_LIMIT): String {
    if (contentLength() > limit) throw IOException("Together response exceeds the size limit")
    val input = source()
    if (input.request(limit + 1)) throw IOException("Together response exceeds the size limit")
    return input.readUtf8()
}
