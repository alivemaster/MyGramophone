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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PluginSearchTest {
    @Test
    fun kindsFollowExportsAndMenuOrder() {
        assertTrue(searchKinds(emptySet()).isEmpty())
        assertTrue(searchKinds(setOf("artist", "album")).isEmpty())
        assertEquals(listOf(SearchKind.Tracks), searchKinds(setOf("search")))
        assertEquals(
            listOf(SearchKind.Tracks, SearchKind.Artists, SearchKind.Shows),
            searchKinds(setOf("search", "artist", "show", "suggest")),
        )
        assertEquals(
            SearchKind.entries,
            searchKinds(setOf("search", "artist", "album", "playlist", "show")),
        )
    }

    @Test
    fun defaultKindIsSongsOrTheFirstItem() {
        assertEquals(SearchKind.Tracks, defaultSearchKind(searchKinds(setOf("search", "album"))))
        assertEquals(SearchKind.Albums, defaultSearchKind(listOf(SearchKind.Albums, SearchKind.Shows)))
        assertEquals(null, defaultSearchKind(emptyList()))
    }

    @Test
    fun blankQueryIsNotSent() {
        assertEquals("", searchQuery("  \n"))
        assertEquals("song", searchQuery("  song  "))
    }

    @Test
    fun emptyPageDoesNotContinue() {
        val page = parseSearchPage(
            mapOf(
                "tracks" to emptyList<Any>(),
                "albums" to listOf(mapOf("id" to "a", "name" to "Al")),
                "more" to true,
            ),
            SearchKind.Tracks,
        )
        assertEquals(0, page.count(SearchKind.Tracks))
        assertTrue(page.albums.isEmpty())
        assertTrue(page.more)
        assertFalse(searchContinues(page.more, page.count(SearchKind.Tracks)))
        assertTrue(searchContinues(true, 2))
        assertFalse(searchContinues(false, 2))
    }

    @Test
    fun albumPageKeepsReleasedAndSkipsBlankIds() {
        val page = parseSearchPage(
            mapOf(
                "albums" to listOf(
                    mapOf(
                        "id" to "1",
                        "name" to "Wave",
                        "released" to "2024-03-01",
                        "artists" to listOf(mapOf("name" to "Ann"), mapOf("name" to "Bea")),
                        "imageUrl" to "https://img/1",
                    ),
                    mapOf("id" to "", "name" to "Skip"),
                ),
                "more" to false,
            ),
            SearchKind.Albums,
        )
        val album = page.albums.single()
        assertEquals("2024-03-01", album.released)
        assertEquals("Ann, Bea", album.artists)
        assertEquals("https://img/1", album.imageUrl)
        val row = album.toRow()
        assertEquals("1", (row.open as Open.Album).id)
        assertFalse(row.menu.any)
    }

    @Test
    fun playlistRowKeepsWhoseListItIs() {
        val page = parseSearchPage(
            mapOf(
                "playlists" to listOf(
                    mapOf("id" to "p", "name" to "Mine", "mine" to true, "fixed" to true, "owner" to "Me"),
                ),
            ),
            SearchKind.Playlists,
        )
        val open = page.playlists.single().toRow { "$it" }.open as Open.Playlist
        assertEquals("p", open.id)
        assertTrue(open.mine)
        assertTrue(open.fixed)
    }

    @Test
    fun sortUsesLoadedItemsAndNaturalOrderIsArrivalOrder() {
        val albums = listOf(
            SearchAlbum("2", "B", "Zed", null, "2020"),
            SearchAlbum("1", "A", "Ann", null, "2024-03-01"),
        )
        assertEquals(listOf("2", "1"), arrangeSearch(albums, SearchOrder.Natural, false) { it.name }.map { it.id })
        assertEquals(listOf("1", "2"), arrangeSearch(albums, SearchOrder.Natural, true) { it.name }.map { it.id })
        assertEquals(listOf("1", "2"), arrangeSearch(albums, SearchOrder.Name, false) { it.name }.map { it.id })
        assertEquals(listOf("2", "1"), arrangeSearch(albums, SearchOrder.Name, true) { it.name }.map { it.id })
        assertEquals(listOf("1", "2"), arrangeSearch(albums, SearchOrder.Artist, false) { it.artists }.map { it.id })
        assertEquals(listOf("2", "1"), arrangeSearch(albums, SearchOrder.Released, false) { it.released }.map { it.id })
        assertEquals(
            listOf(SearchOrder.Natural, SearchOrder.Name, SearchOrder.Artist, SearchOrder.Album),
            ordersFor(SearchKind.Tracks),
        )
        assertEquals(
            listOf(SearchOrder.Natural, SearchOrder.Name),
            ordersFor(SearchKind.Shows),
        )
    }
}
