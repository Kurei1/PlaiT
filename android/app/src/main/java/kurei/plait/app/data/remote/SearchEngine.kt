package kurei.plait.app.data.remote

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kurei.plait.app.data.local.TrackEntity
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabExtractor
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem

enum class SearchSource(val id: String, val label: String, val shortTag: String) {
    ALL("all", "All", "ALL"),
    YOUTUBE("yt", "YouTube", "YT"),
    SOUNDCLOUD("sc", "SoundCloud", "SC");

    companion object {
        fun from(id: String?) = entries.firstOrNull { it.id == id } ?: ALL
    }
}

enum class SearchContentType(val id: String, val label: String) {
    AUDIO("audio", "Audio"),
    PLAYLISTS("playlists", "Playlists"),
    PROFILES("profiles", "Profiles"),
}

data class SearchProfileResult(
    val name: String,
    val channelUrl: String,
    val avatarUrl: String?,
    val subscriberCount: Long,
    val source: SearchSource, // YOUTUBE or SOUNDCLOUD
)

data class SearchAudioResult(
    val videoId: String,
    val title: String,
    val channel: String,
    val channelUrl: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    val source: SearchSource, // YOUTUBE or SOUNDCLOUD
) {
    fun toTrackEntity(): TrackEntity = TrackEntity(
        id = 0,
        playlistId = "",
        videoId = videoId,
        title = title,
        channel = channel,
        durationSeconds = durationSeconds,
        thumbnailUrl = thumbnailUrl,
    )
}

data class SearchPlaylistResult(
    val playlistUrl: String,
    val title: String,
    val uploader: String,
    val itemCount: Long,
    val thumbnailUrl: String?,
    val source: SearchSource, // YOUTUBE or SOUNDCLOUD
)

data class SearchHistoryEntry(
    val query: String,
    val source: SearchSource,
)

data class FollowedCreator(
    val id: String,
    val name: String,
    val channelUrl: String,
    val source: SearchSource, // YOUTUBE or SOUNDCLOUD
    val avatarUrl: String = "",
    val lastSeenVideoId: String = "",
    val lastCheckedAt: Long = 0L,
    val notifyEnabled: Boolean = true,
)

data class ListeningHistoryEntry(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String?,
    val positionMs: Long,
    val durationMs: Long,
    val playedAtMs: Long,
) {
    fun toTrackEntity(): TrackEntity = TrackEntity(
        id = 0,
        playlistId = "",
        videoId = videoId,
        title = title,
        channel = channel,
        durationSeconds = (durationMs / 1000L).coerceAtLeast(0L),
        thumbnailUrl = thumbnailUrl,
    )
}

data class CreatorProfileData(
    val name: String,
    val channelUrl: String,
    val source: SearchSource,
    val avatarUrl: String?,
    val bannerUrl: String?,
    val subscriberCount: Long,
    val uploads: List<SearchAudioResult>,
    val totalUploadsLabel: String = "",
)

/**
 * Stateful pagination session for a Creator Profile page (YouTube-style auto-loading infinite scroll).
 */
class CreatorProfileSession(
    val initialProfile: CreatorProfileData,
    private val tabExtractor: ChannelTabExtractor?,
    private var nextPage: Page?,
    private val source: SearchSource,
) {
    val hasMore: Boolean get() = tabExtractor != null && nextPage != null

    suspend fun loadNextPage(): List<SearchAudioResult> = withContext(Dispatchers.IO) {
        val ex = tabExtractor ?: return@withContext emptyList()
        val page = nextPage ?: return@withContext emptyList()
        runCatching {
            val res = ex.getPage(page)
            nextPage = res.nextPage
            res.items
                .filterIsInstance<StreamInfoItem>()
                .mapNotNull { OnlineSearchEngine.toAudioResultInternal(it, source) }
        }.getOrElse {
            nextPage = null
            emptyList()
        }
    }
}

/**
 * Universal online search engine (YouTube + SoundCloud) built on NewPipeExtractor.
 * Supports narrowing to Audio-only or Playlists-only on both platforms.
 */
object OnlineSearchEngine {

    private fun ytVideoIdFromUrl(url: String): String {
        val m = Regex("""(?:v=|youtu\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})""").find(url)
        return m?.groupValues?.getOrNull(1) ?: url.substringAfterLast('/').substringBefore('?')
    }

    internal fun toAudioResultInternal(item: StreamInfoItem, source: SearchSource): SearchAudioResult? =
        toAudioResult(item, source)

