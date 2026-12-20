package com.jiwenhui.audiencecounter

import okhttp3.HttpUrl

/** Builds the canonical HTTPS request URL used for OkHttp's secure WebSocket upgrade. */
internal object WebcastSocketUrl {
    fun build(host: String, params: Map<String, String>, signature: String): HttpUrl {
        require(host.isNotBlank()) { "WebSocket host is required" }
        require(signature.isNotBlank()) { "WebSocket signature is required" }
        val builder = HttpUrl.Builder()
            .scheme("https")
            .host(host)
            .addPathSegments("webcast/im/push/v2/")
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.addQueryParameter("signature", signature).build()
    }
}
