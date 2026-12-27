package com.offlinebrouter.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * App-scoped singleton holding live region download/update state so progress survives
 * screen lock, app backgrounding, and closing/reopening Offline Data Manager.
 */
class DownloadStateHolder {

    enum class Status { IDLE, RUNNING, SUCCEEDED, FAILED, CANCELLED }

    data class RegionDownloadState(
        val status: Status = Status.IDLE,
        val headline: String = "",
        val detail: String = "",
        val percent: Int? = null,
        val message: String? = null,
        val mapsChangedToken: Long = 0L,
        val dataChangedToken: Long = 0L,
    ) {
        val isRunning: Boolean get() = status == Status.RUNNING
    }

    private val _state = MutableStateFlow(RegionDownloadState())
    val state: StateFlow<RegionDownloadState> = _state.asStateFlow()

    @Volatile
    private var cancelHook: (() -> Unit)? = null

    fun setCancelHook(hook: (() -> Unit)?) {
        cancelHook = hook
    }

    fun requestCancel() {
        cancelHook?.invoke()
    }

    fun markRunning(initialHeadline: String, detail: String = "") {
        _state.update {
            it.copy(
                status = Status.RUNNING,
                headline = initialHeadline,
                detail = detail,
                percent = null,
                message = null,
            )
        }
    }

    fun updateProgress(headline: String, detail: String, percent: Int?) {
        _state.update { current ->
            if (!current.isRunning) current
            else current.copy(headline = headline, detail = detail, percent = percent)
        }
    }

    fun markSucceeded(summary: String, mapsChanged: Boolean) {
        _state.update { current ->
            current.copy(
                status = Status.SUCCEEDED,
                headline = "",
                detail = "",
                percent = 100,
                message = summary,
                mapsChangedToken = if (mapsChanged) current.mapsChangedToken + 1L else current.mapsChangedToken,
                dataChangedToken = current.dataChangedToken + 1L,
            )
        }
    }

    fun markCancelled(message: String = "Cancelled — existing offline data intact") {
        _state.update { current ->
            current.copy(
                status = Status.CANCELLED,
                headline = "",
                detail = "",
                percent = null,
                message = message,
                dataChangedToken = current.dataChangedToken + 1L,
            )
        }
    }

    fun markFailed(reason: String, formattedMessage: String = "Failed: $reason") {
        _state.update { current ->
            current.copy(
                status = Status.FAILED,
                headline = "",
                detail = "",
                percent = null,
                message = formattedMessage,
                dataChangedToken = current.dataChangedToken + 1L,
            )
        }
    }
}
