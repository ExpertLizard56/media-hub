package app.music.repository

import app.hub.text.SearchText
import app.music.model.Album
import app.music.model.Artist
import app.music.model.RemovedSong
import app.music.model.Songs
import app.music.model.Track

/**
 * Every track, and the albums and artists made from them, each in the order the app lists them.
 * Built once per load ([build]); the screens only read it.
 */
data class LibraryIndex(val tracks: List<Track>, val albums: List<Album>, val artists: List<Artist>) {
    private val byId: Map<String, Track> = tracks.associateBy { it.id }
    private val albumsById: Map<String, Album> = albums.associateBy { it.id }
    private val artistsById: Map<String, Artist> = artists.associateBy { it.id }

    fun track(id: String): Track? = byId[id]
    fun album(id: String): Album? = albumsById[id]
    fun artist(id: String): Artist? = artistsById[id]

    /** Every song removed from an album that's still here. */
    val removed: List<RemovedSong> get() = albums.flatMap { it.removed }

    /** The album a track is on, if it's on one. */
    fun albumOf(track: Track): Album? = album(albumId(track.albumArtist, track.album))

    /** The artist a track is by, if it says. */
    fun artistOf(track: Track): Artist? = artist(artistId(track.albumArtist.ifEmpty { track.artist }))

    /** Newest first. */
    val recentlyAdded: List<Track> by lazy { tracks.sortedByDescending { it.addedAt } }

    /** Albums by when their newest track arrived, newest first. */
    val recentlyAddedAlbums: List<Album> by lazy { albums.sortedByDescending { a -> a.tracks.maxOf { it.addedAt } } }

    // What search looks through, folded once rather than on every keystroke (20,000 songs: Oct 11).
    private val trackText by lazy { tracks.map { fold(it.title) to fold(it.title + " " + it.artist + " " + it.album) } }
    private val albumText by lazy { albums.map { fold(it.title) to fold(it.title + " " + it.artist) } }
    private val artistText by lazy { artists.map { fold(it.name).let { n -> n to n } } }

    /** Songs, albums and artists whose names have every word of [query] in them, best first. */
    fun search(query: String): SearchResults {
        val words = SearchText.words(query)
        if (words.isEmpty()) return SearchResults(emptyList(), emptyList(), emptyList())
        // Names that start with the query come first; the rest keep their order.
        fun <T> find(items: List<T>, text: List<Pair<String, String>>): List<T> {
            val first = ArrayList<T>()
            val rest = ArrayList<T>()
            for (i in items.indices) {
                val (name, all) = text[i]
                if (SearchText.matches(all, words)) (if (name.startsWith(words[0])) first else rest).add(items[i])
            }
            return first + rest
        }
        return SearchResults(find(tracks, trackText), find(albums, albumText), find(artists, artistText))
    }

    data class SearchResults(val tracks: List<Track>, val albums: List<Album>, val artists: List<Artist>) {
        val isEmpty: Boolean get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty()
    }

    companion object {
        val EMPTY = LibraryIndex(emptyList(), emptyList(), emptyList())

        fun build(songs: Songs): LibraryIndex {
            // Sort keys worked out once per name, not in every comparison.
            val keys = HashMap<String, String>()
            fun key(text: String) = keys.getOrPut(text) { sortKey(text) }
            val tracks = songs.tracks.sortedWith(compareBy({ key(it.title) }, { key(it.artist) }))
            // One whose album has nothing left goes nowhere.
            val removed = songs.removed.groupBy { albumId(it.albumArtist, it.album) }
            val albums = tracks.filter { it.album.isNotEmpty() }
                .groupBy { albumId(it.albumArtist, it.album) }
                .map { (id, its) ->
                    val first = its.first()
                    Album(
                        id = id,
                        title = first.album,
                        artist = first.albumArtist,
                        year = its.maxOf { it.year },
                        tracks = its.sortedWith(compareBy({ it.disc }, { it.trackNumber }, { key(it.title) })),
                        removed = removed[id].orEmpty()
                            .sortedWith(compareBy({ it.disc }, { it.trackNumber }, { key(it.title) })),
                    )
                }
                .sortedWith(compareBy({ key(it.artist) }, { it.year }, { key(it.title) }))
            val albumsByArtist = albums.filter { it.artist.isNotEmpty() }.groupBy { artistId(it.artist) }
            val artists = tracks.filter { it.albumArtist.isNotEmpty() || it.artist.isNotEmpty() }
                .groupBy { artistId(it.albumArtist.ifEmpty { it.artist }) }
                .map { (id, its) ->
                    Artist(
                        id = id,
                        name = its.first().albumArtist.ifEmpty { its.first().artist },
                        albums = albumsByArtist[id].orEmpty(),
                        tracks = its,
                    )
                }
                .sortedBy { key(it.name) }
            return LibraryIndex(tracks, albums, artists)
        }

        fun albumId(artist: String, album: String) =
            "album:" + fold(artist) + "/" + fold(album) // fold leaves no "/" in a name
        fun artistId(name: String) = "artist:" + fold(name)

        /** The platform's rule (app.hub.text.SearchText): "Beyoncé" finds "beyonce". */
        fun fold(text: String): String = SearchText.fold(text)

        /** As [fold], with a leading "The " ignored ("The Killers" under K). */
        fun sortKey(text: String): String = SearchText.sortKey(text)
    }
}
