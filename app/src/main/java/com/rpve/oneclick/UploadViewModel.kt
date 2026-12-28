package com.rpve.oneclick

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class TargetSettings(
    val targets: List<TargetConfig> = emptyList(),
    val ready: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
)

class UploadViewModel(application: Application) : AndroidViewModel(application) {
    private val store = TargetStore(application)
    private val manager = UploadManager(application)
    private val mutableSettings = MutableStateFlow(TargetSettings())
    private val mutableShowTransferStatus = MutableStateFlow(store.loadShowTransferStatus())
    val settings = mutableSettings.asStateFlow()
    val showTransferStatus = mutableShowTransferStatus.asStateFlow()
    val uploads = UploadCoordinator(viewModelScope, CaptureUploader { target, file, listener ->
        val validation = DestinationValidator.validate(
            DestinationDraft(target.name, target.type, target.url, target.username, target.password),
        )
        if (validation is ValidationResult.Invalid) {
            UploadResult.Failure(validation.message, false)
        } else {
            manager.upload(
                Destination(target.id, target.name, target.type, target.url, target.username),
                target.password,
                file,
                listener,
            )
        }
    })

    init {
        loadTargets()
    }

    fun loadTargets() {
        if (mutableSettings.value.saving) return
        mutableSettings.value = mutableSettings.value.copy(ready = false, saving = true, error = null)
        viewModelScope.launch {
            try {
                val targets = withContext(Dispatchers.IO) { store.loadTargets() }
                mutableSettings.value = TargetSettings(targets = targets, ready = true)
            } catch (exception: Exception) {
                if (exception is kotlinx.coroutines.CancellationException) throw exception
                Log.e("UploadTargets", "Could not load upload targets", exception)
                mutableSettings.value = mutableSettings.value.copy(
                    ready = false, saving = false, error = "Could not load upload targets. Retry loading Settings.",
                )
            }
        }
    }

    fun saveTarget(target: TargetConfig, onSaved: () -> Unit) {
        val current = mutableSettings.value.targets
        val updated = if (current.any { it.id == target.id }) {
            current.map { if (it.id == target.id) target else it }
        } else current + target.copy(enabled = false)
        saveTargets(updated, onSaved)
    }

    fun setEnabled(id: String, enabled: Boolean) {
        saveTargets(mutableSettings.value.targets.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun setShowTransferStatus(show: Boolean) {
        try {
            store.saveShowTransferStatus(show)
            mutableShowTransferStatus.value = show
        } catch (exception: Exception) {
            Log.e("UploadTargets", "Could not save transfer status preference", exception)
            mutableSettings.value = mutableSettings.value.copy(
                error = "Could not save transfer status preference. Your change has not been saved.",
            )
        }
    }

    fun deleteTarget(id: String, onSaved: () -> Unit) {
        if (mutableSettings.value.targets.size <= 1) return
        saveTargets(mutableSettings.value.targets.filterNot { it.id == id }, onSaved)
    }

    private fun saveTargets(targets: List<TargetConfig>, onSaved: () -> Unit = {}) {
        if (!mutableSettings.value.ready || mutableSettings.value.saving) return
        mutableSettings.value = mutableSettings.value.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.saveTargets(targets) }
                mutableSettings.value = TargetSettings(targets = targets, ready = true)
                onSaved()
            } catch (exception: Exception) {
                if (exception is kotlinx.coroutines.CancellationException) throw exception
                Log.e("UploadTargets", "Could not save upload targets", exception)
                mutableSettings.value = mutableSettings.value.copy(
                    saving = false, error = "Could not save upload targets. Your changes have not been confirmed; retry.",
                )
            }
        }
    }

    fun enqueue(file: File, snapshot: List<TargetConfig>) = uploads.enqueue(file, snapshot)
}
