package com.example.batchdownloader

import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.*
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * 批量多线程下载管理器 - 支持100+个任务
 */
class MultiThreadDownloadManager(private val context: Context) {

    // === 任务状态枚举 ===
    enum class TaskStatus {
        PENDING,      // 等待中
        PREPARING,    // 准备中
        DOWNLOADING,  // 下载中
        PAUSED,       // 已暂停
        COMPLETED,    // 已完成
        FAILED        // 已失败
    }

    enum class DownloaderState(val value: Int) {
        WAITING(0),      // 等待中（无任务或全部暂停）
        RUNNING(1),      // 运行中（有任务在下载）
        COMPLETE(2),     // 所有任务完成
        FAILED(3),       // 有任务失败（但可能还有其他任务）
        SUSPEND(4)       // 暂停中（用户手动暂停）
    }

    enum class ErrorCode(val code: Int, val message: String) {
        NULL_URL(10019, "URL为空"),
        NULL_HASH(10020, "MD5值为空"),
        NULL_LOCAL_PATH(10021, "文件路径为空"),
        HASH_VALIDATION_FAILED(10022, "哈希校验失败"),
        NO_SPACE(10023, "设备空间不足")
    }


    private val errorCodeList = mutableListOf<Int>()
    // === 任务数据类 ===
    data class DownloadTask(
//        val id: String,
        val url: String,
        val fileName: String,
        val org_fileName: String,
        val MD5: String? = null,
        val targetDir: String,
        var status: TaskStatus = TaskStatus.PENDING,
        var downloadedBytes: Long = 0,
        var totalBytes: Long = 0,
        var errorMessage: String? = null,
        val createdAt: Long = System.currentTimeMillis()
    ) {
        val progress: Int
            get() = if (totalBytes > 0) {
                (downloadedBytes * 100 / totalBytes).toInt()
            } else 0
    }

    // === 分片信息 ===
    data class Chunk(
        val taskId: String,
        val index: Int,
        val startByte: Long,
        val endByte: Long,
        var downloadedBytes: Long = 0,
        var isCompleted: Boolean = false
    )

    // === 事件系统 ===
    sealed class DownloadEvent {
        data class TaskAdded(val task: DownloadTask) : DownloadEvent()
        data class TaskStarted(val url: String) : DownloadEvent()
        data class TaskProgress(val url: String, val progress: Int, val downloaded: Long, val total: Long) : DownloadEvent()
        data class TaskPaused(val url: String) : DownloadEvent()
        data class TaskCompleted(val url: String, val file: File, val md5Match: Boolean) : DownloadEvent()
        data class TaskFailed(val url: String, val error: String) : DownloadEvent()
        data class LogMessage(val message: String) : DownloadEvent()
    }

    // === 配置参数 ===
    private val maxConcurrentTasks = 5          // 同时最多下载的任务数
    private val maxThreadsPerTask = 3           // 每个任务的分片数
    private val taskSemaphore = Semaphore(maxConcurrentTasks)

    // === 核心组件 ===
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activeTasks = ConcurrentHashMap<String, Job>()  // 正在运行的任务

    private var timerJob: Job? = null
    private var timerInterval: Long = 1000  // 默认1秒间隔
    private var isTimerRunning = false

    // === 数据存储 ===
    private val allTasks = ConcurrentHashMap<String, DownloadTask>()  // 所有任务
    private val succeedTasks = ConcurrentHashMap<String, DownloadTask>()  // 成功任务
    private val taskChunks = ConcurrentHashMap<String, List<Chunk>>() // 任务分片
    private val eventChannel = Channel<DownloadEvent>(Channel.UNLIMITED)

    // === 新增：状态管理 ===
    private val _downloaderState = MutableStateFlow(DownloaderState.WAITING)
    val downloaderState: StateFlow<DownloaderState> = _downloaderState.asStateFlow()
    // === 状态更新器 ===
    private var stateUpdateJob: Job? = null




    private fun logError(errorCode: ErrorCode) {
        errorCodeList.add(errorCode.code)
    }

