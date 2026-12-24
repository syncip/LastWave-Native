package com.lastwave.app.data.recommend

import android.util.Log
import com.lastwave.app.data.local.RecommendationSource
import com.lastwave.app.data.local.SettingsPreferences
import com.lastwave.app.data.music.InnerTubeMusicApi
import com.lastwave.app.data.music.YouTubeMusicTrack
import com.lastwave.app.data.music.YtRadioResult
import com.lastwave.app.data.repository.RelatedGraphRepository
import com.lastwave.app.data.spotify.SpotifyPreferences
import com.lastwave.app.data.spotify.SpotifyRecommendationApi
import com.lastwave.app.data.tidal.TidalAccount
import com.lastwave.app.data.tidal.TidalSource
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Songs like a given one, from YouTube Music or, when chosen and connected, from Spotify or TIDAL. */
@Singleton
class RecommendationRepository @Inject constructor(
    private val innerTube: InnerTubeMusicApi,
    private val relatedGraph: RelatedGraphRepository,
    private val spotifyRecommendations: SpotifyRecommendationApi,
    private val settingsPreferences: SettingsPreferences,
    private val spotifyPreferences: SpotifyPreferences,
    private val tidalAccount: TidalAccount,
    private val tidalSource: TidalSource,
    private val scope: CoroutineScope,
) {
    private class Pick(val title: String, val artists: List<String>, val durationMs: Long?)

    /** Spotify's or TIDAL's picks for one song, each still being looked up on YouTube Music. */
    private class Station(val startedAtMs: Long, val matches: Deferred<List<Deferred<YouTubeMusicTrack?>>>)

    private val stations = ConcurrentHashMap<String, Station>()

    /** The chosen account's picks that were ready within [maxWaitMs], filled up to [limit] from YouTube Music within [totalWaitMs]. */
    suspend fun relatedFor(
        seedVideoId: String?,
        title: String,
        artist: String,
        limit: Int = 20,
        durationSeconds: Int? = null,
        maxWaitMs: Long = EXTERNAL_WAIT_MS,
        totalWaitMs: Long = maxWaitMs + FALLBACK_WAIT_MS,
    ): List<YouTubeMusicTrack> {
        var external: List<YouTubeMusicTrack> = emptyList()
        val filled = withTimeoutOrNull(totalWaitMs) {
            external = externalTracks(activeSource(), seedVideoId, title, artist, durationSeconds, minOf(maxWaitMs, totalWaitMs)).take(limit)
            if (external.size >= limit || seedVideoId.isNullOrBlank()) return@withTimeoutOrNull external
            val youtube = orNull { relatedGraph.relatedFor(seedVideoId, limit) }.orEmpty()
            (external + youtube).distinctBy { it.videoId }.take(limit)
        }
        return filled ?: external
    }

    /** The player's radio: the chosen account's picks when there are any, else YouTube Music's own radio. */
    suspend fun radioFor(seedVideoId: String, title: String, artist: String, durationMs: Long?): YtRadioResult {
        val external = externalTracks(activeSource(), seedVideoId, title, artist, durationMs?.let { (it / 1000L).toInt() }, EXTERNAL_WAIT_MS)
        return if (external.isNotEmpty()) YtRadioResult(external) else innerTube.fetchRadio(seedVideoId)
    }

    /**
     * The recommender that did not lead [radioFor], so a seed one of them doesn't know
     * (a compilation, an unmatched artist) never ends the radio after the first song.
     */
    suspend fun radioBackupFor(seedVideoId: String, title: String, artist: String, durationMs: Long?): List<YouTubeMusicTrack> = when {
        activeSource() != null -> orNull { innerTube.fetchRadio(seedVideoId).tracks }.orEmpty()
        tidalAccount.isLoggedIn ->
            externalTracks(RecommendationSource.TIDAL, seedVideoId, title, artist, durationMs?.let { (it / 1000L).toInt() }, EXTERNAL_WAIT_MS)
        else -> emptyList()
    }

    /** True when a connected Spotify or TIDAL account picks the songs instead of YouTube Music. */
    suspend fun usesExternalSeeds(): Boolean = activeSource() != null

    private suspend fun activeSource(): RecommendationSource? =
        when (val source = settingsPreferences.settings.first().recommendationSource) {
            RecommendationSource.SPOTIFY -> source.takeIf { spotifyPreferences.isConnected.first() }
            RecommendationSource.TIDAL -> source.takeIf { tidalAccount.isLoggedIn }
            RecommendationSource.YOUTUBE_MUSIC -> null
        }

    private suspend fun externalTracks(
        source: RecommendationSource?,
        seedVideoId: String?,
        title: String,
        artist: String,
        durationSeconds: Int?,
        maxWaitMs: Long,
    ): List<YouTubeMusicTrack> {
        // Picks are per account: a different session must never be served the previous one's station.
        val account = when (source) {
            RecommendationSource.SPOTIFY -> spotifyPreferences.getSpdc().orEmpty().hashCode()
            RecommendationSource.TIDAL -> tidalAccount.session.value?.userId
            else -> return emptyList()
        }
        val key = "$source|$account|${title.trim().lowercase()}|${artist.trim().lowercase()}"
        if (stations.size >= MAX_STATIONS) stations.clear()
        // Runs in the app scope: a screen that stops waiting must not throw the work away.
        val station = stations.compute(key) { _, saved ->
            saved?.takeIf { System.currentTimeMillis() - it.startedAtMs < STATION_TTL_MS }
                ?: Station(System.currentTimeMillis(), scope.async { loadStation(source, title, artist, durationSeconds) })
        }!!
        val finished = withTimeoutOrNull(maxWaitMs) { station.matches.await().awaitAll() } != null
        if (!station.matches.isCompleted) return emptyList()
        val matches = station.matches.await()
        val tracks = matches.filter { it.isCompleted }.mapNotNull { it.await() }
            .distinctBy { it.videoId }
            .filter { it.videoId != seedVideoId }
        Log.i(TAG, "$source -> ${tracks.size}/${matches.size} tracks ready from YouTube Music")
        if (finished && tracks.isEmpty()) stations.remove(key, station)
        return tracks
    }

    private suspend fun loadStation(
        source: RecommendationSource,
        title: String,
        artist: String,
        durationSeconds: Int?,
    ): List<Deferred<YouTubeMusicTrack?>> {
        val picks = orNull {
            if (source == RecommendationSource.TIDAL) {
                tidalSource.radioFor(title, artist, STATION_SIZE).map { track ->
                    Pick(track.title, track.artist.split(", "), (track.duration * 1000).toLong().takeIf { it > 0 })
                }
            } else {
                spotifyRecommendations.recommendationsFor(title, artist, durationSeconds?.times(1000L), STATION_SIZE).map { item ->
                    Pick(item.name.orEmpty(), item.artists.map { it.name.orEmpty() }, item.duration_ms ?: item.durationMs)
                }
            }
        }.orEmpty()
        val permits = Semaphore(MAX_CONCURRENT_MATCHES)
        return picks.take(STATION_SIZE).map { pick ->
            scope.async { permits.withPermit { orNull { findOnYouTube(pick) } } }
        }
    }

    private suspend fun findOnYouTube(pick: Pick): YouTubeMusicTrack? {
        if (pick.title.isBlank()) return null
        val artists = pick.artists.filter(String::isNotBlank)
        val credit = if (artists.size > 1 && !FEAT_REGEX.containsMatchIn(pick.title)) {
            "${artists.first()} feat. ${artists.drop(1).joinToString(", ")}"
        } else {
            artists.firstOrNull().orEmpty()
        }
        return innerTube.findBestMatchOrNull(
            pick.title,
            credit,
            prefetchStreams = false,
            expectedDurationMs = pick.durationMs,
        )
    }

    private suspend fun <T> orNull(block: suspend () -> T?): T? = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        Log.w(TAG, "Recommendation unavailable: ${error.message}")
        null
    }

    private companion object {
        const val TAG = "RecommendationRepository"
        const val EXTERNAL_WAIT_MS = 10_000L
        const val FALLBACK_WAIT_MS = 2_000L
        const val STATION_TTL_MS = 60 * 60 * 1000L
        const val STATION_SIZE = 30
        const val MAX_STATIONS = 100
        const val MAX_CONCURRENT_MATCHES = 4
        val FEAT_REGEX = Regex("""\b(feat|ft|featuring)\b""", RegexOption.IGNORE_CASE)
    }
}
