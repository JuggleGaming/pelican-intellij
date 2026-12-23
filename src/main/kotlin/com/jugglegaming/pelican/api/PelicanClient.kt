package com.jugglegaming.pelican.api

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

class PelicanClient(panelUrl: String, private val apiKey: String) {
    val panelUrl: String = normalizePanelUrl(panelUrl)

    fun username(): String = attributes(get("/api/client/account")).str("username") ?: "?"

    fun servers(): List<ServerInfo> {
        val result = mutableListOf<ServerInfo>()
        var page = 1
        while (true) {
            val json = get("/api/client?per_page=100&page=$page")
            json.getAsJsonArray("data")?.forEach { result += it.asJsonObject.getAsJsonObject("attributes").toServer() }
            val totalPages = json.getAsJsonObject("meta")?.getAsJsonObject("pagination")?.get("total_pages")?.asInt ?: 1
            if (page >= totalPages) break
            page++
        }
        return result.sortedBy { it.name.lowercase() }
    }

    fun server(uuid: String): ServerInfo = attributes(get("/api/client/servers/${seg(uuid)}")).toServer()

    fun deleteApiKey(identifier: String) {
        send("DELETE", "/api/client/account/api-keys/${seg(identifier)}")
    }

    fun power(uuid: String, signal: String) {
        send("POST", "/api/client/servers/${seg(uuid)}/power", json("signal" to signal))
    }

    fun command(uuid: String, command: String) {
        send("POST", "/api/client/servers/${seg(uuid)}/command", json("command" to command))
    }

    fun websocket(uuid: String): WebsocketCredentials {
        val data = get("/api/client/servers/${seg(uuid)}/websocket").getAsJsonObject("data")
        return WebsocketCredentials(data.str("token")!!, data.str("socket")!!)
    }

    fun listFiles(uuid: String, directory: String): List<RemoteFile> {
        val json = get("/api/client/servers/${seg(uuid)}/files/list?directory=${q(directory)}")
        return json.getAsJsonArray("data").orEmpty().map {
            val a = it.asJsonObject.getAsJsonObject("attributes")
            RemoteFile(
                name = a.str("name") ?: "",
                isFile = a.get("is_file")?.asBoolean ?: true,
                isSymlink = a.get("is_symlink")?.asBoolean ?: false,
                size = a.get("size")?.takeIf { !it.isJsonNull }?.asLong ?: 0,
            )
        }.sortedWith(compareBy<RemoteFile> { it.isFile }.thenBy { it.name.lowercase() })
    }

    fun download(uuid: String, file: String): ByteArray {
        val url = attributes(get("/api/client/servers/${seg(uuid)}/files/download?file=${q(file)}")).str("url")!!
        val response = http.send(
            HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(5)).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        check(response, url)
        return response.body()
    }

    fun write(uuid: String, file: String, content: ByteArray) {
        send("POST", "/api/client/servers/${seg(uuid)}/files/write?file=${q(file)}", content, "text/plain")
    }

    fun delete(uuid: String, root: String, names: List<String>) {
        send("POST", "/api/client/servers/${seg(uuid)}/files/delete", JsonObject().apply {
            addProperty("root", root)
            add("files", JsonArray().apply { names.forEach(::add) })
        }.toString().toByteArray())
    }

    fun rename(uuid: String, root: String, from: String, to: String) {
        send("PUT", "/api/client/servers/${seg(uuid)}/files/rename", JsonObject().apply {
            addProperty("root", root)
            add("files", JsonArray().apply { add(JsonObject().apply { addProperty("from", from); addProperty("to", to) }) })
        }.toString().toByteArray())
    }

    fun createFolder(uuid: String, root: String, name: String) {
        send("POST", "/api/client/servers/${seg(uuid)}/files/create-folder", json("root" to root, "name" to name))
    }

