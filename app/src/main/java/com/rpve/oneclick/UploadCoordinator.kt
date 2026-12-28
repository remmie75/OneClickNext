package com.rpve.oneclick

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

enum class TransferStatus { QUEUED, UPLOADING, SUCCEEDED, FAILED }

data class TargetTransfer(
    val target: TargetConfig,
    val status: TransferStatus = TransferStatus.QUEUED,
    val progress: UploadProgress? = null,
    val message: String? = null,
)

data class CaptureUpload(
    val id: String,
    val file: File,
    val transfers: List<TargetTransfer>,
    val active: Boolean = true,
    val cleanupError: String? = null,
) {
    val canRetry: Boolean
        get() = !active && (transfers.any { it.status == TransferStatus.FAILED } || cleanupError != null)
}

fun interface CaptureUploader {
    suspend fun upload(target: TargetConfig, file: File, listener: ProgressListener): UploadResult
}

/** All state mutations are confined to the owner's dispatcher; progress may arrive from IO. */
class UploadCoordinator(
    private val scope: CoroutineScope,
    private val uploader: CaptureUploader,
    private val cleanup: (File) -> Boolean = ::deleteTransferredCapture,
) {
    private val mutableCaptures = MutableStateFlow<List<CaptureUpload>>(emptyList())
    val captures = mutableCaptures.asStateFlow()
    private val queue = ArrayDeque<String>()
    private var processing = false

    fun enqueue(file: File, targets: List<TargetConfig>) {
        val enabled = targets.filter { it.enabled }.distinctBy { it.id }
        require(enabled.isNotEmpty()) { "Enable a target before capturing." }
        val capture = CaptureUpload(UUID.randomUUID().toString(), file, enabled.map { TargetTransfer(it.copy()) })
        mutableCaptures.value = mutableCaptures.value.filter { it.active || it.canRetry } + capture
        queue.addLast(capture.id)
        processQueue()
    }

    fun retry(id: String) {
        val capture = mutableCaptures.value.firstOrNull { it.id == id } ?: return
        if (!capture.canRetry) return
        update(id) {
            it.copy(
                active = true,
                cleanupError = null,
                transfers = it.transfers.map { transfer ->
                    if (transfer.status == TransferStatus.FAILED) {
                        transfer.copy(status = TransferStatus.QUEUED, progress = null, message = null)
                    } else transfer
                },
            )
        }
        queue.addLast(id)
        processQueue()
    }

    private fun processQueue() {
        if (processing) return
        processing = true
        scope.launch {
            try {
                while (queue.isNotEmpty()) {
                    val id = queue.removeFirst()
                    val capture = mutableCaptures.value.first { it.id == id }
                    coroutineScope {
                        capture.transfers.filter { it.status == TransferStatus.QUEUED }.map { transfer ->
                            async {
                                updateTransfer(id, transfer.target.id) { it.copy(status = TransferStatus.UPLOADING) }
                                val result = try {
                                    uploader.upload(transfer.target, capture.file) { progress ->
                                        scope.launch {
                                            updateTransfer(id, transfer.target.id) {
                                                if (it.status == TransferStatus.UPLOADING) it.copy(progress = progress) else it
                                            }
                                        }
                                    }
                                } catch (exception: CancellationException) {
                                    throw exception
                                } catch (exception: Exception) {
                                    UploadResult.Failure(exception.message ?: "Upload failed.", false)
                                }
                                updateTransfer(id, transfer.target.id) {
                                    when (result) {
                                        is UploadResult.Success -> it.copy(
                                            status = TransferStatus.SUCCEEDED,
                                            message = result.response ?: "Server returned no response.",
                                        )
                                        is UploadResult.Failure -> it.copy(
                                            status = TransferStatus.FAILED,
                                            message = result.message,
                                        )
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    val finished = mutableCaptures.value.first { it.id == id }
                    val cleanupError = if (finished.transfers.all { it.status == TransferStatus.SUCCEEDED }) {
                        try {
                            if (cleanup(finished.file)) null else "Could not delete ${finished.file.name} from app storage."
                        } catch (exception: Exception) {
                            if (exception is CancellationException) throw exception
                            "Could not delete ${finished.file.name}: ${exception.message ?: "storage error"}"
                        }
                    } else null
                    update(id) { it.copy(active = false, cleanupError = cleanupError) }
                }
            } finally {
                processing = false
            }
        }
    }

    private fun update(id: String, transform: (CaptureUpload) -> CaptureUpload) {
        mutableCaptures.value = mutableCaptures.value.map { if (it.id == id) transform(it) else it }
    }

    private fun updateTransfer(id: String, targetId: String, transform: (TargetTransfer) -> TargetTransfer) {
        update(id) { capture ->
            capture.copy(transfers = capture.transfers.map { if (it.target.id == targetId) transform(it) else it })
        }
    }
}

internal fun deleteTransferredCapture(file: File): Boolean = !file.exists() || file.delete()
