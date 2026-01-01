package com.example.batchdownloader

import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle

import android.widget.Button

import android.widget.TextView
import android.view.View
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

import androidx.lifecycle.lifecycleScope
import androidx.core.widget.NestedScrollView


class MainActivity : AppCompatActivity() {

    private lateinit var downloadManager: MultiThreadDownloadManager
    private lateinit var btnStartDownload: Button
    private lateinit var btnCancelAll: Button
    private lateinit var btnPauseAll: Button
    private lateinit var btnResumeAll: Button
    private lateinit var btnGetStatus: Button
    private lateinit var btnGetSuccessCount: Button
    private lateinit var btnGetSuccessOriginName: Button
    private lateinit var btnGetFailTask: Button
    private lateinit var logView: TextView
    private lateinit var tvDownloadCount: TextView
    private lateinit var logScroll: NestedScrollView




    private val testUrls = List(4) { index ->
        // 使用不同大小的测试文件
        when (index % 4) {
            0 -> "http://ipv4.download.thinkbroadband.com/5MB.zip"
            1 -> "http://ipv4.download.thinkbroadband.com/10MB.zip"
            3 -> "https://proof.ovh.net/files/10Mb.dat"
            else -> "https://dldir1v6.qq.com/qqfile/qq/QQNT/Linux/QQ_3.2.22_251203_amd64_01.deb"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        setupDownloadManager()
        setupListeners()
        startUpdateTimer()
    }

    private fun initViews() {
        btnStartDownload = findViewById(R.id.btnAddBatch)
        btnCancelAll = findViewById(R.id.btnCancelAll)
        btnPauseAll = findViewById(R.id.btnPauseAll)
        btnResumeAll = findViewById(R.id.btnClearAll)
        btnGetStatus = findViewById(R.id.btnGetStatus)
        btnGetSuccessCount = findViewById(R.id.btnGetSuccessCount)
        btnGetSuccessOriginName = findViewById(R.id.btnGetSuccessOriginName)
        btnGetFailTask = findViewById(R.id.btnGetFailTask)

        logView = findViewById(R.id.logView)
        tvDownloadCount = findViewById(R.id.tvDownloadCount)
        logScroll = findViewById(R.id.logScroll)

    }

    private fun setupDownloadManager() {
        downloadManager = MultiThreadDownloadManager(this)

        // 监听下载事件
        lifecycleScope.launch {
            downloadManager.events.collectLatest { event ->
                handleDownloadEvent(event)
            }
        }


    }

    private fun setupListeners() {
        // 开始下载
        btnStartDownload.setOnClickListener {
            val fileName = "downloadURL.json"
            val jsonString = this.assets.open(fileName).bufferedReader().use { it.readText() }
            downloadManager.addBatchTasks(jsonString)
            for (i in 0 until 100) {
                addLog("✅ 添加 ${testUrls.size}个测试任务")
            }
            addLog("✅ 添加 ${testUrls.size}个测试任务")
        }

        // 取消所有任务
        btnCancelAll.setOnClickListener {
            downloadManager.cancelAllDownload()
            addLog("▶️ 取消所有任务")
        }

        // 暂停所有任务
        btnPauseAll.setOnClickListener {
            downloadManager.pauseAll()
            addLog("⏸️ 暂停所有任务")
        }

        btnResumeAll.setOnClickListener {
            downloadManager.resumeAllTask()
            addLog("恢复所有任务下载")
        }

        btnGetStatus.setOnClickListener {
            val statusJson = downloadManager.getAllTaskStatusAndErrorCode()
            addLog(statusJson)
        }

        btnGetSuccessCount.setOnClickListener {
            val info = downloadManager.getSuccessTaskInfo()
            addLog(info)
        }

        btnGetSuccessOriginName.setOnClickListener {
            val names = downloadManager.getSuccessTaskOriginName()
            addLog(names)
        }

        btnGetFailTask.setOnClickListener {
//            val fails = downloadManager.getFailedTaskInfo()
//            addLog(fails)
        }

        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            logView.text = ""
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }

        tvDownloadCount.setOnClickListener {
            val completed = downloadManager.completedTaskCount
            val total = downloadManager.totalTaskCount
            addLog("当前统计：已下载 $completed/$total")
        }
    }

    private fun handleDownloadEvent(event: MultiThreadDownloadManager.DownloadEvent) {
        when (event) {
            is MultiThreadDownloadManager.DownloadEvent.LogMessage -> {
                addLog(event.message)
            }
            is MultiThreadDownloadManager.DownloadEvent.TaskCompleted -> {
                addLog("✅ ${event.file.name} 下载完成" +
                        if (event.md5Match) "" else " (MD5不匹配)")
            }
            is MultiThreadDownloadManager.DownloadEvent.TaskFailed -> {
                addLog("❌ 任务失败: ${event.error}")
            }
            else -> {}
        }
    }


    private fun addLog(message: String) {
        runOnUiThread {
            logView.append("$message\n")
            // 自动滚动到底部
            logScroll.post {
                logScroll.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    private fun startUpdateTimer() {
        lifecycleScope.launch {
            while (isActive) {
                val completed = downloadManager.completedTaskCount
                val total = downloadManager.totalTaskCount
                tvDownloadCount.text = "已下载 $completed/$total"

                delay(1000)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        downloadManager.cleanup()
    }
}
