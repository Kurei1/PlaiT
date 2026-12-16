package kurei.plait.app.data.remote

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Helpers for routing between YouTube and SoundCloud IDs/URLs without breaking
 * existing Room schemas or offline filenames (SoundCloud IDs are URL-safe Base64).
 */
object SourceIds {
    private const val SC_PREFIX = "sc_"
    private const val SC_PLAYLIST_PREFIX = "scpl_"

    fun isSoundCloudId(id: String): Boolean =
        id.startsWith(SC_PREFIX) || id.startsWith(SC_PLAYLIST_PREFIX)

    fun isSoundCloudUrl(url: String): Boolean {
        val u = url.trim().lowercase()
        return u.contains("soundcloud.com") || u.contains("on.soundcloud.com") || u.contains("snd.sc")
    }

    private fun stripSoundCloudHost(url: String): String =
        url.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("m.")
            .removePrefix("www.")

    fun encodeSoundCloudTrackId(trackUrl: String): String {
        val clean = stripSoundCloudHost(trackUrl)
        val b64 = Base64.encodeToString(
            clean.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return "$SC_PREFIX$b64"
    }

    fun encodeSoundCloudPlaylistId(playlistUrl: String): String {
        val clean = stripSoundCloudHost(playlistUrl)
        val b64 = Base64.encodeToString(
            clean.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return "$SC_PLAYLIST_PREFIX$b64"
    }

    fun decodeSoundCloudUrl(id: String): String {
        val payload = id.removePrefix(SC_PREFIX).removePrefix(SC_PLAYLIST_PREFIX)
        return runCatching {
            val decoded = String(
                Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                Charsets.UTF_8,
            )
            if (decoded.startsWith("http://") || decoded.startsWith("https://")) decoded else "https://$decoded"
        }.getOrDefault("https://soundcloud.com")
    }

    fun soundCloudUserUrlFromTrackId(videoId: String): String {
        if (!isSoundCloudId(videoId)) return ""
        val full = decodeSoundCloudUrl(videoId)
        val m = Regex("""^https?://(?:www\.|m\.)?soundcloud\.com/([^/?#]+)""").find(full)
        val user = m?.groupValues?.getOrNull(1)?.takeIf {
            it.isNotBlank() && it.lowercase() !in setOf("discover", "stream", "search", "sets", "you", "stations")
        } ?: return ""
        return "https://soundcloud.com/$user"
    }

    fun externalWatchUrl(videoId: String): String =
        if (isSoundCloudId(videoId)) decodeSoundCloudUrl(videoId)
        else "https://www.youtube.com/watch?v=$videoId"
}

data class RemoteTrack(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
)

data class RemotePlaylist(
    val playlistId: String,
    val title: String,
    val declaredCount: Long,
    val tracks: List<RemoteTrack>,
)

data class ImportProgress(
    val connected: Boolean = false,
    val fetchPercent: Int = 0,
    val overallPercent: Int = 0,
    val playlistLabel: String = "",
)

/** Playlist & Profile/Channel extraction through NewPipeExtractor (YouTube & SoundCloud). Always runs on Dispatchers.IO. */
class PlaylistFetcher {
    private val youtube get() = ServiceList.YouTube
    private val soundcloud get() = ServiceList.SoundCloud

    private fun listIdOf(url: String): String? =
        Regex("[?&]list=([A-Za-z0-9_-]+)").find(url)?.groupValues?.getOrNull(1)

    /** Normalizes Mix URLs like youtube.com/playlist?list=RD<videoId> into watch?v=<videoId>&list=RD<videoId> so NewPipe's Mix extractor accepts them. */
    private fun normalizePlaylistUrl(raw: String): String {
        val u = raw.trim()
        if (SourceIds.isSoundCloudUrl(u)) return u
        val listId = listIdOf(u) ?: return u
        if (listId.startsWith("RD") && !u.contains("v=")) {
            val vid = when {
                listId.startsWith("RDAMVM") && listId.length >= 17 -> listId.substring(6, 17)
                listId.startsWith("RDMM") && listId.length >= 15 -> listId.substring(4, 15)
                listId.length == 13 -> listId.substring(2)
                else -> ""
            }
            if (vid.length == 11) return "https://www.youtube.com/watch?v=$vid&list=$listId"
        }
        return u
    }

    /** Follows redirects on shortlinks like on.soundcloud.com/... or snd.sc/... */
    suspend fun resolveShortlink(rawUrl: String): String = withContext(Dispatchers.IO) {
        val u = rawUrl.trim()
        val lower = u.lowercase()
        if (!lower.contains("on.soundcloud.com") && !lower.contains("snd.sc")) return@withContext u
        runCatching {
            var current = u
            repeat(5) {
                val req = okhttp3.Request.Builder()
                    .url(current)
                    .header("User-Agent", OkHttpDownloader.USER_AGENT)
                    .build()
                PlaitNetwork.noRedirectClient.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val loc = resp.header("Location")
                    if (code in 300..399 && !loc.isNullOrBlank()) {
                        current = URL(URL(current), loc).toString()
                    } else {
                        return@runCatching current
                    }
                }
            }
            current
        }.getOrDefault(u)
    }

    /**
     * Strips trailing profile tab paths (e.g. `/tracks`, `/likes`, `/videos`, `/shorts`)
     * and returns `(baseChannelUrl, tabHint)` if the URL looks like a channel/profile.
     */
    private fun parseChannelTarget(rawUrl: String): Pair<String, String?>? {
        val u = rawUrl.trim().substringBefore("?").trimEnd('/')
        val lower = u.lowercase()
        val sc = SourceIds.isSoundCloudUrl(u)
        if (sc) {
            val scTabs = listOf("/tracks", "/popular-tracks", "/likes", "/reposts", "/albums", "/sets")
            for (tab in scTabs) {
                if (lower.endsWith(tab)) {
                    val base = u.dropLast(tab.length)
                    if (runCatching { soundcloud.channelLHFactory.acceptUrl(base) }.getOrDefault(false)) {
                        return base to tab.removePrefix("/")
                    }
                }
            }
            if (runCatching { soundcloud.channelLHFactory.acceptUrl(u) }.getOrDefault(false)) {
                return u to null
            }
        } else {
            val ytTabs = listOf("/videos", "/shorts", "/streams", "/playlists", "/featured", "/releases")
            for (tab in ytTabs) {
                if (lower.endsWith(tab)) {
                    val base = u.dropLast(tab.length)
                    if (runCatching { youtube.channelLHFactory.acceptUrl(base) }.getOrDefault(false)) {
                        return base to tab.removePrefix("/")
                    }
                }
            }
            if (runCatching { youtube.channelLHFactory.acceptUrl(u) }.getOrDefault(false)) {
                return u to null
            }
        }
        return null
    }

    fun isPlaylistUrl(url: String): Boolean {
        val u = normalizePlaylistUrl(url)
        val sc = SourceIds.isSoundCloudUrl(u)
        val isExplicitPlaylist = if (sc) {
            runCatching { soundcloud.playlistLHFactory.acceptUrl(u) }.getOrDefault(false)
        } else {
            runCatching { youtube.playlistLHFactory.acceptUrl(u) }.getOrDefault(false)
        }
        if (isExplicitPlaylist) return true
        return parseChannelTarget(u) != null
    }

    suspend fun fetchVideo(url: String): RemoteTrack = withContext(Dispatchers.IO) {
        val resolved = resolveShortlink(url.trim())
        val sc = SourceIds.isSoundCloudUrl(resolved)
        val service = if (sc) soundcloud else youtube
        val extractor = service.getStreamExtractor(resolved)
        extractor.fetchPage()
        val videoId = if (sc) {
            SourceIds.encodeSoundCloudTrackId(extractor.url.ifBlank { resolved })
        } else {
            extractor.id
        }
        RemoteTrack(
            videoId = videoId,
            title = extractor.name ?: videoId,
            channel = extractor.uploaderName.orEmpty(),
            durationSeconds = extractor.length.coerceAtLeast(0),
            thumbnailUrl = extractor.thumbnails.maxByOrNull { it.width }?.url
                ?: extractor.thumbnails.firstOrNull()?.url,
        )
    }

    suspend fun fetch(
        url: String,
        onProgress: (ImportProgress) -> Unit = {},
    ): RemotePlaylist = withContext(Dispatchers.IO) {
        val resolved = resolveShortlink(url.trim())
        val normalized = normalizePlaylistUrl(resolved)
        val sc = SourceIds.isSoundCloudUrl(normalized)
        val service = if (sc) soundcloud else youtube

        val isExplicitPlaylist = if (sc) {
            runCatching { soundcloud.playlistLHFactory.acceptUrl(normalized) }.getOrDefault(false)
        } else {
            runCatching { youtube.playlistLHFactory.acceptUrl(normalized) }.getOrDefault(false)
        }

        if (!isExplicitPlaylist) {
            val channelTarget = parseChannelTarget(normalized)
            if (channelTarget != null) {
                return@withContext fetchChannelAsPlaylist(
                    service = service,
                    isSoundCloud = sc,
                    channelUrl = channelTarget.first,
                    tabHint = channelTarget.second,
                    onProgress = onProgress,
                )
            }
        }

        val isMix = !sc && listIdOf(normalized)?.startsWith("RD") == true
        onProgress(ImportProgress(connected = false, fetchPercent = 0, overallPercent = 10))

        val extractor = service.getPlaylistExtractor(normalized)
        extractor.fetchPage()
        currentCoroutineContext().ensureActive()

        val declared = extractor.streamCount
        val items = ArrayList<StreamInfoItem>()
        var page = extractor.initialPage
        items += page.items

        fun calcFetchPct(count: Int, done: Boolean): Int {
            if (done) return 100
            if (declared > 0) return ((count * 100L) / declared).toInt().coerceIn(5, 98)
            return (25 + count / 2).coerceAtMost(95)
        }

        var fPct = calcFetchPct(items.size, !page.hasNextPage() || (isMix && items.size >= 75))
        onProgress(ImportProgress(connected = true, fetchPercent = fPct, overallPercent = 30 + (fPct * 65) / 100, playlistLabel = extractor.name))

        // getInitialPage() only returns the first page — walk every following page (cap Mixes so infinite radios finish).
        var pages = 1
        while (page.hasNextPage() && (!isMix || (pages < 3 && items.size < 75))) {
            currentCoroutineContext().ensureActive()
            page = extractor.getPage(page.nextPage)
            items += page.items
            pages++
            fPct = calcFetchPct(items.size, !page.hasNextPage() || (isMix && (pages >= 3 || items.size >= 75)))
            onProgress(ImportProgress(connected = true, fetchPercent = fPct, overallPercent = 30 + (fPct * 65) / 100, playlistLabel = extractor.name))
        }

        val tracks = items.mapNotNull { item ->
            val id = if (sc) {
                val trackUrl = item.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SourceIds.encodeSoundCloudTrackId(trackUrl)
            } else {
                runCatching { youtube.streamLHFactory.getId(item.url) }.getOrNull()
                    ?: return@mapNotNull null
            }
            RemoteTrack(
                videoId = id,
                title = item.name ?: id,
                channel = item.uploaderName.orEmpty(),
                durationSeconds = item.duration.coerceAtLeast(0),
                thumbnailUrl = item.thumbnails.maxByOrNull { it.width }?.url
                    ?: item.thumbnails.firstOrNull()?.url,
            )
        }.distinctBy { it.videoId }

        if (tracks.isEmpty()) {
            throw IllegalStateException(
                "Extractor returned 0 playable tracks (raw items: ${items.size}, declared: ${extractor.streamCount})"
            )
        }

        onProgress(ImportProgress(connected = true, fetchPercent = 100, overallPercent = 98, playlistLabel = extractor.name))

        val playlistId = if (sc) {
            SourceIds.encodeSoundCloudPlaylistId(extractor.url.ifBlank { normalized })
        } else {
            extractor.id
        }

        RemotePlaylist(
            playlistId = playlistId,
            title = extractor.name,
            declaredCount = extractor.streamCount,
            tracks = tracks,
        )
    }

    private suspend fun fetchChannelAsPlaylist(
        service: org.schabi.newpipe.extractor.StreamingService,
        isSoundCloud: Boolean,
        channelUrl: String,
        tabHint: String?,
        onProgress: (ImportProgress) -> Unit,
    ): RemotePlaylist {
        onProgress(ImportProgress(connected = false, fetchPercent = 0, overallPercent = 10))
        val channelExtractor = service.getChannelExtractor(channelUrl)
        channelExtractor.fetchPage()
        currentCoroutineContext().ensureActive()

        val accountName = channelExtractor.name?.takeIf { it.isNotBlank() } ?: "Profile"
        val tabs = channelExtractor.tabs
        val desiredFilter = when (tabHint?.lowercase()) {
            "likes" -> ChannelTabs.LIKES
            "shorts" -> ChannelTabs.SHORTS
            "streams" -> ChannelTabs.LIVESTREAMS
            else -> if (isSoundCloud) ChannelTabs.TRACKS else ChannelTabs.VIDEOS
        }
        val selectedTab = tabs.firstOrNull { desiredFilter in it.contentFilters }
            ?: tabs.firstOrNull { ChannelTabs.TRACKS in it.contentFilters || ChannelTabs.VIDEOS in it.contentFilters }
            ?: tabs.firstOrNull()
            ?: throw IllegalStateException("No playable tracks tab found for $accountName")

        val tabExtractor = service.getChannelTabExtractor(selectedTab)
        tabExtractor.fetchPage()
        currentCoroutineContext().ensureActive()

        val items = ArrayList<StreamInfoItem>()
        var page = tabExtractor.initialPage
        items += page.items.filterIsInstance<StreamInfoItem>()

        var pages = 1
        var fPct = if (!page.hasNextPage() || items.size >= 200) 100 else 30
        onProgress(ImportProgress(connected = true, fetchPercent = fPct, overallPercent = 30 + (fPct * 65) / 100, playlistLabel = accountName))

        while (page.hasNextPage() && pages < 10 && items.size < 200) {
            currentCoroutineContext().ensureActive()
            page = tabExtractor.getPage(page.nextPage)
            items += page.items.filterIsInstance<StreamInfoItem>()
            pages++
            fPct = if (!page.hasNextPage() || pages >= 10 || items.size >= 200) 100 else (30 + pages * 7).coerceAtMost(95)
            onProgress(ImportProgress(connected = true, fetchPercent = fPct, overallPercent = 30 + (fPct * 65) / 100, playlistLabel = accountName))
        }

        val tracks = items.mapNotNull { item ->
            val id = if (isSoundCloud) {
                val trackUrl = item.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SourceIds.encodeSoundCloudTrackId(trackUrl)
            } else {
                runCatching { youtube.streamLHFactory.getId(item.url) }.getOrNull()
                    ?: return@mapNotNull null
            }
            RemoteTrack(
                videoId = id,
                title = item.name ?: id,
                channel = item.uploaderName.orEmpty().ifBlank { accountName },
                durationSeconds = item.duration.coerceAtLeast(0),
                thumbnailUrl = item.thumbnails.maxByOrNull { it.width }?.url
                    ?: item.thumbnails.firstOrNull()?.url,
            )
        }.distinctBy { it.videoId }

        if (tracks.isEmpty()) {
            throw IllegalStateException("No playable tracks found on $accountName's profile.")
        }

        onProgress(ImportProgress(connected = true, fetchPercent = 100, overallPercent = 98, playlistLabel = accountName))

        val playlistKey = if (tabHint.equals("likes", ignoreCase = true)) "$channelUrl/likes" else channelUrl
        val playlistId = if (isSoundCloud) {
            SourceIds.encodeSoundCloudPlaylistId(playlistKey)
        } else {
            "ch_${channelExtractor.id}"
        }

        return RemotePlaylist(
            playlistId = playlistId,
            title = accountName,
            declaredCount = tracks.size.toLong(),
            tracks = tracks,
        )
    }
}

/**
 * Resolves a videoId to a fresh direct audio URL. Stream URLs are IP-bound and expire,
 * so they are only cached in memory (short TTL) and never persisted.
 */
data class ResolvedStream(val url: String, val isHls: Boolean)

class StreamUrlResolver(
    private val useLowBitrate: () -> Boolean = { false },
) {
    private data class Cached(val stream: ResolvedStream, val at: Long)

    private val cache = ConcurrentHashMap<String, Cached>()

    /** Blocking – called from ExoPlayer's loader thread. */
    fun resolve(videoId: String): String = resolveStream(videoId).url

    fun resolveStream(videoId: String): ResolvedStream {
        val lowBitrate = useLowBitrate()
        val cacheKey = if (lowBitrate) "$videoId:low" else "$videoId:hq"
        val now = System.currentTimeMillis()
        cache[cacheKey]?.let { if (now - it.at < TTL_MS) return it.stream }

        try {
            val isSc = SourceIds.isSoundCloudId(videoId)
            val extractor = if (isSc) {
                ServiceList.SoundCloud.getStreamExtractor(SourceIds.decodeSoundCloudUrl(videoId))
            } else {
                ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=$videoId")
            }
            extractor.fetchPage()
            val progressive = extractor.audioStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                .filter { s ->
                    val suf = s.format?.suffix
                    if (isSc) suf == "mp3" || suf == "m4a" || suf == "ogg" || suf == "opus" else suf == "m4a" || suf == "webm"
                }

            val best: AudioStream = if (lowBitrate) {
                // Data Saver: prefer lowest crisp ~48–64 kbps Opus/audio stream (~60% less data)
                progressive.filter { it.averageBitrate in 40..80 }.minByOrNull { it.averageBitrate }
                    ?: progressive.filter { it.averageBitrate > 0 }.minByOrNull { it.averageBitrate }
                    ?: progressive.firstOrNull()
            } else {
                progressive.maxByOrNull { it.averageBitrate }
            }
                ?: extractor.audioStreams.firstOrNull { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                ?: if (isSc) {
                    val scAll = extractor.audioStreams.filter { it.isUrl }
                    (if (lowBitrate) scAll.filter { it.averageBitrate > 0 }.minByOrNull { it.averageBitrate } else scAll.maxByOrNull { it.averageBitrate })
                        ?: scAll.firstOrNull()
                } else {
                    null
                }
                ?: throw IOException("No playable audio stream for $videoId")
            val url = best.content
            val isHls = best.deliveryMethod == DeliveryMethod.HLS || url.contains(".m3u8", ignoreCase = true)
            val resolved = ResolvedStream(url, isHls)
            cache[cacheKey] = Cached(resolved, now)
            return resolved
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Stream resolution failed for $videoId: ${e.message}", e)
        }
    }

    companion object {
        private const val TTL_MS = 60L * 60 * 1000 // 1h, well below expiry
    }
}
