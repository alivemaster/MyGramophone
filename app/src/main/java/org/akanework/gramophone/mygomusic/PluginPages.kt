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

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.akanework.gramophone.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** One person credited on a track or album. An empty [id] has a name and no page. */
internal data class PluginPerson(
    val id: String,
    val name: String,
)

internal data class PluginTrack(
    val id: String,
    val name: String,
    val artists: String,
    val album: String,
    val imageUrl: String?,
    val durationMs: Long = 0,
    val albumArtist: String = "",
    /** Album release text as the source wrote it, such as a year or a date. */
    val released: String = "",
    /** Set for an episode. The heart then uses likeEpisode, not like. */
    val showId: String = "",
    /** The source already knows this track cannot be played. */
    val unavailable: Boolean = false,
    /** Artists in the order the source credited them, including those with no page. */
    val credits: List<PluginPerson> = emptyList(),
    /** Album id. Empty when the source did not give this track an album page. */
    val albumId: String = "",
    /** Page at the source, for sharing. Empty when the plugin did not give one. */
    val url: String = "",
)

internal data class PluginCaps(
    val rename: Boolean,
    val delete: Boolean,
    /** The source exports `savePlaylist`. */
    val save: Boolean,
    /** The source exports `createPlaylist`. */
    val create: Boolean = false,
    /** The source exports `artist`, so an artist row has a page to open. */
    val artist: Boolean = false,
)

/**
 * Rename and delete are only for a listener's own playlist that the source does not keep fixed.
 * Save and unsave are the other playlists, and only one of them applies.
 */
internal data class RowMenu(
    val play: Boolean = false,
    val rename: Boolean = false,
    val delete: Boolean = false,
    val save: Boolean = false,
    val unsave: Boolean = false,
) {
    val any: Boolean get() = play || rename || delete || save || unsave
}

/** Whether a track page may add, remove, or reorder. Remove and move need the listener's own unfixed playlist. */
internal data class TrackWrites(
    val add: Boolean = false,
    val remove: Boolean = false,
    val move: Boolean = false,
)

internal fun trackPageFlags(
    playlist: Boolean,
    mine: Boolean,
    fixed: Boolean,
    exports: Set<String>,
): TrackWrites {
    val own = playlist && mine && !fixed
    return TrackWrites(
        add = "addToPlaylist" in exports,
        remove = own && "removeFromPlaylist" in exports,
        move = own && "movePlaylistTrack" in exports,
    )
}

internal data class PluginPlaylistChoice(val id: String, val name: String)

/** Playlists the add dialog can list, and whether it may offer to create one. */
internal data class PluginPlaylistPicker(
    val choices: List<PluginPlaylistChoice>,
    val create: Boolean,
)

/** Listener's own playlists the source does not keep fixed. Others, including an empty result, are not listed. */
internal fun writablePlaylistChoices(lists: JSONArray?): List<PluginPlaylistChoice> {
    if (lists == null) return emptyList()
    return buildList {
        for (i in 0 until lists.length()) {
            val obj = lists.optJSONObject(i) ?: continue
            if (!obj.bool("mine") || obj.bool("fixed")) continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(PluginPlaylistChoice(id, name))
        }
    }
}

/** [to] is the index the item occupies after the move, in the list as it was before. */
internal fun <T> moveItem(list: List<T>, from: Int, to: Int): List<T> {
    if (from == to || from !in list.indices || to !in list.indices) return list
    val next = list.toMutableList()
    next.add(to, next.removeAt(from))
    return next
}

internal sealed interface Open {
    data class Playlist(
        val id: String,
        val mine: Boolean = false,
        val fixed: Boolean = false,
    ) : Open
    data class Tracks(val tracks: List<PluginTrack>) : Open
    data class Album(val id: String) : Open
    data class Artist(val id: String) : Open
    data class Show(val id: String) : Open
    data class Page(val page: String) : Open
    data object Albums : Open
    data object StationList : Open
    data object ShowList : Open
    data object Liked : Open
    data class Station(val id: String) : Open
    data object None : Open
}

internal data class PluginRow(
    val title: String,
    val subtitle: String,
    val imageUrl: String?,
    val open: Open,
    val menu: RowMenu,
)

