package com.offline.videomerger

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class MergeStatus(
    val running: Boolean = false,
    val progress: Int = 0,
    val message: String = "Ready — Videos add karke Merge dabao",
    val isDone: Boolean = false,
    val isError: Boolean = false
)

object MergeState {
    private val _status = MutableStateFlow(MergeStatus())
    val status: StateFlow<MergeStatus> = _status

    // Holds queued items for the active MergeService job
    @Volatile
    var pendingItems: List<VideoItem> = emptyList()

    fun update(newStatus: MergeStatus) {
        _status.value = newStatus
    }
}
