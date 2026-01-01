package com.example.batchdownloader.core

data class DownloadTask(
    val id: String,
    val url: String,
    val fileName: String,
    val expectedMD5: String? = null,
    val targetDir: String,
    var status: Status = Status.PENDING,
    var downloaded: Long = 0,
    var totalSize: Long = 0,
    var lastProgressTime: Long = 0
) {
    val progress: Int
        get() = if (totalSize > 0) {
            (downloaded * 100 / totalSize).toInt()
        } else 0

    enum class Status {
        PENDING, DOWNLOADING, PAUSED, COMPLETED, FAILED
    }
}