internal data class PluginGroup(
    val title: String,
    val rows: List<PluginRow>,
    /** This group has its own count bar. Only the listener's playlists do. */
    val counted: Boolean = false,
    /** The count bar shows the add button. Requires [counted] and `createPlaylist`. */
    val create: Boolean = false,
    /**
     * Tracks listed under the title. Only a section that also has `morePage` carries these;
     * the more page is then a row, and these tracks are not also collapsed into one.
     */
    val tracks: List<PluginTrack> = emptyList(),
)

internal sealed interface PluginPage {
    data class Groups(
        val title: String?,
        val groups: List<PluginGroup>,
        val account: Account? = null,
        /** Tracks opened from this page can be added to a playlist. */
        val add: Boolean = false,
        /** Tracks on this page can open an artist page. */
        val artist: Boolean = false,
        /** Tracks on this page can open an album page. */
        val album: Boolean = false,
    ) : PluginPage
    data class Tracks(
        val title: String,
        val tracks: List<PluginTrack>,
        val add: Boolean = false,
        val remove: Boolean = false,
        val move: Boolean = false,
        /** Tracks on this page can open an artist page. */
        val artist: Boolean = false,
        /** Tracks on this page can open an album page. */
        val album: Boolean = false,
        /**
         * Null when this page cannot be saved. Otherwise whether the listener has saved the album.
         */
        val saved: Boolean? = null,
    ) : PluginPage
    data class Artist(
        val title: String,
        val albums: List<PluginRow>,
        val tracks: List<PluginTrack>,
        /** Null when the source has no `followArtist`. Otherwise whether the listener follows them. */
        val following: Boolean? = null,
        val add: Boolean = false,
        val artist: Boolean = false,
        val album: Boolean = false,
    ) : PluginPage
    data class Account(val code: String, val message: String) : PluginPage
    data class Message(val text: String) : PluginPage
}

/** A sign-in or setup failure must not throw away rows that were already listed. */
internal fun rootPage(
    groups: List<PluginGroup>,
    account: PluginPage.Account?,
    failure: PluginPage.Message?,
    empty: PluginPage.Message,
): PluginPage {
    if (groups.isNotEmpty()) return PluginPage.Groups(null, groups, account)
    return account ?: failure ?: empty
}

internal fun groupsFromPlaylists(
    lists: JSONArray?,
    mineTitle: String,
    savedTitle: String,
    caps: PluginCaps,
    songs: (Int) -> String,
): List<PluginGroup> {
    val mine = mutableListOf<PluginRow>()
    val saved = mutableListOf<PluginRow>()
    if (lists != null) {
        for (i in 0 until lists.length()) {
            val obj = lists.optJSONObject(i) ?: continue
            val row = playlistRow(obj, caps, songs) ?: continue
            if (obj.bool("mine")) mine += row else saved += row
        }
    }
    return buildList {
        // An empty "mine" group stays only so the add button still has a place.
        if (mine.isNotEmpty() || caps.create) {
            add(PluginGroup(mineTitle, mine, counted = true, create = caps.create))
        }
        if (saved.isNotEmpty()) add(PluginGroup(savedTitle, saved))
    }
}

