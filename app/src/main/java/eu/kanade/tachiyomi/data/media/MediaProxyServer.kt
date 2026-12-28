package eu.kanade.tachiyomi.data.media

import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

// AM (MEDIA_PROXY_SERVER) -->
/**
 * A loopback HTTP server that media requests are routed through, so the app owns
 * the byte stream instead of handing a remote URL straight to a consumer that
 * fetches it on its own.
 *
 * This exists because downloads and playback share no transport: ffmpeg opens its
 * own connections in native code and mpv demuxes its own, which leaves nothing in
 * between to rank them. ffmpeg's `-readrate` is the only lever available on that
 * side and it is fixed for the life of a session - a download that started while
 * nothing was playing keeps its uncapped rate no matter what happens afterwards.
 * With the fetch happening here, the rate is re-read per chunk, so a download
 * yields the moment playback starts and takes the bandwidth back the moment it
 * stops.
 *
 * Deliberately scoped to the transport only. Caching the bytes that pass through -
 * which is what makes watch-while-downloading a single fetch, and what temporary
 * media retention would be built on - belongs on top of this, not inside it.
 *
 * Fails open: if the server cannot start, [proxyUrlFor] returns null and the
 * caller uses the upstream URL directly, which is exactly today's behaviour.
 */
object MediaProxyServer {

    /**
     * AM (A_A_ONE_RULE_FOR_WHICH_ONE): the frame height a master is narrowed
     * against, or null for Adaptive, which takes the best variant there is.
     *
     * Nothing in this package reaches for a preference, so this is set rather
     * than read - from the one place that reads the quality preference to pick
     * a rendition, since a master's variants are that same pick one level down.
     * Volatile because the narrowing runs on a connection thread.
     */
    @Volatile
    var qualityTargetHeight: Int? = null

    private data class Upstream(
        val url: String,
        val headers: Headers,
        val cacheKey: String?,
        // AM (THROTTLE_DOWNLOADS_ONLY) -->
        // Which consumer registered this. The throttle exists to rank a download
        // below playback, so it must only ever slow a download: once the player
        // started reading through this same server it was being throttled by its
        // own starvation signal - 64 KB/s to the thing that was starving, which is
        // the exact opposite of the intent.
        val throttled: Boolean,
        // <-- AM (THROTTLE_DOWNLOADS_ONLY)
    )

    private val upstreams = ConcurrentHashMap<String, Upstream>()

    // AM (RELEASE_PREVIOUS_REGISTRATION) -->
    /** owner -> its current registration key, so re-registering replaces rather than adds. */
    private val owners = ConcurrentHashMap<String, String>()
    // <-- AM (RELEASE_PREVIOUS_REGISTRATION)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var serverSocket: ServerSocket? = null
    private var client: OkHttpClient? = null
    private var baseClient: OkHttpClient? = null

    @Volatile
    private var mediaCache: MediaCache? = null

    /**
     * Registers [url] and returns a loopback URL serving it, or null if the server
     * could not be started. [release] the returned key when the consumer is done.
     */
    @Synchronized
    fun proxyUrlFor(
        url: String,
        headers: Headers,
        httpClient: OkHttpClient,
        // AM (MEDIA_CACHE) -->
        // Identifies the CONTENT, not this registration: two consumers of the same
        // episode at the same quality pass the same cacheKey and share bytes, even
        // though each gets its own loopback URL. Null opts out of caching.
        cacheKey: String? = null,
        // <-- AM (MEDIA_CACHE)
        // AM (THROTTLE_DOWNLOADS_ONLY) -->
        /** True for a download, false for playback. Only downloads are rate-limited. */
        throttled: Boolean = false,
        // <-- AM (THROTTLE_DOWNLOADS_ONLY)
        // AM (RELEASE_PREVIOUS_REGISTRATION) -->
        /**
         * Identifies the consumer, so its previous registration can be dropped.
         *
         * The player never releases its registrations by design - mpv reopens the
         * URL itself on seeks and reconnects, so the mapping has to outlive any
         * single request. But it registers afresh on every setVideo(): each
         * episode, each quality switch, each reload. Without an owner those
         * entries accumulated for the life of the process, every one of them a
         * live URL and header set kept alive for a file nobody will ask for again.
         */
        owner: String? = null,
        // <-- AM (RELEASE_PREVIOUS_REGISTRATION)
    ): Pair<String, String>? {
        val port = ensureStarted(httpClient) ?: return null
        val key = UUID.randomUUID().toString().replace("-", "")
        // AM (RELEASE_PREVIOUS_REGISTRATION) -->
        if (owner != null) {
            owners.put(owner, key)?.let { upstreams.remove(it) }
        }
        // <-- AM (RELEASE_PREVIOUS_REGISTRATION)
        upstreams[key] = Upstream(url, headers, cacheKey, throttled)
        // AM (PRELOAD_PLAYLISTS): something is being played now, so nothing
        // speculative should still be holding a connection.
        if (!throttled) cancelWarms()
        // AM (PROXY_RELATIVE_PATHS) -->
        // The URL keeps the upstream's own filename as its last path segment, so a
        // consumer resolving a relative reference from it lands on
        // /media/<key>/<that reference> - see serve().
        return key to "http://127.0.0.1:$port/media/$key/${url.fileName()}"
        // <-- AM (PROXY_RELATIVE_PATHS)
    }

    // AM (PROXY_RELATIVE_PATHS) -->
    /** The last path segment of a URL, with any query and fragment dropped. */
    private fun String.fileName(): String =
        substringBefore('?').substringBefore('#').substringAfterLast('/').ifEmpty { "index" }

    /**
     * This upstream's neighbour at [relative], or null if it does not resolve.
     *
     * Inherits the headers (a CDN that needs a Referer for the manifest needs it
     * for the segments too) and the throttle, and gets its own cache entry keyed
     * off the parent's - each segment is a contiguous resource, so everything the
     * cache does for a whole file works for one segment unchanged.
     */
    private fun Upstream.resolveSibling(relative: String): Upstream? {
        val absolute = url.toHttpUrlOrNull()?.resolve(relative)?.toString() ?: return null
        return copy(
            url = absolute,
            cacheKey = cacheKey?.let { "$it-s${relative.hashCode().toUInt()}" },
        )
    }
    // <-- AM (PROXY_RELATIVE_PATHS)

    // AM (MEDIA_CACHE) -->
    fun attachCache(cache: MediaCache) {
        mediaCache = cache
    }

    /** The cache key for an episode at a given quality - see [proxyUrlFor]. */
    fun cacheKeyFor(episodeId: Long?, quality: String): String? {
        if (episodeId == null) return null
        val safeQuality = quality.filter { it.isLetterOrDigit() }.take(MAX_QUALITY_KEY_LENGTH)
        return "ep$episodeId-$safeQuality"
    }
    // <-- AM (MEDIA_CACHE)

    fun release(key: String) {
        upstreams.remove(key)
    }

    // AM (A_REGISTERED_ENTRY_IS_IN_USE) -->
    /**
     * Whether a live registration reads the cache entry [cacheKey] - its own
     * key, or one of the segments a playlist registration derives from it.
     */
    fun isRegistered(cacheKey: String): Boolean = upstreams.values.any { upstream ->
        val key = upstream.cacheKey ?: return@any false
        cacheKey == key || cacheKey.startsWith("$key-s")
    }
    // <-- AM (A_REGISTERED_ENTRY_IS_IN_USE)

    /** Drops a consumer's live mapping only after its player can no longer reopen it. */
    @Synchronized
    fun releaseOwner(owner: String) {
        owners.remove(owner)?.let { upstreams.remove(it) }
    }
    /**
     * The shared client with its call timeout removed.
     *
     * NetworkHelper sets callTimeout(2 minutes) - an absolute ceiling on the whole
     * call including the body, which is right for the API requests it was tuned for
     * and wrong for a media transfer that legitimately runs for tens of minutes.
     * With it in place OkHttp aborted the response mid-body at the two-minute mark,
     * this server closed the connection cleanly, and ffmpeg read that as a normal
     * end of file - producing a truncated download that reported success.
     *
     * readTimeout stays and is raised: a transfer should fail on inactivity, which
     * is what a dead connection actually looks like, not on elapsed time.
     */
    private fun untimedClient(httpClient: OkHttpClient): OkHttpClient {
        client?.takeIf { baseClient === httpClient }?.let { return it }
        baseClient = httpClient
        return httpClient.newBuilder()
            .callTimeout(Duration.ZERO)
            .readTimeout(UPSTREAM_READ_TIMEOUT)
            .build()
            .also { client = it }
    }

