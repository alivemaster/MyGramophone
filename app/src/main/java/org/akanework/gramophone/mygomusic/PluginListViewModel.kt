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

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.os.ConfigurationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.util.Locale
import java.util.UUID

data class PluginListUi(
    val plugins: List<InstalledPlugin> = emptyList(),
    val busy: Boolean = false,
    val confirm: PluginManifest? = null,
    /** owner/repo for [confirm], empty when the package is from this device. */
    val confirmRepo: String = "",
    val failure: PluginPackageException? = null,
)

class PluginListViewModel(app: Application) : AndroidViewModel(app) {
    // filesDir stats on every read. First touch stays on the IO dispatcher.
    private val store by lazy { PluginStore(app) }
    private val github by lazy { PluginGithub() }
    val ui = MutableLiveData(PluginListUi())
    private var pending: StagedPlugin? = null

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val plugins = withContext(Dispatchers.IO) { store.list(locale()) }
            update { it.copy(plugins = plugins) }
        }
    }

    fun stageZip(uri: Uri) {
        if (ui.value?.busy == true) return
        viewModelScope.launch {
            update { it.copy(busy = true, failure = null, confirm = null, confirmRepo = "") }
            try {
                val staged = withContext(Dispatchers.IO) {
                    val cache = getApplication<Application>().cacheDir
                    val zip = File(cache, "mygomusic-archive-${UUID.randomUUID()}.zip")
                    val granted = takeRead(uri)
                    try {
                        getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                            zip.outputStream().use { output ->
                                PluginPackages.copyLimited(input, output, MAX_ARCHIVE_BYTES)
                            }
                        } ?: throw PluginPackageException(PluginFailureKind.Io)
                        PluginPackages.stageZip(zip, cache)
                    } finally {
                        zip.delete()
                        if (granted) releaseRead(uri)
                    }
                }
                publish(staged)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginPackageException) {
                Log.w(TAG, "stage zip", e)
                update { it.copy(busy = false, failure = e) }
            } catch (e: Exception) {
                Log.w(TAG, "stage zip", e)
                update { it.copy(busy = false, failure = PluginPackageException(PluginFailureKind.Io, cause = e)) }
            }
        }
    }

    fun stageTree(uri: Uri) {
        if (ui.value?.busy == true) return
        viewModelScope.launch {
            update { it.copy(busy = true, failure = null, confirm = null, confirmRepo = "") }
            try {
                val staged = withContext(Dispatchers.IO) {
                    val granted = takeRead(uri)
                    try {
                        val tree = DocumentFile.fromTreeUri(getApplication(), uri)
                            ?: throw PluginPackageException(PluginFailureKind.NotAPlugin)
                        PluginPackages.stageDocumentTree(
                            getApplication(),
                            tree,
                            getApplication<Application>().cacheDir,
                        )
                    } finally {
                        if (granted) releaseRead(uri)
                    }
                }
                publish(staged)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginPackageException) {
                Log.w(TAG, "stage folder", e)
                update { it.copy(busy = false, failure = e) }
            } catch (e: Exception) {
                Log.w(TAG, "stage folder", e)
                update { it.copy(busy = false, failure = PluginPackageException(PluginFailureKind.Io, cause = e)) }
            }
        }
    }

    fun stageGithub(repo: String) {
        if (ui.value?.busy == true) return
        viewModelScope.launch {
            update { it.copy(busy = true, failure = null, confirm = null, confirmRepo = "") }
            try {
                // cacheDir and the HTTP client both touch disk. Stay off the main thread.
                val staged = withContext(Dispatchers.IO) {
                    github.stage(repo, getApplication<Application>().cacheDir)
                }
                publish(staged)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginPackageException) {
                Log.w(TAG, "stage github", e)
                update { it.copy(busy = false, failure = e) }
            } catch (e: Exception) {
                Log.w(TAG, "stage github", e)
                update { it.copy(busy = false, failure = PluginPackageException(PluginFailureKind.Github, cause = e)) }
            }
        }
    }

    fun confirmInstall() {
        val staged = pending ?: return
        if (ui.value?.busy == true) return
        viewModelScope.launch {
            yield()
            if (pending !== staged) return@launch
            pending = null
            update { it.copy(busy = true, confirm = null, confirmRepo = "") }
            try {
                val plugins = withContext(Dispatchers.IO) {
                    try {
                        val version = staged.originVersion.ifEmpty { staged.manifest.version }
                        store.install(staged.root, staged.manifest, staged.repo, version)
                        store.list(locale())
                    } finally {
                        staged.discard()
                    }
                }
                update { it.copy(busy = false, plugins = plugins) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginPackageException) {
                Log.w(TAG, "install", e)
                update { it.copy(busy = false, failure = e) }
            } catch (e: Exception) {
                Log.w(TAG, "install", e)
                update { it.copy(busy = false, failure = PluginPackageException(PluginFailureKind.Io, cause = e)) }
            }
        }
    }

    fun discardPending() {
        val staged = pending
        pending = null
        update { it.copy(confirm = null, confirmRepo = "") }
        if (staged != null) {
            viewModelScope.launch(Dispatchers.IO) { staged.discard() }
        }
    }

    fun clearFailure() {
        update { it.copy(failure = null) }
    }

    fun setTabOrder(ids: List<String>) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.setTabOrder(ids) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "tab order", e)
                update {
                    it.copy(
                        failure = e as? PluginPackageException
                            ?: PluginPackageException(PluginFailureKind.Io, cause = e),
                    )
                }
            }
        }
    }

    fun setEnabled(id: String, on: Boolean) {
        viewModelScope.launch {
            try {
                val plugins = withContext(Dispatchers.IO) {
                    store.setEnabled(id, on)
                    store.list(locale())
                }
                update { it.copy(plugins = plugins) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "enabled", e)
                val plugins = withContext(Dispatchers.IO) {
                    runCatching { store.list(locale()) }.getOrNull()
                }
                update {
                    it.copy(
                        plugins = plugins ?: it.plugins,
                        failure = PluginPackageException(PluginFailureKind.Io, cause = e),
                    )
                }
            }
        }
    }

    override fun onCleared() {
        val staged = pending
        pending = null
        // viewModelScope is already cancelled here.
        if (staged != null) {
            CoroutineScope(Dispatchers.IO).launch { staged.discard() }
        }
    }

    private suspend fun publish(staged: StagedPlugin) {
        val allowed = withContext(Dispatchers.IO) { store.canReplace(staged.manifest.id, staged.repo) }
        if (!allowed) {
            val title = staged.manifest.title(locale())
            withContext(Dispatchers.IO) { staged.discard() }
            update {
                it.copy(
                    busy = false,
                    failure = PluginPackageException(PluginFailureKind.AlreadyInstalled, title),
                )
            }
            return
        }
        val previous = pending
        pending = staged
        if (previous != null) {
            withContext(Dispatchers.IO) { previous.discard() }
        }
        update { it.copy(busy = false, confirm = staged.manifest, confirmRepo = staged.repo) }
    }

    private fun locale(): Locale {
        val locales = ConfigurationCompat.getLocales(getApplication<Application>().resources.configuration)
        return locales[0] ?: Locale.getDefault()
    }

    private fun takeRead(uri: Uri): Boolean {
        return try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun releaseRead(uri: Uri) {
        try {
            getApplication<Application>().contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
        }
    }

    private inline fun update(block: (PluginListUi) -> PluginListUi) {
        ui.value = block(ui.value ?: PluginListUi())
    }

    private companion object {
        const val TAG = "Mygomusic"
    }
}
