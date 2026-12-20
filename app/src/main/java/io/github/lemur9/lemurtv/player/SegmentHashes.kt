package io.github.lemur9.lemurtv.player

import okhttp3.*
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.HashingSource
import okio.buffer
import java.util.concurrent.ConcurrentHashMap

// Observe complete downloads without duplicating playback traffic or buffering media in RAM.
internal class SegmentHashes : Interceptor {
    @Volatile var active = false
    @Volatile var values = ConcurrentHashMap<HttpUrl,String>()
        private set
    fun reset() { values = ConcurrentHashMap() }

    override fun intercept(chain: Interceptor.Chain): Response {
        val map = values
        val request = chain.request()
        val response = chain.proceed(request)
        if (!active || response.code != 200 || map.size >= 4096) return response
        val body = response.body
        val length = body.contentLength()
        val hash = HashingSource.sha256(body.source())
        val stream = object : ForwardingSource(hash) {
            var total = 0L
            var complete = false
            override fun read(sink: Buffer, byteCount: Long): Long {
                val read = super.read(sink,byteCount)
                if (read > 0) total += read
                if (!complete && total > 0 && (total == length || (length < 0 && read == -1L))) {
                    complete = true
                    map[request.url] = hash.hash.hex()
                }
                return read
            }
        }
        return response.newBuilder().body(stream.buffer().asResponseBody(body.contentType(),length)).build()
    }
}
