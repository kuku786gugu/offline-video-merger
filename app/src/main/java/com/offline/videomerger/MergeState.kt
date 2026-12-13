package com.offline.videomerger

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class MergeStatus(
    val running: Boolean = false,
    val progress: Int = 0,
    val message: String = "Ready — Merge, Cut, Logo/Text ya Remove Logo tab choose karo",
    val isDone: Boolean = false,
    val isError: Boolean = false,
    val jobType: String = "",
    val outputUri: String? = null,
    val outputPath: String? = null,
    val outputName: String? = null
)

object MergeState {
    private val _status = MutableStateFlow(MergeStatus())
    val status: StateFlow<MergeStatus> = _status

    @Volatile
    var pendingItems: List<VideoItem> = emptyList()

    @Volatile
    var pendingCutItem: VideoItem? = null

    @Volatile
    var pendingOverlay: OverlayConfig? = null

    @Volatile
    var pendingRemoveLogo: RemoveLogoConfig? = null

    fun update(newStatus: MergeStatus) {
        _status.value = newStatus
    }
}
