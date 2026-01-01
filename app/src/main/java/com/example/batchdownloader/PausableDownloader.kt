package com.example.batchdownloader

import android.content.Context
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.*
import java.io.File
import java.io.RandomAccessFile

/**
 * 第二阶段：支持暂停/恢复的下载器
 */
class PausableDownloader(private val context: Context) {

    // 状态枚举
    enum class DownloadState {
        IDLE, DOWNLOADING, PAUSED, COMPLETED, FAILED
    }

    // 使用 StateFlow 监听状态变化
    private val _downloadState = MutableStateFlow(DownloadState.IDLE)
    val downloadState: StateFlow<DownloadState> = _downloadState

    // 当前下载信息
    private var currentJob: Job? = null
    private var downloadedBytes: Long = 0
    private var totalBytes: Long = 0
    private var outputFile: File? = null
    private var downloadUrl: String = ""

    // HTTP客户端（需要支持 Range 请求）
    private val client = OkHttpClient.Builder().build()

    /**
     * 开始或恢复下载
     */
    fun startDownload(url: String, fileName: String) {
        // 取消之前的任务
        currentJob?.cancel()

        downloadUrl = url


        // 原来是
        outputFile = getAccessibleDirectory(fileName)

        val filePath = outputFile!!.absolutePath;


        println("📁 完整路径: $filePath")
        currentJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                _downloadState.value = DownloadState.DOWNLOADING
                downloadWithPauseSupport(url, outputFile!!)
            } catch (e: CancellationException) {
                // 任务被取消（暂停）
                _downloadState.value = DownloadState.PAUSED
            } catch (e: Exception) {
                _downloadState.value = DownloadState.FAILED
                e.printStackTrace()
            }
        }
    }


    private fun getAccessibleDirectory(fileName: String): File {
        val outputDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+：使用外部存储的应用专属目录
            context.getExternalFilesDir(null) ?: context.filesDir
        } else {
            // Android 9-：直接到 Download 目录
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }

        // 确保目录存在
        outputDir?.mkdirs()
        return File(outputDir, fileName)
    }
    /**
     * 核心下载方法（支持暂停）
     */
    private suspend fun downloadWithPauseSupport(url: String, file: File) {
        // 1. 获取文件总大小
        if (totalBytes == 0L) {
            totalBytes = getContentLength(url)
        }

        // 2. 创建或打开文件（支持追加写入）
        val randomAccessFile = RandomAccessFile(file, "rw")

        // 3. 如果文件已存在，从上次位置继续下载
        if (file.exists()) {
            downloadedBytes = file.length()
            randomAccessFile.seek(downloadedBytes)

            // 添加日志，确认文件位置
            println("恢复下载，文件路径: ${file.absolutePath}")
            println("文件大小: ${file.length()} 字节，从 $downloadedBytes 字节处继续")
        } else {
            println("开始新下载，文件路径: ${file.absolutePath}")
        }




        // 4. 创建支持断点续传的请求
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=$downloadedBytes-")  // 关键：告诉服务器从哪个字节开始
            .build()

        // 5. 执行请求
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw Exception("请求失败: ${response.code}")
            }

            // 6. 读取数据流
            response.body?.use { body ->
                val inputStream = body.byteStream()
                val buffer = ByteArray(8192)
                var bytesRead: Int

                // 7. 循环读取（支持暂停检查）
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    // 检查是否被暂停
                    if (_downloadState.value == DownloadState.PAUSED) {
                        randomAccessFile.close()
                        return@use  // 退出下载
                    }

                    // 写入文件
                    randomAccessFile.write(buffer, 0, bytesRead)
                    downloadedBytes += bytesRead

                    // 计算进度
                    val progress = if (totalBytes > 0) {
                        (downloadedBytes * 100 / totalBytes).toInt()
                    } else 0

                    // 更新进度（限制频率）
                    updateProgress(downloadedBytes, totalBytes, progress)
                }

                // 8. 下载完成
                randomAccessFile.close()
                _downloadState.value = DownloadState.COMPLETED
            }
        }
    }

    /**
     * 暂停下载
     */
    fun pauseDownload() {
        _downloadState.value = DownloadState.PAUSED
        currentJob?.cancel()  // 取消协程，触发 CancellationException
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
     * 获取文件总大小
     */
    private suspend fun getContentLength(url: String): Long = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).head().build()
        client.newCall(request).execute().use { response ->
            response.header("Content-Length")?.toLongOrNull() ?: -1L
        }
    }

    /**
     * 更新进度（添加节流控制）
     */
    private var lastUpdateTime = 0L
    private suspend fun updateProgress(downloaded: Long, total: Long, progress: Int) {
        val currentTime = System.currentTimeMillis()
        // 每100毫秒更新一次（防止UI卡顿）
        if (currentTime - lastUpdateTime >= 100) {
            lastUpdateTime = currentTime
            // 这里可以发送进度更新事件
            println("进度: $progress% ($downloaded/$total bytes)")
        }
    }

    /**
     * 获取当前下载信息
     */
    fun getDownloadInfo(): Triple<Long, Long, Int> {
        val progress = if (totalBytes > 0) {
            (downloadedBytes * 100 / totalBytes).toInt()
        } else 0
        return Triple(downloadedBytes, totalBytes, progress)
    }

    /**
     * 重置下载器
     */
    fun reset() {
        currentJob?.cancel()
        _downloadState.value = DownloadState.IDLE
        downloadedBytes = 0
        totalBytes = 0
        outputFile = null
    }

}