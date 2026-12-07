package com.example.data.source

import com.example.data.model.ArtistOriginKind
import com.example.data.model.ArtistProfileShortcut
import com.example.data.model.AudioSourceType
import com.example.data.model.RemoteArtistResult
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.Track
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Pure-Kotlin fuzzy and partial artist matcher supporting:
 * - Case-insensitive and accent/diacritic-insensitive comparisons
 * - Matching 1st, 2nd, 3rd, or later tokens of multi-word artist names
 *   (e.g. "dragons" -> "Imagine Dragons", "angeles" / "azules" -> "Los Ángeles Azules")
 * - Token prefix & substring matching ("imagi" -> "Imagine Dragons")
 * - Bounded Levenshtein typo tolerance ("imagne" / "drgons" -> "Imagine Dragons")
 * - Re-ranking search results so nearby songs by the matched artist appear first
 */
object ArtistSearchMatcher {

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val VEVO_SUFFIX_REGEX = Regex("(vevo|official)$", RegexOption.IGNORE_CASE)

    private val GENERIC_ARTIST_NAMES = setOf(
        "",
        "unknown artist",
        "artista desconocido",
        "youtube music",
        "youtube creator",
        "varios artistas",
        "various artists",
        "vixy"
    )

    private val SPLIT_COLLAB_REGEX = Regex("\\s*(?:,|&|/|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bx\\b)\\s*", RegexOption.IGNORE_CASE)

    fun cleanArtistDisplayName(raw: String): String {
        return raw.trim()
            .replace(TOPIC_SUFFIX_REGEX, "")
            .trim()
    }