    private fun toAudioResult(item: StreamInfoItem, source: SearchSource): SearchAudioResult? {
        val url = item.url ?: return null
        val vid = if (source == SearchSource.SOUNDCLOUD) {
            SourceIds.encodeSoundCloudTrackId(url)
        } else {
            ytVideoIdFromUrl(url)
        }
        if (vid.isBlank()) return null
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
            ?: item.thumbnails.firstOrNull()?.url
            ?: if (source == SearchSource.YOUTUBE) "https://i.ytimg.com/vi/$vid/hqdefault.jpg" else null
        return SearchAudioResult(
            videoId = vid,
            title = item.name?.trim().orEmpty().ifBlank { "Untitled" },
            channel = item.uploaderName?.trim().orEmpty(),
            channelUrl = item.uploaderUrl?.trim().orEmpty(),
            durationSeconds = item.duration.coerceAtLeast(0L),
            thumbnailUrl = thumb,
            source = source,
        )
    }

    private fun toPlaylistResult(item: PlaylistInfoItem, source: SearchSource): SearchPlaylistResult? {
        val url = item.url ?: return null
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
            ?: item.thumbnails.firstOrNull()?.url
        return SearchPlaylistResult(
            playlistUrl = url,
            title = item.name?.trim().orEmpty().ifBlank { "Untitled Playlist" },
            uploader = item.uploaderName?.trim().orEmpty(),
            itemCount = item.streamCount.coerceAtLeast(0L),
            thumbnailUrl = thumb,
            source = source,
        )
    }

