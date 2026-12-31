package app.gamenative.data

import app.gamenative.enums.SyncResult
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.PendingRemoteOperation

data class PostSyncInfo(
    val syncResult: SyncResult,
    val conflictUfsVersion: Int? = null,
    val remoteTimestamp: Long = 0,
    val localTimestamp: Long = 0,
    val uploadsRequired: Boolean = false,
    val uploadsCompleted: Boolean = true,
    val filesUploaded: Int = 0,
    val filesDownloaded: Int = 0,
    val filesDeleted: Int = 0,
    val filesManaged: Int = 0,
    val hashCacheHits: Int = 0,
    val hashCacheMisses: Int = 0,
    val bytesUploaded: Long = 0L,
    val bytesDownloaded: Long = 0L,
    /** Steam Cloud held no saves, so the local ones were sent; a failure then loses nothing and need not stop a launch. */
    val cloudWasEmpty: Boolean = false,
    val microsecTotal: Long = 0L,
    val microsecInitCaches: Long = 0L,
    val microsecValidateState: Long = 0L,
    val microsecAcLaunch: Long = 0L,
    val microsecAcPrepUserFiles: Long = 0L,
    val microsecAcExit: Long = 0L,
    val microsecBuildSyncList: Long = 0L,
    val microsecDeleteFiles: Long = 0L,
    val microsecDownloadFiles: Long = 0L,
    val microsecUploadFiles: Long = 0L,
    val pendingRemoteOperations: List<PendingRemoteOperation> = emptyList(),
)