    fun normalize(raw: String): String {
        val cleaned = cleanArtistDisplayName(raw)
        if (cleaned.isEmpty()) return ""
        val decomposed = Normalizer.normalize(cleaned.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    fun tokenize(raw: String): List<String> =
        normalize(raw)
            .split(' ')
            .filter { it.isNotBlank() }

    /**
     * Scores how well [query] matches [candidateArtistName].
     * Returns 0 when below minimum confidence.
     */
    fun scoreArtistMatch(query: String, candidateArtistName: String): Int {
        val normQuery = normalize(query)
        val normCandidate = normalize(candidateArtistName)
        if (normQuery.length < 2 || normCandidate.isEmpty()) return 0
        if (normCandidate in GENERIC_ARTIST_NAMES) return 0

        if (normQuery == normCandidate) return 1000

        val queryTokens = normQuery.split(' ').filter { it.isNotBlank() }
        val artistTokens = normCandidate.split(' ').filter { it.isNotBlank() }
        if (queryTokens.isEmpty() || artistTokens.isEmpty()) return 0

        // Exact prefix on full name ("imagine d" -> "imagine dragons")
        if (normCandidate.startsWith(normQuery) && normQuery.length >= 3) {
            return 900 - (normCandidate.length - normQuery.length).coerceAtMost(60)
        }

        // Single-token query matching 1st, 2nd, 3rd... part of artist name or fuzzily
        if (queryTokens.size == 1) {
            val qt = queryTokens[0]
            var bestSingle = 0
            artistTokens.forEachIndexed { tokenIndex, at ->
                val indexPenalty = tokenIndex * 22
                val candidateScore = when {
                    qt == at -> 860 - indexPenalty
                    qt.length >= 3 && at.startsWith(qt) -> 760 - indexPenalty - (at.length - qt.length).coerceAtMost(30)
                    qt.length >= 4 && at.contains(qt) -> 660 - indexPenalty
                    qt.length >= 4 -> {
                        val maxDist = if (qt.length >= 7) 2 else 1
                        val dist = boundedLevenshtein(qt, at, maxDist)
                        if (dist in 1..maxDist) 520 - dist * 75 - indexPenalty else 0
                    }
                    else -> 0
                }
                if (candidateScore > bestSingle) bestSingle = candidateScore
            }
            if (bestSingle > 0) return bestSingle

            // Compact no-space check (e.g. "imaginedragons" vs "imagine dragons")
            val compactArtist = normCandidate.replace(" ", "")
            val compactQuery = normQuery.replace(" ", "")
            if (compactQuery.length >= 4) {
                if (compactArtist == compactQuery) return 960
                if (compactArtist.startsWith(compactQuery)) return 820
                if (compactArtist.contains(compactQuery)) return 640
                val maxDist = if (compactQuery.length >= 8) 2 else 1
                val dist = boundedLevenshtein(compactQuery, compactArtist, maxDist)
                if (dist in 1..maxDist) return 510 - dist * 75
            }
            return 0
        }

        // Multi-token query: match each query token against artist tokens (in any part)
        var totalTokenScore = 0
        var matchedTokens = 0
        for (qt in queryTokens) {
            var bestForToken = 0
            artistTokens.forEachIndexed { tokenIndex, at ->
                val indexPenalty = tokenIndex * 16
                val s = when {
                    qt == at -> 860 - indexPenalty
                    qt.length >= 2 && at.startsWith(qt) -> 760 - indexPenalty
                    qt.length >= 4 && at.contains(qt) -> 650 - indexPenalty
                    qt.length >= 4 -> {
                        val maxDist = if (qt.length >= 7) 2 else 1
                        val dist = boundedLevenshtein(qt, at, maxDist)
                        if (dist in 1..maxDist) 520 - dist * 75 - indexPenalty else 0
                    }
                    else -> 0
                }
                if (s > bestForToken) bestForToken = s
            }
            if (bestForToken > 0) {
                matchedTokens++
                totalTokenScore += bestForToken
            }
        }

        if (matchedTokens == 0) {
            if (normCandidate.contains(normQuery)) return 640
            val maxDist = if (normCandidate.length >= 8) 2 else 1
            val fullDist = boundedLevenshtein(normQuery, normCandidate, maxDist)
            return if (fullDist in 1..maxDist) 490 - fullDist * 80 else 0
        }

        val coverage = matchedTokens.toFloat() / queryTokens.size.toFloat()
        if (coverage < 0.5f) return 0

        val avg = totalTokenScore / matchedTokens
        val coverageBonus = if (matchedTokens == queryTokens.size) {
            if (matchedTokens == artistTokens.size) 110 else 60
        } else {
            -120
        }
        return (avg + coverageBonus).coerceAtLeast(0)
    }

    fun isSameArtist(artistA: String, artistB: String): Boolean {
        val normA = normalize(artistA)
        val normB = normalize(artistB)
        if (normA.isEmpty() || normB.isEmpty()) return false
        if (normA == normB) return true
        val partsA = splitArtistCredits(artistA).map(::normalize).filter { it.isNotBlank() }
        val partsB = splitArtistCredits(artistB).map(::normalize).filter { it.isNotBlank() }
        return partsA.any { it == normB } || partsB.any { it == normA }
    }

    fun splitArtistCredits(rawArtist: String): List<String> {
        val cleaned = cleanArtistDisplayName(rawArtist)
        if (cleaned.isBlank()) return emptyList()
        val parts = cleaned.split(SPLIT_COLLAB_REGEX)
            .map { cleanArtistDisplayName(it) }
            .filter { it.isNotBlank() && normalize(it) !in GENERIC_ARTIST_NAMES }
        return if (parts.isEmpty()) listOf(cleaned) else (listOf(cleaned) + parts).distinct()
    }

    private data class MutableCandidate(
        val normalizedKey: String,
        var displayName: String,
        var browseId: String? = null,
        var artworkUri: String? = null,
        var hasLocal: Boolean = false,
        var hasOnline: Boolean = false,
        var localTrackCount: Int = 0,
        var onlineTrackCount: Int = 0,
        var explicitRemoteArtist: Boolean = false
    )

    fun resolveBestArtistShortcut(
        query: String,
        localTracks: List<Track>,
        remoteSongs: List<Track>,
        remoteCollections: List<RemoteMusicCollection> = emptyList(),
        remoteArtists: List<RemoteArtistResult> = emptyList()
    ): ArtistProfileShortcut? = resolveMatchingArtists(
        query = query,
        localTracks = localTracks,
        remoteSongs = remoteSongs,
        remoteCollections = remoteCollections,
        remoteArtists = remoteArtists,
        maxResults = 1
    ).firstOrNull()

    /**
     * Resolves multiple related matching artists ordered descending by fuzzy/partial relevance
     * and local/online catalog richness (supports lowercase/uppercase, accents, 1st/2nd/3rd word
     * fragments, and bounded typos).
     */
    fun resolveMatchingArtists(
        query: String,
        localTracks: List<Track>,
        remoteSongs: List<Track>,
        remoteCollections: List<RemoteMusicCollection> = emptyList(),
        remoteArtists: List<RemoteArtistResult> = emptyList(),
        maxResults: Int = 6
    ): List<ArtistProfileShortcut> {
        val normQuery = normalize(query)
        if (normQuery.length < 2 || maxResults <= 0) return emptyList()

        val candidates = LinkedHashMap<String, MutableCandidate>()

        fun getOrCreate(rawName: String): MutableCandidate? {
            val display = cleanArtistDisplayName(rawName)
            val key = normalize(display)
            if (key.isBlank() || key in GENERIC_ARTIST_NAMES) return null
            return candidates.getOrPut(key) {
                MutableCandidate(normalizedKey = key, displayName = display)
            }
        }

        // 1. Explicit remote artists returned by InnerTube/YouTube Music (preserve API order bonus later)
        val remoteOrderBonus = HashMap<String, Int>()
        remoteArtists.forEachIndexed { idx, artist ->
            val entry = getOrCreate(artist.name) ?: return@forEachIndexed
            entry.hasOnline = true
            entry.explicitRemoteArtist = true
            remoteOrderBonus.putIfAbsent(entry.normalizedKey, (24 - idx * 4).coerceAtLeast(0))
            if (entry.browseId.isNullOrBlank() && !artist.browseId.isNullOrBlank()) {
                entry.browseId = artist.browseId
            }
            if (entry.artworkUri.isNullOrBlank() && !artist.artworkUri.isNullOrBlank()) {
                entry.artworkUri = artist.artworkUri
            }
        }

        // 2. Local tracks grouped by artist (including collaboration credits)
        for (track in localTracks) {
            if (track.sourceType != AudioSourceType.LOCAL && !track.isCachedOffline) continue
            for (credit in splitArtistCredits(track.artist)) {
                val entry = getOrCreate(credit) ?: continue
                if (track.sourceType == AudioSourceType.LOCAL) {
                    entry.hasLocal = true
                } else {
                    entry.hasOnline = true
                }
                entry.localTrackCount++
                if (entry.artworkUri.isNullOrBlank() && !track.artworkUri.isNullOrBlank()) {
                    entry.artworkUri = track.artworkUri
                }
            }
        }

        // 3. Remote songs from search results
        for (track in remoteSongs) {
            for (credit in splitArtistCredits(track.artist)) {
                val entry = getOrCreate(credit) ?: continue
                entry.hasOnline = true
                entry.onlineTrackCount++
                if (entry.artworkUri.isNullOrBlank() && !track.artworkUri.isNullOrBlank()) {
                    entry.artworkUri = track.artworkUri
                }
            }
        }

        // 4. Remote albums / playlists artist subtitle hints
        for (collection in remoteCollections) {
            val subtitleTokens = collection.subtitle.split("•", "·").map { it.trim() }
            for (token in subtitleTokens) {
                if (token.matches(Regex("^\\d{4}$"))) continue
                if (token.contains("pistas", ignoreCase = true) ||
                    token.contains("songs", ignoreCase = true) ||
                    token.contains("álbum", ignoreCase = true) ||
                    token.contains("album", ignoreCase = true) ||
                    token.contains("ep", ignoreCase = true) ||
                    token.contains("single", ignoreCase = true) ||
                    token.contains("playlist", ignoreCase = true)
                ) continue
                val entry = getOrCreate(token) ?: continue
                entry.hasOnline = true
                if (entry.artworkUri.isNullOrBlank() && !collection.artworkUri.isNullOrBlank()) {
                    entry.artworkUri = collection.artworkUri
                }
            }
        }

        val scored = candidates.values.mapNotNull { candidate ->
            val matchScore = scoreArtistMatch(query, candidate.displayName)
            if (matchScore < 380) return@mapNotNull null

            val richnessBonus =
                (if (candidate.explicitRemoteArtist) 55 else 0) +
                    (if (!candidate.browseId.isNullOrBlank()) 30 else 0) +
                    (if (candidate.hasLocal) 20 else 0) +
                    (remoteOrderBonus[candidate.normalizedKey] ?: 0) +
                    min(40, (candidate.onlineTrackCount + candidate.localTrackCount) * 6)

            val totalRank = matchScore + richnessBonus
            Triple(candidate, totalRank, matchScore)
        }

        return scored
            .sortedWith(
                compareByDescending<Triple<MutableCandidate, Int, Int>> { it.second }
                    .thenByDescending { it.third }
                    .thenBy { it.first.displayName.lowercase(Locale.ROOT) }
            )
            .take(maxResults)
            .map { (candidate, _, matchScore) ->
                val origin = when {
                    candidate.hasLocal && candidate.hasOnline -> ArtistOriginKind.HYBRID
                    candidate.hasLocal -> ArtistOriginKind.LOCAL
                    else -> ArtistOriginKind.ONLINE
                }
                ArtistProfileShortcut(
                    name = candidate.displayName,
                    browseId = candidate.browseId,
                    artworkUri = candidate.artworkUri,
                    origin = origin,
                    subtitle = origin.labelEs,
                    matchScore = matchScore
                )
            }
    }

    /**
     * Re-orders songs so tracks matching [matchedArtistName] (or fuzzy query artist) appear first,
     * keeping relative search order inside each group ("búsqueda cercana" right under the artist cards).
     */
    fun prioritizeSongsForArtist(
        songs: List<Track>,
        matchedArtistName: String,
        query: String = matchedArtistName
    ): List<Track> = prioritizeSongsForArtists(
        songs = songs,
        matchedArtistNames = listOf(matchedArtistName),
        query = query
    )

    fun prioritizeSongsForArtists(
        songs: List<Track>,
        matchedArtistNames: List<String>,
        query: String
    ): List<Track> {
        if (songs.isEmpty()) return songs
        val cleanArtists = matchedArtistNames
            .map { it to normalize(it) }
            .filter { it.second.isNotBlank() }
        if (cleanArtists.isEmpty()) return songs

        val scored = songs.mapIndexed { index, track ->
            var bestScore = 0
            cleanArtists.forEachIndexed { artistRank, (artistName, normMatched) ->
                val rankPenalty = (artistRank * 18).coerceAtMost(120)
                val candidateScore = when {
                    isSameArtist(track.artist, artistName) -> 1000 - rankPenalty
                    normalize(track.artist).contains(normMatched) -> 880 - rankPenalty
                    scoreArtistMatch(artistName, track.artist) >= 520 -> 780 - rankPenalty
                    scoreArtistMatch(query, track.artist) >= 520 -> 660 - rankPenalty
                    normalize(track.title).contains(normMatched) -> 420 - rankPenalty
                    else -> 0
                }
                if (candidateScore > bestScore) bestScore = candidateScore
            }
            Triple(track, bestScore, index)
        }

        return scored
            .sortedWith(compareByDescending<Triple<Track, Int, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
    }

    /**
     * Ranks multiple [RemoteArtistResult] items fuzzily for the "Artistas" search tab.
     */
    fun rankRemoteArtists(query: String, artists: List<RemoteArtistResult>): List<RemoteArtistResult> {
        if (artists.isEmpty()) return artists
        return artists
            .distinctBy { normalize(it.name).ifBlank { it.id } }
            .sortedByDescending { scoreArtistMatch(query, it.name) }
    }

    fun boundedLevenshtein(a: String, b: String, maxDistance: Int): Int {
        if (abs(a.length - b.length) > maxDistance) return maxDistance + 1
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            var rowMin = curr[0]
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                val v = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
                curr[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDistance) return maxDistance + 1
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    /**
     * Merges and deduplicates artist tracks across local library, initial top songs,
     * official YouTube Music Songs shelf, releases/albums, and search pages while keeping
     * distinct versions (e.g. remixes / live editions).
     */
    fun deduplicateArtistTracks(
        tracks: List<Track>,
        maxTracks: Int = 300
    ): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val seenIds = HashSet<String>(tracks.size)
        val seenNormalizedTitleDurations = HashMap<String, MutableList<Long>>()
        val result = ArrayList<Track>(tracks.size.coerceAtMost(maxTracks))

        for (track in tracks) {
            if (!seenIds.add(track.id)) continue
            val normTitle = normalize(track.title)
            if (normTitle.isNotBlank()) {
                val durations = seenNormalizedTitleDurations[normTitle]
                if (durations != null) {
                    val isNearDuplicate = durations.any { existingDur ->
                        existingDur <= 0L ||
                            track.durationMs <= 0L ||
                            abs(existingDur - track.durationMs) <= 4_000L
                    }
                    if (isNearDuplicate) continue
                    durations += track.durationMs
                } else {
                    seenNormalizedTitleDurations[normTitle] = mutableListOf(track.durationMs)
                }
            }
            result += track
            if (result.size >= maxTracks) break
        }
        return result
    }
}
