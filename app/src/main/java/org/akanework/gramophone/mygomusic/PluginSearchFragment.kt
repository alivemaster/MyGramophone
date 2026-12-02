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

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.closeKeyboard
import org.akanework.gramophone.logic.enableEdgeToEdgePaddingListener
import org.akanework.gramophone.logic.showKeyboard
import org.akanework.gramophone.logic.ui.MyRecyclerView
import org.akanework.gramophone.ui.fragments.BaseFragment

/**
 * Search for one plugin. The shell is the local search page. Results stay on the plugin's
 * own rows, and the plugin id is not handed to [org.akanework.gramophone.ui.fragments.SearchFragment].
 */
class PluginSearchFragment : BaseFragment(true) {
    private val library by lazy { PluginLibrary(requireContext()) }
    private val cache: PluginPageCache by activityViewModels()
    private lateinit var editText: EditText
    private lateinit var list: MyRecyclerView
    private lateinit var rows: PluginRowsAdapter

    private var kinds: List<SearchKind> = emptyList()
    private var kind: SearchKind = SearchKind.Tracks
    private var order: SearchOrder = SearchOrder.Natural
    private var reverse = false
    private var query = ""
    private var more = false
    private var loading = false
    private var settled = false
    private var failure: String? = null
    private var kindsReady = false
    private var pendingSubmit = false
    private var canAdd = false
    private var canArtist = false
    private var canAlbum = false
    private var epoch = 0
    private var loadJob: Job? = null

