package com.example.batchdownloader.core


import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import okhttp3.*
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

class SimpleDownloadManager(private val context: Context) {

    // === 配置参数 ===
    private val maxConcurrentTasks = 3      // 同时最多3个任务下载
    private val maxThreadsPerTask = 3       // 每个任务最多3个线程
    private val taskSemaphore = Semaphore(maxConcurrentTasks)

    // === 核心组件 ===
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activeTasks = ConcurrentHashMap<String, Job>()

    // === 状态和事件 ===
    sealed class DownloadEvent {
        data class TaskAdded(val task: DownloadTask) : DownloadEvent()
        data class TaskStarted(val taskId: String) : DownloadEvent()
        data class TaskProgress(val taskId: String, val progress: Int, val downloaded: Long, val total: Long) : DownloadEvent()
        data class TaskPaused(val taskId: String) : DownloadEvent()
        data class TaskCompleted(val taskId: String, val file: File, val md5Match: Boolean) : DownloadEvent()
        data class TaskFailed(val taskId: String, val error: String) : DownloadEvent()
    }

    private val eventChannel = Channel<DownloadEvent>(Channel.UNLIMITED)
    val events: Flow<DownloadEvent> = eventChannel.receiveAsFlow()

    // === 公共API ===

    /**
     * 添加下载任务
     */
    fun addTask(
        url: String,
        fileName: String,
        expectedMD5: String? = null,
        targetDir: String = getDefaultDownloadDir()
    ): String {
        val taskId = UUID.randomUUID().toString()
        val task = DownloadTask(
            id = taskId,
            url = url,
            fileName = fileName,
            expectedMD5 = expectedMD5,
            targetDir = targetDir
        )

        // 存储到内存（简化版，无持久化）
        tasks[taskId] = task

        // 发送事件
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
     * 开始/恢复下载
     */
    fun startTask(taskId: String) {
        val task = tasks[taskId] ?: return

        // 如果已经在下载，忽略
        if (activeTasks.containsKey(taskId)) return

        val job = scope.launch {
            try {
                taskSemaphore.acquire()
                activeTasks[taskId] = this.coroutineContext.job

                // 更新状态
                task.status = DownloadTask.Status.DOWNLOADING
                eventChannel.send(DownloadEvent.TaskStarted(taskId))

                // 执行下载
                downloadTask(task)

            } catch (e: CancellationException) {
                // 暂停
                task.status = DownloadTask.Status.PAUSED
                eventChannel.send(DownloadEvent.TaskPaused(taskId))

            } catch (e: Exception) {
                // 失败
                task.status = DownloadTask.Status.FAILED
                eventChannel.send(DownloadEvent.TaskFailed(taskId, e.message ?: "未知错误"))

            } finally {
                activeTasks.remove(taskId)
                taskSemaphore.release()

                // 尝试开始下一个任务
                startNextPendingTask()
            }
        }
    }

    /**
     * 暂停下载
     */
    fun pauseTask(taskId: String) {
        activeTasks[taskId]?.cancel()
    }

    /**
     * 获取所有任务
     */
    fun getAllTasks(): List<DownloadTask> = tasks.values.toList()

    /**
     * 获取特定任务
     */
    fun getTask(taskId: String): DownloadTask? = tasks[taskId]

    /**
     * 删除任务（包括文件）
     */
    suspend fun deleteTask(taskId: String) {
        activeTasks[taskId]?.cancel()
        activeTasks.remove(taskId)

        val task = tasks[taskId]
        task?.let {
            // 删除临时文件
            File(context.cacheDir, it.id).delete()
            // 删除目标文件（如果存在）
            File(it.targetDir, it.fileName).delete()
        }

        tasks.remove(taskId)
    }

    /**
     * 开始所有等待中的任务
     */
    fun startAll() {
        tasks.values
            .filter { it.status == DownloadTask.Status.PENDING || it.status == DownloadTask.Status.PAUSED }
            .forEach { task ->
                if (activeTasks.size < maxConcurrentTasks) {
                    startTask(task.id)
                } else {
                    return@forEach
                }
            }
    }

    /**
     * 暂停所有任务
     */
    fun pauseAll() {
        activeTasks.values.forEach { it.cancel() }
        activeTasks.clear()
    }

    /**
     * 清理所有已完成的任务
     */
    fun clearCompleted() {
        tasks.values
            .filter { it.status == DownloadTask.Status.COMPLETED }
            .map { it.id }
            .forEach { tasks.remove(it) }
    }

    // === 私有方法 ===

    private val tasks = ConcurrentHashMap<String, DownloadTask>()

    /**
     * 核心下载逻辑
     */
    private suspend fun downloadTask(task: DownloadTask) {
        // 1. 获取文件信息
        if (task.totalSize == 0L) {
            task.totalSize = getContentLength(task.url)
        }

        // 2. 准备临时文件
        val tempFile = File(context.cacheDir, task.id)
        val tempDir = File(context.cacheDir, "${task.id}_chunks")
        tempDir.mkdirs()

        // 3. 分片下载
        val chunks = createChunks(task.totalSize, maxThreadsPerTask)
        val chunkFiles = chunks.map { chunk ->
            File(tempDir, "chunk_${chunk.index}")
        }

        // 并发下载所有分片
        coroutineScope {
            chunks.mapIndexed { index, chunk ->
                launch {
                    downloadChunk(task, chunk, chunkFiles[index])
                }
            }.joinAll()
        }

        // 4. 合并文件
        mergeChunks(chunkFiles, tempFile)

        // 5. MD5校验
        val md5Match = if (task.expectedMD5 != null) {
            val actualMD5 = calculateMD5(tempFile)
            actualMD5 == task.expectedMD5
        } else true

        // 6. 移动到目标目录
        if (md5Match) {
            val targetDir = File(task.targetDir).apply { mkdirs() }
            val targetFile = File(targetDir, task.fileName)
            tempFile.renameTo(targetFile)
        }

        // 7. 清理临时文件
        tempDir.deleteRecursively()

        // 8. 更新状态
        task.status = DownloadTask.Status.COMPLETED
        eventChannel.send(
            DownloadEvent.TaskCompleted(
                taskId = task.id,
                file = File(task.targetDir, task.fileName),
                md5Match = md5Match
            )
        )
    }

    /**
     * 下载单个分片
     */
    private suspend fun downloadChunk(task: DownloadTask, chunk: Chunk, chunkFile: File) {
        val startByte = chunk.start + chunk.downloaded
        val request = Request.Builder()
            .url(task.url)
            .header("Range", "bytes=$startByte-${chunk.end}")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw Exception("HTTP ${response.code}")
            }

            response.body?.use { body ->
                val randomAccessFile = RandomAccessFile(chunkFile, "rw")
                randomAccessFile.seek(chunk.downloaded)

                val inputStream = body.byteStream()
                val buffer = ByteArray(8192)
                var bytesRead: Int

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    // 检查是否被取消（暂停）
                    currentCoroutineContext().ensureActive()

                    randomAccessFile.write(buffer, 0, bytesRead)
                    chunk.downloaded += bytesRead
                    task.downloaded += bytesRead

                    // 发送进度更新（节流）
                    if (System.currentTimeMillis() - task.lastProgressTime > 300) {
                        task.lastProgressTime = System.currentTimeMillis()
                        val progress = if (task.totalSize > 0) {
                            (task.downloaded * 100 / task.totalSize).toInt()
                        } else 0

                        eventChannel.trySend(
                            DownloadEvent.TaskProgress(
                                taskId = task.id,
                                progress = progress,
                                downloaded = task.downloaded,
                                total = task.totalSize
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
    private fun createChunks(totalSize: Long, threadCount: Int): List<Chunk> {
        if (totalSize <= 0) {
            // 文件大小未知，创建单个分片
            return listOf(Chunk(0, 0, Long.MAX_VALUE))
        }

        val chunkSize = totalSize / threadCount
        return List(threadCount) { index ->
            val start = index * chunkSize
            val end = if (index == threadCount - 1) totalSize - 1 else start + chunkSize - 1
            Chunk(index, start, end)
        }
    }

    /**
     * 合并分片
     */
    private suspend fun mergeChunks(chunkFiles: List<File>, outputFile: File) {
        withContext(Dispatchers.IO) {
            val output = RandomAccessFile(outputFile, "rw")

            chunkFiles.forEach { chunkFile ->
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
        tasks.values
            .filter { it.status == DownloadTask.Status.PENDING }
            .firstOrNull()
            ?.let { startTask(it.id) }
    }

    /**
     * 获取默认下载目录
     */
    private fun getDefaultDownloadDir(): String {
        return context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
    }

    /**
     * 分片数据类
     */
    private data class Chunk(
        val index: Int,
        val start: Long,
        val end: Long,
        var downloaded: Long = 0,
        var isCompleted: Boolean = false
    )

    /**
     * 清理资源
     */
    fun cleanup() {
        scope.cancel()
        eventChannel.close()
    }
}