internal fun groupsFromSections(
    sections: JSONArray?,
    fallbackTitle: String,
    caps: PluginCaps,
    songs: (Int) -> String,
    seeMore: String,
    skip: (String, String) -> Unit,
): List<PluginGroup> {
    if (sections == null) return emptyList()
    val groups = mutableListOf<PluginGroup>()
    for (i in 0 until sections.length()) {
        val section = sections.optJSONObject(i) ?: continue
        val title = section.str("title").ifEmpty { section.str("pageTitle") }.ifEmpty { fallbackTitle }
        val rows = mutableListOf<PluginRow>()
        val tracks = parseTracks(section.optJSONArray("tracks"))
        val more = section.str("morePage")
        // Tracks plus a more page stay in this group. Tracks alone collapse into one row.
        val inline = tracks.isNotEmpty() && more.isNotEmpty()
        if (tracks.isNotEmpty() && !inline) {
            val rowTitle = section.str("pageTitle").ifEmpty { section.str("title") }.ifEmpty { fallbackTitle }
            rows += PluginRow(rowTitle, songs(tracks.size), null, Open.Tracks(tracks), RowMenu(play = true))
        }
        rows += albumRows(section.optJSONArray("albums"))
        val artists = section.optJSONArray("artists")
        // An artist row opens artist(id). Without that export there is no page to open.
        if (caps.artist) rows += artistRows(artists)
        else if (artists != null && artists.length() > 0) skip(title, "artists")
        rows += playlistRows(section.optJSONArray("playlists"), caps, songs)
        rows += showRows(section.optJSONArray("shows"))
        rows += stationRows(section.optJSONArray("stations"))
        rows += linkRows(section.optJSONArray("links"))
        if (more.isNotEmpty()) {
            // A more page beside other rows is "see more". Alone, it keeps the section title so the row can be opened.
            val beside = rows.isNotEmpty() || inline
            val moreTitle = if (beside) {
                seeMore
            } else {
                section.str("pageTitle").ifEmpty { section.str("title") }.ifEmpty { fallbackTitle }
            }
            val subtitle = if (beside) "" else section.str("subtitle")
            rows += PluginRow(moreTitle, subtitle, null, Open.Page(more), RowMenu())
        }
        if (rows.isEmpty()) {
            val empty = section.str("empty")
            if (empty.isEmpty()) continue
            rows += PluginRow(empty, "", null, Open.None, RowMenu())
        }
        groups += PluginGroup(title, rows, tracks = if (inline) tracks else emptyList())
    }
    return groups
}

private fun playlistRow(obj: JSONObject, caps: PluginCaps, songs: (Int) -> String): PluginRow? {
    val id = obj.str("id")
    val name = obj.str("name")
    if (id.isEmpty() || name.isEmpty()) return null
    val mine = obj.bool("mine")
    val fixed = obj.bool("fixed")
    val saved = obj.bool("saved")
    val subtitle = obj.str("owner").ifEmpty {
        val count = obj.int("trackCount").takeIf { it > 0 } ?: parseTracks(obj.optJSONArray("tracks")).size
        if (count > 0) songs(count) else obj.str("description")
    }
    return PluginRow(
        title = name,
        subtitle = subtitle,
        imageUrl = obj.str("imageUrl").ifEmpty { null },
        open = Open.Playlist(id, mine, fixed),
        menu = RowMenu(
            play = true,
            rename = caps.rename && mine && !fixed,
            delete = caps.delete && mine && !fixed,
            save = caps.save && !mine && !saved,
            unsave = caps.save && saved && !mine,
        ),
    )
}

private fun playlistRows(arr: JSONArray?, caps: PluginCaps, songs: (Int) -> String): List<PluginRow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            playlistRow(obj, caps, songs)?.let { add(it) }
        }
    }
}

private fun artistRows(arr: JSONArray?): List<PluginRow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(PluginRow(name, "", obj.str("imageUrl").ifEmpty { null }, Open.Artist(id), RowMenu()))
        }
    }
}

private fun albumRows(arr: JSONArray?): List<PluginRow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(PluginRow(name, artistNames(obj.optJSONArray("artists")), obj.str("imageUrl").ifEmpty { null }, Open.Album(id), RowMenu(play = true)))
        }
    }
}

private fun showRows(arr: JSONArray?): List<PluginRow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(PluginRow(name, obj.str("publisher"), obj.str("imageUrl").ifEmpty { null }, Open.Show(id), RowMenu(play = true)))
        }
    }
}

private fun stationRows(arr: JSONArray?): List<PluginRow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            add(PluginRow(name, obj.str("description"), obj.str("imageUrl").ifEmpty { null }, Open.Station(id), RowMenu()))
        }
    }
}

private fun linkRows(arr: JSONArray?): List<PluginRow> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val page = obj.str("page")
            val title = obj.str("title")
            if (page.isEmpty() || title.isEmpty()) continue
            add(PluginRow(title, obj.str("subtitle"), obj.str("imageUrl").ifEmpty { null }, Open.Page(page), RowMenu()))
        }
    }
}