    fun cancelAllDownload() {
        activeTasks.values.forEach { job ->
            job.cancel("用户取消所有下载")
        }
        activeTasks.clear()
        cleanupAllTempFiles()

        // 4. 重置分片信息
        taskChunks.clear()
    }


    fun getSuccessTaskOriginName(): String {
        return try {
            val names = succeedTasks.values.map { it.fileName }
            val jsonObject = JSONObject()
            jsonObject.put("successCount", succeedTasks.size)
            jsonObject.put("successNames", names)
            log(jsonObject.toString(2))
            jsonObject.toString(2)
        } catch (e: Exception) {
            JSONObject().apply {
                put("error", "生成成功任务信息失败: ${e.message}")
                put("successCount", succeedTasks.size)
            }.toString()
        }
    }

    private fun cleanupAllTempFiles() {
        try {
            val cacheDir = context.cacheDir
            if (cacheDir.exists() && cacheDir.isDirectory) {
                cacheDir.listFiles()?.forEach { file ->
                    if (file.name.startsWith("task_") || file.name.endsWith(".tmp")) {
                        try {
                            if (file.isDirectory) {
                                file.deleteRecursively()
                            } else {
                                file.delete()
                            }
                            log("🗑️ 清理临时文件: ${file.name}")
                        } catch (e: Exception) {
                            Log.d("MultiThreadDownloadManager", "cleanupAllTempFiles: ")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.d("MultiThreadDownloadManager", "清理临时文件时出错: ${e.message}")

        }
    }


    /**
     * 更新下载器全局状态
     */
    private fun updateDownloaderState() {
        val tasks = getAllTasks()

        when {
            // 1. 没有任务
            tasks.isEmpty() -> {
                _downloaderState.value = DownloaderState.WAITING
            }

            // 4. 所有任务都已完成
            tasks.all { it.status == TaskStatus.COMPLETED } -> {
                _downloaderState.value = DownloaderState.COMPLETE
            }

            // 2. 用户手动暂停
             activeTasks.isEmpty() -> {
                _downloaderState.value = DownloaderState.SUSPEND
            }

            // 3. 有任务在下载中
            tasks.any { it.status == TaskStatus.DOWNLOADING } -> {
                _downloaderState.value = DownloaderState.RUNNING
            }



            // 5. 有任务失败
            tasks.any { it.status == TaskStatus.FAILED } -> {
                _downloaderState.value = DownloaderState.FAILED
            }

            // 6. 有任务在等待或准备中
            tasks.any { it.status == TaskStatus.PENDING || it.status == TaskStatus.PREPARING } -> {
                if (activeTasks.isNotEmpty()) {
                    _downloaderState.value = DownloaderState.RUNNING
                } else {
                    _downloaderState.value = DownloaderState.WAITING
                }
            }

            // 7. 所有任务都暂停
            tasks.all { it.status == TaskStatus.PAUSED } -> {
                _downloaderState.value = DownloaderState.SUSPEND
            }

            // 8. 默认状态
            else -> {
                _downloaderState.value = DownloaderState.WAITING
            }
        }
    }

    fun startStatisticsTimer(interval: Long = 5000) {
        if (isTimerRunning) {
            log("⏱️ 定时器已经在运行中")
            return
        }

        timerInterval = interval
        isTimerRunning = true

        timerJob = scope.launch {
            log("⏱️ 启动统计定时器，间隔: ${interval}ms")

            while (isActive && isTimerRunning) {
                delay(interval)
                printStatistics()
            }
        }
    }

    fun stopStatisticsTimer() {
        isTimerRunning = false
        timerJob?.cancel()
        timerJob = null
        log("⏱️ 停止统计定时器")
    }

    /**
     * 打印任务统计信息
     */
    private fun printStatistics() {
        val tasks = getAllTasks()
        val total = tasks.size
        val pending = tasks.count { it.status == TaskStatus.PENDING }
        val preparing = tasks.count { it.status == TaskStatus.PREPARING }
        val downloading = tasks.count { it.status == TaskStatus.DOWNLOADING }
        val paused = tasks.count { it.status == TaskStatus.PAUSED }
        val completed = tasks.count { it.status == TaskStatus.COMPLETED }
        val failed = tasks.count { it.status == TaskStatus.FAILED }

//        val statsMessage = """
//        ⏱️ 任务统计报告:
//        ┌─────────────────────────────────
//        │ 总计:     $total
//        │ 等待中:   $pending
//        │ 下载中:   $downloading (当前并发: ${activeTasks.size}/$maxConcurrentTasks)
//        │ 已完成:   $completed / $total
//        │ 已失败:   $failed
//        └─────────────────────────────────
//        """.trimIndent()
        val statsMessage =  " === 已完成: $completed / $total === "
        log(statsMessage)

        if (completed == total && total > 0) {
           stopStatisticsTimer()
        }
    }

    // === 公共API ===

    val completedTaskCount: Int
        get() = succeedTasks.size

    val totalTaskCount: Int
        get() = allTasks.size

    /**
     * 获取所有任务
     */
    fun getAllTasks(): List<DownloadTask> = allTasks.values.toList()

    /**
     * 获取特定任务
     */
    fun getTask(taskId: String): DownloadTask? = allTasks[taskId]

    /// 返回所有错误码和下载的总状态
    ///
    /// - Returns:  JSON 字符串, 里面有两个字段:
    ///   errorCode, 代表出现过的所有错误码, 类型为数组
    ///   AllTaskState 所有任务的总状态, Int 类型
    ///   示例 :
    ///    {
    ///     "errorCode" : [10019, 10021, 10019],
    ///     "AllTaskState": 3
    ///    }
    fun getAllTaskStatusAndErrorCode(): String {

        return try {
            updateDownloaderState()
            val jsonObject = JSONObject()
            jsonObject.put("AllTaskState", _downloaderState.value.value)
            jsonObject.put("errorCode", errorCodeList)
            log(jsonObject.toString(2))

            jsonObject.toString(2)

        } catch (e: Exception) {
            log("❌ 生成状态JSON失败: ${e.message}")
            // 返回错误信息
            JSONObject().apply {
                put("error", "生成状态JSON失败: ${e.message}")
                put("AllTaskState", _downloaderState.value.value)
            }.toString()
        }

    }


    /**
     * 返回成功任务的个数
     * @return  json字符串
     */
    fun getSuccessTaskInfo(): String {
        return try {
            val jsonObject = JSONObject()
            jsonObject.put("successCount", succeedTasks.size)
            log(jsonObject.toString(2))

            jsonObject.toString(2)

        } catch (e: Exception) {
            log("❌ 生成状态JSON失败: ${e.message}")
            // 返回错误信息
            JSONObject().apply {
                put("error", "生成状态JSON失败: ${e.message}")
                put("successCount", succeedTasks.size)
            }.toString()
        }
    }

    /**
     * 添加下载任务
     * @return 任务ID
     */
    fun addTask(
        url: String,
        expectedMD5: String? = null,
        targetDir: String = getDefaultDownloadDir(),
        org_fileName: String
    ): String {

        // 检查URL是否为空
        if (url.isBlank()) {
            logError(ErrorCode.NULL_URL)
        }

        // 检查 MD5 是否为空
        val md5IsNull =  expectedMD5?.isBlank() ?: true
        if (md5IsNull) {
            logError(ErrorCode.NULL_HASH)
        }

        val taskId = UUID.randomUUID().toString()
        val fileName =  url.substringAfterLast('/')

        if (targetDir.isBlank()) {
            logError(ErrorCode.NULL_LOCAL_PATH)
        }

        val task = DownloadTask(
            url = url,
            fileName =  fileName,
            MD5 = expectedMD5,
            targetDir = targetDir,
            org_fileName = org_fileName
        )

        allTasks[taskId] = task
        log("📝 添加任务: $fileName (ID: $taskId)")

        scope.launch {
            eventChannel.send(DownloadEvent.TaskAdded(task))
        }

        // 如果未达到并发上限，自动开始
        if (activeTasks.size < maxConcurrentTasks) {
            startTask(taskId)
        }

        return taskId
    }

    /**
     * 批量添加任务
     */
    fun addBatchTasks(jsonString: String): List<String> {
        val taskIds = mutableListOf<String>()
        startStatisticsTimer()

        try {
            val jsonObject = JSONObject(jsonString)
            val urlPrefix = jsonObject.getString("downloadUrl")
            val downloadFilesArray = jsonObject.getJSONArray("res")

            log("📦 解析到 ${downloadFilesArray.length()} 个文件")

            for (i in 0 until downloadFilesArray.length()) {
                try {
                    val fileObj = downloadFilesArray.getJSONObject(i)
                    val fileName = fileObj.getString("name")
                    val md5 = fileObj.optString("MD5", "").takeIf { it.isNotEmpty() }
                    val filePath = fileObj.getString("filePath")
                    val org_fileName = fileObj.getString("org_fileName")


                    // 构建完整的下载URL
                    val fullUrl = "$urlPrefix/$fileName"

                    // 获取目标目录
//                    val targetFile = File(filePath)
//                    val targetDir = targetFile.parent ?: getDefaultDownloadDir()


                    // TODO: 测试代码
                    val cropped = filePath.substringAfter("ResLib").let { "ResLib$it" }
                    // 获取目标目录
                    val targetFile = File(cropped)
                    val targetDir = getDefaultDownloadDir() + targetFile

                    // 添加到任务
                    val taskId = addTask(
                        url = fullUrl,
                        expectedMD5 = md5,
                        targetDir = targetDir,
                        org_fileName = org_fileName
                    )

                    taskIds.add(taskId)

//                    log("✅ 添加任务: $fileName → ${targetFile.absolutePath}")

                } catch (e: Exception) {
                    log("❌ 解析文件信息失败 (索引 $i): ${e.message}")
                }
            }

            log("📦 批量添加 ${taskIds.size} 个任务成功")

        } catch (e: Exception) {
            log("❌ JSON 解析失败: ${e.message}")
        }

        return taskIds
    }

    /**
     * 开始/恢复下载任务
     */
    fun startTask(taskId: String) {
        val task = allTasks[taskId] ?: run {
            log("❌ 找不到任务: $taskId")
            return
        }

        if (activeTasks.containsKey(taskId)) {
            log("⚠️ 任务已在运行中: ${task.fileName}")
            return
        }

        log("🚀 开始任务: ${task.fileName}")

        val job = scope.launch {
            try {
                taskSemaphore.acquire()
                activeTasks[taskId] = this.coroutineContext.job

                // 更新状态
                task.status = TaskStatus.DOWNLOADING
                eventChannel.send(DownloadEvent.TaskStarted(taskId))

                // 执行下载
                downloadTask(task)

            } catch (e: CancellationException) {
                // 暂停
                task.status = TaskStatus.PAUSED
                eventChannel.send(DownloadEvent.TaskPaused(taskId))
                log("⏸️ 任务暂停: ${task.fileName}")

            } catch (e: Exception) {
                // 失败
                task.status = TaskStatus.FAILED
                task.errorMessage = e.message
                eventChannel.send(DownloadEvent.TaskFailed(taskId, e.message ?: "未知错误"))
                log("❌ 任务失败: ${task.fileName} - ${e.message}")

            } finally {
                activeTasks.remove(taskId)
                taskSemaphore.release()

                // 尝试开始下一个等待的任务
                startNextPendingTask()
            }
        }

        // 设置完成回调
        job.invokeOnCompletion { cause ->
            activeTasks.remove(taskId)
        }
    }

    /**
     * 暂停任务
     */
    fun pauseTask(taskId: String) {
        log("⏸️ 暂停任务: $taskId")
        activeTasks[taskId]?.cancel()
    }

    /**
     * 恢复任务
     */
    fun resumeTask(taskId: String) {
        val task = allTasks[taskId]
        if (task?.status == TaskStatus.PAUSED) {
            startTask(taskId)
        }
    }

    /**
     * 删除任务
     */
    suspend fun deleteTask(taskId: String) {
        activeTasks[taskId]?.cancel()
        activeTasks.remove(taskId)

        val task = allTasks[taskId]
        task?.let {
            // 删除临时文件
            val tempDir = File(context.cacheDir, "task_${it.url}")
            if (tempDir.exists()) {
                tempDir.deleteRecursively()
            }

            // 删除目标文件（如果存在）
            val targetFile = File(it.targetDir, it.fileName)
            if (targetFile.exists()) {
                targetFile.delete()
            }
        }

        allTasks.remove(taskId)
        taskChunks.remove(taskId)
        log("🗑️ 删除任务: $taskId")
    }

    /**
     * 开始所有等待中的任务
     */
    fun startAll() {
        log("▶️ 开始所有任务")
        allTasks.values
            .filter { it.status == TaskStatus.PENDING || it.status == TaskStatus.PAUSED }
            .forEach { task ->
                if (activeTasks.size < maxConcurrentTasks) {
                    startTask(task.url)
                } else {
                    return@forEach
                }
            }
    }

    /**
     * 暂停所有任务
     */
    fun pauseAll() {
        log("⏸️ 暂停所有任务")
        activeTasks.values.forEach { it.cancel() }
        activeTasks.clear()
    }

    /**
     * 恢复所有已暂停的任务
     */
    fun resumeAllTask() {
        log("⏯️ 恢复所有任务")
        allTasks.entries
            .filter { it.value.status == TaskStatus.PAUSED }
            .forEach { (taskId, _) ->
                if (!activeTasks.containsKey(taskId)) {
                    startTask(taskId)
                }
            }
    }

    /**
     * 获取事件流
     */
    val events = eventChannel.receiveAsFlow()

    // === 私有方法 ===

    /**
     * 核心下载逻辑
     */
    private suspend fun downloadTask(task: DownloadTask) {
        log("📥 开始下载任务: ${task.fileName}")


        // 1. 获取文件信息
        if (task.totalBytes == 0L) {
            task.status = TaskStatus.PREPARING
            task.totalBytes = getContentLength(task.url)
            if (task.totalBytes <= 0) {
                throw IOException("无法获取文件大小")
            }
            log("📊 文件大小: ${formatBytes(task.totalBytes)}")
        }



        // 2. 准备临时目录
        val tempDir = File(context.cacheDir, "task_${task.url}")
        tempDir.mkdirs()

        // 3. 初始化分片
        val chunks = taskChunks.getOrPut(task.url) {
            createChunks(task.url, task.totalBytes, maxThreadsPerTask)
        }

        val chunkFiles = chunks.map { chunk ->
            File(tempDir, "chunk_${chunk.index}.tmp")
        }

        // 4. 并发下载所有分片
        coroutineScope {
            chunks.mapIndexed { index, chunk ->
                launch {
                    try {
                        downloadChunk(task, chunk, chunkFiles[index])
                    } catch (e: Exception) {
                        log("❌ 分片${chunk.index}下载失败: ${e.message}")
                        throw e
                    }
                }
            }.joinAll()
        }

        // 5. 合并文件
//        log("🔄 合并分片: ${task.fileName}")
        val tempFile = File(tempDir, "merged.tmp")
        mergeChunks(chunkFiles, tempFile)

        // 6. MD5校验
        val md5Match = if (task.MD5 != null) {
            val actualMD5 = calculateMD5(tempFile)
            val match = actualMD5 == task.MD5
            log("🔍 MD5校验: $match (期望:${task.MD5}, 实际:$actualMD5)")
            match
        } else {
            log("🔍 跳过MD5校验")
            true
        }

        // 7. 移动到目标目录
        val targetDir = File(task.targetDir).apply { mkdirs() }
        val targetFile = File(targetDir, task.fileName)

        if (md5Match) {
            if (tempFile.renameTo(targetFile)) {
                log("✅ 文件移动成功: ${targetFile.absolutePath}")
            } else {
                // 如果重命名失败，尝试复制
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
                log("📋 文件复制成功: ${targetFile.absolutePath}")
            }
        } else {
            logError(ErrorCode.HASH_VALIDATION_FAILED)
            log("❌ MD5校验失败，不移动文件")
        }

        // 8. 清理临时文件
        tempDir.deleteRecursively()

        // 9. 更新状态
        task.status = TaskStatus.COMPLETED
        eventChannel.send(
            DownloadEvent.TaskCompleted(
                url = task.url,
                file = targetFile,
                md5Match = md5Match
            )
        )

        succeedTasks[task.url] = task
        log("🎉 任务完成: ${task.fileName}， 当前完成 ${succeedTasks.size} / ${allTasks.size}")
//        getAllTaskStatusAndErrorCode()
        getSuccessTaskInfo()

    }

    /**
     * 下载单个分片
     */
    private suspend fun downloadChunk(task: DownloadTask, chunk: Chunk, chunkFile: File) {
        // 如果分片已完成，跳过
        if (chunk.isCompleted) {
            return
        }

        val startByte = chunk.startByte + chunk.downloadedBytes
        val request = Request.Builder()
            .url(task.url)
            .header("Range", "bytes=$startByte-${chunk.endByte}")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("分片${chunk.index}下载失败: HTTP ${response.code}")
            }

            response.body?.use { body ->
                val randomAccessFile = try {
                    RandomAccessFile(chunkFile, "rw")
                } catch (e: IOException) {
                    if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space") == true) {
                        logError(ErrorCode.NO_SPACE)
                    }
                    throw e
                }
                randomAccessFile.seek(chunk.downloadedBytes)

                val inputStream = body.byteStream()
                val buffer = ByteArray(8192)
                var bytesRead: Int

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    // 检查是否被取消
                    currentCoroutineContext().ensureActive()

                    randomAccessFile.write(buffer, 0, bytesRead)
                    chunk.downloadedBytes += bytesRead
                    task.downloadedBytes += bytesRead

                    // 发送进度更新（节流）
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastProgressUpdate >= 300) {
                        lastProgressUpdate = currentTime
                        eventChannel.trySend(
                            DownloadEvent.TaskProgress(
                                url = task.url,
                                progress = task.progress,
                                downloaded = task.downloadedBytes,
                                total = task.totalBytes
                            )
                        )
                    }
                }

                randomAccessFile.close()
                chunk.isCompleted = true
            }
        }
    }

    /**
     * 创建分片
     */
    private fun createChunks(taskId: String, totalSize: Long, count: Int): List<Chunk> {
        val chunkSize = totalSize / count
        return List(count) { index ->
            val start = index * chunkSize
            val end = if (index == count - 1) totalSize - 1 else start + chunkSize - 1
            Chunk(taskId, index, start, end)
        }
    }

    /**
     * 合并分片
     */
    private suspend fun mergeChunks(chunkFiles: List<File>, outputFile: File) {
        withContext(Dispatchers.IO) {
            val output = RandomAccessFile(outputFile, "rw")

            chunkFiles.sortedBy { it.name }.forEach { chunkFile ->
                if (chunkFile.exists()) {
                    chunkFile.inputStream().use { input ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int

                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                        }
                    }
                }
            }

            output.close()
        }
    }

    /**
     * 计算MD5
     */
    private fun calculateMD5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 获取文件大小
     */
    private suspend fun getContentLength(url: String): Long {
        return withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).head().build()
            client.newCall(request).execute().use { response ->
                response.header("Content-Length")?.toLongOrNull() ?: 0L
            }
        }
    }

    /**
     * 开始下一个等待的任务
     */
    private fun startNextPendingTask() {
        allTasks.values
            .filter { it.status == TaskStatus.PENDING }
            .firstOrNull()
            ?.let { startTask(it.url) }
    }

    /**
     * 获取默认下载目录
     */
    private fun getDefaultDownloadDir(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
        } else {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
        }
    }

    /**
     * 格式化字节显示
     */
    private fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 * 1024 -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024 -> String.format("%.2f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    /**
     * 日志记录
     */
    private fun log(message: String) {
        Log.d("DownloadManager", message)
//        scope.launch {
//            eventChannel.trySend(DownloadEvent.LogMessage(message))
//        }
    }

    private var lastProgressUpdate = 0L

    /**
     * 清理资源
     */
    fun cleanup() {
        pauseAll()
        scope.cancel()
        eventChannel.close()
        stopStatisticsTimer()
    }
}