    private suspend fun searchSingleAudio(query: String, source: SearchSource, limit: Int): List<SearchAudioResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val service = if (source == SearchSource.SOUNDCLOUD) ServiceList.SoundCloud else ServiceList.YouTube
                val filter = if (source == SearchSource.SOUNDCLOUD) listOf("tracks") else listOf("videos")
                val extractor = service.getSearchExtractor(query, filter, "")
                extractor.fetchPage()
                extractor.initialPage.items
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull { toAudioResult(it, source) }
                    .take(limit)
            }.getOrDefault(emptyList())
        }

    private suspend fun searchSinglePlaylists(query: String, source: SearchSource, limit: Int): List<SearchPlaylistResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val service = if (source == SearchSource.SOUNDCLOUD) ServiceList.SoundCloud else ServiceList.YouTube
                val extractor = service.getSearchExtractor(query, listOf("playlists"), "")
                extractor.fetchPage()
                extractor.initialPage.items
                    .filterIsInstance<PlaylistInfoItem>()
                    .mapNotNull { toPlaylistResult(it, source) }
                    .take(limit)
            }.getOrDefault(emptyList())
        }

    suspend fun searchAudio(query: String, source: SearchSource): List<SearchAudioResult> = coroutineScope {
        when (source) {
            SearchSource.YOUTUBE -> searchSingleAudio(query, SearchSource.YOUTUBE, 25)
            SearchSource.SOUNDCLOUD -> searchSingleAudio(query, SearchSource.SOUNDCLOUD, 25)
            SearchSource.ALL -> {
                val yt = async { searchSingleAudio(query, SearchSource.YOUTUBE, 15) }
                val sc = async { searchSingleAudio(query, SearchSource.SOUNDCLOUD, 15) }
                interleave(yt.await(), sc.await())
            }
        }
    }

    private val scHttp get() = PlaitNetwork.client

    private fun upgradeSoundCloudImage(url: String?): String? {
        val u = url?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return u
            .replace("-large.", "-t500x500.")
            .replace("-badge.", "-t500x500.")
            .replace("-t50x50.", "-t500x500.")
            .replace("-t120x120.", "-t500x500.")
    }

    private data class ScPageStats(
        val avatarUrl: String?,
        val followersCount: Long,
        val trackCount: Long,
    )

    private fun fetchSoundCloudPageStats(profileUrl: String): ScPageStats? {
        if (!profileUrl.startsWith("http")) return null
        return runCatching {
            val req = okhttp3.Request.Builder()
                .url(profileUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            scHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val html = resp.body?.string().orEmpty()
                val ogMatch = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)
                    ?: Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:image["']""", RegexOption.IGNORE_CASE).find(html)
                val ogAv = ogMatch?.groupValues?.getOrNull(1)?.trim()?.takeIf {
                    it.isNotBlank() && !it.contains("sc_logo", ignoreCase = true)
                }
                val jsonAv = Regex(""""avatar_url"\s*:\s*"(https?:[^"]+)"""").find(html)?.groupValues?.getOrNull(1)
                    ?.replace("\\u002F", "/")?.replace("\\/", "/")
                val avatar = upgradeSoundCloudImage(ogAv ?: jsonAv)
                val followers = Regex(""""followers_count"\s*:\s*(\d+)""").find(html)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
                val tracks = Regex(""""track_count"\s*:\s*(\d+)""").find(html)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
                ScPageStats(avatar, followers, tracks)
            }
        }.getOrNull()
    }

    private fun fetchYouTubeVideoCountLabel(channelUrl: String): String {
        if (!channelUrl.startsWith("http")) return ""
        return runCatching {
            val req = okhttp3.Request.Builder()
                .url(channelUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            scHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                val html = resp.body?.string().orEmpty()
                // Strictly scope to the channel's own pageHeaderViewModel so featured channels / playlists are never matched
                val headerIdx = html.indexOf("\"pageHeaderViewModel\":{\"title\":")
                if (headerIdx >= 0) {
                    val slice = html.substring(headerIdx, (headerIdx + 3500).coerceAtMost(html.length))
                    val m = Regex(""""content"\s*:\s*"(\d[\d.,]*[KMB]?\s+videos?)"""").find(slice)
                    if (m != null) return@use m.groupValues[1].trim()
                }
                // Fallback for legacy c4TabbedHeaderRenderer
                val c4Idx = html.indexOf("\"c4TabbedHeaderRenderer\":")
                if (c4Idx >= 0) {
                    val slice = html.substring(c4Idx, (c4Idx + 3500).coerceAtMost(html.length))
                    val runsMatch = Regex(""""videos?CountText"\s*:\s*\{\s*"runs"\s*:\s*\[\s*\{\s*"text"\s*:\s*"([^"]+)"\s*\}\s*,\s*\{\s*"text"\s*:\s*"([^"]+)"\s*\}""").find(slice)
                    if (runsMatch != null) return@use (runsMatch.groupValues[1] + runsMatch.groupValues[2]).trim()
                }
                ""
            }
        }.getOrDefault("")
    }

    private fun fetchSoundCloudOgImage(profileUrl: String): String? =
        fetchSoundCloudPageStats(profileUrl)?.avatarUrl

    private suspend fun searchSingleProfiles(query: String, source: SearchSource, limit: Int): List<SearchProfileResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val service = if (source == SearchSource.SOUNDCLOUD) ServiceList.SoundCloud else ServiceList.YouTube
                val filter = if (source == SearchSource.SOUNDCLOUD) listOf("users") else listOf("channels")
                val extractor = service.getSearchExtractor(query, filter, "")
                extractor.fetchPage()
                extractor.initialPage.items
                    .filterIsInstance<ChannelInfoItem>()
                    .mapNotNull { ch ->
                        val url = ch.url ?: return@mapNotNull null
                        val name = ch.name?.trim().orEmpty()
                        if (name.isEmpty()) return@mapNotNull null
                        val rawAv = ch.thumbnails.maxByOrNull { it.width }?.url ?: ch.thumbnails.firstOrNull()?.url
                        val av = if (source == SearchSource.SOUNDCLOUD) upgradeSoundCloudImage(rawAv) else rawAv
                        SearchProfileResult(
                            name = name,
                            channelUrl = url,
                            avatarUrl = av,
                            subscriberCount = ch.subscriberCount,
                            source = source,
                        )
                    }
                    .take(limit)
            }.getOrDefault(emptyList())
        }

    suspend fun searchProfiles(query: String, source: SearchSource): List<SearchProfileResult> = coroutineScope {
        when (source) {
            SearchSource.YOUTUBE -> searchSingleProfiles(query, SearchSource.YOUTUBE, 20)
            SearchSource.SOUNDCLOUD -> searchSingleProfiles(query, SearchSource.SOUNDCLOUD, 20)
            SearchSource.ALL -> {
                val yt = async { searchSingleProfiles(query, SearchSource.YOUTUBE, 12) }
                val sc = async { searchSingleProfiles(query, SearchSource.SOUNDCLOUD, 12) }
                interleave(yt.await(), sc.await())
            }
        }
    }

    suspend fun searchPlaylists(query: String, source: SearchSource): List<SearchPlaylistResult> = coroutineScope {
        when (source) {
            SearchSource.YOUTUBE -> searchSinglePlaylists(query, SearchSource.YOUTUBE, 20)
            SearchSource.SOUNDCLOUD -> searchSinglePlaylists(query, SearchSource.SOUNDCLOUD, 20)
            SearchSource.ALL -> {
                val yt = async { searchSinglePlaylists(query, SearchSource.YOUTUBE, 12) }
                val sc = async { searchSinglePlaylists(query, SearchSource.SOUNDCLOUD, 12) }
                interleave(yt.await(), sc.await())
            }
        }
    }

    /** Resolves a creator's avatar URL and channel URL (fast lightweight channel search when URL is unknown). */
    suspend fun resolveCreatorAvatar(name: String, channelUrl: String, source: SearchSource): Pair<String?, String?> =
        withContext(Dispatchers.IO) {
            val isSc = source == SearchSource.SOUNDCLOUD || SourceIds.isSoundCloudUrl(channelUrl)
            val service = if (isSc) ServiceList.SoundCloud else ServiceList.YouTube
            if (channelUrl.isNotBlank()) {
                val direct = runCatching {
                    val ch = service.getChannelExtractor(channelUrl)
                    ch.fetchPage()
                    val rawAv = ch.avatars.maxByOrNull { it.width }?.url ?: ch.avatars.firstOrNull()?.url
                    val avatar = if (isSc) upgradeSoundCloudImage(rawAv) ?: fetchSoundCloudOgImage(channelUrl) else rawAv
                    avatar to channelUrl
                }.getOrNull()
                if (direct?.first != null) return@withContext direct
            }
            // Fast channel/user search by name — prefer exact-name match with the HIGHEST followers/subscribers
            val fromSearch = runCatching {
                val filter = if (isSc) listOf("users") else listOf("channels")
                val ex = service.getSearchExtractor(name, filter, "")
                ex.fetchPage()
                val channels = ex.initialPage.items.filterIsInstance<ChannelInfoItem>()
                val exactMatches = channels.filter { it.name.equals(name, ignoreCase = true) }
                val match = exactMatches.maxByOrNull { it.subscriberCount }
                    ?: channels.filter { it.name.contains(name, ignoreCase = true) }.maxByOrNull { it.subscriberCount }
                    ?: channels.maxByOrNull { it.subscriberCount }
                if (match != null) {
                    val rawAv = match.thumbnails.maxByOrNull { it.width }?.url ?: match.thumbnails.firstOrNull()?.url
                    val avatar = if (isSc) upgradeSoundCloudImage(rawAv) ?: fetchSoundCloudOgImage(match.url.orEmpty()) else rawAv
                    avatar to match.url
                } else null
            }.getOrNull()
            if (fromSearch != null && (!fromSearch.first.isNullOrBlank() || !fromSearch.second.isNullOrBlank())) {
                return@withContext fromSearch
            }

            // SoundCloud fallback: locate exact user profile URL from their uploaded tracks
            if (isSc) {
                val fromTracks = runCatching {
                    val ex = ServiceList.SoundCloud.getSearchExtractor(name, listOf("tracks"), "")
                    ex.fetchPage()
                    val streams = ex.initialPage.items.filterIsInstance<StreamInfoItem>()
                    val hit = streams.firstOrNull { it.uploaderName.equals(name, ignoreCase = true) && !it.uploaderUrl.isNullOrBlank() }
                        ?: streams.firstOrNull { it.uploaderName?.contains(name, ignoreCase = true) == true && !it.uploaderUrl.isNullOrBlank() }
                    val url = hit?.uploaderUrl?.trim().orEmpty()
                    if (url.isNotBlank()) {
                        val ch = ServiceList.SoundCloud.getChannelExtractor(url)
                        ch.fetchPage()
                        val rawAv = ch.avatars.maxByOrNull { it.width }?.url ?: ch.avatars.firstOrNull()?.url
                        val av = upgradeSoundCloudImage(rawAv) ?: fetchSoundCloudOgImage(url)
                        av to url
                    } else null
                }.getOrNull()
                if (fromTracks != null) return@withContext fromTracks
            }
            null to null
        }

    private fun urlMatchesSource(url: String, isSc: Boolean): Boolean {
        if (url.isBlank()) return false
        return if (isSc) SourceIds.isSoundCloudUrl(url) else !SourceIds.isSoundCloudUrl(url)
    }

    /** Loads a full creator profile page + live pagination session for auto-loading infinite scroll. */
    suspend fun openCreatorProfileSession(name: String, channelUrl: String, source: SearchSource): CreatorProfileSession =
        withContext(Dispatchers.IO) {
            val isSc = source == SearchSource.SOUNDCLOUD || (source == SearchSource.ALL && SourceIds.isSoundCloudUrl(channelUrl))
            val actualSrc = if (isSc) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE
            val service = if (isSc) ServiceList.SoundCloud else ServiceList.YouTube

            // Never reuse a URL that belongs to the opposite platform
            var targetUrl = channelUrl.trim().takeIf { urlMatchesSource(it, isSc) }.orEmpty()
            var fallbackAvatar: String? = null
            if (targetUrl.isBlank()) {
                val (av, foundUrl) = resolveCreatorAvatar(name, "", actualSrc)
                fallbackAvatar = av
                if (!foundUrl.isNullOrBlank() && urlMatchesSource(foundUrl, isSc)) {
                    targetUrl = foundUrl
                }
            }

            if (targetUrl.isNotBlank()) {
                val loaded = runCatching {
                    val ch = service.getChannelExtractor(targetUrl)
                    ch.fetchPage()

                    // Fetch real total upload count + backup avatar/followers in parallel
                    val scStats = if (isSc) fetchSoundCloudPageStats(targetUrl) else null
                    val ytCountLabel = if (!isSc) fetchYouTubeVideoCountLabel(targetUrl) else ""

                    val rawAv = ch.avatars.maxByOrNull { it.width }?.url
                        ?: ch.avatars.firstOrNull()?.url
                        ?: fallbackAvatar
                    val avatar = if (isSc) {
                        upgradeSoundCloudImage(rawAv) ?: scStats?.avatarUrl
                    } else rawAv

                    val banner = ch.banners.maxByOrNull { it.width }?.url
                        ?: ch.banners.firstOrNull()?.url

                    val subs = ch.subscriberCount.takeIf { it > 0L } ?: (scStats?.followersCount ?: -1L)
                    val totalLabel = when {
                        isSc && (scStats?.trackCount ?: -1L) > 0L -> "${scStats!!.trackCount} tracks"
                        !isSc && ytCountLabel.isNotBlank() -> ytCountLabel
                        else -> ""
                    }

                    val tab = ch.tabs.firstOrNull {
                        it.contentFilters.any { f -> f.equals("videos", true) || f.equals("tracks", true) }
                    } ?: ch.tabs.firstOrNull()

                    var tabEx: ChannelTabExtractor? = null
                    var nextPage: Page? = null
                    val uploads = if (tab != null) {
                        val ex = service.getChannelTabExtractor(tab)
                        ex.fetchPage()
                        tabEx = ex
                        val initial = ex.initialPage
                        nextPage = initial.nextPage
                        initial.items
                            .filterIsInstance<StreamInfoItem>()
                            .mapNotNull { toAudioResult(it, actualSrc) }
                            .distinctBy { it.videoId }
                    } else emptyList()

                    val finalUploads = if (uploads.isNotEmpty()) uploads else {
                        val searched = searchSingleAudio(name, actualSrc, 25)
                        val exact = searched.filter { it.channel.equals(name, ignoreCase = true) }
                        if (exact.isNotEmpty()) exact else searched
                    }

                    val profile = CreatorProfileData(
                        name = ch.name?.takeIf { it.isNotBlank() } ?: name,
                        channelUrl = targetUrl,
                        source = actualSrc,
                        avatarUrl = avatar,
                        bannerUrl = banner,
                        subscriberCount = subs,
                        uploads = finalUploads,
                        totalUploadsLabel = totalLabel,
                    )
                    CreatorProfileSession(profile, tabEx, nextPage, actualSrc)
                }.getOrNull()
                if (loaded != null) return@withContext loaded
            }

            // Fallback if channel extractor fails
            val fallbackUploads = searchSingleAudio(name, actualSrc, 25)
            val fallbackProfile = CreatorProfileData(
                name = name,
                channelUrl = targetUrl,
                source = actualSrc,
                avatarUrl = fallbackAvatar,
                bannerUrl = null,
                subscriberCount = -1L,
                uploads = fallbackUploads,
                totalUploadsLabel = "",
            )
            CreatorProfileSession(fallbackProfile, null, null, actualSrc)
        }

    /** Fetches latest uploads from a followed creator (uses channel URL if available, else searches creator name). */
    suspend fun fetchLatestFromCreator(creator: FollowedCreator, limit: Int = 5): List<SearchAudioResult> =
        withContext(Dispatchers.IO) {
            if (creator.channelUrl.isNotBlank()) {
                val direct = runCatching {
                    val isSc = creator.source == SearchSource.SOUNDCLOUD || SourceIds.isSoundCloudUrl(creator.channelUrl)
                    val service = if (isSc) ServiceList.SoundCloud else ServiceList.YouTube
                    val ch = service.getChannelExtractor(creator.channelUrl)
                    ch.fetchPage()
                    val tab = ch.tabs.firstOrNull {
                        it.contentFilters.any { f -> f.equals("videos", true) || f.equals("tracks", true) }
                    } ?: ch.tabs.firstOrNull()
                    if (tab != null) {
                        val tabEx = service.getChannelTabExtractor(tab)
                        tabEx.fetchPage()
                        tabEx.initialPage.items
                            .filterIsInstance<StreamInfoItem>()
                            .mapNotNull { toAudioResult(it, if (isSc) SearchSource.SOUNDCLOUD else SearchSource.YOUTUBE) }
                            .take(limit)
                    } else emptyList()
                }.getOrDefault(emptyList())
                if (direct.isNotEmpty()) return@withContext direct
            }
            // Fallback: search by creator name on their source
            val src = if (creator.source == SearchSource.ALL) SearchSource.YOUTUBE else creator.source
            searchSingleAudio(creator.name, src, limit)
        }

    /** Searches videos from a specific creator using a query (for channel profile search). */
    suspend fun searchChannelVideos(creatorName: String, query: String, source: SearchSource): List<SearchAudioResult> {
        val src = if (source == SearchSource.ALL) SearchSource.YOUTUBE else source
        val combined = "$creatorName ${query.trim()}".trim()
        val raw = searchSingleAudio(combined, src, 25)
        val exact = raw.filter { it.channel.equals(creatorName, ignoreCase = true) }
        return if (exact.isNotEmpty()) exact else raw
    }

    private fun <T> interleave(a: List<T>, b: List<T>): List<T> {
        val out = ArrayList<T>(a.size + b.size)
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            if (i < a.size) out.add(a[i])
            if (i < b.size) out.add(b[i])
        }
        return out
    }
}

