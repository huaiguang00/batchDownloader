package com.example.batchdownloader.entity

import androidx.room.*
import java.util.*

@Entity(
    tableName = "download_tasks",
    indices = [
        Index("status"),
        Index("priority"),
        Index("created_at")
    ]
)
data class TaskEntity(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),

    @ColumnInfo(name = "url")
    val url: String,

    @ColumnInfo(name = "file_name")
    val fileName: String,

    @ColumnInfo(name = "save_path")
    val savePath: String,

    @ColumnInfo(name = "total_size")
    var totalSize: Long = 0,

    @ColumnInfo(name = "downloaded_size")
    var downloadedSize: Long = 0,

    @ColumnInfo(name = "status")
    var status: TaskStatus = TaskStatus.PENDING,

    @ColumnInfo(name = "priority")
    var priority: Int = 3,  // 1-5，1最高

    @ColumnInfo(name = "thread_count")
    var threadCount: Int = 3,

    @ColumnInfo(name = "md5")
    val md5: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    var updatedAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "error_message")
    var errorMessage: String? = null,

    @ColumnInfo(name = "retry_count")
    var retryCount: Int = 0
) {
    val progress: Float
        get() = if (totalSize > 0) {
            downloadedSize.toFloat() / totalSize
        } else 0f

    val progressPercent: Int
        get() = (progress * 100).toInt()
}

enum class TaskStatus {
    PENDING,       // 等待中
    PREPARING,     // 准备中（获取文件信息）
    DOWNLOADING,   // 下载中
    PAUSED,        // 已暂停
    COMPLETED,     // 已完成
    FAILED,        // 已失败
    CANCELLED      // 已取消
}

// 优先级枚举
enum class TaskPriority(val value: Int) {
    HIGHEST(1),    // 最高
    HIGH(2),       // 高
    NORMAL(3),     // 正常（默认）
    LOW(4),        // 低
    LOWEST(5)      // 最低
}