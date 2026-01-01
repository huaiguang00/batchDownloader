package com.example.batchdownloader

import android.content.Context
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.*
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * 第三阶段：支持多线程下载的下载器
 */
class MultiThreadDownloader(private val context: Context) {

    // 状态枚举
    enum class DownloadState {
        IDLE, PREPARING, DOWNLOADING, MERGING, COMPLETED, PAUSED, FAILED
    }

    // 状态流
    private val _downloadState = MutableStateFlow(DownloadState.IDLE)
    val downloadState: StateFlow<DownloadState> = _downloadState

    // 分片信息
    data class Chunk(
        val index: Int,
        val startByte: Long,
        val endByte: Long,
        var downloadedBytes: Long = 0,
        var isCompleted: Boolean = false
    )

    // 下载信息
    private var currentJob: Job? = null
    private var downloadUrl: String = ""
    private var outputFile: File? = null
    private var totalBytes: Long = 0
    private var downloadedBytes: Long = 0
    private var chunks: List<Chunk> = emptyList()

    // 配置
    private val threadCount = 3  // 下载线程数
    private val client = OkHttpClient.Builder().build()

    /**
     * 开始下载
     */
    fun startDownload(url: String, fileName: String) {
        // 取消之前的任务
        currentJob?.cancel()

        downloadUrl = url
        outputFile = getAccessibleDirectory(fileName)

        currentJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                _downloadState.value = DownloadState.PREPARING
                downloadWithMultipleThreads(url, outputFile!!)
            } catch (e: CancellationException) {
                _downloadState.value = DownloadState.PAUSED
                saveChunksProgress()  // 暂停时保存进度
            } catch (e: Exception) {
                _downloadState.value = DownloadState.FAILED
                e.printStackTrace()
            }
        }
    }

    /**
     * 多线程下载核心方法
     */
    private suspend fun downloadWithMultipleThreads(url: String, file: File) {
        // 1. 获取文件信息
        if (totalBytes == 0L) {
            totalBytes = getContentLength(url)
            if (totalBytes <= 0) {
                throw IllegalArgumentException("无法获取文件大小")
            }
        }

        // 2. 初始化分片
        if (chunks.isEmpty()) {
            chunks = createChunks(totalBytes, threadCount)
            loadChunksProgress(file)  // 加载已有的进度
        }

        // 3. 准备临时文件
        val tempDir = File(context.cacheDir, "download_chunks")
        tempDir.mkdirs()

        // 4. 创建分片文件
        val chunkFiles = chunks.map { chunk ->
            File(tempDir, "chunk_${chunk.index}.tmp")
        }

        _downloadState.value = DownloadState.DOWNLOADING

        // 5. 并发下载所有分片 - 使用 coroutineScope
        coroutineScope {  // 添加这行，创建一个新的协程作用域
            val chunkJobs = chunks.mapIndexed { index, chunk ->
                launch { downloadChunk(url, chunk, chunkFiles[index]) }
            }

            // 等待所有分片完成
            chunkJobs.joinAll()
        }


        // 6. 合并分片
        _downloadState.value = DownloadState.MERGING
        mergeChunks(chunkFiles, file)

        // 7. 清理临时文件
        chunkFiles.forEach { it.delete() }
        tempDir.delete()

        // 8. 验证文件（可选）
        // val isValid = verifyFile(file, expectedMd5)

        _downloadState.value = DownloadState.COMPLETED
    }

    /**
     * 下载单个分片
     */
    private suspend fun downloadChunk(url: String, chunk: Chunk, chunkFile: File) {
        // 如果分片已完成，跳过
        if (chunk.isCompleted) {
            return
        }

        // 创建支持Range的请求
        val startByte = chunk.startByte + chunk.downloadedBytes
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=$startByte-${chunk.endByte}")
            .build()

        // 执行请求
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("分片${chunk.index}下载失败: HTTP ${response.code}")
            }

            response.body?.use { body ->
                // 创建或打开分片文件（支持续传）
                val randomAccessFile = RandomAccessFile(chunkFile, "rw")
                randomAccessFile.seek(chunk.downloadedBytes)

                val inputStream = body.byteStream()
                val buffer = ByteArray(8192)
                var bytesRead: Int

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    // 检查是否暂停
                    if (_downloadState.value == DownloadState.PAUSED) {
                        randomAccessFile.close()
                        saveChunkProgress(chunk, chunkFile)
                        return@use
                    }

                    // 写入分片文件
                    randomAccessFile.write(buffer, 0, bytesRead)
                    chunk.downloadedBytes += bytesRead

                    // 更新总进度
                    withContext(Dispatchers.Main) {
                        downloadedBytes += bytesRead
                    }
                }

                randomAccessFile.close()
                chunk.isCompleted = true
                saveChunkProgress(chunk, chunkFile)
            }
        }
    }

    /**
     * 创建分片
     */
    private fun createChunks(totalSize: Long, count: Int): List<Chunk> {
        val chunkSize = totalSize / count
        val chunks = mutableListOf<Chunk>()

        for (i in 0 until count) {
            val start = i * chunkSize
            val end = if (i == count - 1) totalSize - 1 else start + chunkSize - 1

            chunks.add(Chunk(
                index = i,
                startByte = start,
                endByte = end
            ))
        }

        return chunks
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
     * 保存分片进度
     */
    private fun saveChunkProgress(chunk: Chunk, chunkFile: File) {
        // 这里可以保存到SharedPreferences或数据库
        // 简化版：只更新内存状态
        println("分片${chunk.index}进度: ${chunk.downloadedBytes}/${chunk.endByte - chunk.startByte + 1}")
    }

    /**
     * 加载分片进度
     */
    private fun loadChunksProgress(file: File) {
        // 这里可以从存储加载之前的进度
        // 简化版：如果文件已存在，计算每个分片的进度
        if (file.exists()) {
            val fileSize = file.length()
            chunks.forEach { chunk ->
                if (fileSize > chunk.startByte) {
                    val downloaded = minOf(
                        fileSize - chunk.startByte,
                        chunk.endByte - chunk.startByte + 1
                    )
                    chunk.downloadedBytes = downloaded
                    chunk.isCompleted = downloaded >= (chunk.endByte - chunk.startByte + 1)
                }
            }
            downloadedBytes = chunks.sumOf { it.downloadedBytes }
        }
    }

    /**
     * 保存所有分片进度（暂停时调用）
     */
    private fun saveChunksProgress() {
        // 这里可以保存到持久化存储
        println("保存分片进度，总进度: $downloadedBytes/$totalBytes")
    }

    /**
     * 暂停下载
     */
    fun pauseDownload() {
        _downloadState.value = DownloadState.PAUSED
        currentJob?.cancel()
    }

    /**
     * 恢复下载
     */
    fun resumeDownload() {
        if (_downloadState.value == DownloadState.PAUSED && outputFile != null) {
            startDownload(downloadUrl, outputFile!!.name)
        }
    }

    /**
     * 获取文件大小
     */
    private suspend fun getContentLength(url: String): Long = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).head().build()
        client.newCall(request).execute().use { response ->
            response.header("Content-Length")?.toLongOrNull() ?: -1L
        }
    }

    /**
     * 获取可访问的目录
     */
    private fun getAccessibleDirectory(fileName: String): File {
        val outputDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getExternalFilesDir(null) ?: context.filesDir
        } else {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }

        outputDir?.mkdirs()
        return File(outputDir, fileName)
    }

    /**
     * 获取下载进度
     */
    fun getDownloadProgress(): Triple<Long, Long, Int> {
        val progress = if (totalBytes > 0) {
            (downloadedBytes * 100 / totalBytes).toInt()
        } else 0
        return Triple(downloadedBytes, totalBytes, progress)
    }

    /**
     * 获取分片详细信息
     */
    fun getChunksInfo(): List<String> {
        return chunks.map { chunk ->
            "分片${chunk.index}: ${chunk.downloadedBytes}/${chunk.endByte - chunk.startByte + 1} " +
                    "(${if (chunk.isCompleted) "✅" else "⏳"})"
        }
    }

    /**
     * 重置下载器
     */
    fun reset() {
        currentJob?.cancel()
        _downloadState.value = DownloadState.IDLE
        downloadedBytes = 0
        totalBytes = 0
        chunks = emptyList()
        outputFile = null
    }
}