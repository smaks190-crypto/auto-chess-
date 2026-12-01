package dev.nox.local

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.util.AtomicFile
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

internal object StreamableMcp {
    const val GITHUB = "https://api.githubcopilot.com/mcp/"
    private const val PROTOCOL = "2025-03-26"
    private val versions = setOf(PROTOCOL, "2025-06-18", "2025-11-25")
    private val headerValue = Regex("[!-~]{1,2048}")

    fun endpoint(value: String): URI? {
        val url = runCatching { URI(value) }.getOrNull() ?: return null
        return url.takeIf { it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null &&
            it.fragment == null && it.rawQuery == null && it.port in -1..65535 && value.length <= 512 }
    }

    fun probe(url: URI, token: String): Int {
        require(token.isEmpty() || headerValue.matches(token))
        var session: String? = null
        var version = PROTOCOL
        fun request(method: String, id: Int? = null, params: JSONObject? = null): JSONObject? {
            val body = JSONObject().put("jsonrpc", "2.0").put("method", method)
            if (id != null) body.put("id", id)
            if (params != null) body.put("params", params)
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            val connection = url.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 4000
                connection.readTimeout = 5000
                connection.setRequestProperty("Accept", "application/json, text/event-stream")
                connection.setRequestProperty("Content-Type", "application/json")
                if (method != "initialize") connection.setRequestProperty("MCP-Protocol-Version", version)
                session?.let { connection.setRequestProperty("Mcp-Session-Id", it) }
                if (token.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                val code = connection.responseCode
                if (code == 401 || code == 403) throw IOException("Сервер отклонил доступ")
                if (id == null && code == 202) return null
                if (code != 200) throw IOException("Сервер отклонил MCP-запрос")
                if (method == "initialize") {
                    session = connection.getHeaderField("Mcp-Session-Id")?.also {
                        if (!headerValue.matches(it)) throw IOException("Некорректная сессия MCP")
                    }
                }
                if (id == null) return null
                val sse = connection.contentType?.substringBefore(';')?.trim() == "text/event-stream"
                return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var count = 0
                    val data = StringBuilder()
                    fun result(json: String): JSONObject? {
                        val envelope = JSONObject(json)
                        if (envelope.opt("id") != id) return null
                        if (envelope.optString("jsonrpc") != "2.0" || envelope.has("error"))
                            throw IOException("Сервер вернул ошибку MCP")
                        return envelope.getJSONObject("result")
                    }
                    val line = StringBuilder()
                    val deadline = android.os.SystemClock.elapsedRealtime() + 8000
                    while (true) {
                        val c = reader.read()
                        if (++count > 262144 || android.os.SystemClock.elapsedRealtime() > deadline)
                            throw IOException("Ответ MCP слишком большой или пришёл слишком поздно")
                        if (c < 0 || (sse && c == 10)) {
                            val value = line.toString().trimEnd('\r')
                            if (sse) {
                                if (value.startsWith("data:")) data.append(value.removePrefix("data:").trimStart()).append('\n')
                                if ((value.isEmpty() || c < 0) && data.isNotEmpty()) {
                                    result(data.toString())?.let { return@use it }
                                    data.setLength(0)
                                }
                                line.setLength(0)
                            } else result(value)?.let { return@use it }
                            if (c < 0) throw IOException("Сервер не вернул результат MCP")
                        } else line.append(c.toChar())
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }
            } finally {
                connection.disconnect()
            }
        }
        val init = requireNotNull(request("initialize", 1, JSONObject().put("protocolVersion", PROTOCOL)
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "N.O.X. Android").put("version", "1"))))
        version = init.optString("protocolVersion").takeIf { it in versions }
            ?: throw IOException("Версия MCP не поддерживается")
        request("notifications/initialized")
        if (init.optJSONObject("capabilities")?.has("tools") != true) return 0
        return requireNotNull(request("tools/list", 2)).getJSONArray("tools").length()
    }
}

