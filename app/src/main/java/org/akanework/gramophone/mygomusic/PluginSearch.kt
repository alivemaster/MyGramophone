/*
 *     Copyright (C) 2026 alivemaster
 *
 *     MyGramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     MyGramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.mygomusic

import org.akanework.gramophone.logic.comparators.AlphaNumericComparator
import org.json.JSONArray
import org.json.JSONObject

/** What a search asks for. [export] is the page the results open, when one is required. */
internal enum class SearchKind(val wire: String, val export: String?) {
    Tracks("tracks", null),
    Artists("artists", "artist"),
    Albums("albums", "album"),
    Playlists("playlists", "playlist"),
    Shows("shows", "show"),
}

/** How already loaded results are ordered. The plugin is not asked again. */
internal enum class SearchOrder {
    Natural,
    Name,
    Artist,
    Album,
    Released,
}

internal data class SearchAlbum(
    val id: String,
    val name: String,
    val artists: String,
    val imageUrl: String?,
    val released: String,
)

internal data class SearchArtist(
    val id: String,
    val name: String,
    val imageUrl: String?,
)

internal data class SearchPlaylist(
    val id: String,
    val name: String,
    val imageUrl: String?,
    val owner: String,
    val trackCount: Int,
    val description: String,
    val mine: Boolean,
    val fixed: Boolean,
)

internal data class SearchShow(
    val id: String,
    val name: String,
    val imageUrl: String?,
    val publisher: String,
)

/** One page of one kind. The other lists stay empty. */
internal data class SearchPage(
    val tracks: List<PluginTrack> = emptyList(),
    val albums: List<SearchAlbum> = emptyList(),
    val artists: List<SearchArtist> = emptyList(),
    val playlists: List<SearchPlaylist> = emptyList(),
    val shows: List<SearchShow> = emptyList(),
    val more: Boolean = false,
) {
    fun count(kind: SearchKind): Int = when (kind) {
        SearchKind.Tracks -> tracks.size
        SearchKind.Albums -> albums.size
        SearchKind.Artists -> artists.size
        SearchKind.Playlists -> playlists.size
        SearchKind.Shows -> shows.size
    }
}

/** Kinds this plugin can both search and open, in menu order. */
internal fun searchKinds(exports: Set<String>): List<SearchKind> {
    if ("search" !in exports) return emptyList()
    return SearchKind.entries.filter { it.export == null || it.export in exports }
}

/** Songs when that item exists, otherwise the first item the menu actually has. */
internal fun defaultSearchKind(kinds: List<SearchKind>): SearchKind? {
    if (kinds.isEmpty()) return null
    return kinds.firstOrNull { it == SearchKind.Tracks } ?: kinds.first()
}

internal fun ordersFor(kind: SearchKind): List<SearchOrder> = when (kind) {
    SearchKind.Tracks -> listOf(SearchOrder.Natural, SearchOrder.Name, SearchOrder.Artist, SearchOrder.Album)
    SearchKind.Albums -> listOf(SearchOrder.Natural, SearchOrder.Name, SearchOrder.Artist, SearchOrder.Released)
    else -> listOf(SearchOrder.Natural, SearchOrder.Name)
}

internal fun searchQuery(raw: String): String = raw.trim()

/**
 * The next offset is how many of this kind are already loaded.
 * A page that claims more but arrived empty is the end, so it is not followed.
 */
internal fun searchContinues(more: Boolean, received: Int): Boolean = more && received > 0

internal fun parseSearchPage(value: Any?, kind: SearchKind): SearchPage {
    val obj = when (value) {
        is JSONObject -> value
        else -> pluginJson(value) as? JSONObject
    } ?: return SearchPage()
    val more = obj.opt("more") == true
    return when (kind) {
        SearchKind.Tracks -> SearchPage(tracks = parseTracks(obj.optJSONArray("tracks")), more = more)
        SearchKind.Albums -> SearchPage(albums = parseSearchAlbums(obj.optJSONArray("albums")), more = more)
        SearchKind.Artists -> SearchPage(artists = parseSearchArtists(obj.optJSONArray("artists")), more = more)
        SearchKind.Playlists -> SearchPage(playlists = parseSearchPlaylists(obj.optJSONArray("playlists")), more = more)
        SearchKind.Shows -> SearchPage(shows = parseSearchShows(obj.optJSONArray("shows")), more = more)
    }
}

private val searchTextOrder = AlphaNumericComparator()

/** [Natural] keeps the order the plugin returned, including pages already appended. */
internal fun <T> arrangeSearch(
    items: List<T>,
    order: SearchOrder,
    reverse: Boolean,
    text: (T) -> String,
): List<T> {
    val sorted = if (order == SearchOrder.Natural) {
        items
    } else {
        items.sortedWith { left, right -> searchTextOrder.compare(text(left), text(right)) }
    }
    return if (reverse) sorted.asReversed() else sorted
}

internal fun SearchAlbum.toRow(): PluginRow = PluginRow(
    title = name,
    subtitle = artists,
    imageUrl = imageUrl,
    open = Open.Album(id),
    menu = RowMenu(),
)

internal fun SearchArtist.toRow(): PluginRow = PluginRow(
    title = name,
    subtitle = "",
    imageUrl = imageUrl,
    open = Open.Artist(id),
    menu = RowMenu(),
)

internal fun SearchPlaylist.toRow(songs: (Int) -> String): PluginRow {
    val subtitle = when {
        owner.isNotEmpty() -> owner
        trackCount > 0 -> songs(trackCount)
        else -> description
    }
    return PluginRow(
        title = name,
        subtitle = subtitle,
        imageUrl = imageUrl,
        open = Open.Playlist(id, mine, fixed),
        menu = RowMenu(),
    )
}

internal fun SearchShow.toRow(): PluginRow = PluginRow(
    title = name,
    subtitle = publisher,
    imageUrl = imageUrl,
    open = Open.Show(id),
    menu = RowMenu(),
)

private fun parseSearchAlbums(arr: JSONArray?): List<SearchAlbum> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(
                SearchAlbum(
                    id = id,
                    name = name,
                    artists = personNames(obj.optJSONArray("artists")),
                    imageUrl = obj.str("imageUrl").ifEmpty { null },
                    released = obj.str("released"),
                ),
            )
        }
    }
}

private fun parseSearchArtists(arr: JSONArray?): List<SearchArtist> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(SearchArtist(id, name, obj.str("imageUrl").ifEmpty { null }))
        }
    }
}

private fun parseSearchPlaylists(arr: JSONArray?): List<SearchPlaylist> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(
                SearchPlaylist(
                    id = id,
                    name = name,
                    imageUrl = obj.str("imageUrl").ifEmpty { null },
                    owner = obj.str("owner"),
                    trackCount = (obj.opt("trackCount") as? Number)?.toInt() ?: 0,
                    description = obj.str("description"),
                    mine = obj.opt("mine") == true,
                    fixed = obj.opt("fixed") == true,
                ),
            )
        }
    }
}

private fun parseSearchShows(arr: JSONArray?): List<SearchShow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(SearchShow(id, name, obj.str("imageUrl").ifEmpty { null }, obj.str("publisher")))
        }
    }
}

private fun personNames(arr: JSONArray?): String {
    if (arr == null) return ""
    return buildList {
        for (i in 0 until arr.length()) {
            val name = arr.optJSONObject(i)?.str("name").orEmpty()
            if (name.isNotEmpty()) add(name)
        }
    }.joinToString(", ")
}

private fun JSONObject.str(key: String): String = opt(key) as? String ?: ""
