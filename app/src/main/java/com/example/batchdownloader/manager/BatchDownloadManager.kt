//package com.example.batchdownloader.manager
//
//
//import android.content.Context
//import android.util.Log
//import kotlinx.coroutines.*
//import kotlinx.coroutines.channels.Channel
//import kotlinx.coroutines.flow.*
//import okhttp3.OkHttpClient
//import java.io.File
//import java.io.RandomAccessFile
//import java.util.concurrent.ConcurrentHashMap
//import java.util.concurrent.atomic.AtomicInteger
//import com.example.batchdownloader.entity.*
//import kotlinx.coroutines.sync.Semaphore
//import java.util.*
//import kotlin.coroutines.coroutineContext
//
//class BatchDownloadManager private constructor(context: Context) {
//
//    // === 单例模式 ===
//    companion object {
//        @Volatile
//        private var INSTANCE: BatchDownloadManager? = null
//
//        fun getInstance(context: Context): BatchDownloadManager {
//            return INSTANCE ?: synchronized(this) {
//                INSTANCE ?: BatchDownloadManager(context.applicationContext).also {
//                    INSTANCE = it
//                }
//            }
//        }
//    }
//
//    // === 配置参数 ===
//    private val maxConcurrentTasks = 5          // 同时最大下载任务数
//    private val maxRetries = 3                  // 每个任务最大重试次数
//    private val taskSemaphore = Semaphore(maxConcurrentTasks)  // 任务并发控制
//
//    // === 核心组件 ===
//    private val context: Context = context
//    private val database = DownloadDatabase.getInstance(context)
//    private val taskDao: TaskDao = database.taskDao()
//    private val okHttpClient = OkHttpClient.Builder()
//        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
//        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
//        .build()
//
//    // === 状态管理 ===
//    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
//    private val activeTasks = ConcurrentHashMap<String, Job>()  // 正在运行的任务
//    private val taskProgressMap = ConcurrentHashMap<String, Flow<TaskProgress>>()
//
//    // 统计信息
//    private val _stats = MutableStateFlow(DownloadStats())
//    val stats: StateFlow<DownloadStats> = _stats
//
//    // 事件通道（用于发送全局事件）
//    private val eventChannel = Channel<DownloadEvent>(Channel.UNLIMITED)
//    val events: Flow<DownloadEvent> = eventChannel.receiveAsFlow()
//
//    // === 数据类定义 ===
//    data class TaskProgress(
//        val taskId: String,
//        val downloaded: Long,
//        val total: Long,
//        val progress: Int,
//        val speed: Long = 0  // 字节/秒
//    )
//
//    data class DownloadStats(
//        val totalTasks: Int = 0,
//        val pendingTasks: Int = 0,
//        val downloadingTasks: Int = 0,
//        val completedTasks: Int = 0,
//        val failedTasks: Int = 0,
//        val totalDownloaded: Long = 0,
//        val totalSize: Long = 0
//    )
//
//    sealed class DownloadEvent {
//        data class TaskAdded(val taskId: String) : DownloadEvent()
//        data class TaskStarted(val taskId: String) : DownloadEvent()
//        data class TaskProgress(val progress: BatchDownloadManager.TaskProgress) : DownloadEvent()
//        data class TaskCompleted(val taskId: String, val file: File) : DownloadEvent()
//        data class TaskFailed(val taskId: String, val error: String) : DownloadEvent()
//        data class TaskPaused(val taskId: String) : DownloadEvent()
//        data class StatsUpdated(val stats: DownloadStats) : DownloadEvent()
//    }
//
//    // === 公共API ===
//
//    /**
//     * 添加单个下载任务
//     */
//    suspend fun addTask(
//        url: String,
//        fileName: String,
//        saveDir: String? = null,
//        priority: Int = TaskPriority.NORMAL.value,
//        threadCount: Int = 3,
//        md5: String? = null
//    ): String {
//        val taskId = UUID.randomUUID().toString()
//        val savePath = getSavePath(fileName, saveDir)
//
//        val task = TaskEntity(
//            id = taskId,
//            url = url,
//            fileName = fileName,
//            savePath = savePath,
//            priority = priority.coerceIn(1, 5),
//            threadCount = threadCount.coerceIn(1, 8),
//            md5 = md5
//        )
//
//        taskDao.insertTask(task)
//        eventChannel.send(DownloadEvent.TaskAdded(taskId))
//        updateStats()
//
//        // 自动开始（如果未达到并发上限）
//        if (activeTasks.size < maxConcurrentTasks) {
//            startTask(taskId)
//        }
//
//        return taskId
//    }
//
//    /**
//     * 批量添加任务
//     * @param tasks List<Pair<url, fileName>>
//     * @return 添加成功的任务数量
//     */
//    suspend fun addBatchTasks(
//        tasks: List<Pair<String, String>>,
//        priority: Int = TaskPriority.NORMAL.value,
//        threadCount: Int = 3
//    ): Int {
//        if (tasks.isEmpty()) return 0
//
//        val addedCount = AtomicInteger(0)
//
//        // 分批插入，避免事务过大
//        tasks.chunked(100).forEach { chunk ->
//            chunk.forEach { (url, fileName) ->
//                try {
//                    addTask(url, fileName, null, priority, threadCount)
//                    addedCount.incrementAndGet()
//                } catch (e: Exception) {
//                    // 记录错误但继续添加其他任务
//                    e.printStackTrace()
//                }
//            }
//            delay(50)  // 小延迟避免阻塞
//        }
//
//        return addedCount.get()
//    }
//
//    /**
//     * 开始下载任务
//     */
//    fun startTask(taskId: String) {
//        if (activeTasks.containsKey(taskId)) {
//            // 任务已在运行
//            logDebug("⚠️ 任务 $taskId 已在运行中")
//            return
//        }
//
//        // 为什么暂停不了
//        val job = scope.launch {
//            try {
//                logDebug("🚀 任务 $taskId 开始执行，Job: ${this.coroutineContext.job.hashCode()}")
//                activeTasks[taskId] = this.coroutineContext.job
//
//                taskSemaphore.acquire()
//
//                // 更新状态
//                updateTaskStatus(taskId, TaskStatus.DOWNLOADING)
//                eventChannel.send(DownloadEvent.TaskStarted(taskId))
//
//                // 执行下载
//                downloadTask(taskId)
//
//            } catch (e: CancellationException) {
//                // 任务被取消（暂停）
//                updateTaskStatus(taskId, TaskStatus.PAUSED)
//                logDebug("⏸️ 任务 $taskId 被取消: ${e.message}")
//                eventChannel.send(DownloadEvent.TaskPaused(taskId))
//
//            } catch (e: Exception) {
//                // 下载失败
//                handleTaskFailure(taskId, e)
//                logDebug("❌ 任务 $taskId 失败: ${e.message}")
//            } finally {
//                logDebug("❌ 任务 $taskId 失败")
//                activeTasks.remove(taskId)
//                taskSemaphore.release()
//
//                // 尝试开始下一个等待的任务
//                startNextPendingTask()
//
//                updateStats()
//            }
//        }
//
//        // 设置完成回调
//        job.invokeOnCompletion { cause ->
//            logDebug("🏁 任务 $taskId Job完成，原因: ${cause?.message}")
//
//            activeTasks.remove(taskId)
//        }
//    }
//
//
//    private fun logDebug(message: String) {
//        Log.d("BatchDownloadManager", message)
//
//    }
//    /**
//     * 暂停任务
//     */
//    suspend fun pauseTask(taskId: String) {
//        logDebug("🔍 开始暂停任务: $taskId")
//        logDebug("🔍 当前活跃任务数: ${activeTasks.size}")
//        logDebug("🔍 活跃任务ID: ${activeTasks.keys}")
//
//        val job = activeTasks[taskId]
//        if (job != null) {
//            logDebug("🔍 找到任务Job，准备取消")
//            job.cancel("用户手动暂停")
//            activeTasks.remove(taskId)
//            logDebug("🔍 Job已取消并从活跃任务中移除")
//        } else {
//            logDebug("⚠️ 警告：未找到任务的Job，可能已结束或未开始")
//        }
//
//        // 更新数据库状态
//        updateTaskStatus(taskId, TaskStatus.PAUSED)
//        logDebug("✅ 任务状态已更新为PAUSED")
//
//        eventChannel.trySend(DownloadEvent.TaskPaused(taskId))
//    }
//
//    /**
//     * 恢复任务
//     */
//    fun resumeTask(taskId: String) {
//        scope.launch {
//            val task = taskDao.getTaskById(taskId)
//            if (task?.status == TaskStatus.PAUSED) {
//                startTask(taskId)
//            }
//        }
//    }
//
//    /**
//     * 取消任务（删除）
//     */
//    suspend fun cancelTask(taskId: String) {
//        activeTasks[taskId]?.cancel()
//        taskDao.deleteTaskWithChunks(taskId)
//        updateStats()
//    }
//
//    /**
//     * 获取任务进度流
//     */
//    fun getTaskProgress(taskId: String): Flow<TaskProgress> {
//        return taskProgressMap.getOrPut(taskId) {
//            flow {
//                while (true) {
//                    val task = taskDao.getTaskById(taskId)
//                    task?.let {
//                        emit(TaskProgress(
//                            taskId = it.id,
//                            downloaded = it.downloadedSize,
//                            total = it.totalSize,
//                            progress = it.progressPercent
//                        ))
//                    }
//                    delay(500)  // 每500ms更新一次
//                }
//            }.flowOn(Dispatchers.IO)
//        }
//    }
//
//    /**
//     * 获取所有任务
//     */
//    fun getAllTasks(): Flow<List<TaskEntity>> {
//        return taskDao.getAllTasks()
//    }
//
//    /**
//     * 开始所有等待中的任务（直到达到并发上限）
//     */
//    fun startAllPendingTasks() {
//        scope.launch {
//            val pendingTasks = taskDao.getTasksByStatus(TaskStatus.PENDING)
//            pendingTasks.forEach { task ->
//                if (activeTasks.size < maxConcurrentTasks) {
//                    startTask(task.id)
//                } else {
//                    return@forEach
//                }
//                delay(100)  // 避免同时启动太多任务
//            }
//        }
//    }
//
//    /**
//     * 暂停所有任务
//     */
//    suspend fun pauseAllTasks() {
//        activeTasks.values.forEach { it.cancel() }
//        activeTasks.clear()
//
//        // 更新数据库状态
//        val downloadingTasks = taskDao.getTasksByStatus(TaskStatus.DOWNLOADING)
//        downloadingTasks.forEach { task ->
//            updateTaskStatus(task.id, TaskStatus.PAUSED)
//        }
//    }
//
//
//
//    // === 私有方法 ===
//
//    /**
//     * 核心下载逻辑
//     */
//    private suspend fun downloadTask(taskId: String) {
//        val task = taskDao.getTaskById(taskId) ?: return
//
//        // 1. 准备阶段：获取文件信息
//        if (task.totalSize == 0L) {
//            updateTaskStatus(taskId, TaskStatus.PREPARING)
//            val contentLength = getContentLength(task.url)
//            if (contentLength > 0) {
//                task.totalSize = contentLength
//                taskDao.updateTask(task)
//            }
//        }
//
//        // 2. 初始化分片
//        var chunks = taskDao.getChunksByTask(taskId)
//        if (chunks.isEmpty()) {
//            chunks = createChunks(task.totalSize, task.threadCount)
//            chunks.forEach { chunk ->
//                taskDao.insertChunk(chunk.copy(taskId = taskId))
//            }
//        }
//
//        // 3. 多线程下载分片
//        val tempDir = prepareTempDirectory(taskId)
//        val chunkFiles = chunks.map { chunk ->
//            File(tempDir, "chunk_${chunk.chunkIndex}.tmp")
//        }
//
//        // 使用supervisorScope，一个分片失败不影响其他分片
//        supervisorScope {
//            val chunkJobs = chunks.mapIndexed { index, chunk ->
//                launch {
//                    downloadChunk(task, chunk, chunkFiles[index])
//                }
//            }
//
//            // 等待所有分片完成
//            chunkJobs.joinAll()
//        }
//
//        // 4. 合并分片
//        mergeChunks(chunkFiles, File(task.savePath))
//
//        // 5. 清理和验证
//        tempDir.deleteRecursively()
//        taskDao.deleteChunksByTask(taskId)
//
//        // 6. 完成
//        updateTaskStatus(taskId, TaskStatus.COMPLETED)
//        eventChannel.send(
//            DownloadEvent.TaskCompleted(taskId, File(task.savePath))
//        )
//    }
//
//    /**
//     * 下载单个分片
//     */
//    private suspend fun downloadChunk(task: TaskEntity, chunk: ChunkEntity, chunkFile: File) {
//        var retryCount = 0
//
//        val currentJob = coroutineContext.job
//        logDebug("分片${chunk.chunkIndex}开始，Job: ${currentJob.hashCode()}")
//
//        while (retryCount <= maxRetries) {
//            try {
//                val startByte = chunk.startByte + chunk.downloadedBytes
//                val request = okhttp3.Request.Builder()
//                    .url(task.url)
//                    .header("Range", "bytes=$startByte-${chunk.endByte}")
//                    .build()
//
//                okHttpClient.newCall(request).execute().use { response ->
//                    if (!response.isSuccessful && response.code != 206) {
//                        throw Exception("HTTP ${response.code}")
//                    }
//
//                    response.body?.use { body ->
//                        val randomAccessFile = RandomAccessFile(chunkFile, "rw")
//                        randomAccessFile.seek(chunk.downloadedBytes)
//
//                        val inputStream = body.byteStream()
//                        val buffer = ByteArray(8192)
//                        var bytesRead: Int
//                        var chunkDownloaded = chunk.downloadedBytes
//
//                        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
//                            // 检查任务是否被取消
////                            currentCoroutineContext().ensureActive()
//                            if (!currentJob.isActive) {
//                                logDebug("🛑 分片${chunk.chunkIndex}: Job不再活跃，准备退出")
//                                randomAccessFile?.close()
//                                taskDao.updateChunk(chunk)
//                                throw CancellationException("下载被取消")
//                            }
//                            // 写入文件
//                            randomAccessFile.write(buffer, 0, bytesRead)
//                            chunkDownloaded += bytesRead
//
//                            // 更新分片进度
//                            chunk.downloadedBytes = chunkDownloaded
//                            taskDao.updateChunk(chunk)
//
//                            // 更新任务总进度
//                            task.downloadedSize += bytesRead
//                            taskDao.updateDownloadedSize(task.id, task.downloadedSize)
//
//                            // 发送进度事件
//                            val progress = TaskProgress(
//                                taskId = task.id,
//                                downloaded = task.downloadedSize,
//                                total = task.totalSize,
//                                progress = task.progressPercent
//                            )
//                            eventChannel.send(DownloadEvent.TaskProgress(progress))
//                        }
//
//                        randomAccessFile.close()
//                        chunk.isCompleted = true
//                        taskDao.updateChunk(chunk)
//                    }
//                }
//
//                return  // 成功，退出重试循环
//
//            } catch (e: Exception) {
//                retryCount++
//                if (retryCount <= maxRetries) {
//                    delay(retryCount * 2000L)  // 指数退避
//                } else {
//                    throw e
//                }
//            }
//        }
//    }
//
//    /**
//     * 创建分片
//     */
//    private fun createChunks(totalSize: Long, threadCount: Int): List<ChunkEntity> {
//        if (totalSize <= 0) {
//            // 文件大小未知，创建单个分片
//            return listOf(
//                ChunkEntity(
//                    taskId = "",  // 会在插入时设置
//                    chunkIndex = 0,
//                    startByte = 0,
//                    endByte = Long.MAX_VALUE
//                )
//            )
//        }
//
//        val chunkSize = totalSize / threadCount
//        val chunks = mutableListOf<ChunkEntity>()
//
//        for (i in 0 until threadCount) {
//            val start = i * chunkSize
//            val end = if (i == threadCount - 1) {
//                totalSize - 1
//            } else {
//                start + chunkSize - 1
//            }
//
//            chunks.add(
//                ChunkEntity(
//                    taskId = "",
//                    chunkIndex = i,
//                    startByte = start,
//                    endByte = end
//                )
//            )
//        }
//
//        return chunks
//    }
//
//    /**
//     * 获取文件大小
//     */
//    private suspend fun getContentLength(url: String): Long {
//        return try {
//            val request = okhttp3.Request.Builder().url(url).head().build()
//            val response = okHttpClient.newCall(request).execute()
//            response.header("Content-Length")?.toLongOrNull() ?: -1L
//        } catch (e: Exception) {
//            -1L
//        }
//    }
//
//    /**
//     * 获取保存路径
//     */
//    private fun getSavePath(fileName: String, customDir: String?): String {
//        return if (customDir != null) {
//            File(customDir, fileName).absolutePath
//        } else {
//            val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
//            File(baseDir, fileName).absolutePath
//        }
//    }
//
//    /**
//     * 准备临时目录
//     */
//    private fun prepareTempDirectory(taskId: String): File {
//        val tempDir = File(context.cacheDir, "temp_$taskId")
//        if (!tempDir.exists()) {
//            tempDir.mkdirs()
//        }
//        return tempDir
//    }
//
//    /**
//     * 合并分片
//     */
//    private suspend fun mergeChunks(chunkFiles: List<File>, outputFile: File) {
//        withContext(Dispatchers.IO) {
//            val output = RandomAccessFile(outputFile, "rw")
//
//            chunkFiles.sortedBy { it.name }.forEach { chunkFile ->
//                if (chunkFile.exists()) {
//                    chunkFile.inputStream().use { input ->
//                        val buffer = ByteArray(8192)
//                        var bytesRead: Int
//
//                        while (input.read(buffer).also { bytesRead = it } != -1) {
//                            output.write(buffer, 0, bytesRead)
//                        }
//                    }
//                }
//            }
//
//            output.close()
//        }
//    }
//
//    /**
//     * 处理任务失败
//     */
//    private suspend fun handleTaskFailure(taskId: String, error: Exception) {
//        val task = taskDao.getTaskById(taskId) ?: return
//
//        task.retryCount++
//        task.errorMessage = error.message
//
//        if (task.retryCount >= maxRetries) {
//            // 重试次数用完，标记为失败
//            updateTaskStatus(taskId, TaskStatus.FAILED)
//            eventChannel.send(
//                DownloadEvent.TaskFailed(taskId, error.message ?: "Unknown error")
//            )
//        } else {
//            // 还可以重试，放回等待队列
//            updateTaskStatus(taskId, TaskStatus.PENDING)
//        }
//
//        taskDao.updateTask(task)
//    }
//
//    /**
//     * 更新任务状态
//     */
//    private suspend fun updateTaskStatus(taskId: String, status: TaskStatus) {
//        taskDao.updateTaskStatus(taskId, status)
//        val task = taskDao.getTaskById(taskId)
//        task?.updatedAt = System.currentTimeMillis()
//        task?.let { taskDao.updateTask(it) }
//    }
//
//    /**
//     * 开始下一个等待的任务
//     */
//    private fun startNextPendingTask() {
//        scope.launch {
//            if (activeTasks.size < maxConcurrentTasks) {
//                val pendingTasks = taskDao.getPendingTasks(
//                    listOf(TaskStatus.PENDING),
//                    maxConcurrentTasks - activeTasks.size
//                )
//
//                pendingTasks.forEach { task ->
//                    startTask(task.id)
//                    delay(100)  // 避免同时启动
//                }
//            }
//        }
//    }
//
//    /**
//     * 更新统计信息
//     */
//    private suspend fun updateStats() {
//        val allTasks = taskDao.getAllTasks().first()  // Flow的第一次发射
//
//        val stats = DownloadStats(
//            totalTasks = allTasks.size,
//            pendingTasks = allTasks.count { it.status == TaskStatus.PENDING },
//            downloadingTasks = allTasks.count { it.status == TaskStatus.DOWNLOADING },
//            completedTasks = allTasks.count { it.status == TaskStatus.COMPLETED },
//            failedTasks = allTasks.count { it.status == TaskStatus.FAILED },
//            totalDownloaded = allTasks.sumOf { it.downloadedSize },
//            totalSize = allTasks.sumOf { it.totalSize }
//        )
//
//        _stats.value = stats
//        eventChannel.send(DownloadEvent.StatsUpdated(stats))
//    }
//
//    /**
//     * 初始化（应用启动时调用）
//     */
//    fun initialize() {
//        scope.launch {
//            // 恢复之前未完成的任务
//            val incompleteTasks = taskDao.getTasksByStatus(TaskStatus.DOWNLOADING)
//            incompleteTasks.forEach { task ->
//                updateTaskStatus(task.id, TaskStatus.PAUSED)
//            }
//
//            // 开始自动下载
//            startNextPendingTask()
//
//            // 开始统计更新
//            startStatsUpdater()
//        }
//    }
//
//    /**
//     * 启动统计信息定时更新
//     */
//    private fun startStatsUpdater() {
//        scope.launch {
//            while (true) {
//                delay(2000)  // 每2秒更新一次统计
//                updateStats()
//            }
//        }
//    }
//
//    /**
//     * 清理资源
//     */
//    fun cleanup() {
//        scope.coroutineContext.cancelChildren()
//        eventChannel.close()
//    }
//}