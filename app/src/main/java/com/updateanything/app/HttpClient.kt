package com.updateanything.app

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

object HttpClient {
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    data class ConditionalResponse(
        val body: String,
        val etag: String,
        val lastModified: String,
        val notModified: Boolean
    )

    fun fetchConditional(
        url: String,
        etag: String = "",
        lastModified: String = ""
    ): ConditionalResponse {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
        if (etag.isNotBlank()) reqBuilder.header("If-None-Match", etag)
        if (lastModified.isNotBlank()) reqBuilder.header("If-Modified-Since", lastModified)

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 304) {
                return ConditionalResponse(
                    body = "",
                    etag = resp.header("ETag").orEmpty().ifBlank { etag },
                    lastModified = resp.header("Last-Modified").orEmpty().ifBlank { lastModified },
                    notModified = true
                )
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            return ConditionalResponse(
                body = resp.body?.string().orEmpty(),
                etag = resp.header("ETag").orEmpty(),
                lastModified = resp.header("Last-Modified").orEmpty(),
                notModified = false
            )
        }
    }

    fun fetchText(url: String): String = fetchConditional(url).body

    fun probeContentLength(url: String): Long {
        val req = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", USER_AGENT)
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                resp.header("Content-Length")?.toLongOrNull() ?: -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }
}
