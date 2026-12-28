package com.rpve.oneclick

object UploadErrorPolicy {
    fun isRetryableHttp(code: Int): Boolean = code == 408 || code == 425 || code == 429 || code >= 500
}
