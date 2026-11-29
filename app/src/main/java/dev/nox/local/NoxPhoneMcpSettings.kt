package dev.nox.local

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.util.AtomicFile
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Read-only status check for the current NOX Phone MCP Termux transport. */
internal object NoxPhoneMcpProtocol {
    const val ENDPOINT = "http://127.0.0.1:18765/mcp"
    private const val SERVER = "nox-phone-mcp"
    private val tokenPattern = Regex("[a-fA-F0-9]{64}")
    private val versionPattern = Regex("[0-9][0-9a-zA-Z.\\-]{0,29}")

    fun validToken(value: String) = tokenPattern.matches(value)

    internal fun result(reader: BufferedReader, id: Int): JSONObject {
        val json = StringBuilder()
        val buffer = CharArray(1024)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            if (json.length + count > 32768) throw IOException("MCP response too large")
            json.append(buffer, 0, count)
        }
        val envelope = JSONObject(json.toString())
        if (envelope.opt("id") != id || envelope.optString("jsonrpc") != "2.0" || envelope.has("error")) {
            throw IOException("Invalid MCP response")
        }
        return envelope.getJSONObject("result")
    }

    internal fun version(initialized: JSONObject, status: JSONObject): String {
        if (initialized.getJSONObject("serverInfo").optString("name") != SERVER ||
            status.opt("isError") != false) throw IOException("Unexpected MCP peer")
        val item = status.getJSONArray("content").getJSONObject(0)
        if (item.optString("type") != "text") throw IOException("Invalid MCP status")
        val details = JSONObject(item.getString("text"))
        val version = details.optString("version")
        if (details.optString("name") != SERVER || !versionPattern.matches(version)) {
            throw IOException("Unexpected MCP server info")
        }
        return version
    }

    fun probe(token: String): String {
        require(validToken(token))
        val initialized = call(1, "initialize", JSONObject()
            .put("protocolVersion", "2025-03-26")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "N.O.X. Android").put("version", BuildConfig.VERSION_NAME)), token)
        if (initialized.getJSONObject("serverInfo").optString("name") != SERVER) {
            throw IOException("Unexpected MCP peer")
        }
        val status = call(2, "tools/call", JSONObject()
            .put("name", "server_info").put("arguments", JSONObject()), token)
        return version(initialized, status)
    }

    private fun call(id: Int, method: String, params: JSONObject, token: String): JSONObject {
        val bytes = JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("method", method).put("params", params).toString().toByteArray(Charsets.UTF_8)
        val connection = URI(ENDPOINT).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 2000
            connection.readTimeout = 2800
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("X-NOX-Origin", token)
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            if (code == 401 || code == 403) throw InvalidPhoneMcpToken()
            if (code != 200) throw IOException("MCP request rejected")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { result(it, id) }
        } finally {
            connection.disconnect()
        }
    }
}

private class InvalidPhoneMcpToken : IOException()

internal class NoxPhoneMcpSettings(
    private val activity: Activity,
    private val dialogBuilder: () -> AlertDialog.Builder,
    private val onStatus: () -> Unit
) {
    private val vault = PhoneMcpVault(activity.applicationContext)
    private var lastStatus: String? = null
    val status: String get() = lastStatus ?: if (vault.exists) "Настроено · проверить" else "Не настроено"

    fun show() {
        val field = EditText(activity).apply {
            hint = if (vault.exists) "Новый токен (по желанию)" else "Токен X-NOX-Origin"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            isSingleLine = true
        }
        val help = TextView(activity).apply {
            text = "Локальный сервер Termux\n${NoxPhoneMcpProtocol.ENDPOINT}\n\nПодключение проверяет состояние сервера."
        }
        val detail = TextView(activity).apply { text = status }
        val margin = (20f * activity.resources.displayMetrics.density).roundToInt()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin / 2, margin, margin / 2)
            addView(help)
            addView(field)
            addView(detail)
        }
        val builder = dialogBuilder().setTitle("NOX Phone MCP").setView(content)
            .setNegativeButton("Закрыть", null).setPositiveButton("Проверить", null)
        if (vault.exists) {
            builder.setNeutralButton("Удалить") { _, _ ->
                vault.clear()
                lastStatus = null
                onStatus()
            }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            val check = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            check.setOnClickListener {
                if (!DeviceInteraction.unlocked(activity)) return@setOnClickListener
                val candidate = field.text.toString().trim()
                if (candidate.isNotEmpty() && !NoxPhoneMcpProtocol.validToken(candidate)) {
                    field.error = "Введи 64-значный токен сервера Termux."
                    return@setOnClickListener
                }
                if (candidate.isEmpty() && !vault.exists) {
                    field.error = "Вставь токен NOX Phone MCP."
                    return@setOnClickListener
                }
                check.isEnabled = false
                field.isEnabled = false
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = false
                detail.text = "Проверяю локальный сервер…"
                thread(name = "nox-phone-mcp-probe", isDaemon = true) {
                    val started = SystemClock.elapsedRealtime()
                    val result = runCatching {
                        val token = candidate.ifEmpty { vault.read() }
                        NoxPhoneMcpProtocol.probe(token)
                    }
                    activity.runOnUiThread {
                        if (!dialog.isShowing || activity.isDestroyed || !DeviceInteraction.unlocked(activity)) return@runOnUiThread
                        lastStatus = result.fold(onSuccess = { version ->
                            if (candidate.isNotEmpty() && !runCatching { vault.save(candidate) }.isSuccess) {
                                "Сервер ответил. Токен сохранить не удалось."
                            } else {
                                field.text?.clear()
                                "Подключено · v$version · ${SystemClock.elapsedRealtime() - started} мс"
                            }
                        }, onFailure = {
                            if (it is InvalidPhoneMcpToken) "Сервер отклонил токен."
                            else "Сервер не ответил. Проверь, запущен ли NOX Phone MCP в Termux."
                        })
                        detail.text = status
                        check.isEnabled = true
                        field.isEnabled = true
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = true
                        onStatus()
                    }
                }
            }
        }
        dialog.setOnDismissListener { field.text?.clear() }
        dialog.show()
    }
}

private class PhoneMcpVault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "nox-phone-mcp.token"))
    val exists: Boolean get() = file.baseFile.isFile

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "nox_phone_mcp_origin_v1"
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "Stored connection key unavailable" }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    fun read(): String {
        val sealed = file.readFully()
        require(sealed.size == 92)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
        val clear = cipher.doFinal(sealed, 12, sealed.size - 12)
        return try { clear.toString(Charsets.US_ASCII) } finally { clear.fill(0) }
    }

    fun save(token: String) {
        require(NoxPhoneMcpProtocol.validToken(token))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        val clear = token.toByteArray(Charsets.US_ASCII)
        val encrypted = try { cipher.iv + cipher.doFinal(clear) } finally { clear.fill(0) }
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun clear() = file.delete()
}