internal class McpConnections(
    private val activity: Activity,
    private val dialogBuilder: () -> AlertDialog.Builder,
    private val changed: () -> Unit
) {
    private data class Connection(val id: String, val name: String, val url: String, val token: String, val tools: Int)
    private val vault = McpConnectionVault(activity.applicationContext)
    private var connections = vault.read().let { entries ->
        (0 until entries.length()).mapNotNull { index ->
            val item = entries.optJSONObject(index) ?: return@mapNotNull null
            Connection(item.getString("id"), item.getString("name"), item.getString("url"),
                item.getString("token"), item.getInt("tools"))
        }
    }
    val githubStatus: String get() = connections.firstOrNull { it.id == "github" }
        ?.let { "Проверено · инструментов: " + it.tools } ?: "Не подключён"
    val customStatus: String get() = connections.count { it.id != "github" }.let {
        if (it == 0) "Нет подключений" else "Подключений: " + it
    }

    fun show(github: Boolean) {
        if (!DeviceInteraction.unlocked(activity)) return
        val items = connections.filter { (it.id == "github") == github }
        if (github || items.isEmpty()) { edit(github, items.firstOrNull()); return }
        dialogBuilder().setTitle("Свои MCP-серверы")
            .setItems(items.map { it.name }.toTypedArray()) { _, index -> edit(false, items[index]) }
            .setPositiveButton("Добавить") { _, _ -> edit(false, null) }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun commit(next: List<Connection>) {
        vault.save(JSONArray(next.map {
            JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)
                .put("token", it.token).put("tools", it.tools)
        }))
        connections = next
        changed()
    }

    private fun edit(github: Boolean, existing: Connection?) {
        fun field(placeholder: String, value: String = "") = EditText(activity).apply {
            hint = placeholder
            setSingleLine(true)
            setText(value)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val name = field("Название", existing?.name.orEmpty())
        val endpoint = field("HTTPS-адрес MCP", existing?.url.orEmpty())
        val secret = field(if (github) "Токен GitHub" else "Bearer-токен (если нужен)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val status = TextView(activity).apply {
            text = if (existing == null) "Проверка подключается к серверу и читает список инструментов."
                else "Проверено · инструментов: " + existing.tools
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, padding / 2)
            if (!github) { addView(name); addView(endpoint) }
            addView(secret)
            addView(status)
        }
        val dialog = dialogBuilder().setTitle(if (github) "GitHub" else "Свой MCP-сервер")
            .setView(content).setNegativeButton("Закрыть", null).setPositiveButton("Подключить", null)
            .apply { if (existing != null) setNeutralButton("Отключить", null) }.create()
        dialog.setOnShowListener {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val remove = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            remove?.setOnClickListener {
                if (existing != null && DeviceInteraction.unlocked(activity)) {
                    runCatching { commit(connections.filterNot { it.id == existing.id }) }
                        .onSuccess { dialog.dismiss() }.onFailure { status.text = "Не удалось удалить подключение" }
                }
            }
            button.setOnClickListener {
                if (!DeviceInteraction.unlocked(activity)) return@setOnClickListener
                val title = if (github) "GitHub" else name.text.toString().trim()
                if (title.length !in 1..64) { name.error = "Введите название до 64 символов"; return@setOnClickListener }
                val address = StreamableMcp.endpoint(if (github) StreamableMcp.GITHUB else endpoint.text.toString().trim())
                if (address == null) { endpoint.error = "Введите HTTPS-адрес MCP"; return@setOnClickListener }
                val token = secret.text.toString().trim().ifEmpty {
                    existing?.token?.takeIf { existing.url == address.toString() }.orEmpty()
                }
                if (github && token.isEmpty()) { secret.error = "Введите токен GitHub"; return@setOnClickListener }
                if (token.length > 2048 || token.any { it !in '!'..'~' }) {
                    secret.error = "Недопустимый формат токена"; return@setOnClickListener
                }
                if (existing == null && !github && connections.count { it.id != "github" } >= 12) {
                    status.text = "Достигнут лимит из 12 подключений"; return@setOnClickListener
                }
                button.isEnabled = false
                remove?.isEnabled = false
                status.text = "Подключаюсь…"
                thread(isDaemon = true, name = "nox-mcp-probe") {
                    val checked = runCatching { StreamableMcp.probe(address, token) }
                    activity.runOnUiThread {
                        if (activity.isDestroyed || !dialog.isShowing) return@runOnUiThread
                        button.isEnabled = true
                        remove?.isEnabled = true
                        if (!DeviceInteraction.unlocked(activity)) {
                            status.text = "Разблокируйте телефон и повторите проверку."
                            return@runOnUiThread
                        }
                        if (checked.isSuccess) {
                            val connection = Connection(existing?.id ?: if (github) "github" else UUID.randomUUID().toString(),
                                title, address.toString(), token, checked.getOrThrow())
                            runCatching { commit(connections.filterNot { it.id == connection.id } + connection) }
                                .onSuccess { dialog.dismiss() }
                                .onFailure { status.text = "Не удалось сохранить подключение" }
                        } else status.text = "Подключение не подтверждено. Проверьте адрес и доступ."
                    }
                }
            }
        }
        dialog.setOnDismissListener { secret.text.clear() }
        dialog.show()
    }
}

private class McpConnectionVault(context: Context) {
    private val file = AtomicFile(java.io.File(context.noBackupFilesDir, "mcp-connections.v1"))
    private val alias = "nox_mcp_connections_v1"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun read(): JSONArray = runCatching {
        val encrypted = file.readFully()
        require(encrypted.size in 29..65536)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, encrypted, 0, 12))
        val clear = cipher.doFinal(encrypted, 12, encrypted.size - 12)
        try { JSONArray(clear.toString(Charsets.UTF_8)) } finally { clear.fill(0) }
    }.getOrElse { JSONArray() }

    fun save(value: JSONArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        val clear = value.toString().toByteArray(Charsets.UTF_8)
        val encrypted = try { cipher.iv + cipher.doFinal(clear) } finally { clear.fill(0) }
        check(encrypted.size <= 65536)
        val out = file.startWrite()
        try {
            out.write(encrypted)
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
    }
}