internal fun parseTracks(arr: JSONArray?): List<PluginTrack> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() || name.isEmpty()) continue
            val album = obj.optJSONObject("album")
            val image = obj.str("imageUrl").ifEmpty { album?.str("imageUrl").orEmpty() }.ifEmpty { null }
            val credits = people(obj.optJSONArray("artists"))
            add(
                PluginTrack(
                    id,
                    name,
                    artistNames(credits),
                    album?.str("name").orEmpty(),
                    image,
                    (obj.opt("duration") as? Number)?.toLong() ?: 0,
                    artistNames(people(album?.optJSONArray("artists"))),
                    album?.str("released").orEmpty(),
                    obj.str("showId"),
                    obj.bool("unavailable"),
                    credits,
                    album?.str("id").orEmpty(),
                    obj.str("url").trim(),
                ),
            )
        }
    }
}

private fun people(arr: JSONArray?): List<PluginPerson> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isEmpty() && name.isEmpty()) continue
            add(PluginPerson(id, name))
        }
    }
}

private fun artistNames(arr: JSONArray?): String = artistNames(people(arr))

private fun artistNames(people: List<PluginPerson>): String {
    return people.map { it.name }.filter { it.isNotEmpty() }.joinToString(", ")
}

/**
 * Pages a track can open. One entry per credited artist who has an id, then its album.
 * A name with no id has no page. Nothing is listed for a page the source did not export.
 */
internal fun trackLinks(track: PluginTrack, openArtist: Boolean, openAlbum: Boolean): List<TrackLink> {
    return buildList {
        if (openArtist) {
            for (person in track.credits) {
                if (person.id.isNotEmpty()) add(TrackLink(artist = true, person.id, person.name))
            }
        }
        if (openAlbum && track.albumId.isNotEmpty()) {
            add(TrackLink(artist = false, track.albumId, track.album))
        }
    }
}

/** Where a track menu item goes. [artist] false means the album. */
internal data class TrackLink(val artist: Boolean, val id: String, val name: String)

/** Passed through fragment arguments. -1 means this page has no save action. */
internal fun savedArg(saved: Boolean?): Int = when (saved) {
    true -> 1
    false -> 0
    null -> -1
}

/**
 * Null hides the star. Saving someone else's playlist needs `savePlaylist`; the listener's own does not.
 */
internal fun playlistStar(exports: Set<String>, mine: Boolean, saved: Boolean): Boolean? =
    if ("savePlaylist" in exports && !mine) saved else null

/** Null hides the follow button. The artist page only follows when `followArtist` is exported. */
internal fun artistFollow(exports: Set<String>, following: Boolean): Boolean? =
    if ("followArtist" in exports) following else null

internal fun savedOf(arg: Int): Boolean? = when (arg) {
    1 -> true
    0 -> false
    else -> null
}

internal fun pageLinks(exports: Set<String>) = PageLinks(
    add = "addToPlaylist" in exports,
    artist = "artist" in exports,
    album = "album" in exports,
)

internal data class PageLinks(
    val add: Boolean = false,
    val artist: Boolean = false,
    val album: Boolean = false,
)

private fun JSONObject.str(key: String): String = opt(key) as? String ?: ""

private fun JSONObject.bool(key: String): Boolean = opt(key) == true

private fun JSONObject.int(key: String): Int = (opt(key) as? Number)?.toInt() ?: 0

internal class PluginLibrary(context: Context) {
    private val app = context.applicationContext

    suspend fun root(pluginId: String): PluginPage = load(pluginId) { ctx ->
        val caps = caps(ctx.exports)
        val groups = mutableListOf<PluginGroup>()
        var account: PluginPage.Account? = null
        var failure: PluginPage.Message? = null
        val nav = ctx.manifest.navigation.ifEmpty { defaultNav() }
        for (item in nav) {
            when (val page = navGroup(ctx, item, caps)) {
                null -> Unit
                is PluginPage.Account -> if (account == null) account = page
                is PluginPage.Message -> failure = page
                is PluginPage.Groups -> groups += page.groups
                is PluginPage.Tracks -> groups += PluginGroup(page.title, listOf(trackRow(page.title, page.tracks)))
                is PluginPage.Artist -> Unit
            }
        }
        if ("playlists" in ctx.exports) {
            when (val page = catch(pluginId) {
                val lists = asArray(ctx.runtime.call("playlists"))
                PluginPage.Groups(null, groupsFromPlaylists(lists, app.getString(R.string.mygomusic_my_playlists), app.getString(R.string.mygomusic_saved_playlists), caps, songs))
            }) {
                is PluginPage.Account -> if (account == null) account = page
                is PluginPage.Message -> failure = page
                is PluginPage.Groups -> groups += page.groups
                else -> Unit
            }
        }
        val page = rootPage(groups, account, failure, PluginPage.Message(app.getString(R.string.mygomusic_empty)))
        if (page is PluginPage.Groups) {
            val links = pageLinks(ctx.exports)
            page.copy(add = links.add, artist = links.artist, album = links.album)
        } else {
            page
        }
    }

