package com.example.batchdownloader.adapter


import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.batchdownloader.MultiThreadDownloadManager
import com.example.batchdownloader.MultiThreadDownloadManager.DownloadTask
import com.example.batchdownloader.R

class TaskAdapter(
    private val onStartPauseClick: (String) -> Unit,
    private val onCancelClick: (String) -> Unit
) : ListAdapter<DownloadTask, TaskAdapter.TaskViewHolder>(TaskDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TaskViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_task, parent, false)
        return TaskViewHolder(view, onStartPauseClick, onCancelClick)
    }

    override fun onBindViewHolder(holder: TaskViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class TaskViewHolder(
        itemView: View,
        private val onStartPauseClick: (String) -> Unit,
        private val onCancelClick: (String) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {

        private val tvFileName: TextView = itemView.findViewById(R.id.tvFileName)
        private val tvStatus: TextView = itemView.findViewById(R.id.tvStatus)
        private val tvProgress: TextView = itemView.findViewById(R.id.tvProgress)
        private val tvSizeInfo: TextView = itemView.findViewById(R.id.tvSizeInfo)
        private val tvSpeed: TextView = itemView.findViewById(R.id.tvSpeed)
        private val tvThreads: TextView = itemView.findViewById(R.id.tvThreads)
        private val tvETA: TextView = itemView.findViewById(R.id.tvETA)
        private val progressBar: ProgressBar = itemView.findViewById(R.id.progressBar)
        private val btnStartPause: ImageButton = itemView.findViewById(R.id.btnStartPause)
        private val btnCancel: ImageButton = itemView.findViewById(R.id.btnCancel)

        fun bind(task: DownloadTask) {
            // 设置文件名
            tvFileName.text = task.fileName

            // 设置状态
            tvStatus.text = when (task.status) {
                MultiThreadDownloadManager.TaskStatus.PENDING -> "等待中"
                MultiThreadDownloadManager.TaskStatus.PREPARING -> "准备中"
                MultiThreadDownloadManager.TaskStatus.DOWNLOADING -> "下载中"
                MultiThreadDownloadManager.TaskStatus.PAUSED -> "已暂停"
                MultiThreadDownloadManager.TaskStatus.COMPLETED -> "已完成"
                MultiThreadDownloadManager.TaskStatus.FAILED -> "失败"
            }

            // 设置状态背景和颜色
            val context = itemView.context
            val backgroundResId = when (task.status) {
                MultiThreadDownloadManager.TaskStatus.PENDING -> R.drawable.bg_status_pending
                MultiThreadDownloadManager.TaskStatus.PREPARING -> R.drawable.bg_status_pending
                MultiThreadDownloadManager.TaskStatus.DOWNLOADING -> R.drawable.bg_status_downloading
                MultiThreadDownloadManager.TaskStatus.PAUSED -> R.drawable.bg_status_pending
                MultiThreadDownloadManager.TaskStatus.COMPLETED -> R.drawable.bg_status_completed
                MultiThreadDownloadManager.TaskStatus.FAILED -> R.drawable.bg_status_failed
            }
            tvStatus.setBackgroundResource(backgroundResId)

            // 计算进度
            val progress = if (task.totalBytes > 0) {
                (task.downloadedBytes * 100 / task.totalBytes).toInt()
            } else {
                0
            }

            // 设置进度文本和进度条
            tvProgress.text = "$progress%"
            progressBar.progress = progress

            // 设置文件大小信息
            tvSizeInfo.text = "${formatBytes(task.downloadedBytes)}/${formatBytes(task.totalBytes)}"

            // 设置下载速度（仅在下载中时显示）
            if (task.status == MultiThreadDownloadManager.TaskStatus.DOWNLOADING) {
                // 注意：MultiThreadDownloadManager 中没有 downloadSpeed 字段
                // 如果需要显示速度，需要在 DownloadTask 中添加速度字段
                tvSpeed.text = "速度: 计算中..."
                tvSpeed.visibility = View.VISIBLE
            } else {
                tvSpeed.visibility = View.GONE
            }

            // 设置线程数（固定显示为3）
            tvThreads.text = "线程: 3"

            // 设置ETA（预计完成时间） - 这里需要添加逻辑计算
            tvETA.text = ""

            // 设置按钮图标和点击事件
            when (task.status) {
                MultiThreadDownloadManager.TaskStatus.DOWNLOADING -> {
                    btnStartPause.setImageResource(android.R.drawable.ic_media_pause)
                    btnStartPause.contentDescription = "暂停"
                }
                MultiThreadDownloadManager.TaskStatus.COMPLETED -> {
                    btnStartPause.setImageResource(android.R.drawable.ic_menu_upload)
                    btnStartPause.isEnabled = false
                    btnCancel.isEnabled = false
                }
                else -> {
                    btnStartPause.setImageResource(android.R.drawable.ic_media_play)
                    btnStartPause.contentDescription = "开始"
                    btnStartPause.isEnabled = true
                    btnCancel.isEnabled = true
                }
            }

            // 设置按钮点击监听
            btnStartPause.setOnClickListener {
                onStartPauseClick(task.url)
            }

            btnCancel.setOnClickListener {
                onCancelClick(task.url)
            }

            // 设置错误信息（如果失败）
            if (task.status == MultiThreadDownloadManager.TaskStatus.FAILED) {
                tvSizeInfo.text = task.errorMessage ?: "下载失败"
                tvSizeInfo.setTextColor(context.getColor(android.R.color.holo_red_dark))
            }
        }

        private fun formatBytes(bytes: Long): String {
            return when {
                bytes >= 1024 * 1024 * 1024 -> {
                    String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
                }
                bytes >= 1024 * 1024 -> {
                    String.format("%.2f MB", bytes / (1024.0 * 1024.0))
                }
                bytes >= 1024 -> {
                    String.format("%.2f KB", bytes / 1024.0)
                }
                else -> {
                    "$bytes B"
                }
            }
        }
    }

    class TaskDiffCallback : DiffUtil.ItemCallback<DownloadTask>() {
        override fun areItemsTheSame(oldItem: DownloadTask, newItem: DownloadTask): Boolean {
            return oldItem.url == newItem.url
        }

        override fun areContentsTheSame(oldItem: DownloadTask, newItem: DownloadTask): Boolean {
            return oldItem.status == newItem.status &&
                    oldItem.downloadedBytes == newItem.downloadedBytes &&
                    oldItem.totalBytes == newItem.totalBytes &&
                    oldItem.progress == newItem.progress &&
                    oldItem.errorMessage == newItem.errorMessage
        }

        override fun getChangePayload(oldItem: DownloadTask, newItem: DownloadTask): Any? {
            // 返回一个标记，表示哪些内容发生了变化
            val payload = mutableListOf<String>()

            if (oldItem.status != newItem.status) payload.add("status")
            if (oldItem.downloadedBytes != newItem.downloadedBytes) payload.add("progress")
            if (oldItem.errorMessage != newItem.errorMessage) payload.add("error")

            return if (payload.isNotEmpty()) payload else null
        }
    }
}