/**
 * Persists Search History, Followed Creators, and cached "Latest from Following" feed.
 */
class SearchAndFollowStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("plait_search_follow", Context.MODE_PRIVATE)

    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<SearchHistoryEntry>> = _history.asStateFlow()

    private val _followed = MutableStateFlow(loadFollowed())
    val followed: StateFlow<List<FollowedCreator>> = _followed.asStateFlow()

    private val _latestFeed = MutableStateFlow(loadFeed())
    val latestFeed: StateFlow<List<SearchAudioResult>> = _latestFeed.asStateFlow()

    // Cached creator metadata: lowercase name -> (avatarUrl, channelUrl)
    private val _creatorMeta = MutableStateFlow(loadCreatorMeta())
    val creatorMeta: StateFlow<Map<String, Pair<String, String>>> = _creatorMeta.asStateFlow()

    // Visited / watched video IDs (auto-marked when played, toggleable via eye icon in Latest)
    private val _visitedVideoIds = MutableStateFlow(loadVisited())
    val visitedVideoIds: StateFlow<Set<String>> = _visitedVideoIds.asStateFlow()

    // Listening history for Continue Listening -> History
    private val _listeningHistoryEnabled = MutableStateFlow(prefs.getBoolean(KEY_LISTEN_HIST_ENABLED, true))
    val listeningHistoryEnabled: StateFlow<Boolean> = _listeningHistoryEnabled.asStateFlow()

    private val _listeningHistory = MutableStateFlow(loadListeningHistory())
    val listeningHistory: StateFlow<List<ListeningHistoryEntry>> = _listeningHistory.asStateFlow()

    fun markVisited(videoId: String) {
        val id = videoId.trim()
        if (id.isEmpty() || id in _visitedVideoIds.value) return
        val next = (_visitedVideoIds.value + id).toList().takeLast(500).toSet()
        _visitedVideoIds.value = next
        saveVisited(next)
    }

    fun toggleVisited(videoId: String) {
        val id = videoId.trim()
        if (id.isEmpty()) return
        val cur = _visitedVideoIds.value
        val next = if (id in cur) cur - id else (cur + id).toList().takeLast(500).toSet()
        _visitedVideoIds.value = next
        saveVisited(next)
    }

    fun setListeningHistoryEnabled(enabled: Boolean) {
        _listeningHistoryEnabled.value = enabled
        prefs.edit().putBoolean(KEY_LISTEN_HIST_ENABLED, enabled).apply()
    }

    fun recordListening(
        videoId: String,
        title: String,
        channel: String,
        thumbnailUrl: String?,
        positionMs: Long,
        durationMs: Long,
    ) {
        if (!_listeningHistoryEnabled.value) return
        val id = videoId.trim()
        if (id.isEmpty()) return
        val existing = _listeningHistory.value.firstOrNull { it.videoId == id }
        val entry = ListeningHistoryEntry(
            videoId = id,
            title = title.ifBlank { existing?.title ?: "Untitled" },
            channel = channel.ifBlank { existing?.channel.orEmpty() },
            thumbnailUrl = thumbnailUrl?.takeIf { it.isNotBlank() } ?: existing?.thumbnailUrl,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = if (durationMs > 0L) durationMs else (existing?.durationMs ?: 0L),
            playedAtMs = System.currentTimeMillis(),
        )
        val next = (listOf(entry) + _listeningHistory.value.filterNot { it.videoId == id }).take(100)
        _listeningHistory.value = next
        saveListeningHistory(next)
    }

    fun removeListeningHistoryItem(videoId: String) {
        val next = _listeningHistory.value.filterNot { it.videoId == videoId }
        _listeningHistory.value = next
        saveListeningHistory(next)
    }

    fun clearListeningHistory() {
        _listeningHistory.value = emptyList()
        prefs.edit().remove(KEY_LISTEN_HISTORY).apply()
    }

    fun metaKey(name: String, source: SearchSource): String {
        val s = if (source == SearchSource.SOUNDCLOUD) "sc" else "yt"
        return "$s:${name.trim().lowercase()}"
    }

    fun getCreatorMeta(name: String, source: SearchSource): Pair<String, String>? =
        _creatorMeta.value[metaKey(name, source)]

    fun cacheCreatorMeta(name: String, source: SearchSource, avatarUrl: String?, channelUrl: String?) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val key = metaKey(cleanName, source)
        val prev = _creatorMeta.value[key]
        val av = avatarUrl?.takeIf { it.isNotBlank() } ?: prev?.first.orEmpty()
        val url = channelUrl?.takeIf { it.isNotBlank() } ?: prev?.second.orEmpty()
        if (av.isEmpty() && url.isEmpty()) return
        if (prev?.first == av && prev?.second == url) return
        val next = _creatorMeta.value.toMutableMap()
        next[key] = av to url
        _creatorMeta.value = next
        saveCreatorMeta(next)

        // Also enrich FollowedCreator on the same platform
        val curF = _followed.value
        val updatedF = curF.map { c ->
            if (c.name.equals(cleanName, ignoreCase = true) && c.source == source) {
                c.copy(
                    avatarUrl = av.ifBlank { c.avatarUrl },
                    channelUrl = url.ifBlank { c.channelUrl },
                )
            } else c
        }
        if (updatedF != curF) {
            _followed.value = updatedF
            saveFollowed(updatedF)
        }
    }

    fun addHistory(query: String, source: SearchSource) {
        val q = query.trim()
        if (q.isEmpty()) return
        val next = listOf(SearchHistoryEntry(q, source)) +
            _history.value.filterNot { it.query.equals(q, ignoreCase = true) }
        val trimmed = next.take(20)
        _history.value = trimmed
        saveHistory(trimmed)
    }

    fun removeHistory(query: String) {
        val next = _history.value.filterNot { it.query.equals(query, ignoreCase = true) }
        _history.value = next
        saveHistory(next)
    }

    fun clearHistory() {
        _history.value = emptyList()
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun isFollowed(name: String): Boolean =
        _followed.value.any { it.name.equals(name.trim(), ignoreCase = true) }

    fun importFollowed(creators: List<FollowedCreator>): Int {
        val current = _followed.value.toMutableList()
        var added = 0
        for (c in creators) {
            val clean = c.name.trim()
            if (clean.isBlank()) continue
            if (current.none { it.name.equals(clean, ignoreCase = true) }) {
                current.add(c.copy(name = clean))
                added++
            }
        }
        if (added > 0) {
            _followed.value = current
            saveFollowed(current)
        }
        return added
    }

    fun toggleFollow(name: String, channelUrl: String, source: SearchSource): Boolean {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return false
        val existing = _followed.value.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
        return if (existing != null) {
            unfollow(existing.id)
            false
        } else {
            val actualSrc = if (source == SearchSource.ALL) SearchSource.YOUTUBE else source
            val meta = getCreatorMeta(cleanName, actualSrc)
            val id = "${actualSrc.id}_${cleanName.lowercase()}"
            val creator = FollowedCreator(
                id = id,
                name = cleanName,
                channelUrl = channelUrl.trim().ifBlank { meta?.second.orEmpty() },
                source = actualSrc,
                avatarUrl = meta?.first.orEmpty(),
            )
            val next = listOf(creator) + _followed.value
            _followed.value = next
            saveFollowed(next)
            true
        }
    }

    fun unfollow(id: String) {
        val removed = _followed.value.firstOrNull { it.id == id }
        val next = _followed.value.filterNot { it.id == id }
        _followed.value = next
        saveFollowed(next)
        if (removed != null) {
            val prunedFeed = _latestFeed.value.filterNot { it.channel.equals(removed.name, ignoreCase = true) }
            _latestFeed.value = prunedFeed
            saveFeed(prunedFeed)
        }
    }

    fun setCreatorNotifyEnabled(id: String, enabled: Boolean) {
        val next = _followed.value.map {
            if (it.id == id) it.copy(notifyEnabled = enabled) else it
        }
        _followed.value = next
        saveFollowed(next)
    }

    fun updateCreatorChecked(id: String, lastSeenVideoId: String, checkedAt: Long) {
        val next = _followed.value.map {
            if (it.id == id) it.copy(lastSeenVideoId = lastSeenVideoId, lastCheckedAt = checkedAt) else it
        }
        _followed.value = next
        saveFollowed(next)
    }

    fun updateLatestFeed(items: List<SearchAudioResult>) {
        val distinct = items.distinctBy { it.videoId }.take(30)
        _latestFeed.value = distinct
        saveFeed(distinct)
    }

    private fun loadHistory(): List<SearchHistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val q = o.optString("q", "").trim()
                if (q.isEmpty()) null else SearchHistoryEntry(q, SearchSource.from(o.optString("src", "all")))
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistory(list: List<SearchHistoryEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("q", it.query).put("src", it.source.id)) }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun loadFollowed(): List<FollowedCreator> {
        val raw = prefs.getString(KEY_FOLLOWED, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id", "").ifBlank { return@mapNotNull null }
                val src = SearchSource.from(o.optString("src", "yt"))
                val rawUrl = o.optString("url", "")
                val rawAvatar = o.optString("avatar", "")
                val urlMismatch = rawUrl.isNotBlank() && ((src == SearchSource.SOUNDCLOUD) != SourceIds.isSoundCloudUrl(rawUrl))
                val avatarMismatch = rawAvatar.isNotBlank() && ((src == SearchSource.SOUNDCLOUD) && rawAvatar.contains("yt3.ggpht.com", ignoreCase = true))
                FollowedCreator(
                    id = id,
                    name = o.optString("name", ""),
                    channelUrl = if (urlMismatch) "" else rawUrl,
                    source = src,
                    avatarUrl = if (urlMismatch || avatarMismatch) "" else rawAvatar,
                    lastSeenVideoId = o.optString("lastVid", ""),
                    lastCheckedAt = o.optLong("checkedAt", 0L),
                    notifyEnabled = o.optBoolean("notify", true),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveFollowed(list: List<FollowedCreator>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("name", c.name)
                    .put("url", c.channelUrl)
                    .put("src", c.source.id)
                    .put("avatar", c.avatarUrl)
                    .put("lastVid", c.lastSeenVideoId)
                    .put("checkedAt", c.lastCheckedAt)
                    .put("notify", c.notifyEnabled)
            )
        }
        prefs.edit().putString(KEY_FOLLOWED, arr.toString()).apply()
    }

    private fun loadFeed(): List<SearchAudioResult> {
        val raw = prefs.getString(KEY_FEED, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val vid = o.optString("vid", "").ifBlank { return@mapNotNull null }
                SearchAudioResult(
                    videoId = vid,
                    title = o.optString("title", ""),
                    channel = o.optString("ch", ""),
                    channelUrl = o.optString("chUrl", ""),
                    durationSeconds = o.optLong("dur", 0L),
                    thumbnailUrl = o.optString("thumb", "").ifBlank { null },
                    source = SearchSource.from(o.optString("src", "yt")),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveFeed(list: List<SearchAudioResult>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject()
                    .put("vid", r.videoId)
                    .put("title", r.title)
                    .put("ch", r.channel)
                    .put("chUrl", r.channelUrl)
                    .put("dur", r.durationSeconds)
                    .put("thumb", r.thumbnailUrl.orEmpty())
                    .put("src", r.source.id)
            )
        }
        prefs.edit().putString(KEY_FEED, arr.toString()).apply()
    }

    private fun loadCreatorMeta(): Map<String, Pair<String, String>> {
        val raw = prefs.getString(KEY_CREATOR_META, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = mutableMapOf<String, Pair<String, String>>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                // Ignore legacy un-namespaced keys so stale YT/SC cross-platform collisions are cleanly discarded
                if (!k.startsWith("yt:") && !k.startsWith("sc:")) continue
                val v = obj.optJSONObject(k) ?: continue
                map[k] = v.optString("av", "") to v.optString("url", "")
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun saveCreatorMeta(map: Map<String, Pair<String, String>>) {
        val obj = JSONObject()
        map.entries.take(80).forEach { (k, pair) ->
            obj.put(k, JSONObject().put("av", pair.first).put("url", pair.second))
        }
        prefs.edit().putString(KEY_CREATOR_META, obj.toString()).apply()
    }

    private fun loadVisited(): Set<String> {
        val raw = prefs.getString(KEY_VISITED_IDS, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }.toSet()
        }.getOrDefault(emptySet())
    }

    private fun saveVisited(set: Set<String>) {
        val arr = JSONArray()
        set.forEach { arr.put(it) }
        prefs.edit().putString(KEY_VISITED_IDS, arr.toString()).apply()
    }

    private fun loadListeningHistory(): List<ListeningHistoryEntry> {
        val raw = prefs.getString(KEY_LISTEN_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val vid = o.optString("vid", "").ifBlank { return@mapNotNull null }
                ListeningHistoryEntry(
                    videoId = vid,
                    title = o.optString("title", ""),
                    channel = o.optString("ch", ""),
                    thumbnailUrl = o.optString("thumb", "").ifBlank { null },
                    positionMs = o.optLong("pos", 0L),
                    durationMs = o.optLong("dur", 0L),
                    playedAtMs = o.optLong("at", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveListeningHistory(list: List<ListeningHistoryEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject()
                    .put("vid", e.videoId)
                    .put("title", e.title)
                    .put("ch", e.channel)
                    .put("thumb", e.thumbnailUrl.orEmpty())
                    .put("pos", e.positionMs)
                    .put("dur", e.durationMs)
                    .put("at", e.playedAtMs)
            )
        }
        prefs.edit().putString(KEY_LISTEN_HISTORY, arr.toString()).apply()
    }

    companion object {
        private const val KEY_HISTORY = "search_history_json"
        private const val KEY_FOLLOWED = "followed_creators_json"
        private const val KEY_FEED = "latest_followed_feed_json"
        private const val KEY_CREATOR_META = "creator_meta_json"
        private const val KEY_VISITED_IDS = "visited_video_ids_json"
        private const val KEY_LISTEN_HISTORY = "listening_history_json"
        private const val KEY_LISTEN_HIST_ENABLED = "listening_history_enabled"
    }
}