    @Synchronized
    private fun ensureStarted(httpClient: OkHttpClient): Int? {
        untimedClient(httpClient)
        serverSocket?.takeIf { !it.isClosed }?.let { return it.localPort }

        return try {
            val socket = ServerSocket(0, BACKLOG, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            scope.launch { acceptLoop(socket) }
            logcat(LogPriority.INFO) { "MEDIA_PROXY_SERVER listening on ${socket.localPort}" }
            socket.localPort
        } catch (e: IOException) {
            logcat(LogPriority.ERROR, e) { "MEDIA_PROXY_SERVER failed to start" }
            serverSocket = null
            null
        }
    }

    private suspend fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val connection = try {
                socket.accept()
            } catch (e: IOException) {
                if (socket.isClosed) return
                logcat(LogPriority.WARN, e) { "MEDIA_PROXY_SERVER accept failed" }
                continue
            }
            scope.launch { serve(connection) }
        }
    }

    private class TruncatedUpstreamException(written: Long, expected: Long) :
        IOException("Upstream ended after $written of $expected bytes")

    private fun serve(connection: Socket) {
        connection.use { socket ->
            try {
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val input = socket.getInputStream()
                val output = socket.getOutputStream()

                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return respondError(output, 400)
                val method = parts[0]
                val path = parts[1]

                var range: String? = null
                while (true) {
                    val header = readLine(input) ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("Range:", ignoreCase = true)) {
                        range = header.substringAfter(':').trim()
                    }
                }

                // AM (PROXY_RELATIVE_PATHS) -->
                // The path is /media/<key>/<relative path>, and everything after
                // the key is resolved against the upstream URL rather than looked
                // up. A manifest (DASH .mpd, HLS .m3u8) is a text index whose
                // entries are RELATIVE, and a consumer resolves them against the
                // URL it fetched the manifest from - which is this server. Served
                // under a bare key those became paths with no registration, so
                // every segment 404'd and playback sat there loading forever
                // ("dash: Failed to open an initialization section").
                //
                // Resolving instead of parsing is what makes this work for both
                // formats and needs no manifest support at all: DASH
                // SegmentTemplate URLs are generated at playback time from
                // $Number$/$Time$ placeholders and cannot be enumerated up front,
                // so any scheme that rewrites a manifest's contents can only ever
                // cover the formats it knows how to parse. This covers whatever
                // the consumer asks for.
                val trimmed = path.trimStart('/').removePrefix("media/")
                val key = trimmed.substringBefore('/')
                val relative = trimmed.substringAfter('/', "")
                val parent = upstreams[key] ?: return respondError(output, 404)
                val httpClient = client ?: return respondError(output, 503)

                // The manifest itself is served under its own name so relative
                // resolution has a sibling to work from; anything else is a
                // resource beside it.
                val upstream = if (relative.isEmpty() || relative == parent.url.fileName()) {
                    parent
                } else {
                    parent.resolveSibling(relative) ?: return respondError(output, 404)
                }
                // <-- AM (PROXY_RELATIVE_PATHS)

                // AM (MEDIA_CACHE) -->
                val cache = mediaCache
                // AM (HLS_SERVE_ONE_VARIANT) -->
                // A playlist is a text index, not media. serveCached() frames a
                // byte range of a known total length and never passes through
                // forward(), so a cached manifest would be served unfiltered -
                // and sharing the bytes of a text file between a player and a
                // download buys nothing in the first place.
                val entry = upstream.cacheKey
                    ?.takeUnless { looksLikePlaylist(upstream.url, null) }
                    ?.let { cache?.entryFor(it) }
                // <-- AM (HLS_SERVE_ONE_VARIANT)
                // AM (PRELOAD_PLAYLISTS) -->
                // Playback leads: a warm still filling this entry stands down so
                // the two are never pulling the same bytes at once.
                upstream.cacheKey?.let { warmingKeys.remove(it) }
                val cachedPlaylist = if (range == null || range.trim().equals("bytes=0-", true)) {
                    cachedPlaylistFor(upstream.url)
                } else {
                    null
                }
                if (cachedPlaylist != null) {
                    logcat(LogPriority.INFO) { "PRELOAD_PLAYLISTS served from memory" }
                    respondPlaylist(method, range, cachedPlaylist, output)
                    // <-- AM (PRELOAD_PLAYLISTS)
                } else if (entry != null) {
                    serveCached(method, upstream, range, httpClient, output, entry)
                } else {
                    forward(method, upstream, range, httpClient, output)
                }
                // <-- AM (MEDIA_CACHE)
            } catch (e: TruncatedUpstreamException) {
                runCatching { socket.setSoLinger(true, 0) }
                logcat(LogPriority.ERROR) { "MEDIA_PROXY_SERVER resetting connection: ${e.message}" }
            } catch (e: IOException) {
                // The consumer hung up (a seek closes the old connection, and
                // cancelling a download closes it mid-stream). Routine, not an error.
                logcat(LogPriority.VERBOSE) { "MEDIA_PROXY_SERVER connection closed: ${e.message}" }
            }
        }
    }

    // AM (MEDIA_CACHE) -->
    /**
     * Serves [entry]'s range, reading each chunk from whichever source has it.
     *
     * The source is re-chosen per chunk rather than once per request, and that is
     * the whole mechanism: a player running behind a download of the same episode
     * reads entirely from disk and never opens a socket, and the instant it catches
     * up with what has been fetched it opens its own upstream request and carries
     * on. Neither side waits on the other, so a stalled download cannot freeze
     * playback - it just means the player fetches those bytes itself.
     */
    private fun serveCached(
        method: String,
        upstream: Upstream,
        range: String?,
        httpClient: OkHttpClient,
        output: OutputStream,
        entry: MediaCache.Entry,
    ) {
        val start = parseRangeStart(range)
        val total = entry.totalLength ?: probeTotalLength(upstream, httpClient, entry)
        if (total == null) {
            // Without a length there is no way to frame a correct response, so fall
            // back to a straight pass-through and leave the cache out of it.
            forward(method, upstream, range, httpClient, output)
            return
        }

        val end = parseRangeEnd(range) ?: (total - 1)
        if (start >= total || end < start) {
            respondError(output, 416)
            return
        }

        val length = end - start + 1
        output.write(
            buildString {
                if (range != null) {
                    append("HTTP/1.1 206 Partial Content\r\n")
                    append("Content-Range: bytes ").append(start).append("-").append(end)
                        .append("/").append(total).append("\r\n")
                } else {
                    append("HTTP/1.1 200 OK\r\n")
                }
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: ").append(length).append("\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(),
        )

        if (method.equals("HEAD", ignoreCase = true)) {
            output.flush()
            return
        }

        entry.acquire()
        // AM (A_DOWNLOAD_WAITS_ONLY_FOR_BYTES_PLAYBACK_IS_FETCHING): a player's
        // request is on record for exactly as long as it is being served.
        val playerRead = if (upstream.throttled) null else entry.beginPlayerRead(end)
        try {
            var position = start
            val buffer = ByteArray(CHUNK_BYTES)
            var upstreamBody: InputStream? = null
            var upstreamPosition = -1L
            // AM (MEASURE_SERVED_RATE): the meter's unit is a held socket, so the
            // transfer is opened and closed wherever the body is, and a stretch
            // served out of the cache counts as neither bytes nor busy time.
            var transfer: Throttle.Transfer? = null

            try {
                while (position <= end) {
                    val cached = entry.availableAt(position)
                    if (cached > 0) {
                        // Someone else already fetched this. Drop any socket we were
                        // holding - it is pointed at bytes we no longer need.
                        upstreamBody?.close()
                        upstreamBody = null
                        transfer?.close()
                        transfer = null
                        val want = minOf(cached, (end - position + 1), CHUNK_BYTES.toLong()).toInt()
                        val read = entry.read(position, buffer, want)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        position += read
                        continue
                    }

                    // AM (PLAYER_LEADS_DOWNLOAD_FOLLOWS) -->
                    // One fetcher per region, and playback is the one that leads.
                    //
                    // Throttling was the wrong shape for this: ranking a download
                    // below playback still had both of them pulling the same bytes
                    // over one connection, just at different speeds. A byte an open
                    // player request is fetching towards is left to that request:
                    // the download reads what is on disk and waits for the rest,
                    // following behind at whatever pace playback sets.
                    //
                    // A byte no player request will deliver is the download's own
                    // to fetch - the head, a region playback skipped, the tail
                    // ffmpeg reads for the index or at the end of a remux. Waiting
                    // on those while playback fetched something else could hold a
                    // download at 100% for as long as playback ran: see
                    // MediaCache.Entry.playbackWillDeliver.
                    //
                    // Liveness comes from FOLLOW_WINDOW alone: a request that ends
                    // is dropped from the entry, and one that stops pulling stops
                    // counting within that window, however it stopped.
                    if (upstream.throttled && entry.playbackWillDeliver(position, FOLLOW_WINDOW_NANOS)) {
                        upstreamBody?.close()
                        upstreamBody = null
                        transfer?.close()
                        transfer = null
                        Thread.sleep(FOLLOW_POLL_MS)
                        continue
                    }
                    // <-- AM (PLAYER_LEADS_DOWNLOAD_FOLLOWS)

                    if (upstreamBody == null || upstreamPosition != position) {
                        upstreamBody?.close()
                        transfer?.close()
                        upstreamBody = openUpstream(upstream, httpClient, position, end)
                        // Not capacity evidence: this body is feeding a reader and
                        // moves at that reader's pace, not the link's.
                        transfer = Throttle.begin(upstream.url, capacity = false)
                        upstreamPosition = position
                    }

                    val read = upstreamBody?.read(buffer) ?: -1
                    if (read == -1) break
                    if (upstream.throttled) Throttle.acquire(read)
                    transfer?.note(read)
                    // AM (PLAYER_LEADS_DOWNLOAD_FOLLOWS) -->
                    // Only playback's own fetches move the marker a download
                    // follows; a download's reads must not make it look like the
                    // leader and stall the real one.
                    playerRead?.let { entry.notePlayerFetch(it, position + read) }
                    // <-- AM (PLAYER_LEADS_DOWNLOAD_FOLLOWS)
                    entry.write(position, buffer, read)
                    // AM (EVICT_ON_WRITE): outside entry.write's own lock on
                    // purpose - the check takes the cache lock and reads every
                    // entry's byte count, so calling it while holding an entry
                    // would invert the two locks against the cache's own sweeps.
                    mediaCache?.noteBytesWritten(read)
                    output.write(buffer, 0, read)
                    position += read
                    upstreamPosition = position
                }
            } finally {
                upstreamBody?.close()
                transfer?.close()
            }

            output.flush()
            if (position <= end) {
                throw TruncatedUpstreamException(position - start, length)
            }
        } finally {
            playerRead?.let { entry.endPlayerRead(it) }
            entry.release()
            // AM (RETAIN_RECENT_EPISODE_MEDIA) -->
            // Write the range map out now the transfer is over, so the bytes just
            // fetched are usable by a later process rather than being an
            // unreadable file with no record of which parts are real.
            mediaCache?.persist()
            // <-- AM (RETAIN_RECENT_EPISODE_MEDIA)
        }
    }

    private fun openUpstream(
        upstream: Upstream,
        httpClient: OkHttpClient,
        from: Long,
        to: Long,
    ): InputStream {
        val request = Request.Builder()
            .url(upstream.url)
            .headers(upstream.headers)
            .header("Range", "bytes=$from-$to")
            .build()
        val response = httpClient.newCall(request).execute()

        // AM (TRUST_ONLY_HONOURED_RANGES) -->
        // A range request is asked for, not guaranteed. A server that ignores the
        // header answers 200 with the body from byte zero, and this code then wrote
        // those bytes at `from` - filling the cache with data that is wrong, marked
        // as present, and indistinguishable from real bytes on the next read. Worse
        // than a failed fetch, because a failure retries and corruption plays.
        //
        // 206 means the range was honoured. A 200 for a request that started at
        // zero is the same bytes either way and fine. Anything else is refused
        // here rather than trusted.
        val honoured = response.code == HTTP_PARTIAL_CONTENT || (response.code == HTTP_OK && from == 0L)
        if (!honoured) {
            response.close()
            throw IOException(
                "Upstream ignored the range request: wanted bytes=$from-$to, got ${response.code}",
            )
        }
        // <-- AM (TRUST_ONLY_HONOURED_RANGES)

        return response.body.byteStream()
    }

    /**
     * Learns the resource's total size from a one-byte range request, which is what
     * makes a correct Content-Range possible for everything served afterwards.
     */
    private fun probeTotalLength(
        upstream: Upstream,
        httpClient: OkHttpClient,
        entry: MediaCache.Entry,
    ): Long? {
        val request = Request.Builder()
            .url(upstream.url)
            .headers(upstream.headers)
            .header("Range", "bytes=0-0")
            .build()
        val total = runCatching {
            httpClient.newCall(request).execute().use { response ->
                response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: response.header("Content-Length")?.toLongOrNull()
            }
        }.getOrNull()
        entry.totalLength = total
        return total
    }

    private fun parseRangeStart(range: String?): Long {
        val spec = range?.substringAfter("bytes=", "") ?: return 0L
        return spec.substringBefore('-').trim().toLongOrNull() ?: 0L
    }

    private fun parseRangeEnd(range: String?): Long? {
        val spec = range?.substringAfter("bytes=", "") ?: return null
        return spec.substringAfter('-').trim().toLongOrNull()
    }
    // <-- AM (MEDIA_CACHE)

    private fun forward(
        method: String,
        upstream: Upstream,
        range: String?,
        httpClient: OkHttpClient,
        output: OutputStream,
    ) {
        val requestBuilder = Request.Builder()
            .url(upstream.url)
            .headers(upstream.headers)
        if (range != null) {
            requestBuilder.header("Range", range)
        }

        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val body = response.body
            val expectedBytes = response.header("Content-Length")?.toLongOrNull()

            // AM (HLS_SERVE_ONE_VARIANT) -->
            // A Master Playlist is rewritten to the single variant that will be
            // played. Everything else passes through untouched.
            // mpv's stream callback opens every url with "Range: bytes=0-",
            // which asks for the whole body and gets a 206 back. An earlier
            // version required no Range header at all and so never examined a
            // single playlist - confirmed on-device, every one logged
            // "range=bytes=0- code=206" on its way past. A rangeless request
            // and a request for byte zero onwards want the same bytes, and a
            // partial range of a text index is not something to rewrite.
            val wantsWholeBody = range == null || range.trim().equals("bytes=0-", ignoreCase = true)
            val eligible = wantsWholeBody &&
                response.isSuccessful &&
                !method.equals("HEAD", ignoreCase = true) &&
                looksLikePlaylist(upstream.url, response.header("Content-Type"))
            if (!eligible && looksLikePlaylist(upstream.url, response.header("Content-Type"))) {
                // The only way a playlist is served without being examined, so
                // it says which of the three conditions kept it out.
                logcat(LogPriority.INFO) {
                    "HLS_SERVE_ONE_VARIANT playlist passed through: " +
                        "method=$method range=$range code=${response.code}"
                }
            }
            val playlistBody = if (eligible) {
                // AM (MEASURE_SERVED_RATE): counted here, where the bytes cross the
                // network, rather than where the narrowed body is written out - a
                // manifest that is rewritten is served shorter than it was fetched,
                // and one replayed from the cache is not fetched at all. Its length
                // in bytes is its length in characters: a manifest is ASCII.
                val transfer = Throttle.begin(upstream.url, capacity = false)
                val text = try {
                    body.string().also { transfer.note(it.length) }
                } finally {
                    transfer.close()
                }
                val served = narrowMasterPlaylist(text) ?: text
                // AM (PRELOAD_PLAYLISTS): keep what was served, not what was
                // fetched, so a replay is handed the same narrowed master.
                val bytes = served.toByteArray()
                storePlaylist(upstream.url, served, bytes, response.header("Content-Type"))
                bytes
            } else {
                null
            }
            // <-- AM (HLS_SERVE_ONE_VARIANT)

            val responseHeaders = buildString {
                append("HTTP/1.1 ").append(response.code).append(" ").append(statusText(response.code))
                    .append("\r\n")
                append("Accept-Ranges: bytes\r\n")
                response.header("Content-Type")?.let { append("Content-Type: ").append(it).append("\r\n") }
                // AM (HLS_SERVE_ONE_VARIANT) -->
                // Both length headers describe the playlist that was FETCHED.
                // A rewritten one is shorter, and a 206 whose Content-Range
                // promises more bytes than follow leaves the reader waiting on
                // a body that already ended.
                if (playlistBody != null) {
                    val last = (playlistBody.size - 1).coerceAtLeast(0)
                    append("Content-Length: ").append(playlistBody.size).append("\r\n")
                    if (response.code == 206) {
                        append("Content-Range: bytes 0-").append(last)
                            .append("/").append(playlistBody.size).append("\r\n")
                    }
                } else {
                    response.header("Content-Length")?.let { append("Content-Length: ").append(it).append("\r\n") }
                    response.header("Content-Range")?.let { append("Content-Range: ").append(it).append("\r\n") }
                }
                // <-- AM (HLS_SERVE_ONE_VARIANT)
                // One response per connection: a consumer that seeks opens a new
                // one anyway, and this removes any chance of desyncing the stream
                // by mismanaging keep-alive framing.
                append("Connection: close\r\n\r\n")
            }
            output.write(responseHeaders.toByteArray())

            if (method.equals("HEAD", ignoreCase = true)) {
                output.flush()
                return
            }

            // AM (HLS_SERVE_ONE_VARIANT) -->
            // Already read in full above; there is no stream left to loop over,
            // and a text index is never large enough to want one. The truncation
            // check below does not apply either - the length served is this
            // body's own, not the upstream's.
            if (playlistBody != null) {
                output.write(playlistBody)
                output.flush()
                return
            }
            // <-- AM (HLS_SERVE_ONE_VARIANT)

            var written = 0L
            val buffer = ByteArray(CHUNK_BYTES)
            // Not capacity evidence: written straight through to whoever asked
            // for it, so its rate is their reading pace.
            val transfer = Throttle.begin(upstream.url, capacity = false)
            try {
                body.byteStream().use { stream ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read == -1) break
                        if (upstream.throttled) Throttle.acquire(read)
                        transfer.note(read)
                        output.write(buffer, 0, read)
                        written += read
                    }
                }
            } finally {
                transfer.close()
            }
            output.flush()

            // A body that ends early must not look like a clean end of file. The
            // headers are long gone by now, so the status cannot be retracted - but
            // closing with SO_LINGER 0 sends a reset instead of a FIN, which ffmpeg
            // reports as a failed read rather than silently remuxing a short file
            // into a download that claims to be complete.
            if (expectedBytes != null && written < expectedBytes) {
                throw TruncatedUpstreamException(written, expectedBytes)
            }
        }
    }

    // AM (PRELOAD_PLAYLISTS) -->
    private data class CachedPlaylist(val body: ByteArray, val contentType: String?)

    /**
     * Manifests already fetched this session, keyed by UPSTREAM url.
     *
     * Keyed that way on purpose: [proxyUrlFor] mints a fresh UUID on every
     * registration, so the same episode played twice arrives under two loopback
     * urls and anything keyed by those would never hit. The upstream url is what
     * is actually stable across a re-registration, a quality switch and a
     * switch back to an episode played a minute ago.
     *
     * Only immutable manifests are kept - a master, or a VOD media playlist that
     * has reached EXT-X-ENDLIST. A live playlist is a moving window and serving
     * a remembered copy of one would pin playback to a stale segment list.
     *
     * Memory, not disk, and tiny: a master is a few hundred bytes and a
     * media playlist is one EXTINF plus one uri per segment, so a 24-minute
     * episode is around 17 KB. [PLAYLIST_CACHE_ENTRIES] of them is well under a
     * megabyte, which is why this needs no interaction with MediaCache's ceiling
     * and no eviction policy beyond least-recently-used.
     */
    private val playlistCache = object : LinkedHashMap<String, CachedPlaylist>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedPlaylist>): Boolean =
            size > PLAYLIST_CACHE_ENTRIES
    }

    /**
     * Cache keys a speculative warm is currently filling.
     *
     * Removed by [serve] the moment a real request arrives for that entry, which
     * is how the warm learns to stand down - see [streamSegmentInto].
     */
    private val warmingKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * A client for speculative fetches only, sharing the caller's connection
     * pool but with a dispatcher of its own.
     *
     * OkHttp's dispatcher limits concurrent requests PER HOST, and a warm pulls
     * 20MB segments from the same CDN host playback uses. Sharing the player's
     * client let two of those occupy the host's slots while a transition's own
     * request queued behind them - confirmed on-device (2026-11-06): manifests
     * served from memory at 20:26:14, playback not starting until 20:26:19, and
     * a 21MB warm completing at 20:26:44. One request at a time here means a
     * warm can never be the reason playback is waiting for a connection.
     */
    @Volatile
    private var warmClient: OkHttpClient? = null

    private fun warmClientFrom(httpClient: OkHttpClient): OkHttpClient {
        warmClient?.let { return it }
        return synchronized(this) {
            warmClient ?: httpClient.newBuilder()
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 1
                        maxRequestsPerHost = 1
                    },
                )
                .build()
                .also { warmClient = it }
        }
    }

    /**
     * Stops every warm in flight.
     *
     * Called when a new stream is registered, which means the user started
     * something: whatever was being speculatively fetched is now, at best, not
     * the thing in front of them. Per-entry standing down (see [serve]) only
     * covers a warm for the very episode being opened; this covers the far more
     * common case of having moved somewhere else entirely.
     */
    private fun cancelWarms() {
        if (warmingKeys.isNotEmpty()) {
            logcat(LogPriority.INFO) { "PRELOAD_PLAYLISTS cancelling ${warmingKeys.size} warm(s)" }
            warmingKeys.clear()
        }
    }

    private fun cachedPlaylistFor(url: String): CachedPlaylist? =
        synchronized(playlistCache) { playlistCache[url] }

    private fun storePlaylist(url: String, text: String, body: ByteArray, contentType: String?) {
        // A master is fixed for the life of the content; a media playlist is only
        // final once it says so.
        val immutable = text.contains("#EXT-X-STREAM-INF") || text.contains("#EXT-X-ENDLIST")
        if (!immutable) return
        synchronized(playlistCache) { playlistCache[url] = CachedPlaylist(body, contentType) }
    }

    /**
     * Fetches an HLS entry's manifests ahead of playback, so the loadfile finds
     * them already here.
     *
     * This is the half of preloading that a url resolve does not do. Resolving
     * the next episode's video url ahead of time removes the hoster round trips;
     * it leaves mpv to fetch the master, then the variant playlist, then the
     * first segments, at the moment the episode starts - measured on-device at
     * around half a second with everything else warm, and far worse cold. Doing
     * the two manifest fetches here moves that off the transition entirely, at a
     * cost of kilobytes.
     *
     * The master is narrowed before it is stored, so the copy mpv is handed has
     * one variant and the other renditions are never probed. The chosen
     * variant's own playlist is then fetched and stored too, because that is the
     * second round trip and it is just as fixed.
     *
     * Blocking: call it from an IO context. Failures are silent by design - a
     * warm that did not happen just means the normal path fetches as it always
     * did.
     */
    fun warmPlaylists(url: String, headers: Headers, httpClient: OkHttpClient, cacheKey: String? = null) {
        if (!looksLikePlaylist(url, null)) return
        val (masterText, masterType) = fetchPlaylist(url, headers, httpClient) ?: return
        val narrowed = narrowMasterPlaylist(masterText)
        val served = narrowed ?: masterText
        storePlaylist(url, served, served.toByteArray(), masterType)

        // Only a narrowed master names a single variant to follow.
        val variant = narrowed
            ?.lines()
            ?.firstOrNull { it.isNotBlank() && !it.startsWith("#") }
            ?: return
        val variantUrl = url.toHttpUrlOrNull()?.resolve(variant)?.toString() ?: return
        val (variantText, variantType) = fetchPlaylist(variantUrl, headers, httpClient) ?: return
        storePlaylist(variantUrl, variantText, variantText.toByteArray(), variantType)
        logcat(LogPriority.INFO) { "PRELOAD_PLAYLISTS warmed master and variant for $variant" }
        warmSegments(url, variantUrl, variantText, headers, httpClient, cacheKey)
    }

    /**
     * Fetches the opening segments into [MediaCache], under the exact keys this
     * server will look them up by.
     *
     * The manifests alone are not the preload. Measured on-device (2026-11-06):
     * with both manifests served from memory and the segments already on disk a
     * transition reached "Starting playback" in 85-97ms; with the same manifests
     * warm and the segments cold it took 2.0-2.5s, because ffmpeg reads two
     * segments before it starts and each one is about a second on a phone
     * connection. Media3's playlist preloading buffers the next item's samples
     * for the same reason, and this app's own scroller holds cards open at
     * CacheTier.Near rather than merely knowing their urls.
     *
     * [WARM_SEGMENT_COUNT] is two because two is what the demuxer waits for.
     * Beyond that it is bytes spent on an episode the user may never reach.
     *
     * The key has to match what [serve] computes for the same request, which is
     * [resolveSibling]'s derivation over the path mpv asks for - hence
     * relativising the absolute segment url against the MASTER, the registered
     * upstream. A segment that cannot be expressed that way, or whose url
     * carries a signed query, is simply not warmed: the key would not match, the
     * normal path fetches it, and nothing breaks.
     */
    private fun warmSegments(
        masterUrl: String,
        variantUrl: String,
        variantText: String,
        headers: Headers,
        httpClient: OkHttpClient,
        cacheKey: String?,
    ) {
        if (cacheKey == null) return
        val cache = mediaCache ?: return
        val segments = variantText.lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .take(WARM_SEGMENT_COUNT)
        for (uri in segments) {
            val absolute = variantUrl.toHttpUrlOrNull()?.resolve(uri)?.toString() ?: continue
            val relative = relativeToSiblingOf(masterUrl, absolute) ?: continue
            val key = "$cacheKey-s${relative.hashCode().toUInt()}"
            val entry = cache.entryFor(key)
            val known = entry.totalLength
            if (known != null && entry.availableAt(0) >= known) continue
            // The active video comes first. Throttling alone was not enough: it
            // slowed a warm that was already competing, where the right answer
            // for a purely speculative fetch is not to start until what the
            // viewer is actually watching is comfortably ahead.
            if (!awaitHealthyBuffer()) {
                logcat(LogPriority.INFO) { "PRELOAD_PLAYLISTS buffer never settled - skipping segment warm" }
                break
            }
            warmingKeys.add(key)
            try {
                val written = streamSegmentInto(entry, key, absolute, headers, httpClient)
                logcat(LogPriority.INFO) { "PRELOAD_PLAYLISTS warmed segment $relative ($written bytes)" }
            } finally {
                warmingKeys.remove(key)
            }
            // A warm that was abandoned, because playback arrived or the fetch
            // failed, has no business starting the next segment.
            val complete = entry.totalLength?.let { entry.availableAt(0) >= it } == true
            if (!complete) break
        }
    }

    /**
     * Fills [entry] from the network as the bytes arrive, and stops the moment
     * playback wants the same entry.
     *
     * Both halves matter. Buffering the whole segment and writing it at the end
     * left the entry empty for the seconds the fetch took, so a transition into
     * that episode mid-warm found nothing cached and fetched the same 20MB
     * again alongside this one - confirmed on-device (2026-11-06), a transition
     * that otherwise took under 100ms took 1.4s because it collided with the
     * warm of the very segment it needed. Writing incrementally means a reader
     * arriving late consumes what has already landed.
     *
     * Abandoning on contact is the rule PLAYER_LEADS_DOWNLOAD_FOLLOWS already
     * sets out: one fetcher per region, and playback is the one that leads. A
     * warm is the most speculative fetcher there is, so it yields rather than
     * competing for the same bytes on the same connection.
     */
    private fun streamSegmentInto(
        entry: MediaCache.Entry,
        key: String,
        url: String,
        headers: Headers,
        httpClient: OkHttpClient,
    ): Long = runCatching {
        val client = warmClientFrom(httpClient)
        client.newCall(Request.Builder().url(url).headers(headers).build()).execute().use { response ->
            if (!response.isSuccessful) return@use 0L
            val length = response.header("Content-Length")?.toLongOrNull()
            if (length != null && length > WARM_SEGMENT_MAX_BYTES) return@use 0L
            if (length != null) entry.totalLength = length
            var offset = 0L
            val buffer = ByteArray(CHUNK_BYTES)
            // Races the link, but under the limiter, so what it would report is
            // this server's own cap rather than the source's.
            val transfer = Throttle.begin(url, capacity = false)
            try {
                response.body.byteStream().use { stream ->
                    while (true) {
                        if (key !in warmingKeys) return@use offset
                        // Starving mid-warm means the active video lost the race for
                        // bandwidth. Stop outright rather than carry on at the
                        // throttle's floor; what has landed stays cached.
                        if (PlayerMediaHolder.playbackStarved.value) return@use offset
                        val read = stream.read(buffer)
                        if (read == -1) break
                        // Yields bandwidth the same way a download does - a warm is
                        // the lowest-priority fetcher in the system, and the rate
                        // limiter already ranks it below a starving player.
                        Throttle.acquire(read)
                        transfer.note(read)
                        entry.write(offset, buffer, read)
                        offset += read
                        if (offset > WARM_SEGMENT_MAX_BYTES) return@use offset
                    }
                }
            } finally {
                transfer.close()
            }
            if (length == null) entry.totalLength = offset
            offset
        }
    }.getOrDefault(0L)

    // AM (PRELOAD_PROGRESSIVE_FILES) -->
    /**
     * Fetches the opening bytes of a progressive file into [MediaCache] under
     * [cacheKey], so a load of it starts from disk.
     *
     * The progressive counterpart of [warmSegments], under the same rules: it
     * waits for the active video to be comfortably ahead, yields the moment a
     * player asks for the same entry, stops if playback starves, and is ranked
     * below everything by the limiter. [warmPlaylists] returns for anything
     * that is not a playlist, which left every plain file - a pair's two
     * halves among them - fetched cold on the transition with the viewer
     * waiting: the container header and the first seconds of both streams,
     * on two connections, before the first frame.
     *
     * The head, not the file: [WARM_FILE_HEAD_BYTES] covers the header and the
     * opening seconds the demuxer reads before it starts, and the rest is
     * fetched by the player as it plays, from where the warm left off.
     *
     * Blocking: call it from an IO context. Failures are silent.
     */
    fun warmFileHead(url: String, headers: Headers, httpClient: OkHttpClient, cacheKey: String) {
        if (!url.startsWith("http") || looksLikePlaylist(url, null)) return
        val cache = mediaCache ?: return
        val entry = cache.entryFor(cacheKey)
        val wanted = entry.totalLength?.let { minOf(it, WARM_FILE_HEAD_BYTES) } ?: WARM_FILE_HEAD_BYTES
        if (entry.availableAt(0) >= wanted) return
        if (!awaitHealthyBuffer()) {
            logcat(LogPriority.INFO) { "PRELOAD_PROGRESSIVE_FILES buffer never settled - skipping $cacheKey" }
            return
        }
        warmingKeys.add(cacheKey)
        try {
            val written = streamHeadInto(entry, cacheKey, url, headers, httpClient)
            logcat(LogPriority.INFO) { "PRELOAD_PROGRESSIVE_FILES warmed $cacheKey ($written bytes)" }
        } finally {
            warmingKeys.remove(cacheKey)
        }
    }

    /**
     * [streamSegmentInto] for the first [WARM_FILE_HEAD_BYTES] of a file: a
     * ranged request, the total length taken from its Content-Range so the
     * entry is framed for the reads that follow, and the same yields.
     */
    private fun streamHeadInto(
        entry: MediaCache.Entry,
        key: String,
        url: String,
        headers: Headers,
        httpClient: OkHttpClient,
    ): Long = streamRangeInto(
        entry = entry,
        url = url,
        headers = headers,
        httpClient = httpClient,
        from = 0L,
        to = WARM_FILE_HEAD_BYTES - 1,
        keepGoing = { key in warmingKeys },
        forPlayback = false,
    )

    /**
     * Fetches [from]..[to] of [url] into [entry], returning the bytes written.
     *
     * [keepGoing] is how the caller stands the fetch down: it is asked before
     * every chunk and the loop stops the moment it answers false.
     *
     * [forPlayback] says whether these bytes are for something being watched
     * now. A speculative warm yields to playback - it stops on starvation and
     * goes through the rate limiter - and neither of those is right for bytes
     * the playhead is about to reach: stopping on starvation would stand down
     * at the exact moment the fetch is most needed, and the limiter exists to
     * rank downloads below playback, not to slow playback down.
     */
    private fun streamRangeInto(
        entry: MediaCache.Entry,
        url: String,
        headers: Headers,
        httpClient: OkHttpClient,
        from: Long,
        to: Long,
        keepGoing: () -> Boolean,
        forPlayback: Boolean,
    ): Long = runCatching {
        val client = warmClientFrom(httpClient)
        val request = Request.Builder()
            .url(url)
            .headers(headers)
            .header("Range", "bytes=$from-$to")
            .build()
        client.newCall(request).execute().use { response ->
            val total = when (response.code) {
                HTTP_PARTIAL_CONTENT -> response.header("Content-Range")
                    ?.substringAfterLast('/')
                    ?.toLongOrNull()
                HTTP_OK -> if (from == 0L) response.header("Content-Length")?.toLongOrNull() else null
                else -> return@use 0L
            } ?: return@use 0L
            entry.totalLength = total
            val wanted = to - from + 1
            var written = 0L
            val buffer = ByteArray(CHUNK_BYTES)
            // The one transfer in this server that is both unthrottled and
            // racing the link: a bounded range pulled as fast as it will come,
            // ahead of a reader rather than for one. It is the instrument the
            // whole capacity estimate rests on. A download takes the same path
            // but under the limiter, so it is evidence of nothing.
            val transfer = Throttle.begin(url, capacity = forPlayback)
            try {
                response.body.byteStream().use { stream ->
                    while (written < wanted) {
                        if (!keepGoing()) return@use written
                        if (!forPlayback && PlayerMediaHolder.playbackStarved.value) return@use written
                        val want = minOf(buffer.size.toLong(), wanted - written).toInt()
                        val read = stream.read(buffer, 0, want)
                        if (read == -1) break
                        // AM (MEASURE_SERVED_RATE): acquiring is conditional and
                        // recording is not. Both sat inside this branch, which left
                        // the ahead-fetch - the largest single mover of bytes in
                        // this server - out of the measurement entirely.
                        if (!forPlayback) Throttle.acquire(read)
                        transfer.note(read)
                        entry.write(from + written, buffer, read)
                        written += read
                    }
                }
            } finally {
                transfer.close()
            }
            written
        }
    }.getOrDefault(0L)
    // <-- AM (PRELOAD_PROGRESSIVE_FILES)

    // AM (ADAPTIVE_TIMELINE) -->
    /**
     * The ahead-fetch running for each piece of content, and how far it goes.
     *
     * A generation per content key rather than one global token: while a
     * rendition change is pending, two renditions legitimately need fetching at
     * once - the one being read now, up to the switch point, and the one taking
     * over after it. One token meant the second request stood the first one
     * down, which is how the rendition actually on screen lost its buffer.
     *
     * Deliberately not [warmingKeys] either: that set is cleared whenever
     * something new starts playing and an entry leaves it the moment a real
     * request arrives for it, both right for a speculative warm and wrong here.
     * An ahead-fetch is for the file being played, so a request arriving for it
     * is the normal case, not a signal to stand down.
     */
    private val aheadRuns = ConcurrentHashMap<String, Long>()
    private val aheadSerial = AtomicLong()

    /**
     * Fetches [from]..[to] of whatever [proxyUrl] serves into the cache, so it
     * is on local storage before anything asks for it.
     *
     * This is the piece a rendition change needs. mpv opens the incoming part
     * and seeks it to the switch point, but it does not read from it until the
     * switch actually happens - so without this, the first bytes of the new
     * rendition are fetched over the network at the instant of the handover,
     * which is the one moment there is no slack for it. Fetching them here
     * means the handover reads from disk. It is also what holds the depth once
     * mpv's own cache is kept short enough for a switch to land soon.
     *
     * Only the bytes not already held are fetched, so re-asking for an
     * overlapping range costs nothing, and an ask made while a fetch for the
     * same content is still running is dropped rather than restarting it - the
     * playhead moves continuously, so extending the target every couple of
     * seconds would tear down and re-establish the request forever and never
     * finish one. The next ask after it completes extends the buffer instead.
     * Returns immediately; the fetch runs on this server's own scope.
     */
    fun fetchAhead(proxyUrl: String, from: Long, to: Long) {
        val key = registrationKeyOf(proxyUrl) ?: return
        val upstream = upstreams[key] ?: return
        val cacheKey = upstream.cacheKey ?: return
        val cache = mediaCache ?: return
        val httpClient = baseClient ?: client ?: return
        if (to < from) return

        val entry = cache.entryFor(cacheKey)
        val limit = entry.totalLength?.let { minOf(to, it - 1) } ?: to
        if (limit < from) return

        // A fetch already running for this content is doing this job.
        if (aheadRuns.containsKey(cacheKey)) return

        val generation = aheadSerial.incrementAndGet()
        aheadRuns[cacheKey] = generation

        scope.launch {
            try {
                // Past whatever is already held from the start of the range,
                // which on a re-ask is usually all of it. One request for the
                // remainder rather than a walk looking for holes: a hole
                // further in gets rewritten with the same bytes, which costs
                // bandwidth but cannot produce a wrong file, and holes do not
                // arise in the first place for a range nothing has read yet.
                val start = from + entry.availableAt(from)
                if (start > limit) {
                    logcat(LogPriority.INFO) {
                        "AdaptiveTimeline: $from-$limit already held for $cacheKey"
                    }
                    return@launch
                }
                val fetched = streamRangeInto(
                    entry = entry,
                    url = upstream.url,
                    headers = upstream.headers,
                    httpClient = httpClient,
                    from = start,
                    to = limit,
                    keepGoing = { aheadRuns[cacheKey] == generation },
                    forPlayback = true,
                )
                logcat(LogPriority.INFO) {
                    "AdaptiveTimeline: fetched ahead $fetched of ${limit - start + 1} bytes " +
                        "at $start for $cacheKey"
                }
            } finally {
                aheadRuns.remove(cacheKey, generation)
            }
        }
    }

    /** Stands down every ahead-fetch, for a player that is going away. */
    fun cancelFetchAhead() {
        aheadRuns.clear()
    }

    // AM (ONE_ADAPTIVE_TIMELINE) -->
    /**
     * Stands down the ahead-fetch for [proxyUrl]'s content, for a timeline that
     * is ending while others go on: the feed holds one per card, and stopping
     * one must not cancel what the card being watched is fetching.
     */
    fun cancelFetchAhead(proxyUrl: String) {
        val key = registrationKeyOf(proxyUrl) ?: return
        val cacheKey = upstreams[key]?.cacheKey ?: return
        aheadRuns.remove(cacheKey)
    }
    // <-- AM (ONE_ADAPTIVE_TIMELINE)

    // AM (ADAPTIVE_QUALITY) -->
    /**
     * Contiguous bytes of [proxyUrl]'s content already on local storage from
     * [offset] onwards, which is zero when [offset] itself is not held.
     *
     * The same question [fetchAhead] asks itself before fetching anything, asked
     * from outside: this is where the depth actually is now that mpv holds only
     * enough to switch inside, so this and not `demuxer-cache-time` is what any
     * rule about how much buffer there is has to read.
     */
    fun heldBytesFrom(proxyUrl: String, offset: Long): Long {
        val key = registrationKeyOf(proxyUrl) ?: return 0L
        val cacheKey = upstreams[key]?.cacheKey ?: return 0L
        val cache = mediaCache ?: return 0L
        if (offset < 0) return 0L
        return cache.entryFor(cacheKey).availableAt(offset)
    }
    // <-- AM (ADAPTIVE_QUALITY)

    /**
     * What [proxyUrl] identifies as content, rather than as a registration.
     *
     * Two loopback URLs for the same episode at the same quality share this,
     * which is what lets anything derived from the file - an index of its
     * sample tables, say - survive the registration being replaced.
     */
    fun contentKeyOf(proxyUrl: String): String? =
        registrationKeyOf(proxyUrl)?.let { upstreams[it]?.cacheKey }

    // AM (MEASURE_SERVED_RATE) -->
    /**
     * What the source behind [proxyUrl] has been serving per connection, with
     * [connections] of them open, in bytes per second - or null when no recent
     * transfer says.
     *
     * [connections] is how many this server expects to be holding against that
     * source at the moment the bytes are wanted. Throttling is usually a
     * per-connection cap, so the number this answers with is only meaningful
     * alongside the count it was asked about.
     *
     * [maxAgeNanos] is how old an estimate the caller will accept. There is no
     * one right answer to that: see the overload it forwards to.
     *
     * Keyed by host rather than by registration, which is what the per-connection
     * cap is a property of. Per registration the answer would be absent for
     * precisely the rendition a switch is aimed at - a different registration, with
     * no transfer of its own yet - and absent means no switch, so the feature would
     * never fire. Renditions of one episode come off one host in the ordinary case;
     * when they do not, the incoming host has no samples and it fails closed, which
     * is the right answer rather than a missing one.
     *
     * Null is the only safe-to-ignore reading. Every caller must treat it as "do
     * not act", not as zero and not as slow: the rate is not ours to guarantee, so
     * an unknown one is a replacement that does not happen.
     */
    fun servedBytesPerSecond(proxyUrl: String, connections: Int, maxAgeNanos: Long): Long? {
        val key = registrationKeyOf(proxyUrl) ?: return null
        val host = upstreams[key]?.url?.toHttpUrlOrNull()?.host ?: return null
        return Throttle.servedBytesPerSecond(host, connections, maxAgeNanos)
    }
    // <-- AM (MEASURE_SERVED_RATE)

    /** The registration key out of a loopback URL this server handed out. */
    private fun registrationKeyOf(proxyUrl: String): String? {
        val path = proxyUrl.toHttpUrlOrNull()?.pathSegments ?: return null
        return if (path.size >= 2 && path[0] == "media") path[1] else null
    }
    // <-- AM (ADAPTIVE_TIMELINE)

    /**
     * Blocks until the active session's buffer is comfortably ahead, or gives
     * up.
     *
     * Returns true when there is nothing streaming to protect, or its fill has
     * reached [HEALTHY_BUFFER_FILL] - the same threshold the rate limiter treats
     * as "no longer needs the bandwidth". Returns false if the buffer has not
     * settled within [WARM_BUFFER_WAIT_MS], which is the honest outcome on a
     * connection that cannot sustain one stream, let alone two: the warm is
     * abandoned and the next prefetch cycle tries again.
     */
    private fun awaitHealthyBuffer(): Boolean {
        val deadline = System.nanoTime() + WARM_BUFFER_WAIT_MS * 1_000_000L
        while (true) {
            if (!PlayerMediaHolder.streamingPlaybackActive.value) return true
            if (!PlayerMediaHolder.playbackStarved.value) {
                val fill = PlayerMediaHolder.playbackBufferFill.value
                if (fill == null || fill >= HEALTHY_BUFFER_FILL) return true
            }
            if (System.nanoTime() >= deadline) return false
            Thread.sleep(WARM_BUFFER_POLL_MS)
        }
    }

    /** [absolute] expressed the way a consumer would ask this server for it. */
    private fun relativeToSiblingOf(parentUrl: String, absolute: String): String? {
        val parent = parentUrl.toHttpUrlOrNull() ?: return null
        val target = absolute.toHttpUrlOrNull() ?: return null
        if (parent.scheme != target.scheme || parent.host != target.host || parent.port != target.port) {
            return null
        }
        // A signed or otherwise parameterised segment url is left alone - the
        // request path this server sees would not carry the same query.
        if (absolute.contains('?')) return null
        val base = parentUrl.substringBefore('?').substringBeforeLast('/') + "/"
        if (!absolute.startsWith(base)) return null
        return absolute.removePrefix(base).takeIf { it.isNotEmpty() }
    }

    private fun fetchPlaylist(
        url: String,
        headers: Headers,
        httpClient: OkHttpClient,
    ): Pair<String, String?>? = runCatching {
        httpClient.newCall(Request.Builder().url(url).headers(headers).build()).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val type = response.header("Content-Type")
            // AM (MEASURE_SERVED_RATE): a speculative warm, so limiter-ranked, but
            // the bytes crossed the network and are counted like any others.
            val transfer = Throttle.begin(url, capacity = false)
            val text = try {
                response.body.string().also { transfer.note(it.length) }
            } finally {
                transfer.close()
            }
            if (text.length > PLAYLIST_MAX_CHARS) null else text to type
        }
    }.getOrNull()

    /** Writes a manifest we already hold, framed to match what was asked for. */
    private fun respondPlaylist(
        method: String,
        range: String?,
        cached: CachedPlaylist,
        output: OutputStream,
    ) {
        val body = cached.body
        val last = (body.size - 1).coerceAtLeast(0)
        val partial = range != null
        output.write(
            buildString {
                append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Accept-Ranges: bytes\r\n")
                cached.contentType?.let { append("Content-Type: ").append(it).append("\r\n") }
                append("Content-Length: ").append(body.size).append("\r\n")
                if (partial) {
                    append("Content-Range: bytes 0-").append(last).append("/").append(body.size).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }.toByteArray(),
        )
        // AM (MEASURE_SERVED_RATE): nothing is recorded here. This manifest is
        // already in memory and is being written to a loopback socket, so counting
        // it was counting bytes that never crossed the network - and against a
        // transferring-time denominator it is worse than noise, because it adds
        // bytes to a window that may have no busy time to divide them by at all.
        if (!method.equals("HEAD", ignoreCase = true)) {
            output.write(body)
        }
        output.flush()
    }
    // <-- AM (PRELOAD_PLAYLISTS)

    // AM (HLS_SERVE_ONE_VARIANT) -->
    /**
     * Whether this response is worth reading as text before serving it.
     *
     * Cheap and wrong-side-safe: a false positive costs one buffered text file,
     * and [narrowMasterPlaylist] then returns null and the bytes are served
     * unchanged. Nothing that is not announced as a playlist is ever buffered,
     * so media bodies keep streaming as they do now.
     */
    private fun looksLikePlaylist(url: String, contentType: String?): Boolean =
        url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
            contentType?.contains("mpegurl", ignoreCase = true) == true

    /**
     * Rewrites an HLS Master Playlist down to its highest-bandwidth variant, or
     * returns null when [text] is not one.
     *
     * ffmpeg's HLS demuxer reads a master by opening EVERY variant's media
     * playlist and the first segments of each, then plays one and discards the
     * rest. Measured on-device (2026-11-06): a four-rendition master spent 11.7s
     * between the first open and "Starting playback", twelve fetches of which
     * eleven were thrown away. Serving one variant leaves it nothing to probe.
     *
     * This is the narrow exception to PROXY_RELATIVE_PATHS' "resolve, don't
     * parse" rule, and it does not weaken it. That rule exists because DASH
     * SegmentTemplate urls are generated at playback time and cannot be
     * enumerated, so a rewriting proxy could never be general. Nothing here
     * enumerates or rewrites a url: the variant lines are the playlist's own
     * text, kept verbatim, and every path in the result still resolves against
     * this server exactly as before.
     *
     * Dropped: the other EXT-X-STREAM-INF entries and their uri lines, and
     * EXT-X-I-FRAME-STREAM-INF, which only describes trick-play playlists.
     * Kept verbatim: EXT-X-MEDIA renditions - separate audio and subtitle
     * tracks belong to the variant that is played - and every other tag.
     *
     * Variants are not surfaced in the UI (MPVModels parses hls-bitrate and
     * program-id; nothing reads either), so highest bandwidth is the whole
     * policy. Quality is chosen by the source before a url reaches here.
     */
    private fun narrowMasterPlaylist(text: String): String? {
        // A BOM or leading blank line is common enough from a CDN, and a body
        // that is a playlist should not be passed through for the sake of one.
        val trimmed = text.removePrefix("﻿").trimStart()
        if (!trimmed.startsWith("#EXTM3U")) {
            logcat(LogPriority.INFO) { "HLS_SERVE_ONE_VARIANT not a playlist, serving unchanged" }
            return null
        }
        if (!trimmed.contains("#EXT-X-STREAM-INF")) {
            logcat(LogPriority.INFO) { "HLS_SERVE_ONE_VARIANT media playlist, serving unchanged" }
            return null
        }

        val lines = trimmed.lines()
        val variantTags = lines.indices.filter {
            lines[it].startsWith("#EXT-X-STREAM-INF") && uriLineAfter(lines, it) != -1
        }
        // One variant is already the narrow case, and a master whose entries
        // have no uri line is malformed - pass both through untouched rather
        // than rebuilding them from a parse that clearly did not understand it.
        if (variantTags.size < 2) {
            logcat(LogPriority.INFO) {
                "HLS_SERVE_ONE_VARIANT ${variantTags.size} usable variants, serving unchanged"
            }
            return null
        }

        // AM (A_A_ONE_RULE_FOR_WHICH_ONE) -->
        // Which variant to keep is the quality question, so it is asked the way
        // the quality question is asked everywhere else. It used to be answered
        // here with the highest BANDWIDTH, unconditionally: a target of 720p got
        // the 4K variant anyway, and a master was the one place a quality
        // preference did not reach.
        //
        // RESOLUTION is read where a variant declares it, which is what a fixed
        // target is matched against. A master that declares none falls back to
        // the bandwidth order, and that is the same fallback the quality sheet
        // uses, not a rule of its own.
        // AM (PLAYABLE_ON_THIS_DEVICE): judged from the master's own RESOLUTION,
        // FRAME-RATE and CODECS, which say all a decoder needs to know - unless
        // that would leave nothing, when the variants there are stay in.
        val choosable = variantTags.filter { tag ->
            val format = variantFormatOf(lines[tag]) ?: return@filter true
            DecoderCapabilities.verdict(format) != DecoderCapabilities.Verdict.UNPLAYABLE
        }.ifEmpty { variantTags }
        val pick = RenditionTimeline.pickForTarget(
            items = choosable,
            label = { "" },
            resolution = { resolutionOf(lines[it]) },
            bitrate = { bandwidthOf(lines[it]).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() },
            // AM (USABLE_QUALITY): with no height asked for, the tallest
            // variant worth choosing here, judged the way every other quality
            // choice is - see PlayableRenditions.ceilingHeight.
            targetHeight = qualityTargetHeight
                ?: PlayableRenditions.ceilingHeightOfFormats(choosable.mapNotNull { variantFormatOf(lines[it]) }),
        ) ?: return null
        val bestTag = choosable[pick]
        val bestBandwidth = bandwidthOf(lines[bestTag])
        // <-- AM (A_A_ONE_RULE_FOR_WHICH_ONE)
        val bestUri = uriLineAfter(lines, bestTag)

        val kept = StringBuilder()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-I-FRAME-STREAM-INF") -> i++
                line.startsWith("#EXT-X-STREAM-INF") -> {
                    val uri = uriLineAfter(lines, i)
                    if (i == bestTag) {
                        kept.append(line).append('\n').append(lines[bestUri]).append('\n')
                    }
                    i = if (uri == -1) i + 1 else uri + 1
                }
                else -> {
                    kept.append(line).append('\n')
                    i++
                }
            }
        }
        logcat(LogPriority.INFO) {
            "HLS_SERVE_ONE_VARIANT serving 1 of ${variantTags.size} variants " +
                "(bandwidth $bestBandwidth, height ${resolutionOf(lines[bestTag])}, " +
                "target $qualityTargetHeight)"
        }
        return kept.toString()
    }

    /**
     * AM (A_A_ONE_RULE_FOR_WHICH_ONE): the frame height a variant declares, from
     * `RESOLUTION=1920x1080`, or null where it declares none.
     */
    private fun resolutionOf(tag: String): Int? =
        RESOLUTION_ATTRIBUTE.find(tag)?.groupValues?.getOrNull(2)?.toIntOrNull()

    // AM (PLAYABLE_ON_THIS_DEVICE) -->
    /**
     * A variant's format from its stream tag: `RESOLUTION`, `FRAME-RATE` and
     * the video entry of `CODECS`. Null where it declares no resolution.
     */
    private fun variantFormatOf(tag: String): StreamFormat? {
        val size = RESOLUTION_ATTRIBUTE.find(tag)?.groupValues ?: return null
        val height = size.getOrNull(2)?.toIntOrNull() ?: return null
        val codecs = CODECS_ATTRIBUTE.find(tag)?.groupValues?.getOrNull(1).orEmpty()
        return StreamFormat(
            mime = codecs.split(',').firstNotNullOfOrNull { StreamFormat.mimeOfFourcc(it.trim()) },
            width = size.getOrNull(1)?.toIntOrNull(),
            height = height,
            frameRate = FRAME_RATE_ATTRIBUTE.find(tag)?.groupValues?.getOrNull(1)?.toDoubleOrNull(),
        )
    }

    private val CODECS_ATTRIBUTE = Regex("CODECS\\s*=\\s*\"([^\"]*)\"")
    private val FRAME_RATE_ATTRIBUTE = Regex("FRAME-RATE\\s*=\\s*([0-9.]+)")
    // <-- AM (PLAYABLE_ON_THIS_DEVICE)

    /** The index of the uri line belonging to the stream tag at [tag], or -1. */
    private fun uriLineAfter(lines: List<String>, tag: Int): Int {
        for (i in tag + 1 until lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            return if (line.startsWith("#")) -1 else i
        }
        return -1
    }

    /**
     * AM (A_A_ONE_RULE_FOR_WHICH_ONE): `RESOLUTION=<width>x<height>`, whose
     * second number is the height - the one a fixed quality target names.
     */
    private val RESOLUTION_ATTRIBUTE = Regex("RESOLUTION\\s*=\\s*(\\d{2,5})[xX](\\d{2,5})")

    /** BANDWIDTH from a stream tag; AVERAGE-BANDWIDTH is deliberately ignored. */
    private fun bandwidthOf(tag: String): Long {
        val marker = "BANDWIDTH="
        var index = tag.indexOf(marker)
        while (index > 0) {
            // AVERAGE-BANDWIDTH ends with the same characters, so a match is
            // only the real attribute when what precedes it is a separator.
            val before = tag[index - 1]
            if (before == ',' || before == ':') break
            index = tag.indexOf(marker, index + 1)
        }
        if (index < 0) return -1
        return tag.substring(index + marker.length)
            .takeWhile { it.isDigit() }
            .toLongOrNull() ?: -1
    }
    // <-- AM (HLS_SERVE_ONE_VARIANT)

    private fun respondError(output: OutputStream, code: Int) {
        try {
            output.write(
                "HTTP/1.1 $code ${statusText(code)}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
            )
            output.flush()
        } catch (_: IOException) {
            // Nothing useful to do if even the error response can't be written.
        }
    }

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        400 -> "Bad Request"
        404 -> "Not Found"
        416 -> "Range Not Satisfiable"
        503 -> "Service Unavailable"
        else -> "Status $code"
    }

    /** Reads one CRLF-terminated line without buffering past it into the body. */
    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte == -1) return if (line.isEmpty()) null else line.toString()
            if (byte == '\n'.code) return line.toString().removeSuffix("\r")
            line.append(byte.toChar())
            if (line.length > MAX_REQUEST_LINE) return null
        }
    }

    /**
     * Rate limiter shared by every connection this server is serving, and the
     * meter the rest of the app asks what the network is actually delivering.
     *
     * The limit is re-read on every chunk rather than fixed when a transfer starts,
     * which is the entire point of owning the fetch: the cap appears when playback
     * starts and disappears when it stops, part-way through a download.
     *
     * An absolute byte rate, not a multiple of the media's own bitrate: the thing
     * being protected is the connection, and a high-bitrate file would otherwise be
     * allowed to draw proportionally more of it.
     *
     * What it allocates from is what the connection has actually been delivering -
     * every byte through this server, whichever consumer pulled it - and what
     * decides the share is how full the player's own read-ahead buffer is. A stream
     * the link comfortably outruns (watching 720p on a connection good for 4K)
     * keeps its buffer pegged full, so the download is not capped at all; that is
     * the independence a download deserves when nothing is competing. A buffer that
     * is falling behind hands the download a proportionally smaller slice, and one
     * that has run dry leaves it only a trickle.
     *
     * AM (MEASURE_SERVED_RATE): three things were wrong with how that rate was
     * measured, and each of them made it unusable as the input to a switching
     * decision rather than merely imprecise.
     *
     * The ahead-fetch - most of the bytes this server moves - was not counted at
     * all, because [streamRangeInto] had its record call inside the same branch as
     * the limiter. Acquiring is conditional, because the limiter exists to rank a
     * download below playback. Recording never is: the byte crossed the network
     * whoever pulled it.
     *
     * The rate divided by the window length instead of by the time spent
     * transferring, so a link that delivered 2 MB in one busy second out of ten
     * read as 200 KB/s, and an idle link read as zero rather than as unknown. Fed
     * to a selection rule, that number collapses at exactly the moment the buffer
     * is healthy enough that nothing is being fetched, and the rule down-switches
     * on it. The denominator is now the wall time at least one transfer was open,
     * and the result is null - unknown - when there is too little of it to divide
     * by, which is a different answer from zero and has to stay different.
     *
     * Wall time, and deliberately not time spent inside read(): a reader that takes
     * bytes in bursts finds them already in the socket buffer and returns
     * instantly, which would read as an enormous rate.
     *
     * And it was one number across every upstream at once. A limiter sharing one
     * link between a download and a player wants precisely that, so the aggregate
     * stays for it. A deadline test does not: it needs what this source is serving
     * now. Throttling is usually a per-connection cap, so the rate is a property of
     * (source, connection count) - with a rendition change pending there are two
     * connections to the same source, the fetch-ahead of what is on screen and the
     * fetch-ahead of what is taking over - and it is held per key as an EWMA, so a
     * source that begins throttling mid-session shows up within a couple of samples
     * instead of being averaged away.
     *
     * What may teach that estimate is narrower than what it counts, and the
     * distinction is the whole of [begin]'s `capacity` flag: only a transfer
     * racing the link is evidence about the link. Everything else - a throttled
     * download, a read paced by the demuxer behind it - counts towards the
     * aggregate and the connection count and says nothing about capacity.
     */
    private object Throttle {
        private val lock = Any()
        private var tokens = 0.0
        private var lastRefillNanos = System.nanoTime()

        // AM (MEASURE_SERVED_RATE) -->
        /** Guards every field below it. */
        private val meter = Any()

        /** Rolling record of bytes served, as (nanoTime, bytes) buckets. */
        private val samples = ArrayDeque<Pair<Long, Long>>()
        private var windowBytes = 0L

        /**
         * Closed wall intervals in which at least one transfer was open, as
         * (from, to). Disjoint by construction: one is opened when the open count
         * rises from zero and closed when it falls back to zero, so they are
         * already the union and can be summed.
         */
        private val busy = ArrayDeque<Pair<Long, Long>>()
        private var openCount = 0
        private var openSinceNanos = 0L

        /** Open transfers per host, which is the connection count of a sample. */
        private val connections = HashMap<String, Int>()

        private data class RateKey(val host: String, val connections: Int)
        private class Rate(var bytesPerSecond: Double, var atNanos: Long)

        private val rates = HashMap<RateKey, Rate>()

        /**
         * Opens a transfer over [url], to be [Transfer.close]d when the socket is
         * released.
         *
         * [capacity] says whether this transfer's own rate is evidence of what
         * the source will give us. Only a transfer that is trying to go as fast
         * as it can is, and most of them are not:
         *
         * A transfer under this limiter delivers at the limiter's own rate, and
         * an estimate learned from our own cap would ratchet itself downwards.
         *
         * A transfer serving a read, rather than running ahead of one, is paced
         * by whoever is reading. mpv pulls a few hundred kilobits a second of
         * audio through a connection it holds open for minutes; measured, that
         * connection reports a few tens of KB/s, and it reports it continuously
         * while the fetch-ahead reports its real figure in short bursts every
         * couple of seconds. The continuous one wins the average, and the
         * estimate converges on the demuxer's appetite instead of the link's
         * capacity. That is not a conservative error that can be tolerated: the
         * number it produces is unrelated to the question being asked of it.
         *
         * A transfer that is not capacity evidence still counts towards the
         * connection count and the aggregate window. Both of those are about the
         * link as it actually is - every byte in flight competes, whatever
         * paced it - and only the capacity estimate needs the distinction.
         */
        fun begin(url: String, capacity: Boolean): Transfer {
            val host = url.toHttpUrlOrNull()?.host
            val now = System.nanoTime()
            synchronized(meter) {
                if (openCount == 0) openSinceNanos = now
                openCount++
                if (host != null) connections[host] = (connections[host] ?: 0) + 1
            }
            return Transfer(host, capacity)
        }

        /** One upstream connection, for as long as this server holds the socket. */
        class Transfer(
            private val host: String?,
            private val capacity: Boolean,
        ) {
            private var spanBytes = 0L
            private var spanFromNanos = 0L
            private var spanConnections = 0
            private var spanStarted = false

            /**
             * True while the open span still begins at this transfer's first
             * byte, which is what entitles a short transfer to be sampled whole
             * at [close]. Any restart - a span emitted, or the concurrency
             * changing under it - makes the open span an interior window of the
             * transfer instead, and interior windows are what the duration floor
             * exists to keep out.
             */
            private var spanFromFirstByte = false
            private var closed = false

            /** Records [bytes] that have just arrived over this connection. */
            fun note(bytes: Int) {
                if (bytes <= 0 || closed) return
                val now = System.nanoTime()
                Throttle.noteBytes(now, bytes.toLong())
                val source = host ?: return
                if (!capacity) return

                val open = Throttle.connectionsTo(source)
                if (!spanStarted) {
                    spanStarted = true
                    spanFromFirstByte = true
                    spanFromNanos = now
                    spanConnections = open
                } else if (open != spanConnections) {
                    // A span whose concurrency changed part-way through describes
                    // neither count, so it restarts rather than being attributed -
                    // and a restarted span no longer covers the whole transfer.
                    spanFromFirstByte = false
                    spanFromNanos = now
                    spanBytes = 0L
                    spanConnections = open
                }
                spanBytes += bytes

                // A span is a rate only once it has lasted long enough to be one.
                // Bytes do not make it honest: on a fast link a byte threshold is
                // reached inside a single TCP burst, and what gets measured is the
                // burst rather than what the link sustains - which over-reports,
                // and over-reporting is the one direction nothing here may err in.
                // A second is tens of round trips, which is long enough for the
                // bursts to average out.
                //
                // AM (MEASURE_SLOW_SPANS): and duration is the WHOLE of what makes
                // it honest, so a byte floor on top of it was not a second safeguard
                // but a hole. A span that has run a second has averaged its bursts
                // however few bytes arrived in it, and few bytes arriving in a
                // second is not a measurement to be discarded - it is the
                // measurement, and the only one that can ever report a link that
                // has collapsed. Requiring 256 KB as well meant a link doing 20 KB/s
                // emitted nothing for thirteen seconds, and one doing nothing at all
                // emitted nothing ever, while the last fast estimate stood - accepted
                // at any age by AdaptiveQuality.supported, which therefore went on
                // pricing the playing rendition as affordable throughout exactly the
                // stall a down-switch exists to answer. media3's meter samples every
                // transfer whose elapsed time is above zero and weights it by
                // sqrt(bytes); it has no threshold a slow transfer can fail.
                val elapsed = now - spanFromNanos
                if (elapsed >= RATE_SAMPLE_NANOS) {
                    Throttle.noteRate(source, spanConnections, spanBytes, elapsed, now)
                    spanFromFirstByte = false
                    spanFromNanos = now
                    spanBytes = 0L
                }
            }

            fun close() {
                if (closed) return
                closed = true
                val now = System.nanoTime()
                // A fetch that finished before a span could run its second is
                // still a rate - over the whole of itself, which is the one window
                // of it that cannot be a burst, because it carries that fetch's own
                // slow start. Strictly the whole of itself: [spanFromFirstByte] is
                // false the moment anything restarts the span, and what is left
                // then is an interior window wearing a whole transfer's clothes. A
                // concurrent fetch starting or finishing is enough to do it, and
                // with two renditions being held ahead at once that happens
                // constantly - which is how a 300 KB tail arriving in 17ms got
                // reported as 17 MB/s on a link doing six.
                val source = host
                if (source != null && capacity && spanFromFirstByte && spanBytes > 0L) {
                    val elapsed = now - spanFromNanos
                    // AM (MEASURE_SLOW_SPANS): two ways to be a whole transfer worth
                    // dividing into a rate, and a slow one qualifies by the same
                    // thing a span does. Size with the short floor is the fast case
                    // the floor was written for - a megabyte landing in 200ms. The
                    // alternative is for the transfer that took a second or more to
                    // deliver whatever it delivered: its window starts at its own
                    // first byte, so there is no backlog in it to mistake for speed,
                    // and a small range that took that long took that long because
                    // of the link.
                    val sizeable = spanBytes >= RATE_SAMPLE_MIN_BYTES && elapsed >= RATE_MIN_SPAN_NANOS
                    if (sizeable || elapsed >= RATE_SAMPLE_NANOS) {
                        Throttle.noteRate(source, spanConnections, spanBytes, elapsed, now)
                    }
                }
                Throttle.end(host, now)
            }
        }

        private fun noteBytes(now: Long, bytes: Long) {
            synchronized(meter) {
                samples.addLast(now to bytes)
                windowBytes += bytes
                prune(now)
            }
        }

        private fun end(host: String?, now: Long) {
            synchronized(meter) {
                if (openCount > 0) openCount--
                if (openCount == 0) busy.addLast(openSinceNanos to now)
                if (host != null) {
                    val left = (connections[host] ?: 1) - 1
                    if (left <= 0) connections.remove(host) else connections[host] = left
                }
                prune(now)
            }
        }

        private fun connectionsTo(host: String): Int = synchronized(meter) { connections[host] ?: 0 }

        private fun noteRate(host: String, open: Int, bytes: Long, elapsedNanos: Long, now: Long) {
            if (elapsedNanos <= 0L || open < 1) return
            val sample = bytes * NANOS_PER_SECOND / elapsedNanos
            synchronized(meter) {
                val key = RateKey(host, open)
                val existing = rates[key]
                if (existing == null) {
                    rates[key] = Rate(sample, now)
                } else {
                    // A stale estimate is a starting point, not something to blend
                    // towards: the link it described may not be the one in front
                    // of us any more.
                    val base = if (now - existing.atNanos > RATE_STALE_NANOS) {
                        sample
                    } else {
                        existing.bytesPerSecond
                    }
                    existing.bytesPerSecond = RATE_EWMA_ALPHA * sample + (1 - RATE_EWMA_ALPHA) * base
                    existing.atNanos = now
                }
                // Estimates are kept until something displaces them rather than
                // until they age out, because a caller may ask for the oldest
                // one there is. Bounded by count instead: one entry per (host,
                // connection count) seen, and the least recently sampled goes
                // when a session has reached more sources than that.
                while (rates.size > MAX_RATE_KEYS) {
                    val oldest = rates.entries.minByOrNull { it.value.atNanos } ?: break
                    rates.remove(oldest.key)
                }
            }
        }

        /**
         * The per-connection rate [host] has been serving with [want] connections
         * open, or null if nothing within [maxAgeNanos] says.
         *
         * How fresh an estimate has to be is the caller's question, not this
         * meter's. The two callers want opposite things from the same number: a
         * test that is about to commit to a handover at a particular instant has
         * to refuse anything that might have gone stale, while a rule asking
         * which rendition a connection can carry wants the best figure there is,
         * because the alternative to an old figure is no figure.
         */
        fun servedBytesPerSecond(host: String, want: Int, maxAgeNanos: Long): Long? {
            if (want < 1) return null
            val now = System.nanoTime()
            return synchronized(meter) {
                val fresh = { rate: Rate -> now - rate.atNanos <= maxAgeNanos }
                val exact = rates[RateKey(host, want)]?.takeIf(fresh)
                if (exact != null) {
                    exact.bytesPerSecond.toLong()
                } else {
                    // Nothing at this concurrency. The freshest sample at another
                    // one can still bound it, but only downwards. A per-connection
                    // cap means each connection keeps its rate however many are
                    // open; a link-limited source splits one rate between them, and
                    // nothing here can tell which of the two a source is. Scaling a
                    // sample taken with fewer connections down by the ratio is
                    // exactly the link-limited answer and is pessimistic for a
                    // capped source, so it is safe under both. Scaling upwards is
                    // only right for the link-limited one, so a sample taken with
                    // more connections open is carried across unchanged instead.
                    val best = rates.entries
                        .filter { it.key.host == host && fresh(it.value) }
                        .maxByOrNull { it.value.atNanos }
                    when {
                        best == null -> null
                        best.key.connections < want ->
                            (best.value.bytesPerSecond * best.key.connections / want).toLong()
                        else -> best.value.bytesPerSecond.toLong()
                    }
                }
            }
        }

        private fun prune(now: Long) {
            val cutoff = now - MEASURE_WINDOW_NANOS
            while (samples.isNotEmpty() && samples.first().first < cutoff) {
                windowBytes -= samples.removeFirst().second
            }
            while (busy.isNotEmpty() && busy.first().second < cutoff) {
                busy.removeFirst()
            }
        }

        /** Wall nanos inside the window during which something was transferring. */
        private fun busyNanos(now: Long): Long {
            val cutoff = now - MEASURE_WINDOW_NANOS
            var total = 0L
            for ((from, to) in busy) {
                total += (to - maxOf(from, cutoff)).coerceAtLeast(0L)
            }
            if (openCount > 0) total += (now - maxOf(openSinceNanos, cutoff)).coerceAtLeast(0L)
            return total
        }

        /**
         * Aggregate throughput across every upstream, in bytes per second, or null
         * when too little of the window was spent transferring to divide by.
         */
        private fun measuredBytesPerSecond(): Long? {
            val now = System.nanoTime()
            return synchronized(meter) {
                prune(now)
                val transferring = busyNanos(now)
                if (transferring < MIN_MEASURE_NANOS || windowBytes <= 0L) {
                    null
                } else {
                    (windowBytes * NANOS_PER_SECOND / transferring).toLong()
                }
            }
        }
        // <-- AM (MEASURE_SERVED_RATE)

        /**
         * The download's allowance right now, or null for uncapped.
         *
         * Uncapped whenever playback is not streaming, or its buffer is at or near
         * target - the cases where a download costs playback nothing.
         */
        private fun limitBytesPerSecond(): Long? {
            if (PlayerMediaHolder.playbackStarved.value) return STARVED_FLOOR_BYTES_PER_SECOND
            val fill = PlayerMediaHolder.playbackBufferFill.value ?: return null
            if (fill >= HEALTHY_BUFFER_FILL) return null

            // Linear from the floor share at empty to the full measured rate at a
            // healthy buffer. Deliberately simple: the input is noisy and a
            // cleverer curve would be false precision.
            val share = MIN_DOWNLOAD_SHARE +
                (1f - MIN_DOWNLOAD_SHARE) * (fill / HEALTHY_BUFFER_FILL)
            // AM (MEASURE_SERVED_RATE): an unknown rate is no basis for a share, so
            // it holds the download at the floor - the same place the old zero put
            // it, now reached only when nothing has actually been transferring.
            val measured = measuredBytesPerSecond() ?: return STARVED_FLOOR_BYTES_PER_SECOND
            if (measured <= 0L) return STARVED_FLOOR_BYTES_PER_SECOND
            return (measured * share).toLong().coerceAtLeast(STARVED_FLOOR_BYTES_PER_SECOND)
        }

        fun acquire(bytes: Int) {
            while (true) {
                val limit = limitBytesPerSecond() ?: return
                synchronized(lock) {
                    val now = System.nanoTime()
                    val elapsedSeconds = (now - lastRefillNanos) / NANOS_PER_SECOND
                    lastRefillNanos = now
                    val capacity = maxOf(limit.toDouble(), bytes.toDouble())
                    tokens = minOf(capacity, tokens + elapsedSeconds * limit)
                    if (tokens >= bytes) {
                        tokens -= bytes
                        return
                    }
                }
                Thread.sleep(THROTTLE_WAIT_MS)
            }
        }
    }

    private const val BACKLOG = 8
    private const val CHUNK_BYTES = 32 * 1024

    // AM (PRELOAD_PLAYLISTS) -->
    /**
     * How many manifests to remember. At roughly 17 KB for a 24-minute episode
     * and a few hundred bytes for a master, 256 of them is a few megabytes -
     * enough to cover a long queue and every episode revisited in a session.
     */
    private const val PLAYLIST_CACHE_ENTRIES = 256

    /** A manifest larger than this is not one worth holding in memory. */
    private const val PLAYLIST_MAX_CHARS = 2 * 1024 * 1024

    /**
     * How many opening segments to fetch ahead. Two, because that is what the
     * HLS demuxer reads before it starts; a third would be bandwidth spent on an
     * episode that may never be reached.
     */
    private const val WARM_SEGMENT_COUNT = 2

    /**
     * A segment larger than this is not warmed. These go to disk through
     * MediaCache and are bounded by its own ceiling, but a single oversized
     * object should not be pulled in whole on an episode nobody asked for yet.
     */
    private const val WARM_SEGMENT_MAX_BYTES = 24L * 1024 * 1024

    // AM (PRELOAD_PROGRESSIVE_FILES)
    /**
     * How much of a progressive file is warmed: a faststart header and the
     * opening seconds at the bitrates these entries run at, which is what the
     * demuxer reads before it will start. Storage is the cheap side of this.
     */
    private const val WARM_FILE_HEAD_BYTES = 1024L * 1024

    /**
     * How long a warm waits for the active video's buffer to be comfortably
     * ahead before giving up on this cycle.
     *
     * A minute is long enough to cover an ordinary dip and short enough that a
     * thread is not parked for the length of an episode. Giving up costs
     * nothing: the prefetch loop comes back.
     */
    private const val WARM_BUFFER_WAIT_MS = 60_000L

    private const val WARM_BUFFER_POLL_MS = 500L
    // <-- AM (PRELOAD_PLAYLISTS)
    private const val SOCKET_TIMEOUT_MS = 30_000
    private val UPSTREAM_READ_TIMEOUT: Duration = Duration.ofSeconds(60)
    private const val MAX_REQUEST_LINE = 8 * 1024
    private const val THROTTLE_WAIT_MS = 20L
    private const val MAX_QUALITY_KEY_LENGTH = 24
    private const val NANOS_PER_SECOND = 1_000_000_000.0

    // AM (MEASURED_BANDWIDTH_SHARE) -->
    /** Buffer fill at or above which a download is not capped at all. */
    private const val HEALTHY_BUFFER_FILL = 0.8f

    /** Share of measured throughput a download keeps with an empty buffer. */
    private const val MIN_DOWNLOAD_SHARE = 0.05f

    /** Absolute floor, so a throttled download still progresses and does not time out. */
    private const val STARVED_FLOOR_BYTES_PER_SECOND = 64_000L

    // AM (PLAYER_LEADS_DOWNLOAD_FOLLOWS) -->
    /** How recently playback must have fetched to still count as leading. */
    private val FOLLOW_WINDOW_NANOS = 3L * 1_000_000_000L

    private const val FOLLOW_POLL_MS = 100L
    // <-- AM (PLAYER_LEADS_DOWNLOAD_FOLLOWS)

    // AM (TRUST_ONLY_HONOURED_RANGES) -->
    private const val HTTP_OK = 200
    private const val HTTP_PARTIAL_CONTENT = 206
    // <-- AM (TRUST_ONLY_HONOURED_RANGES)

    private const val MEASURE_WINDOW_SECONDS = 10.0
    private const val MEASURE_WINDOW_NANOS = (MEASURE_WINDOW_SECONDS * 1_000_000_000L).toLong()
    // <-- AM (MEASURED_BANDWIDTH_SHARE)

    // AM (MEASURE_SERVED_RATE) -->
    /**
     * Busy time below which the window has nothing worth dividing by, and the
     * aggregate rate is unknown rather than low. A quarter-second is several
     * chunks at any rate a video plays at.
     */
    private const val MIN_MEASURE_NANOS = 250_000_000L

    /**
     * How long a span of a continuing transfer must run to be a rate.
     *
     * Duration is what makes a span honest, and there is deliberately no byte
     * threshold that can complete one sooner. A rule that let 512 KB close a
     * span whatever its duration measured a TCP burst out of a filled socket
     * buffer - milliseconds of it - and reported several times what the link
     * sustains. A second is tens of round trips, over which the bursts average.
     */
    private const val RATE_SAMPLE_NANOS = 1_000_000_000L

    /**
     * Shortest whole transfer that may be sampled as one.
     *
     * A fetch-ahead of a megabyte or two finishes well inside a second, so on a
     * fast link almost nothing would ever be sampled if a second were required
     * of every span - a 1.2 MB top-up over a 6 MB/s link is about 200ms, and
     * those top-ups are nearly all of the traffic once a buffer is established.
     *
     * A completed transfer may be measured this short because its window starts
     * where the response does. There is no backlog in the socket for it to
     * mistake for speed: the server cannot send before the request, and the read
     * loop starts the moment the headers land, so nothing has had time to pile
     * up. What it measures instead is the whole arrival including its ramp,
     * which under-reports. That is exactly what an interior window cannot claim,
     * and the difference between the two is the whole reason this floor can be a
     * tenth of a second while a span's is a full one.
     */
    private const val RATE_MIN_SPAN_NANOS = 100_000_000L

    /**
     * Size at which a whole transfer may be sampled on its size alone, over the
     * short floor rather than the full second.
     *
     * AM (MEASURE_SLOW_SPANS): this is all it is for now. It was a floor under
     * every sample, which silenced the measurement in proportion to how slow the
     * link had become - the one quantity the estimate exists to track.
     */
    private const val RATE_SAMPLE_MIN_BYTES = 256L * 1024

    /**
     * Weight on the newest sample. At 0.4 a step change - a source that starts
     * throttling mid-session - is two thirds of the way through after two samples
     * and effectively complete after four, which is the responsiveness a switching
     * decision needs from an estimate it is about to act on.
     */
    private const val RATE_EWMA_ALPHA = 0.4

    /**
     * Past this gap between samples, the previous estimate is treated as
     * describing a link that may no longer be there, so the next sample replaces
     * it outright instead of being blended into it. This is not an expiry: what
     * counts as too old to read is the caller's to say, per call.
     */
    private const val RATE_STALE_NANOS = 5L * 1_000_000_000L

    /** Most (host, connection count) estimates kept at once. */
    private const val MAX_RATE_KEYS = 32
    // <-- AM (MEASURE_SERVED_RATE)
}
// <-- AM (MEDIA_PROXY_SERVER)
