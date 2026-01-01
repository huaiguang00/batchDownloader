package com.example.batchdownloader.entity


import androidx.room.*

@Entity(
    tableName = "download_chunks",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("task_id", "chunk_index")]
)
data class ChunkEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "task_id")
    val taskId: String,

    @ColumnInfo(name = "chunk_index")
    val chunkIndex: Int,

    @ColumnInfo(name = "start_byte")
    val startByte: Long,

    @ColumnInfo(name = "end_byte")
    val endByte: Long,

    @ColumnInfo(name = "downloaded_bytes")
    var downloadedBytes: Long = 0,

    @ColumnInfo(name = "is_completed")
    var isCompleted: Boolean = false
)