    fun upload(uuid: String, directory: String, fileName: String, content: ByteArray) {
        val url = attributes(get("/api/client/servers/${seg(uuid)}/files/upload")).str("url")!!
        val boundary = "----pelican-" + UUID.randomUUID()
        val body = ByteArrayOutputStream().apply {
            val safeName = fileName.replace("\"", "_").replace("\r", "").replace("\n", "")
            write("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"$safeName\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
            write(content)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val target = "$url&directory=${q(directory)}"
        val response = http.send(
            HttpRequest.newBuilder(URI(target))
                .timeout(Duration.ofMinutes(10))
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        check(response, "upload")
    }

    private fun get(path: String): JsonObject = parse(send("GET", path))

    private fun send(method: String, path: String, body: ByteArray? = null, contentType: String = "application/json"): ByteArray {
        val builder = HttpRequest.newBuilder(URI(panelUrl + path))
            .timeout(Duration.ofSeconds(60))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
        if (body != null) builder.header("Content-Type", contentType)
        builder.method(method, if (body != null) HttpRequest.BodyPublishers.ofByteArray(body) else HttpRequest.BodyPublishers.noBody())
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
        check(response, path.substringBefore('?'))
        return response.body()
    }

    companion object {
        private const val EXCHANGE_PATH = "/open-in-ide/exchange"
        private const val LEGACY_EXCHANGE_PATH = "/api/intellij-open/exchange"

        internal val http: HttpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()

        fun normalizePanelUrl(url: String): String = url.trim().trimEnd('/')

        fun isAcceptablePanelUrl(url: String): Boolean {
            val uri = runCatching { URI(normalizePanelUrl(url)) }.getOrNull() ?: return false
            if (uri.host.isNullOrBlank() || uri.userInfo != null) return false
            return when (uri.scheme?.lowercase()) {
                "https" -> true
                "http" -> uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
                else -> false
            }
        }

        fun exchange(panelUrl: String, code: String): ExchangeResult {
            val base = normalizePanelUrl(panelUrl)
            val body = json("code" to code, "device" to deviceName())
            fun post(path: String): HttpResponse<ByteArray> = http.send(
                HttpRequest.newBuilder(URI("$base$path"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            var response = post(EXCHANGE_PATH)
            // Panels with an older panel plugin only know the legacy route.
            if (response.statusCode() == 404) response = post(LEGACY_EXCHANGE_PATH)
            check(response, "exchange")
            val json = parse(response.body())
            return ExchangeResult(
                apiKey = json.str("api_key")!!,
                identifier = json.str("identifier")!!,
                username = json.getAsJsonObject("user")?.str("username") ?: "?",
            )
        }

        private fun deviceName(): String =
            (macComputerName()
                ?: System.getenv("COMPUTERNAME")
                ?: System.getenv("HOSTNAME")
                ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull())
                ?.let { if (it.contains(' ')) it else it.substringBefore('.') }
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "unknown"

        private fun macComputerName(): String? {
            if (!System.getProperty("os.name").orEmpty().startsWith("Mac")) return null
            return runCatching {
                val process = ProcessBuilder("scutil", "--get", "ComputerName").redirectErrorStream(true).start()
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    return null
                }
                process.inputStream.bufferedReader().readText().trim().takeIf { process.exitValue() == 0 }
            }.getOrNull()
        }

        private fun check(response: HttpResponse<ByteArray>, what: String) {
            if (response.statusCode() in 200..299) return
            val text = String(response.body(), StandardCharsets.UTF_8)
            val message = runCatching {
                val json = JsonParser.parseString(text).asJsonObject
                json.str("error")
                    ?: json.getAsJsonArray("errors")?.firstOrNull()?.asJsonObject?.let { it.str("detail") ?: it.str("code") }
                    ?: json.str("message")
            }.getOrNull() ?: text.take(200).ifBlank { "HTTP ${response.statusCode()}" }
            throw PelicanApiException(response.statusCode(), "$message (HTTP ${response.statusCode()}, $what)")
        }

        private fun parse(bytes: ByteArray): JsonObject =
            if (bytes.isEmpty()) JsonObject() else JsonParser.parseString(String(bytes, StandardCharsets.UTF_8)).asJsonObject

        private fun attributes(json: JsonObject): JsonObject = json.getAsJsonObject("attributes") ?: json

        private fun json(vararg pairs: Pair<String, String>): ByteArray =
            JsonObject().apply { pairs.forEach { (k, v) -> addProperty(k, v) } }.toString().toByteArray()

        private fun q(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

        private fun seg(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

        internal fun JsonObject.str(key: String): String? = get(key)?.takeIf { !it.isJsonNull }?.asString

        private fun JsonArray?.orEmpty(): List<JsonElement> = this?.toList() ?: emptyList()

        private fun JsonObject.toServer() = ServerInfo(
            uuid = str("uuid") ?: "",
            identifier = str("identifier") ?: "",
            name = str("name") ?: "?",
            node = str("node"),
        )
    }
}
