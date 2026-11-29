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
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class InstalledPlugin(
    val directoryName: String,
    val title: String,
    val version: String,
    val broken: Boolean,
    val enabled: Boolean,
)

data class PluginOrigin(
    val repo: String,
    val version: String,
)

/**
 * plugins/<id> is the package. data/<id> is kept when the package is deleted.
 * .order.json is the installed-list order. .tab-order.json is only the home-screen
 * tab order. .origin.json is where that package came from:
 * a local install stores the version and no repo, a GitHub install also stores
 * owner/repo. A package is replaced only by another from the same place.
 */
class PluginStore(private val root: File) {
    constructor(context: Context) : this(File(context.filesDir, "mygomusic"))

    private val pluginsDir: File get() = File(root, "plugins")

    fun dataDir(id: String): File {
        if (!isPluginId(id)) throw PluginPackageException(PluginFailureKind.BadId, id)
        return File(File(root, "data"), id)
    }

    fun packageDir(id: String): File = pluginDir(id)

    fun list(locale: Locale): List<InstalledPlugin> {
        return directoriesInOrder().map { dir ->
            val enabled = isEnabled(dir.name)
            try {
                val manifest = PluginManifest.read(dir)
                InstalledPlugin(dir.name, manifest.title(locale), manifest.version, false, enabled)
            } catch (e: Exception) {
                // Kept visible so a package that no longer parses can still be deleted.
                Log.w(TAG, "plugin ${dir.name}", e)
                InstalledPlugin(dir.name, dir.name, "", true, enabled)
            }
        }
    }

    /** Home-screen tabs. Installed-list order is [list]. */
    fun tabs(locale: Locale): List<InstalledPlugin> {
        val shown = list(locale).filter { !it.broken && it.enabled }
        val rank = readIds(TAB_ORDER_FILE).withIndex().associate { it.value to it.index }
        val known = shown.filter { it.directoryName in rank }.sortedBy { rank.getValue(it.directoryName) }
        val rest = shown.filter { it.directoryName !in rank }
        return known + rest
    }

    /**
     * [tabIds] is the new order of plugins shown as tabs.
     * This does not change [list]. Plugins that are not tabs keep their places here.
     */
    fun setTabOrder(tabIds: List<String>) {
        val installed = directoriesInOrder().map { it.name }.toHashSet()
        val moving = tabIds.filter { it in installed }.distinct()
        if (moving.isEmpty()) return
        val current = readIds(TAB_ORDER_FILE).filter { it in installed }
        val known = current.toHashSet()
        val base = current + moving.filter { it !in known }
        val queue = ArrayDeque(moving)
        val moveSet = moving.toHashSet()
        writeIds(TAB_ORDER_FILE, base.map { id -> if (id in moveSet) queue.removeFirst() else id })
    }

    private fun directoriesInOrder(): List<File> {
        val dirs = pluginsDir.listFiles().orEmpty().filter {
            it.isDirectory && isPluginId(it.name)
        }
        val byName = dirs.associateBy { it.name }
        val order = readOrder()
        val ordered = order.mapNotNull { byName[it] }
        val rest = dirs.filter { it.name !in order }.sortedBy { it.name }
        return ordered + rest
    }

    /** Missing file means on. The flag lives in the data directory, so reinstalling keeps it. */
    fun isEnabled(id: String): Boolean {
        val file = File(dataDir(id), ENABLED_FILE)
        if (!file.isFile) return true
        return !file.readText(Charsets.UTF_8).trim().equals("false", ignoreCase = true)
    }

    fun setEnabled(id: String, on: Boolean) {
        val dir = dataDir(id)
        if (!dir.isDirectory && !dir.mkdirs()) throw PluginPackageException(PluginFailureKind.Io)
        val tmp = File(dir, "$ENABLED_FILE.tmp")
        tmp.writeText(if (on) "true" else "false", Charsets.UTF_8)
        val dest = File(dir, ENABLED_FILE)
        if (dest.exists() && !dest.delete()) throw PluginPackageException(PluginFailureKind.Io)
        if (!tmp.renameTo(dest)) throw PluginPackageException(PluginFailureKind.Io)
    }

    /** [repo] empty means a folder or zip from this device. */
    fun canReplace(id: String, repo: String): Boolean {
        val dir = pluginDir(id)
        if (!dir.exists()) return true
        if (!dir.isDirectory) return false
        return readOrigin(dir).repo == repo
    }