    suspend fun browse(pluginId: String, page: String, title: String): PluginPage = load(pluginId) { ctx ->
        if ("browse" !in ctx.exports) return@load emptyPage()
        val obj = asObject(ctx.runtime.call("browse", mapOf("page" to page)))
        opened(obj, obj.str("title").ifEmpty { title }, caps(ctx.exports), ctx.exports)
    }

    suspend fun albums(pluginId: String, title: String): PluginPage = load(pluginId) { ctx ->
        if ("savedAlbums" !in ctx.exports) return@load emptyPage()
        val found = paged(ctx, "savedAlbums") { it.optJSONArray("albums") ?: JSONArray() }
        val rows = albumRows(found)
        if (rows.isEmpty()) emptyPage() else PluginPage.Groups(title, listOf(PluginGroup(title, rows)))
    }

    suspend fun stations(pluginId: String, title: String): PluginPage = load(pluginId) { ctx ->
        if ("stations" !in ctx.exports) return@load emptyPage()
        val rows = stationRows(asArray(ctx.runtime.call("stations")))
        if (rows.isEmpty()) emptyPage() else PluginPage.Groups(title, listOf(PluginGroup(title, rows)))
    }

    suspend fun shows(pluginId: String, title: String): PluginPage = load(pluginId) { ctx ->
        if ("shows" !in ctx.exports) return@load emptyPage()
        val rows = showRows(asArray(ctx.runtime.call("shows")))
        if (rows.isEmpty()) emptyPage() else PluginPage.Groups(title, listOf(PluginGroup(title, rows)))
    }

    suspend fun songs(pluginId: String, open: Open, title: String): PluginPage = when (open) {
        is Open.Tracks -> PluginPage.Tracks(title, open.tracks)
        is Open.Playlist -> playlist(pluginId, open.id, title, open.mine, open.fixed)
        is Open.Album -> album(pluginId, open.id, title)
        is Open.Show -> show(pluginId, open.id, title)
        Open.Liked -> liked(pluginId, title)
        else -> PluginPage.Message(app.getString(R.string.mygomusic_empty))
    }

    suspend fun stationTracks(pluginId: String, id: String): PluginPage = load(pluginId) { ctx ->
        if ("stationNext" !in ctx.exports) return@load emptyPage()
        val tracks = parseTracks(asArray(ctx.runtime.call("stationNext", mapOf("id" to id))))
        if (tracks.isEmpty()) emptyPage() else PluginPage.Tracks("", tracks)
    }

    suspend fun rename(pluginId: String, id: String, name: String) = act(pluginId) {
        it.runtime.call("renamePlaylist", mapOf("id" to id, "name" to name))
    }

    suspend fun delete(pluginId: String, id: String) = act(pluginId) {
        it.runtime.call("deletePlaylist", mapOf("id" to id))
    }

    suspend fun unsave(pluginId: String, id: String) = act(pluginId) {
        it.runtime.call("savePlaylist", mapOf("id" to id, "on" to false))
    }

    suspend fun save(pluginId: String, id: String) = act(pluginId) {
        it.runtime.call("savePlaylist", mapOf("id" to id, "on" to true))
    }

    /** The new playlist's id, or empty when the plugin did not return one. */
    suspend fun create(pluginId: String, name: String): String = io(pluginId) { ctx ->
        asObject(ctx.runtime.call("createPlaylist", mapOf("name" to name))).str("id")
    }

    suspend fun addTracks(pluginId: String, id: String, trackIds: List<String>) = act(pluginId) {
        it.runtime.call("addToPlaylist", mapOf("id" to id, "trackIds" to trackIds))
    }

