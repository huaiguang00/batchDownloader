package com.example.batchdownloader.util


import java.util.*

class TestFileGenerator {

    // 测试文件URL池（各种大小的测试文件）
    private val testUrls = listOf(
        // 小文件（适合快速测试）
        "http://ipv4.download.thinkbroadband.com/5MB.zip",
        "http://cachefly.cachefly.net/1mb.test",
        "https://proof.ovh.net/files/1Mb.dat",

        // 中等文件
        "http://ipv4.download.thinkbroadband.com/10MB.zip",
//        "http://speedtest.ftp.otenet.gr/files/test10Mb.db", 这个文件下不了
        "http://212.183.159.230/10MB.zip",

        // 大文件（真实测试）
        "http://ipv4.download.thinkbroadband.com/20MB.zip",
        "http://212.183.159.230/20MB.zip",
        "http://ipv4.download.thinkbroadband.com/50MB.zip",

        // 各种文件类型
        "https://www.w3.org/WAI/ER/tests/xhtml/testfiles/resources/pdf/dummy.pdf",
//        "https://sample-videos.com/img/Sample-jpg-image-1mb.jpg", 这个耶不行
//        "https://sample-videos.com/video123/mp4/720/big_buck_bunny_720p_1mb.mp4"  // 不行
    )

    // 文件名前缀
    private val fileTypes = listOf(
        "document", "image", "video", "archive", "software",
        "ebook", "music", "database", "backup", "log"
    )

    private val fileExtensions = listOf(
        "zip", "pdf", "jpg", "mp4", "mp3", "db", "log", "txt", "exe", "apk"
    )

    /**
     * 生成测试任务列表
     */
    fun generateTestTasks(count: Int): List<Pair<String, String>> {
        val tasks = mutableListOf<Pair<String, String>>()
        val random = Random()

        repeat(count) { index ->
            // 随机选择一个URL
            val url = testUrls[random.nextInt(testUrls.size)]

            // 生成唯一的文件名
            val fileType = fileTypes[random.nextInt(fileTypes.size)]
            val extension = fileExtensions[random.nextInt(fileExtensions.size)]
            val timestamp = System.currentTimeMillis()
            val randomId = (1000 + random.nextInt(9000)).toString()

            val fileName = "${fileType}_${timestamp}_${randomId}_${index}.$extension"

            tasks.add(Pair(url, fileName))

            // 每生成100个任务稍微休息一下，避免UI卡顿
            if (index % 100 == 0) {
                Thread.sleep(10)
            }
        }

        return tasks
    }

    /**
     * 获取随机测试URL
     */
    fun getRandomTestUrl(): String {
        return testUrls[Random().nextInt(testUrls.size)]
    }

    /**
     * 生成特定大小的测试任务
     */
    fun generateTasksBySize(count: Int, targetSizeMB: Int): List<Pair<String, String>> {
        // 根据目标大小选择最接近的URL
        val sizeCategories = mapOf(
            1 to listOf(
                "http://cachefly.cachefly.net/1mb.test",
                "https://proof.ovh.net/files/1Mb.dat"
            ),
            5 to listOf("http://ipv4.download.thinkbroadband.com/5MB.zip"),
            10 to listOf(
                "http://ipv4.download.thinkbroadband.com/10MB.zip",
                "http://speedtest.ftp.otenet.gr/files/test10Mb.db"
            ),
            20 to listOf("http://ipv4.download.thinkbroadband.com/20MB.zip"),
            50 to listOf("http://ipv4.download.thinkbroadband.com/50MB.zip"),
            100 to listOf("http://ipv4.download.thinkbroadband.com/100MB.zip")
        )

        // 找到最接近的尺寸
        val closestSize = sizeCategories.keys.minByOrNull {
            kotlin.math.abs(it - targetSizeMB)
        } ?: 5

        val urlPool = sizeCategories[closestSize] ?: testUrls
        val random = Random()

        return List(count) { index ->
            val url = urlPool[random.nextInt(urlPool.size)]
            val fileName = "test_${targetSizeMB}MB_${System.currentTimeMillis()}_$index.zip"
            Pair(url, fileName)
        }
    }

    /**
     * 生成混合大小的测试任务（模拟真实场景）
     */
    fun generateMixedTasks(count: Int): List<Pair<String, String>> {
        val tasks = mutableListOf<Pair<String, String>>()
        val random = Random()

        // 大小分布：70%小文件，20%中文件，10%大文件
        repeat(count) { index ->
            val rand = random.nextFloat()
            val url = when {
                rand < 0.7 -> {  // 小文件（1-5MB）
                    testUrls.filter { it.contains("1mb", ignoreCase = true) ||
                            it.contains("5MB", ignoreCase = true) }
                        .random()
                }
                rand < 0.9 -> {  // 中文件（10-20MB）
                    testUrls.filter { it.contains("10MB", ignoreCase = true) ||
                            it.contains("20MB", ignoreCase = true) }
                        .random()
                }
                else -> {  // 大文件（50MB+）
                    testUrls.filter { it.contains("50MB", ignoreCase = true) }
                        .random()
                }
            }

            val sizeLabel = when {
                rand < 0.7 -> "small"
                rand < 0.9 -> "medium"
                else -> "large"
            }

            val fileName = "${sizeLabel}_file_${System.currentTimeMillis()}_$index.zip"
            tasks.add(Pair(url, fileName))
        }

        return tasks
    }
}