    private val tracks = mutableListOf<PluginTrack>()
    private val albums = mutableListOf<SearchAlbum>()
    private val artists = mutableListOf<SearchArtist>()
    private val playlists = mutableListOf<SearchPlaylist>()
    private val shows = mutableListOf<SearchShow>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val root = inflater.inflate(R.layout.fragment_search, container, false)
        val appBar = root.findViewById<AppBarLayout>(R.id.appbarlayout)
        appBar.enableEdgeToEdgePaddingListener()
        editText = root.findViewById(R.id.edit_text)
        list = root.findViewById(R.id.recyclerview)
        list.enableEdgeToEdgePaddingListener(ime = true)
        rows = PluginRowsAdapter(
            fragment = this,
            pluginId = pluginId(),
            onRow = ::onRow,
            onRowMenu = { _, _ -> },
            onTrack = { items, index, title ->
                PluginPlayback.play(mainActivity, pluginId(), items, index, title.ifEmpty { queueTitle() })
            },
            onTrackMenu = ::onTrackMenu,
            onPlayAll = { _, _ -> },
            onCreate = {},
        )
        list.adapter = rows
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0) considerMore()
            }
        })
        root.findViewById<View>(R.id.return_button).setOnClickListener {
            requireActivity().supportFragmentManager.popBackStack()
        }
        editText.imeOptions = EditorInfo.IME_ACTION_SEARCH
        editText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH && actionId != EditorInfo.IME_ACTION_DONE) {
                return@setOnEditorActionListener false
            }
            submit()
            true
        }
        render(scrollTop = false)
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rows.observePlayer()
        prepare()
    }

    override fun onPause() {
        if (!isHidden) requireActivity().closeKeyboard(editText)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden && !mainActivity.playerBottomSheet.visibleAndExpanded) {
            requireActivity().showKeyboard(editText)
        } else {
            editText.clearFocus()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        if (hidden) {
            requireActivity().closeKeyboard(editText)
            super.onHiddenChanged(true)
        } else {
            super.onHiddenChanged(false)
            requireActivity().showKeyboard(editText)
        }
    }

    private fun prepare() {
        if (pluginId().isEmpty()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val names = try {
                PluginLikes.exports(requireContext(), pluginId())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (view != null) reportPluginCall(this@PluginSearchFragment, pluginId(), e)
                emptySet()
            }
            if (view == null) return@launch
            kinds = searchKinds(names)
            canAdd = "addToPlaylist" in names
            canArtist = "artist" in names
            canAlbum = "album" in names
            if (!kindsReady) {
                kind = defaultSearchKind(kinds) ?: SearchKind.Tracks
                kindsReady = true
                if (pendingSubmit && query.isNotEmpty()) {
                    pendingSubmit = false
                    reload()
                    return@launch
                }
            }
            render(scrollTop = false)
        }
    }

    private fun submit() {
        val text = searchQuery(editText.text?.toString().orEmpty())
        if (text.isEmpty()) return
        requireActivity().closeKeyboard(editText)
        query = text
        if (!kindsReady) {
            pendingSubmit = true
            return
        }
        reload()
    }

    private fun onKind(next: SearchKind) {
        if (next == kind) return
        kind = next
        order = SearchOrder.Natural
        reverse = false
        reload()
    }

    private fun reload() {
        epoch++
        loadJob?.cancel()
        tracks.clear()
        albums.clear()
        artists.clear()
        playlists.clear()
        shows.clear()
        more = false
        settled = false
        failure = null
        loading = false
        render(scrollTop = true)
        if (query.isEmpty() || kinds.isEmpty()) return
        request(0)
    }

    private fun request(offset: Int) {
        if (loading || query.isEmpty() || kinds.isEmpty()) return
        val token = epoch
        val kindNow = kind
        val queryNow = query
        loading = true
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val page = library.search(pluginId(), queryNow, kindNow, offset)
                if (token != epoch || view == null) return@launch
                val received = page.count(kindNow)
                more = searchContinues(page.more, received)
                append(kindNow, page)
                settled = true
                failure = null
                render(scrollTop = offset == 0)
                if (more) scheduleMore()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token != epoch || view == null) return@launch
                more = false
                val call = e as? PluginCallException
                if (call != null && (call.code == "signIn" || call.code == "setup")) {
                    showPluginAccountDialog(
                        requireActivity(),
                        pluginId(),
                        PluginPage.Account(call.code, call.message?.trim().orEmpty()),
                    )
                } else if (loadedCount() == 0) {
                    failure = e.message?.trim().orEmpty().ifEmpty { getString(R.string.mygomusic_plugin_failed) }
                    settled = true
                    render(scrollTop = false)
                } else {
                    reportPluginCall(this@PluginSearchFragment, pluginId(), e)
                }
            } finally {
                if (token == epoch) loading = false
            }
        }
    }

    private fun append(kindNow: SearchKind, page: SearchPage) {
        when (kindNow) {
            SearchKind.Tracks -> tracks += page.tracks
            SearchKind.Albums -> albums += page.albums
            SearchKind.Artists -> artists += page.artists
            SearchKind.Playlists -> playlists += page.playlists
            SearchKind.Shows -> shows += page.shows
        }
    }

    private fun scheduleMore() {
        val target = list
        target.post {
            if (view == null || !target.isAttachedToWindow) return@post
            val last = (target.layoutManager as? LinearLayoutManager)?.findLastVisibleItemPosition()
                ?: return@post
            if (last == RecyclerView.NO_POSITION) {
                target.post { considerMore() }
            } else {
                considerMore()
            }
        }
    }

    private fun considerMore() {
        if (!more || loading || query.isEmpty() || view == null) return
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val last = lm.findLastVisibleItemPosition()
        if (last == RecyclerView.NO_POSITION) return
        if (last < rows.itemCount - 3 && list.canScrollVertically(1)) return
        request(loadedCount())
    }

    private fun render(scrollTop: Boolean) {
        val count = loadedCount()
        val note = when {
            !failure.isNullOrEmpty() && count == 0 -> failure
            settled && count == 0 -> getString(R.string.mygomusic_search_none)
            else -> null
        }
        val title = queueTitle()
        val songs = { n: Int -> resources.getQuantityString(R.plurals.songs, n, n) }
        when (kind) {
            SearchKind.Tracks -> {
                val shown = arrangeSearch(tracks.toList(), order, reverse) { track ->
                    when (order) {
                        SearchOrder.Name -> track.name
                        SearchOrder.Artist -> track.artists
                        SearchOrder.Album -> track.album
                        else -> track.name
                    }
                }
                rows.submitSearch(count, shown, emptyList(), false, note, ::onCategory, ::onSort, title)
            }
            SearchKind.Albums -> {
                val shown = arrangeSearch(albums.toList(), order, reverse) { album ->
                    when (order) {
                        SearchOrder.Name -> album.name
                        SearchOrder.Artist -> album.artists
                        SearchOrder.Released -> album.released
                        else -> album.name
                    }
                }
                rows.submitSearch(count, emptyList(), shown.map { it.toRow() }, true, note, ::onCategory, ::onSort, title)
            }
            SearchKind.Artists -> {
                val shown = arrangeSearch(artists.toList(), order, reverse) { it.name }
                rows.submitSearch(count, emptyList(), shown.map { it.toRow() }, false, note, ::onCategory, ::onSort, title)
            }
            SearchKind.Playlists -> {
                val shown = arrangeSearch(playlists.toList(), order, reverse) { it.name }
                rows.submitSearch(count, emptyList(), shown.map { it.toRow(songs) }, false, note, ::onCategory, ::onSort, title)
            }
            SearchKind.Shows -> {
                val shown = arrangeSearch(shows.toList(), order, reverse) { it.name }
                rows.submitSearch(count, emptyList(), shown.map { it.toRow() }, false, note, ::onCategory, ::onSort, title)
            }
        }
        if (scrollTop) list.scrollToPosition(0)
    }

    private fun onCategory(anchor: View) {
        if (kinds.isEmpty()) return
        val popup = PopupMenu(requireContext(), anchor)
        val group = 1
        kinds.forEachIndexed { index, item ->
            popup.menu.add(group, index + 1, index, kindLabel(item))
        }
        popup.menu.setGroupCheckable(group, true, true)
        val selected = kinds.indexOf(kind)
        if (selected >= 0) popup.menu.findItem(selected + 1).isChecked = true
        popup.setOnMenuItemClickListener { item ->
            val next = kinds.getOrNull(item.itemId - 1) ?: return@setOnMenuItemClickListener false
            onKind(next)
            true
        }
        popup.show()
    }

    private fun onSort(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.inflate(R.menu.mygomusic_search_sort)
        val shown = ordersFor(kind)
        popup.menu.findItem(R.id.natural).isVisible = SearchOrder.Natural in shown
        popup.menu.findItem(R.id.name).isVisible = SearchOrder.Name in shown
        popup.menu.findItem(R.id.artist).isVisible = SearchOrder.Artist in shown
        popup.menu.findItem(R.id.album).isVisible = SearchOrder.Album in shown
        popup.menu.findItem(R.id.release_date).isVisible = SearchOrder.Released in shown
        popup.menu.findItem(orderId(order)).isChecked = true
        popup.menu.findItem(R.id.reverse_order).isChecked = reverse
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.reverse_order -> {
                    reverse = !reverse
                    render(scrollTop = true)
                    true
                }
                else -> {
                    val next = orderOf(item.itemId) ?: return@setOnMenuItemClickListener false
                    if (next != order) {
                        order = next
                        render(scrollTop = true)
                    }
                    true
                }
            }
        }
        popup.show()
    }

    private fun onRow(row: PluginRow) {
        when (val open = row.open) {
            is Open.Album -> mainActivity.openPluginAlbum(pluginId(), open.id, row.title)
            is Open.Artist -> mainActivity.openPluginArtist(pluginId(), open.id, row.title)
            is Open.Playlist -> openListed(PluginPlaylistDetailFragment.KIND_PLAYLIST, open, row.title)
            is Open.Show -> openListed(PluginPlaylistDetailFragment.KIND_SHOW, open, row.title)
            else -> Unit
        }
    }

    private fun openListed(kindName: String, open: Open, title: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                when (val page = library.songs(pluginId(), open, title)) {
                    is PluginPage.Tracks -> {
                        if (view == null) return@launch
                        val playlist = open as? Open.Playlist
                        val id = when (open) {
                            is Open.Playlist -> open.id
                            is Open.Show -> open.id
                            else -> ""
                        }
                        mainActivity.openPluginDetail(
                            pluginId = pluginId(),
                            kind = kindName,
                            id = id,
                            title = page.title.ifEmpty { title },
                            token = cache.putTracks(page.tracks),
                            add = page.add,
                            remove = page.remove,
                            move = page.move,
                            mine = playlist?.mine == true,
                            fixed = playlist?.fixed == true,
                            artist = page.artist,
                            album = page.album,
                            saved = savedArg(page.saved),
                        )
                    }
                    is PluginPage.Account -> if (view != null) showPluginAccountDialog(requireActivity(), pluginId(), page)
                    is PluginPage.Message -> if (view != null) toast(page.text)
                    else -> if (view != null) toast(null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (view != null) reportPluginCall(this@PluginSearchFragment, pluginId(), e)
            }
        }
    }

    private fun onTrackMenu(track: PluginTrack, anchor: View) {
        PopupMenu(requireContext(), anchor).showPluginTrackMenu(
            context = requireContext(),
            add = canAdd,
            remove = false,
            links = trackLinks(track, canArtist, canAlbum),
            url = track.url,
            onPlayNext = { PluginPlayback.playNext(mainActivity, pluginId(), listOf(track)) },
            onQueue = { PluginPlayback.enqueue(mainActivity, pluginId(), listOf(track)) },
            onAdd = { addTrack(track) },
            onRemove = {},
            onLink = ::openLink,
            onDetails = { mainActivity.openPluginTrackDetails(pluginId(), track) },
        )
    }

    private fun openLink(link: TrackLink) {
        if (link.artist) mainActivity.openPluginArtist(pluginId(), link.id, link.name)
        else mainActivity.openPluginAlbum(pluginId(), link.id, link.name)
    }

    private fun addTrack(track: PluginTrack) {
        choosePluginPlaylist(
            pluginId(),
            library,
            busy = {},
            onNew = {
                createPluginPlaylist(pluginId(), library, track.id) { id ->
                    if (id.isNotEmpty() && view != null) {
                        Toast.makeText(requireContext(), R.string.mygomusic_added, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) { id ->
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    library.addTracks(pluginId(), id, listOf(track.id))
                    if (view != null) {
                        Toast.makeText(requireContext(), R.string.mygomusic_added, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (view != null) reportPluginCall(this@PluginSearchFragment, pluginId(), e)
                }
            }
        }
    }

    private fun loadedCount(): Int = when (kind) {
        SearchKind.Tracks -> tracks.size
        SearchKind.Albums -> albums.size
        SearchKind.Artists -> artists.size
        SearchKind.Playlists -> playlists.size
        SearchKind.Shows -> shows.size
    }

    private fun queueTitle(): String = getString(R.string.search_query, query)

    private fun kindLabel(item: SearchKind): String = when (item) {
        SearchKind.Tracks -> getString(R.string.category_songs)
        SearchKind.Artists -> getString(R.string.category_artists)
        SearchKind.Albums -> getString(R.string.category_albums)
        SearchKind.Playlists -> getString(R.string.category_playlists)
        SearchKind.Shows -> getString(R.string.mygomusic_shows)
    }

    private fun toast(text: String?) {
        val message = text?.ifBlank { null } ?: getString(R.string.mygomusic_plugin_failed)
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    private fun pluginId(): String = arguments?.getString(ARG_PLUGIN).orEmpty()

    companion object {
        const val ARG_PLUGIN = "pluginId"

        private fun orderId(order: SearchOrder): Int = when (order) {
            SearchOrder.Natural -> R.id.natural
            SearchOrder.Name -> R.id.name
            SearchOrder.Artist -> R.id.artist
            SearchOrder.Album -> R.id.album
            SearchOrder.Released -> R.id.release_date
        }

        private fun orderOf(id: Int): SearchOrder? = when (id) {
            R.id.natural -> SearchOrder.Natural
            R.id.name -> SearchOrder.Name
            R.id.artist -> SearchOrder.Artist
            R.id.album -> SearchOrder.Album
            R.id.release_date -> SearchOrder.Released
            else -> null
        }
    }
}