    suspend fun removeTracks(pluginId: String, id: String, trackIds: List<String>) = act(pluginId) {
        it.runtime.call("removeFromPlaylist", mapOf("id" to id, "trackIds" to trackIds))
    }

    suspend fun artist(pluginId: String, id: String, title: String): PluginPage = load(pluginId) { ctx ->
        if ("artist" !in ctx.exports) return@load emptyPage()
        val obj = asObject(ctx.runtime.call("artist", mapOf("id" to id)))
        val person = obj.optJSONObject("artist")
        val links = pageLinks(ctx.exports)
        PluginPage.Artist(
            title = person?.str("name").orEmpty().ifEmpty { title },
            albums = albumRows(obj.optJSONArray("albums")),
            tracks = parseTracks(obj.optJSONArray("tracks")),
            following = artistFollow(ctx.exports, person?.bool("following") == true),
            add = links.add,
            artist = links.artist,
            album = links.album,
        )
    }

    suspend fun follow(pluginId: String, id: String, on: Boolean) = act(pluginId) {
        it.runtime.call("followArtist", mapOf("id" to id, "on" to on))
    }

    suspend fun saveAlbum(pluginId: String, id: String, on: Boolean) = act(pluginId) {
        it.runtime.call("saveAlbum", mapOf("id" to id, "on" to on))
    }

    suspend fun search(pluginId: String, query: String, kind: SearchKind, offset: Int): SearchPage =
        io(pluginId) { ctx ->
            parseSearchPage(
                ctx.runtime.call(
                    "search",
                    mapOf("query" to query, "kind" to kind.wire, "offset" to offset),
                ),
                kind,
            )
        }

    suspend fun moveTrack(pluginId: String, id: String, from: Int, to: Int) = act(pluginId) {
        // Both indices are from the list before the move. `to` is where the track ends up.
        it.runtime.call("movePlaylistTrack", mapOf("id" to id, "from" to from, "to" to to))
    }

    suspend fun writablePlaylists(pluginId: String): PluginPlaylistPicker = io(pluginId) { ctx ->
        val choices = if ("playlists" !in ctx.exports) {
            emptyList()
        } else {
            writablePlaylistChoices(asArray(ctx.runtime.call("playlists")))
        }
        PluginPlaylistPicker(choices, create = "createPlaylist" in ctx.exports)
    }

    private suspend fun playlist(
        pluginId: String,
        id: String,
        title: String,
        hintMine: Boolean,
        hintFixed: Boolean,
    ): PluginPage = load(pluginId) { ctx ->
        val obj = asObject(ctx.runtime.call("playlist", mapOf("id" to id)))
        val tracks = parseTracks(obj.optJSONArray("tracks"))
        val mine = if (obj.has("mine")) obj.bool("mine") else hintMine
        val fixed = if (obj.has("fixed")) obj.bool("fixed") else hintFixed
        val saved = playlistStar(ctx.exports, mine, obj.bool("saved"))
        listed(
            obj.str("name").ifEmpty { title },
            tracks,
            ctx.exports,
            playlist = true,
            mine = mine,
            fixed = fixed,
            saved = saved,
        )
    }

    private suspend fun album(pluginId: String, id: String, title: String): PluginPage = load(pluginId) { ctx ->
        val obj = asObject(ctx.runtime.call("album", mapOf("id" to id)))
        val album = obj.optJSONObject("album")
        val tracks = parseTracks(obj.optJSONArray("tracks"))
        val saved = if ("saveAlbum" in ctx.exports) album?.bool("saved") == true else null
        listed(album?.str("name").orEmpty().ifEmpty { title }, tracks, ctx.exports, saved = saved)
    }

    private suspend fun show(pluginId: String, id: String, title: String): PluginPage = load(pluginId) { ctx ->
        val episodes = paged(ctx, "show", mapOf("id" to id)) { page ->
            page.optJSONArray("episodes") ?: JSONArray()
        }
        listed(title, parseTracks(episodes), ctx.exports)
    }

    private suspend fun liked(pluginId: String, title: String): PluginPage = load(pluginId) { ctx ->
        if ("liked" !in ctx.exports) return@load emptyPage()
        val tracks = paged(ctx, "liked") { it.optJSONArray("tracks") ?: JSONArray() }
        listed(title, parseTracks(tracks), ctx.exports)
    }

