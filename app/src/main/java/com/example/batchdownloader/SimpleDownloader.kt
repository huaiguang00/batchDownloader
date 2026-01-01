package com.example.batchdownloader
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 第一阶段：最简单的下载器
 * 功能：只能下载单个文件，不能暂停
 */
class SimpleDownloader(private val context: Context) {

    // 创建 OkHttpClient 实例（HTTP客户端）
    private val client = OkHttpClient.Builder().build()

    /**
     * 下载文件的核心方法
     * @param url 文件的网络地址
     * @param fileName 保存到本地的文件名
     * @param onProgress 进度回调（可选）
     */
    suspend fun downloadFile(
        url: String,
        fileName: String,
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null
    ): File = withContext(Dispatchers.IO) {  // 在IO线程执行网络操作

        // 1. 创建下载请求
        val request = Request.Builder()
            .url(url)
            .get()  // GET请求
            .build()

        // 2. 执行请求并获取响应
        val response = client.newCall(request).execute()

        // 3. 检查响应是否成功
        if (!response.isSuccessful) {
            throw Exception("下载失败: HTTP ${response.code}")
        }

        // 4. 获取文件总大小
        val contentLength = response.body?.contentLength() ?: -1L



        // adb 可以访问的路径
        val outputDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+：使用外部存储的应用专属目录
            context.getExternalFilesDir(null) ?: context.filesDir
        } else {
            // Android 9-：直接到 Download 目录
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }

        // 确保目录存在
        outputDir?.mkdirs()

        val outputFile = File(outputDir, fileName)


        // 6. 获取响应体（文件数据流）
        response.body?.use { body ->
            // 创建输入流（从网络读取数据）
            val inputStream = body.byteStream()
            // 创建输出流（写入本地文件）
            val outputStream = FileOutputStream(outputFile)

            // 7. 缓冲区（每次读取8KB）
            val buffer = ByteArray(8192)
            var bytesRead: Int
            var totalBytesRead = 0L

            // 8. 循环读取数据
            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                // 写入到本地文件
                outputStream.write(buffer, 0, bytesRead)
                totalBytesRead += bytesRead

                // 回调进度（在主线程）
                onProgress?.let {
                    withContext(Dispatchers.Main) {
                        it(totalBytesRead, contentLength)
                    }
                }
            }

            // 9. 关闭流
            outputStream.close()
            inputStream.close()
        }

        // 10. 返回下载好的文件
        return@withContext outputFile
    }
}