    fun install(
        pluginRoot: File,
        manifest: PluginManifest,
        repo: String = "",
        originVersion: String = manifest.version,
    ) {
        if (!isPluginId(manifest.id)) {
            throw PluginPackageException(PluginFailureKind.BadId, manifest.id)
        }
        pluginsDir.mkdirs()
        val target = pluginDir(manifest.id)
        if (target.exists() && !target.isDirectory) {
            throw PluginPackageException(PluginFailureKind.Io)
        }
        if (target.isDirectory && readOrigin(target).repo != repo) {
            throw PluginPackageException(PluginFailureKind.AlreadyInstalled, manifest.id)
        }
        try {
            writeOrigin(pluginRoot, originVersion, repo)
            place(pluginRoot, target)
            remember(manifest.id)
        } finally {
            PluginHeaderCache.invalidate()
            PluginLikes.clear()
        }
    }

    fun delete(id: String, deleteData: Boolean = false) {
        if (deleteData) {
            val data = dataDir(id)
            if (data.exists() && !data.deleteRecursively()) {
                throw PluginPackageException(PluginFailureKind.Io)
            }
        }
        val dir = pluginDir(id)
        if (dir.exists() && !dir.deleteRecursively()) {
            throw PluginPackageException(PluginFailureKind.Io)
        }
        val order = readOrder()
        if (order.remove(id)) writeOrder(order)
        val tabs = readIds(TAB_ORDER_FILE)
        if (tabs.remove(id)) writeIds(TAB_ORDER_FILE, tabs)
        PluginHeaderCache.invalidate()
        PluginLikes.clear()
    }

    fun readOrigin(dir: File): PluginOrigin {
        val file = File(dir, ORIGIN_FILE)
        if (!file.isFile) return PluginOrigin("", "")
        return try {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            PluginOrigin(obj.optString("repo", ""), obj.optString("version", ""))
        } catch (_: Exception) {
            PluginOrigin("", "")
        }
    }

    private fun pluginDir(id: String): File {
        if (!isPluginId(id)) throw PluginPackageException(PluginFailureKind.BadId, id)
        return File(pluginsDir, id)
    }

    private fun writeOrigin(dir: File, version: String, repo: String) {
        val json = JSONObject()
        if (repo.isNotEmpty()) json.put("repo", repo)
        json.put("version", version)
        val tmp = File(dir, "$ORIGIN_FILE.tmp")
        tmp.writeText(json.toString(), Charsets.UTF_8)
        val dest = File(dir, ORIGIN_FILE)
        if (dest.exists() && !dest.delete()) throw PluginPackageException(PluginFailureKind.Io)
        if (!tmp.renameTo(dest)) throw PluginPackageException(PluginFailureKind.Io)
    }

    private fun place(pluginRoot: File, target: File) {
        val backup = File(pluginsDir, ".replacing-${target.name}")
        if (backup.exists()) backup.deleteRecursively()
        val had = target.exists()
        if (had && !target.renameTo(backup)) throw PluginPackageException(PluginFailureKind.Io)
        try {
            moveTree(pluginRoot, target)
        } catch (e: Throwable) {
            if (had) backup.renameTo(target)
            if (e is PluginPackageException) throw e
            throw PluginPackageException(PluginFailureKind.Io, cause = e as? Exception)
        }
        backup.deleteRecursively()
    }

    private fun moveTree(from: File, to: File) {
        if (from.renameTo(to)) return
        PluginPackages.copyTree(from, to, skipHidden = false)
        if (!from.deleteRecursively()) throw PluginPackageException(PluginFailureKind.Io)
    }

    private fun remember(id: String) {
        val order = readOrder()
        if (id in order) return
        order.add(id)
        writeOrder(order)
    }

    private fun readOrder(): MutableList<String> = readIds(ORDER_FILE)

    private fun writeOrder(ids: List<String>) = writeIds(ORDER_FILE, ids)

    private fun readIds(name: String): MutableList<String> {
        val file = File(pluginsDir, name)
        if (!file.isFile) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            MutableList(arr.length()) { arr.getString(it) }.filter { isPluginId(it) }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun writeIds(name: String, ids: List<String>) {
        pluginsDir.mkdirs()
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        val tmp = File(pluginsDir, "$name.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        val dest = File(pluginsDir, name)
        if (dest.exists() && !dest.delete()) throw PluginPackageException(PluginFailureKind.Io)
        if (!tmp.renameTo(dest)) throw PluginPackageException(PluginFailureKind.Io)
    }

    private companion object {
        const val TAG = "Mygomusic"
        const val ORIGIN_FILE = ".origin.json"
        const val ORDER_FILE = ".order.json"
        const val TAB_ORDER_FILE = ".tab-order.json"
        const val ENABLED_FILE = "enabled"
    }
}