    private suspend fun navGroup(ctx: Ctx, item: PluginNav, caps: PluginCaps): PluginPage? {
        if (item.builtin.isNotEmpty()) {
            return when (item.builtin) {
                "home" -> if ("home" !in ctx.exports) null else catch(ctx.pluginId) {
                    val obj = asObject(ctx.runtime.call("home"))
                    val title = navTitle(ctx.manifest, item, R.string.mygomusic_home)
                    PluginPage.Groups(title, groupsFromSections(obj.optJSONArray("sections"), title, caps, songs, seeMore()) { section, kind ->
                        Log.w(TAG, "plugin ${ctx.pluginId} skipped $kind in $section")
                    })
                }
                "liked" -> if ("liked" !in ctx.exports) null else rowPage(navTitle(ctx.manifest, item, R.string.mygomusic_liked), Open.Liked, play = true)
                "savedAlbums" -> if ("savedAlbums" !in ctx.exports) null else rowPage(navTitle(ctx.manifest, item, R.string.mygomusic_saved_albums), Open.Albums, play = false)
                "stations" -> if ("stations" !in ctx.exports) null else rowPage(navTitle(ctx.manifest, item, R.string.mygomusic_stations), Open.StationList, play = false)
                "shows" -> if ("shows" !in ctx.exports) null else rowPage(navTitle(ctx.manifest, item, R.string.mygomusic_shows), Open.ShowList, play = false)
                else -> {
                    Log.w(TAG, "plugin ${ctx.pluginId} skipped builtin ${item.builtin}")
                    null
                }
            }
        }
        if (item.page.isEmpty() || "browse" !in ctx.exports) return null
        val title = navTitle(ctx.manifest, item, 0).ifEmpty { item.page }
        return rowPage(title, Open.Page(item.page), play = false)
    }

    private fun rowPage(title: String, open: Open, play: Boolean): PluginPage.Groups {
        val row = PluginRow(title, "", null, open, RowMenu(play = play))
        return PluginPage.Groups(title, listOf(PluginGroup(title, listOf(row))))
    }

    private fun opened(obj: JSONObject, title: String, caps: PluginCaps, exports: Set<String>): PluginPage {
        val groups = groupsFromSections(obj.optJSONArray("sections"), title, caps, songs, seeMore()) { section, kind ->
            Log.w(TAG, "skipped $kind in $section")
        }
        val rows = groups.flatMap { it.rows }
        // A page whose only row is already tracks opens those tracks. Links and playlists stay a list.
        if (rows.size == 1 && rows[0].open is Open.Tracks) {
            return listed(rows[0].title.ifEmpty { title }, (rows[0].open as Open.Tracks).tracks, exports)
        }
        if (rows.isEmpty()) return emptyPage()
        val links = pageLinks(exports)
        return PluginPage.Groups(title, groups, add = links.add, artist = links.artist, album = links.album)
    }

    private fun listed(
        title: String,
        tracks: List<PluginTrack>,
        exports: Set<String>,
        playlist: Boolean = false,
        mine: Boolean = false,
        fixed: Boolean = false,
        saved: Boolean? = null,
    ): PluginPage.Tracks {
        val flags = trackPageFlags(playlist, mine, fixed, exports)
        val links = pageLinks(exports)
        return PluginPage.Tracks(
            title,
            tracks,
            flags.add,
            flags.remove,
            flags.move,
            artist = links.artist,
            album = links.album,
            saved = saved,
        )
    }

    private suspend fun paged(ctx: Ctx, export: String, extra: Map<String, Any?> = emptyMap(), read: (JSONObject) -> JSONArray): JSONArray {
        val all = JSONArray()
        var offset = 0
        repeat(40) {
            val args = extra.toMutableMap()
            args["offset"] = offset
            val page = asObject(ctx.runtime.call(export, args))
            val chunk = read(page)
            for (i in 0 until chunk.length()) all.put(chunk.get(i))
            if (!page.bool("more") || chunk.length() == 0) return all
            offset += chunk.length()
        }
        return all
    }

