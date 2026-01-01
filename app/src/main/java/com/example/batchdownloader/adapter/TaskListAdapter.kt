//import android.view.LayoutInflater
//import android.view.View
//import android.view.ViewGroup
//import android.widget.Button
//import android.widget.ProgressBar
//import android.widget.TextView
//import androidx.recyclerview.widget.DiffUtil
//import androidx.recyclerview.widget.ListAdapter
//import androidx.recyclerview.widget.RecyclerView
//import com.example.batchdownloader.R
//import com.example.batchdownloader.MultiThreadDownloadManager
//import com.google.android.libraries.mapsplatform.transportation.driver.api.base.data.TaskInfo
//import java.text.DecimalFormat
//
//class TaskAdapter(
//    private val onStartPauseClick: (String) -> Unit,
//    private val onCancelClick: (String) -> Unit
//) : ListAdapter<MultiThreadDownloadManager.TaskInfo, TaskAdapter.TaskViewHolder>(TaskDiffCallback()) {
//
//    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TaskViewHolder {
//        val view = LayoutInflater.from(parent.context)
//            .inflate(R.layout.item_task, parent, false)
//        return TaskViewHolder(view, onStartPauseClick, onCancelClick)
//    }
//
//    override fun onBindViewHolder(holder: TaskViewHolder, position: Int) {
//        val task = getItem(position)
//        holder.bind(task)
//    }
//
//    class TaskViewHolder(
//        itemView: View,
//        private val onStartPauseClick: (String) -> Unit,
//        private val onCancelClick: (String) -> Unit
//    ) : RecyclerView.ViewHolder(itemView) {
//
//        private val tvFileName: TextView = itemView.findViewById(R.id.tvFileName)
//        private val tvStatus: TextView = itemView.findViewById(R.id.tvStatus)
//        private val tvProgress: TextView = itemView.findViewById(R.id.tvProgress)
//        private val tvSpeed: TextView = itemView.findViewById(R.id.tvSpeed)
//        private val progressBar: ProgressBar = itemView.findViewById(R.id.progressBar)
//        private val btnStartPause: Button = itemView.findViewById(R.id.btnStartPause)
//        private val btnCancel: Button = itemView.findViewById(R.id.btnCancel)
//
//        fun bind(task: MultiThreadDownloadManager.TaskInfo) {
//            // 文件名
//            tvFileName.text = task.fileName ?: "未知文件"
//
//            // 状态
//            tvStatus.text = when (task.status) {
//                MultiThreadDownloadManager.TaskStatus.PENDING -> "等待中"
//                MultiThreadDownloadManager.TaskStatus.DOWNLOADING -> "下载中"
//                MultiThreadDownloadManager.TaskStatus.PAUSED -> "已暂停"
//                MultiThreadDownloadManager.TaskStatus.COMPLETED -> "已完成"
//                MultiThreadDownloadManager.TaskStatus.FAILED -> "失败"
//            }
//
//            // 进度
//            val progressText = when (task.status) {
//                MultiThreadDownloadManager.TaskStatus.COMPLETED -> "100%"
//                else -> {
//                    val progress = if (task.totalSize > 0) {
//                        (task.downloadedSize * 100 / task.totalSize).toInt()
//                    } else {
//                        0
//                    }
//                    "$progress%"
//                }
//            }
//            tvProgress.text = progressText
//
//            // 进度条
//            progressBar.max = 100
//            progressBar.progress = if (task.status == MultiThreadDownloadManager.TaskStatus.COMPLETED) {
//                100
//            } else {
//                if (task.totalSize > 0) {
//                    (task.downloadedSize * 100 / task.totalSize).toInt()
//                } else {
//                    0
//                }
//            }
//
//            // 下载速度
//            tvSpeed.text = formatSpeed(task.downloadSpeed)
//
//            // 按钮状态
//            when (task.status) {
//                MultiThreadDownloadManager.TaskStatus.PENDING,
//                MultiThreadDownloadManager.TaskStatus.PAUSED,
//                MultiThreadDownloadManager.TaskStatus.FAILED -> {
//                    btnStartPause.text = "开始"
//                    btnStartPause.isEnabled = true
//                }
//                MultiThreadDownloadManager.TaskStatus.DOWNLOADING -> {
//                    btnStartPause.text = "暂停"
//                    btnStartPause.isEnabled = true
//                }
//                MultiThreadDownloadManager.TaskStatus.COMPLETED -> {
//                    btnStartPause.text = "完成"
//                    btnStartPause.isEnabled = false
//                }
//            }
//
//            // 按钮点击事件
//            btnStartPause.setOnClickListener {
//                onStartPauseClick(task.id)
//            }
//
//            btnCancel.setOnClickListener {
//                onCancelClick(task.id)
//            }
//
//            // 文件大小信息
//            val sizeText = if (task.totalSize > 0) {
//                "${formatSize(task.downloadedSize)} / ${formatSize(task.totalSize)}"
//            } else {
//                "${formatSize(task.downloadedSize)} / 未知大小"
//            }
//            tvProgress.text = "$progressText ($sizeText)"
//        }
//
//        private fun formatSize(size: Long): String {
//            return when {
//                size >= 1024 * 1024 * 1024 -> {
//                    String.format("%.2f GB", size.toDouble() / (1024 * 1024 * 1024))
//                }
//                size >= 1024 * 1024 -> {
//                    String.format("%.2f MB", size.toDouble() / (1024 * 1024))
//                }
//                size >= 1024 -> {
//                    String.format("%.2f KB", size.toDouble() / 1024)
//                }
//                else -> {
//                    "$size B"
//                }
//            }
//        }
//
//        private fun formatSpeed(speed: Double): String {
//            return when {
//                speed >= 1024 * 1024 -> {
//                    String.format("%.2f MB/s", speed / (1024 * 1024))
//                }
//                speed >= 1024 -> {
//                    String.format("%.2f KB/s", speed / 1024)
//                }
//                else -> {
//                    String.format("%.0f B/s", speed)
//                }
//            }
//        }
//    }
//
//    class TaskDiffCallback : DiffUtil.ItemCallback<MultiThreadDownloadManager.TaskInfo>() {
//        override fun areItemsTheSame(
//            oldItem: MultiThreadDownloadManager.TaskInfo,
//            newItem: MultiThreadDownloadManager.TaskInfo
//        ): Boolean {
//            return oldItem.id == newItem.id
//        }
//
//        override fun areContentsTheSame(
//            oldItem: MultiThreadDownloadManager.TaskInfo,
//            newItem: MultiThreadDownloadManager.TaskInfo
//        ): Boolean {
//            return oldItem.status == newItem.status &&
//                    oldItem.downloadedSize == newItem.downloadedSize &&
//                    oldItem.downloadSpeed == newItem.downloadSpeed
//        }
//    }
//}