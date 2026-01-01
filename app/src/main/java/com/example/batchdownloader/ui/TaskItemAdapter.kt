package com.example.simpledownloader.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.batchdownloader.R
import com.example.batchdownloader.core.DownloadTask

import java.text.DecimalFormat

class TaskItemAdapter(
    private val onStartPauseClick: (String) -> Unit,
    private val onCancelClick: (String) -> Unit
) : ListAdapter<DownloadTask, TaskItemAdapter.ViewHolder>(TaskDiffCallback()) {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvFileName: TextView = view.findViewById(R.id.tvFileName)
        val tvStatus: TextView = view.findViewById(R.id.tvStatus)
        val progressBar: ProgressBar = view.findViewById(R.id.progressBar)
        val tvProgress: TextView = view.findViewById(R.id.tvProgress)
        val btnStartPause: ImageButton = view.findViewById(R.id.btnStartPause)
        val btnCancel: ImageButton = view.findViewById(R.id.btnCancel)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_task, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val task = getItem(position)

        // 文件名
        holder.tvFileName.text = task.fileName

        // 状态
        holder.tvStatus.text = when (task.status) {
            DownloadTask.Status.PENDING -> "等待"
            DownloadTask.Status.DOWNLOADING -> "下载中"
            DownloadTask.Status.PAUSED -> "已暂停"
            DownloadTask.Status.COMPLETED -> "已完成"
            DownloadTask.Status.FAILED -> "失败"
        }

        // 设置状态颜色
        val statusColor = when (task.status) {
            DownloadTask.Status.DOWNLOADING -> R.color.blue_500
            DownloadTask.Status.COMPLETED -> R.color.green_500
            DownloadTask.Status.FAILED -> R.color.red_500
            else -> R.color.gray_500
        }
        holder.tvStatus.setTextColor(holder.itemView.context.getColor(statusColor))

        // 进度条
        holder.progressBar.progress = task.progress

        // 进度文本
        val downloadedStr = formatBytes(task.downloaded)
        val totalStr = if (task.totalSize > 0) formatBytes(task.totalSize) else "未知"
        holder.tvProgress.text = "${task.progress}% ($downloadedStr/$totalStr)"

        // 按钮图标
        val iconRes = when (task.status) {
            DownloadTask.Status.DOWNLOADING -> android.R.drawable.ic_media_pause
            else -> android.R.drawable.ic_media_play
        }
        holder.btnStartPause.setImageResource(iconRes)

        // 按钮点击
        holder.btnStartPause.setOnClickListener {
            onStartPauseClick(task.id)
        }

        holder.btnCancel.setOnClickListener {
            onCancelClick(task.id)
        }
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 -> {
                val size = bytes / (1024.0 * 1024.0)
                "${DecimalFormat("#0.00").format(size)} MB"
            }
            bytes >= 1024 -> {
                val size = bytes / 1024.0
                "${DecimalFormat("#0.00").format(size)} KB"
            }
            else -> "$bytes B"
        }
    }
}

class TaskDiffCallback : DiffUtil.ItemCallback<DownloadTask>() {
    override fun areItemsTheSame(oldItem: DownloadTask, newItem: DownloadTask): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: DownloadTask, newItem: DownloadTask): Boolean {
        return oldItem == newItem
    }
}