    private fun trackRow(title: String, tracks: List<PluginTrack>): PluginRow {
        return PluginRow(title, songs(tracks.size), null, Open.Tracks(tracks), RowMenu(play = true))
    }

    private fun navTitle(manifest: PluginManifest, item: PluginNav, fallback: Int): String {
        if (item.title.isNotEmpty()) return manifest.text(locale(), item.title)
        if (fallback == 0) return ""
        return app.getString(fallback)
    }

    private fun caps(exports: Set<String>) = PluginCaps(
        rename = "renamePlaylist" in exports,
        delete = "deletePlaylist" in exports,
        save = "savePlaylist" in exports,
        create = "createPlaylist" in exports,
        artist = "artist" in exports,
    )

    private fun defaultNav() = listOf(
        PluginNav("", "", "home"),
        PluginNav("", "", "liked"),
        PluginNav("", "", "savedAlbums"),
        PluginNav("", "", "stations"),
        PluginNav("", "", "shows"),
    )

    private fun emptyPage() = PluginPage.Message(app.getString(R.string.mygomusic_empty))

    private val songs: (Int) -> String = { count ->
        app.resources.getQuantityString(R.plurals.songs, count, count)
    }

    private fun seeMore(): String = app.getString(R.string.mygomusic_see_more)

    private suspend fun catch(pluginId: String, block: suspend () -> PluginPage): PluginPage {
        return try {
            block()
        } catch (e: PluginCallException) {
            logged(pluginId, e)
        } catch (e: CancellationException) {
            throw e
        }
    }

    private fun logged(pluginId: String, e: PluginCallException): PluginPage {
        if (e.code == "signIn" || e.code == "setup") {
            return PluginPage.Account(e.code, e.message?.trim().orEmpty())
        }
        Log.w(TAG, "plugin $pluginId", e)
        val message = e.message?.trim().orEmpty()
        return PluginPage.Message(message.ifEmpty { app.getString(R.string.mygomusic_plugin_failed) })
    }

    private suspend fun load(pluginId: String, block: suspend (Ctx) -> PluginPage): PluginPage {
        return withContext(Dispatchers.IO) {
            try {
                val ctx = ctx(pluginId) ?: return@withContext PluginPage.Message(app.getString(R.string.mygomusic_stream_only))
                block(ctx)
            } catch (e: PluginCallException) {
                logged(pluginId, e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "plugin $pluginId", e)
                PluginPage.Message(e.message?.takeIf { it.isNotBlank() } ?: app.getString(R.string.mygomusic_plugin_failed))
            }
        }
    }

    private suspend fun act(pluginId: String, block: suspend (Ctx) -> Unit) {
        io(pluginId, block)
    }

    private suspend fun <T> io(pluginId: String, block: suspend (Ctx) -> T): T {
        return withContext(Dispatchers.IO) {
            val ctx = ctx(pluginId) ?: throw PluginCallException("", app.getString(R.string.mygomusic_stream_only))
            block(ctx)
        }
    }

    private suspend fun ctx(pluginId: String): Ctx? {
        val store = PluginStore(app)
        val dir = store.packageDir(pluginId)
        val manifest = PluginManifest.read(dir)
        if (manifest.playback != "stream") return null
        val runtime = PluginRuntime(manifest, dir, store.dataDir(pluginId), locale())
        val names = runtime.exports()
        // The toolbar reads this same cache. This is the tab's own export read, not a pass over every plugin.
        PluginLikes.remember(pluginId, names)
        return Ctx(pluginId, manifest, runtime, names)
    }

    private fun locale(): Locale {
        val config = app.resources.configuration
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.locales[0]
        } else {
            @Suppress("DEPRECATION")
            config.locale
        }
    }

    private class Ctx(
        val pluginId: String,
        val manifest: PluginManifest,
        val runtime: PluginRuntime,
        val exports: Set<String>,
    )

    private companion object {
        const val TAG = "Mygomusic"
    }
}

private fun asObject(value: Any?): JSONObject = pluginJson(value) as? JSONObject ?: JSONObject()

private fun asArray(value: Any?): JSONArray = when (val wrapped = pluginJson(value)) {
    is JSONArray -> wrapped
    is JSONObject -> JSONArray().put(wrapped)
    else -> JSONArray()
}
