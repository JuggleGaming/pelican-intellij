package com.jugglegaming.pelican.api

data class ServerInfo(
    val uuid: String,
    val identifier: String,
    val name: String,
    val node: String?,
)

data class RemoteFile(
    val name: String,
    val isFile: Boolean,
    val isSymlink: Boolean,
    val size: Long,
)

data class WebsocketCredentials(val token: String, val socketUrl: String)

data class ExchangeResult(
    val apiKey: String,
    val identifier: String,
    val username: String,
)

data class ServerStats(
    val state: String,
    val cpuPercent: Double,
    val memoryBytes: Long,
    val memoryLimitBytes: Long,
)

class PelicanApiException(val status: Int, message: String) : Exception(message)

object RemotePaths {
    fun normalize(path: String?): String {
        val parts = ArrayDeque<String>()
        for (part in (path ?: "").replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(part)
            }
        }
        return "/" + parts.joinToString("/")
    }

    fun name(path: String): String = normalize(path).substringAfterLast('/')

    fun join(dir: String, name: String): String = normalize("$dir/$name")
}
