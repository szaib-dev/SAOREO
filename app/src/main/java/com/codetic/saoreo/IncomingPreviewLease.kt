package com.codetic.saoreo

/** A ringing camera belongs to one incoming call and can only transfer to that call. */
internal class IncomingPreviewLease {
    var id: String? = null
        private set
    private var failedId: String? = null

    fun open(id: String): Boolean {
        if (this.id != null || id == failedId) return false
        this.id = id
        return true
    }

    fun takeForCall(id: String?): Boolean {
        if (id == null || id != this.id) return false
        clear()
        return true
    }

    fun fail(id: String) {
        if (this.id == id) {
            failedId = id
            clear()
        }
    }

    fun clear() {
        id = null
    }
}

internal enum class IncomingVideoStage { Ringing, Connecting, Finished }

internal fun incomingVideoStage(
    id: String, ringingId: String?, accepted: Boolean, roomId: String?,
    failedId: String?, now: Long, expires: Long,
): IncomingVideoStage = when {
    failedId == id -> IncomingVideoStage.Finished
    accepted && roomId == id -> IncomingVideoStage.Connecting
    now >= expires -> IncomingVideoStage.Finished
    ringingId == id -> if (accepted) IncomingVideoStage.Connecting else IncomingVideoStage.Ringing
    // The ring can clear before the accepted call snapshot arrives.
    accepted && ringingId == null && roomId == null -> IncomingVideoStage.Connecting
    else -> IncomingVideoStage.Finished
}

internal fun canPreviewIncomingVideo(
    enabled: Boolean, resumed: Boolean, unlocked: Boolean, interactive: Boolean, cameraPermission: Boolean,
): Boolean = enabled && resumed && unlocked && interactive && cameraPermission
