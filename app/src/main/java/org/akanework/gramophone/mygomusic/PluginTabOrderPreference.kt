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
import android.os.Bundle
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.os.ConfigurationCompat
import androidx.preference.DialogPreference
import androidx.preference.PreferenceDialogFragmentCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.ItemTouchHelper.DOWN
import androidx.recyclerview.widget.ItemTouchHelper.UP
import androidx.recyclerview.widget.RecyclerView
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.allowDiskAccessInStrictMode
import org.akanework.gramophone.logic.ui.MyRecyclerView
import java.util.Locale

/**
 * Same drag list as the local tab order, without the divider that hides tabs.
 * Order is only the home-screen plugin tabs, not the installed list or the `tabs` setting.
 */
class PluginTabOrderPreference(context: Context, attrs: AttributeSet) : DialogPreference(context, attrs) {
    override fun getDialogLayoutResource(): Int = R.layout.tab_order_dialog

    class PluginTabOrderDialog : PreferenceDialogFragmentCompat() {
        private val rows by lazy { readTabRows((preference as PluginTabOrderPreference).context) }
        private val adapter by lazy { RowAdapter(rows) }

        override fun onBindDialogView(view: View) {
            super.onBindDialogView(view)
            val recyclerView = view.findViewById<MyRecyclerView>(R.id.recyclerview)
            recyclerView.adapter = adapter
            ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(UP or DOWN, 0) {
                override fun isLongPressDragEnabled(): Boolean = true

                override fun isItemViewSwipeEnabled(): Boolean = false

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder,
                ): Boolean {
                    val from = viewHolder.bindingAdapterPosition
                    val to = target.bindingAdapterPosition
                    if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                    rows.add(to, rows.removeAt(from))
                    adapter.notifyItemMoved(from, to)
                    return true
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    throw IllegalStateException()
                }
            }).attachToRecyclerView(recyclerView)
        }

        override fun onDialogClosed(positiveResult: Boolean) {
            if (positiveResult) {
                (preference as PluginTabOrderPreference).callChangeListener(rows.map { it.id })
            }
        }

        companion object {
            fun newInstance(key: String): PluginTabOrderDialog {
                return PluginTabOrderDialog().apply {
                    arguments = Bundle().apply {
                        putString(ARG_KEY, key)
                    }
                }
            }
        }
    }
}

private data class TabRow(val id: String, val title: String)

private fun readTabRows(context: Context): MutableList<TabRow> {
    return allowDiskAccessInStrictMode {
        val locale = ConfigurationCompat.getLocales(context.resources.configuration)[0]
            ?: Locale.getDefault()
        PluginStore(context).tabs(locale)
            .map { TabRow(it.directoryName, it.title) }
            .toMutableList()
    }
}

private class RowAdapter(private val rows: List<TabRow>) : MyRecyclerView.Adapter<RowAdapter.Holder>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.tab_order_item, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.name.text = rows[position].title
    }

    override fun getItemCount() = rows.size

    class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val name: TextView = itemView.findViewById(R.id.tabName)
    }
}
