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
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.net.toUri
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.recyclerview.widget.ItemTouchHelper
import coil3.load
import coil3.request.crossfade
import coil3.request.error
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.enableEdgeToEdgePaddingListener
import org.akanework.gramophone.logic.ui.MyRecyclerView
import org.akanework.gramophone.logic.ui.placeholderScaleToFit
import org.akanework.gramophone.ui.components.EditSongAdapter
import org.akanework.gramophone.ui.fragments.BaseFragment

/** Same shell as the local playlist editor. Changes stay here until the check mark. */
class PluginPlaylistEditFragment : BaseFragment(false) {
    private val library by lazy { PluginLibrary(requireContext()) }
    private val cache: PluginPageCache by activityViewModels()
    private val state: PluginPlaylistEditState by viewModels()
    private lateinit var touchHelper: ItemTouchHelper
    private var saving = false
    private var applied = false
    private var missing = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val root = inflater.inflate(R.layout.fragment_edit_playlist, container, false)
        val toolbar = root.findViewById<MaterialToolbar>(R.id.topAppBar)
        val collapsing = root.findViewById<CollapsingToolbarLayout>(R.id.collapsingtoolbar)
        val list = root.findViewById<MyRecyclerView>(R.id.recyclerview)
        val loading = root.findViewById<View>(R.id.loadingCircle)
        val appBar = root.findViewById<AppBarLayout>(R.id.appbarlayout)
        appBar.enableEdgeToEdgePaddingListener()
        list.enableEdgeToEdgePaddingListener()
        list.setAppBar(appBar)
        toolbar.setNavigationIcon(R.drawable.outline_close_24)
        toolbar.inflateMenu(R.menu.playlist_apply_menu)
        collapsing.title = requireArguments().getString(PluginPlaylistDetailFragment.ARG_TITLE)
        if (state.rows == null) {
            val token = requireArguments().getInt(PluginPlaylistDetailFragment.ARG_TOKEN, 0)
            val cached = if (token != 0) cache.tracks(token) else null
            if (cached == null || playlistId().isEmpty() || (!canRemove() && !canMove())) {
                missing = cached == null
                loading.visibility = View.GONE
                return root
            }
            state.rows = cached.toMutableList()
        }
        loading.visibility = View.GONE
        val adapter = RowAdapter()
        touchHelper = ItemTouchHelper(adapter.PlaylistCardMoveCallback())
        list.adapter = adapter
        touchHelper.attachToRecyclerView(list)
        list.fastScroll(null, null)
        toolbar.setNavigationOnClickListener { maybeLeave() }
        toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.apply && !saving) commit()
            true
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { maybeLeave() }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (state.rows == null) {
            if (missing) {
                Toast.makeText(requireContext(), R.string.mygomusic_plugin_failed, Toast.LENGTH_LONG).show()
            }
            parentFragmentManager.popBackStack()
        }
    }

    private fun leave() {
        if (applied) {
            parentFragmentManager.setFragmentResult(
                RESULT,
                Bundle().apply { putString(PluginPlaylistDetailFragment.ARG_ID, playlistId()) },
            )
        }
        parentFragmentManager.popBackStack()
    }

    private fun maybeLeave() {
        if (saving) return
        if (state.edits.isEmpty()) {
            leave()
            return
        }
        val title = requireArguments().getString(PluginPlaylistDetailFragment.ARG_TITLE).orEmpty()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.discard_changes_title)
            .setMessage(getString(R.string.discard_changes_msg, title))
            .setPositiveButton(R.string.save) { _, _ -> commit() }
            .setNegativeButton(R.string.discard) { _, _ ->
                leave()
            }
            .setNeutralButton(android.R.string.cancel) { _, _ -> }
            .show()
    }

    private fun commit() {
        if (saving) return
        if (state.edits.isEmpty()) {
            leave()
            return
        }
        val pluginId = pluginId()
        val playlistId = playlistId()
        saving = true
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = try {
                while (state.edits.isNotEmpty()) {
                    when (val edit = state.edits.first()) {
                        is PluginPlaylistEdit.Remove ->
                            library.removeTracks(pluginId, playlistId, listOf(edit.trackId))
                        is PluginPlaylistEdit.Move ->
                            library.moveTrack(pluginId, playlistId, edit.from, edit.to)
                    }
                    state.edits.removeAt(0)
                    applied = true
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (view != null) reportPluginCall(this@PluginPlaylistEditFragment, pluginId, e)
                false
            }
            saving = false
            if (ok && view != null) leave()
        }
    }

    private fun pluginId(): String =
        requireArguments().getString(PluginPlaylistDetailFragment.ARG_PLUGIN).orEmpty()

    private fun playlistId(): String =
        requireArguments().getString(PluginPlaylistDetailFragment.ARG_ID).orEmpty()

    private fun canRemove(): Boolean =
        requireArguments().getBoolean(PluginPlaylistDetailFragment.ARG_REMOVE)

    private fun canMove(): Boolean =
        requireArguments().getBoolean(PluginPlaylistDetailFragment.ARG_MOVE)

    private inner class RowAdapter : EditSongAdapter(
        requireContext(),
        false,
        showDragHandle = canMove(),
        allowRemove = canRemove(),
    ) {
        override fun getItemCount(): Int = state.rows?.size ?: 0

        override fun startDrag(holder: ViewHolder) {
            touchHelper.startDrag(holder)
        }

        override fun onClick(pos: Int) {}

        override fun getItem(pos: Int): MediaItem {
            val track = state.rows!![pos]
            return MediaItem.Builder()
                .setMediaId(track.id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.name)
                        .setArtist(track.artists)
                        .setArtworkUri(track.imageUrl?.takeIf { it.isNotBlank() }?.toUri())
                        .build(),
                )
                .build()
        }

        override fun loadCover(cover: ImageView, item: MediaItem, position: Int, placeholder: Int) {
            val url = state.rows?.getOrNull(position)?.imageUrl
            cover.load(PluginCovers.sized(url, PluginCovers.LIST_PIXELS)) {
                placeholderScaleToFit(placeholder)
                crossfade(true)
                error(placeholder)
            }
        }

        override fun onRowMoved(from: Int, to: Int) {
            val rows = state.rows ?: return
            if (from == to || from !in rows.indices || to !in rows.indices) return
            rows.add(to, rows.removeAt(from))
            state.edits.add(PluginPlaylistEdit.Move(from, to))
            notifyItemMoved(from, to)
        }

        override fun removeItem(pos: Int) {
            val rows = state.rows ?: return
            val track = rows.removeAt(pos)
            state.edits.add(PluginPlaylistEdit.Remove(track.id))
            notifyItemRemoved(pos)
        }
    }

    companion object {
        const val RESULT = "pluginPlaylistEdited"
    }
}

internal class PluginPlaylistEditState : ViewModel() {
    var rows: MutableList<PluginTrack>? = null
    val edits = ArrayList<PluginPlaylistEdit>()
}

internal sealed interface PluginPlaylistEdit {
    data class Remove(val trackId: String) : PluginPlaylistEdit
    data class Move(val from: Int, val to: Int) : PluginPlaylistEdit
}
