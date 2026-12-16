package com.songguomusic.app.visual.emily

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Same single HTTP read as the original observer, with optional server-validated receipts. */
internal class VerifiedAnalysisMediaGateway(
    private val client: OkHttpClient,
    private val store: VerifiedAnalysisMediaStore,
    private val register: (Call) -> Unit,
    private val unregister: (Call) -> Unit,
) {
    sealed interface Result {
        data class Binary(val input: InputStream, val mime: String, val bytes: Long?, val status: Int, val policy: String) : Result
        data class Proof(val value: VerifiedAnalysisMediaStore.Proof) : Result
    }
    fun read(
        url: String,
        key: String?,
        owner: Long,
        forceFull: Boolean,
        current: () -> Boolean,
        headers: Map<String, String> = emptyMap(),
    ): Result {
        if (!current()) throw IOException("Stale visual resource")
        val candidate = if (!forceFull && key != null) store.candidate(key) else null
        val request = Request.Builder().url(url).get().apply {
            headers.forEach { (name, value) -> header(name, value) }
            candidate?.let { header("If-None-Match", it.etag) }
        }.build()
        val call = client.newCall(request)
        register(call)
        try {
            if (!current()) throw IOException("Stale visual resource")
            val reply = call.execute()
            if (!current()) { reply.close(); throw IOException("Stale visual resource") }
            // BridgeInterceptor restores the user's request on the outer response. The
            // network receipt includes CookieJar/authenticator/encoding/header changes.
            val identity = reply.networkResponse?.request?.let(::requestIdentity)
            val responseEtags = reply.headers.values("ETag")
            val etag = responseEtags.singleOrNull()
            val cacheControl = reply.headers.values("Cache-Control").joinToString(",")
            val vary = reply.headers.values("Vary").joinToString(",")
            if (reply.code == 304) {
                val proof = candidate?.takeIf {
                    identity != null && it.requestIdentity == identity && (responseEtags.isEmpty() || etag == it.etag) &&
                        VerifiedAnalysisMediaStore.permits(it.etag, cacheControl, vary)
                }?.let { if (current()) store.proof(it, owner) else null }
                reply.close(); unregister(call)
                if (proof != null && current()) return Result.Proof(proof)
                if (key != null) store.discard(key)
                // Missing/expired/pinned files or a malformed 304 cannot impersonate an audio body.
                if (candidate != null && !forceFull && current()) return read(url, key, owner, true, current, headers)
                throw IOException("Unverified visual response")
            }
            val body = reply.body
            if (!reply.isSuccessful || body.contentLength() > 256L * 1024 * 1024) {
                if (key != null) store.discard(key)
                val code = reply.code
                val bytes = body.contentLength()
                reply.close(); throw IOException("Unavailable visual response (code=$code, bytes=$bytes)")
            }
            val size = body.contentLength().takeIf { it >= 0 }
            val upstreamMime = body.contentType()?.toString()?.substringBefore(';') ?: "application/octet-stream"
            // Only the native 304 branch may mint this local receipt type.
            val mime = if (upstreamMime.equals("application/vnd.song.analysis-proof+json", true))
                "application/octet-stream" else upstreamMime
            val raw = body.byteStream()
            val retainable = identity != null && reply.code == 200 && reply.header("Content-Range") == null &&
                VerifiedAnalysisMediaStore.permits(etag, cacheControl, vary)
            if (key != null && !retainable) store.discard(key)
            val retained = if (key != null && retainable) {
                store.tee(raw, key, etag!!, identity!!, mime, size, current)
            } else raw
            val input = object : FilterInputStream(retained) {
                private var closed = false
                override fun close() {
                    if (closed) return
                    closed = true
                    try { super.close() } finally { reply.close(); unregister(call) }
                }
            }
            if (!current()) { input.close(); throw IOException("Stale visual resource") }
            val policy = when {
                key == null -> "unverified-scope"
                identity == null -> "no-network-receipt"
                size != null && size > 32L * 1024 * 1024 -> "over-retention-limit"
                !VerifiedAnalysisMediaStore.permits(etag, cacheControl, vary) -> "weak-or-uncacheable-response"
                else -> "strong-validator-candidate"
            }
            return Result.Binary(input, mime, size, reply.code, policy)
        } catch (error: Exception) { call.cancel(); unregister(call); throw error }
    }
    private fun requestIdentity(request: Request): String = VerifiedAnalysisMediaStore.hash(buildString {
        append(request.method).append('\n').append(request.url).append('\n')
        request.headers.names().filterNot { it.equals("If-None-Match", true) || it.equals("If-Modified-Since", true) }
            .sortedBy { it.lowercase() }.forEach { name ->
                append(name.lowercase()).append(':').append(request.headers.values(name).joinToString("\u0000")).append('\n')
            }
    })
}
