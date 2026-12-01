package dev.nox.local

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Native-only credential owner for the single selected ChatGPT registration. */
internal class ChatGptAuth private constructor(context: Context) {
    data class Profile(val email: String, val name: String, val selectedModel: String, val replyKind: String)

    private val app = context.applicationContext
    private val vault = ChatGptVault(app)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "nox-chatgpt-auth") }
    private val stateLock = Any()
    private val refreshLock = Any()
    @Volatile private var account: ChatGptAccount? = null
    private var loadedFromVault = false
    @Volatile private var disconnecting = false
    private var signingIn: Attempt? = null

    fun profile(): Profile? = synchronized(stateLock) {
        if (!DeviceInteraction.unlocked(app)) return null
        loadVault()
        account?.takeIf { !disconnecting && it.tokens != null }?.let {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("${it.clientId}\u0000${it.subject}".toByteArray(Charsets.UTF_8))
            Profile(it.email, it.name, it.model, "cloud_chat:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
        }
    }

    fun signIn(onBrowser: (Uri) -> Unit, onResult: (Boolean, String) -> Unit) {
        val attempt = synchronized(stateLock) {
            if (signingIn != null || disconnecting || !DeviceInteraction.unlocked(app)) {
                main.post { onResult(false, "Вход уже выполняется или телефон заблокирован") }
                return
            }
            loadVault()
            Attempt().also { signingIn = it }
        }
        worker.execute {
            val result = try {
                checkActive(attempt)
                login(attempt, onBrowser)
                true to "Аккаунт ChatGPT подключён"
            } catch (ex: Exception) {
                false to when {
                    attempt.cancelled -> "Вход в ChatGPT отменён"
                    ex is SocketTimeoutException -> "Время входа в ChatGPT истекло"
                    ex is ChatGptOAuth.ConsentDenied || ex is ChatGptOAuth.PermissionMissing || ex is ChatGptOAuth.InvalidResponse ->
                        ex.message.orEmpty()
                    else -> "Не удалось подключить аккаунт ChatGPT. Попробуй ещё раз."
                }
            } finally {
                synchronized(stateLock) { if (signingIn === attempt) signingIn = null }
            }
            main.post { onResult(result.first, result.second) }
        }
    }

    fun cancelSignIn() {
        synchronized(stateLock) {
            signingIn?.let { attempt ->
                attempt.cancelled = true
                runCatching { attempt.listener?.close() }
            }
        }
    }

    private fun login(attempt: Attempt, onBrowser: (Uri) -> Unit) {
        val returning = account
        val host = synchronized(stateLock) { vault.hostId() }
        var client = returning?.clientId
        for (index in 0..1) {
            val authorization = authorize(attempt, client, host, returning, onBrowser)
            checkActive(attempt)
            val callback = authorization.callback
            val response = try {
                ChatGptOAuth.exchange(callback, authorization.redirect, authorization.verifier)
            } catch (error: ChatGptOAuth.OAuthFailure) {
                if (error.code != "invalid_grant" || index != 0) throw error
                client = callback.clientId
                continue
            }
            val now = seconds()
            val tokens = ChatGptOAuth.tokens(response, now)
            val identity = ChatGptOAuth.identity(tokens.identity, callback.clientId, authorization.nonce, now)
            if (returning != null && identity.subject != returning.subject) throw ChatGptOAuth.InvalidResponse()
            synchronized(stateLock) {
                checkActive(attempt)
                val record = ChatGptAccount(callback.clientId, identity.subject, identity.email, identity.name,
                    account?.model.orEmpty(), tokens)
                vault.save(record)
                account = record
            }
            return
        }
    }

    private fun authorize(attempt: Attempt, client: String?, host: String, returning: ChatGptAccount?,
                          onBrowser: (Uri) -> Unit): Authorization {
        val state = ChatGptOAuth.randomValue()
        val nonce = ChatGptOAuth.randomValue()
        val verifier = ChatGptOAuth.randomValue()
        return ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            synchronized(stateLock) {
                checkActive(attempt)
                attempt.listener = listener
            }
            val redirect = "http://127.0.0.1:${listener.localPort}${ChatGptOAuth.CALLBACK_PATH}"
            val browser = Uri.parse(ChatGptOAuth.authorizeUri(client, host, redirect, state, nonce,
                verifier, returning?.tokens?.identity, returning?.email))
            main.post { if (!attempt.cancelled) onBrowser(browser) }
            Authorization(awaitCallback(listener, state, client, attempt), redirect, verifier, nonce)
        }
    }

    private fun checkActive(attempt: Attempt) {
        if (attempt.cancelled || disconnecting || !DeviceInteraction.unlocked(app)) throw IOException("Вход отменён")
    }

    private fun awaitCallback(listener: ServerSocket, state: String, client: String?, attempt: Attempt): ChatGptOAuth.Callback {
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
        while (true) {
            checkActive(attempt)
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw SocketTimeoutException()
            listener.soTimeout = TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1).toInt()
            listener.accept().use { connection ->
                val path = try { callbackPath(connection, listener.localPort) } catch (_: IOException) { null }
                try {
                    val callback = path?.let { ChatGptOAuth.callback(it, state, client) }
                    if (callback != null) {
                        reply(connection, true, "Код получен. Вернись в Нокс, чтобы завершить подключение.")
                        return callback
                    }
                    reply(connection, false, "Этот запрос не относится к активному входу.")
                } catch (error: ChatGptOAuth.ConsentDenied) {
                    reply(connection, false, "Вход не завершён. Вернись в Нокс.")
                    throw error
                } catch (error: ChatGptOAuth.InvalidResponse) {
                    reply(connection, false, "Вход не завершён. Вернись в Нокс.")
                    throw error
                }
            }
        }
    }

    private fun callbackPath(connection: Socket, port: Int): String? {
        if (!connection.inetAddress.isLoopbackAddress) return null
        // Bound the entire header read, including slow-drip clients on loopback.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        val input = BufferedInputStream(connection.getInputStream())
        val line = readLine(input, connection, deadline)?.split(' ') ?: return null
        if (line.size != 3 || line[0] != "GET" || !line[2].matches(Regex("HTTP/1\\.[01]"))) return null
        var host: String? = null
        repeat(48) {
            val header = readLine(input, connection, deadline) ?: return null
            if (header.isEmpty()) return line[1].takeIf { host == "127.0.0.1:$port" }
            if (header.substringBefore(':').equals("host", ignoreCase = true)) {
                if (host != null) return null
                host = header.substringAfter(':').trim()
            }
        }
        return null
    }

    private fun readLine(input: InputStream, connection: Socket, deadline: Long): String? {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() <= 8192) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw SocketTimeoutException()
            connection.soTimeout = TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1).toInt()
            val value = input.read()
            if (value == -1) return null
            if (value == 10) return bytes.toString(Charsets.US_ASCII.name()).trimEnd('\r')
            if (value !in 32..126 && value != 13 && value != 9) return null
            bytes.write(value)
        }
        return null
    }

    private fun reply(socket: Socket, accepted: Boolean, text: String) {
        runCatching {
            val body = text.toByteArray(Charsets.UTF_8)
            val status = if (accepted) "200 OK" else "400 Bad Request"
            socket.getOutputStream().apply {
                write(("HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
                    "Connection: close\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray(Charsets.US_ASCII))
                write(body)
                flush()
            }
        }
    }

    fun selectModel(model: String): Boolean = synchronized(stateLock) {
        if (!DeviceInteraction.unlocked(app)) return false
        loadVault()
        val old = account?.takeIf { !disconnecting && it.tokens != null } ?: return false
        if (!ChatGptOAuth.isModel(model)) return false
        if (old.model == model) return true
        val updated = old.with(model = model)
        if (!runCatching { vault.save(updated) }.isSuccess) return false
        account = updated
        true
    }

    /** Worker method. Serialize token rotation and never return credentials under keyguard. */
    fun accessToken(forceRefresh: Boolean = false): String? = synchronized(refreshLock) {
        val snapshot = synchronized(stateLock) {
            if (disconnecting || !DeviceInteraction.unlocked(app)) return null
            loadVault()
            account
        } ?: return null
        val old = snapshot.tokens ?: return null
        if (!forceRefresh && old.expiresAt > seconds() + 60) return old.access
        val tokens = try {
            ChatGptOAuth.tokens(ChatGptOAuth.refresh(snapshot.clientId, old.refresh), seconds(), old)
        } catch (error: ChatGptOAuth.OAuthFailure) {
            if (!ChatGptOAuth.terminalRefresh(error)) throw error
            invalidate(old)
            return null
        } catch (_: ChatGptOAuth.PermissionMissing) {
            invalidate(old)
            return null
        } catch (_: ChatGptOAuth.InvalidResponse) {
            invalidate(old)
            return null
        }
        if (tokens.identity != old.identity) {
            val identity = try {
                ChatGptOAuth.identity(tokens.identity, snapshot.clientId, null, seconds())
            } catch (_: ChatGptOAuth.InvalidResponse) {
                invalidate(old)
                return null
            }
            if (identity.subject != snapshot.subject) {
                invalidate(old)
                return null
            }
        }
        synchronized(stateLock) {
            val current = account?.takeIf { it.tokens === old } ?: return null
            val updated = current.with(tokens = tokens)
            try {
                vault.save(updated)
            } finally {
                // A rotated refresh token cannot be retried even if local storage fails.
                account = updated
            }
            if (disconnecting || !DeviceInteraction.unlocked(app)) null else tokens.access
        }
    }

    private fun invalidate(previous: ChatGptOAuth.Tokens) {
        synchronized(stateLock) {
            val current = account?.takeIf { it.tokens === previous } ?: return
            val inactive = current.with(tokens = null)
            if (runCatching { vault.save(inactive) }.isFailure) vault.clear()
            account = inactive
        }
    }

    fun disconnect(onDone: () -> Unit) = disconnectWithResult { onDone() }

    fun disconnectWithResult(onDone: (Boolean) -> Unit) {
        synchronized(stateLock) {
            if (disconnecting || !DeviceInteraction.unlocked(app)) {
                main.post { onDone(false) }
                return
            }
            loadVault()
            disconnecting = true
            cancelSignIn()
        }
        worker.execute {
            val revoked = synchronized(refreshLock) {
                val saved = account
                val remote = if (saved?.tokens != null) runCatching { revoke(saved, saved.tokens) }.getOrDefault(false) else true
                synchronized(stateLock) {
                    val inactive = saved?.with(tokens = null)
                    if (inactive != null && runCatching { vault.save(inactive) }.isFailure) vault.clear()
                    account = inactive
                    disconnecting = false
                }
                remote
            }
            main.post { onDone(revoked) }
        }
    }

    private fun loadVault() {
        if (!loadedFromVault) {
            account = runCatching(vault::read).getOrNull()
            loadedFromVault = true
        }
    }

    private fun revoke(account: ChatGptAccount, tokens: ChatGptOAuth.Tokens): Boolean {
        repeat(2) { attempt ->
            try {
                ChatGptOAuth.revoke(account.clientId, tokens.refresh)
                return true
            } catch (error: ChatGptOAuth.OAuthFailure) {
                if (error.status < 500) return false
            } catch (_: IOException) {
                // A retry of revocation is safe for an already invalid token.
            }
            if (attempt == 0) Thread.sleep(350)
        }
        return false
    }

    private class Attempt {
        @Volatile var cancelled = false
        var listener: ServerSocket? = null
    }

    private class Authorization(val callback: ChatGptOAuth.Callback, val redirect: String,
                                val verifier: String, val nonce: String)

    companion object {
        @Volatile private var instance: ChatGptAuth? = null
        fun get(context: Context): ChatGptAuth =
            instance ?: synchronized(this) { instance ?: ChatGptAuth(context).also { instance = it } }

        private fun seconds(): Long = System.currentTimeMillis() / 1000
    }
}

private class ChatGptAccount(
    val clientId: String, val subject: String, val email: String, val name: String, val model: String,
    val tokens: ChatGptOAuth.Tokens?
) {
    fun with(model: String = this.model, tokens: ChatGptOAuth.Tokens? = this.tokens) =
        ChatGptAccount(clientId, subject, email, name, model, tokens)
}

private class ChatGptVault(private val context: Context) {
    private val record = AtomicFile(context.noBackupFilesDir.resolve("chatgpt-account.v1"))
    private val host = AtomicFile(context.noBackupFilesDir.resolve("chatgpt-host.v1"))
    private val alias = "nox-chatgpt-account-v1"
    private val aad = ("${context.packageName}:chatgpt-account-v1").toByteArray()

    fun hostId(): String {
        val saved = read(host)?.toString(Charsets.US_ASCII)
        if (saved != null) {
            require(saved.startsWith("urn:uuid:") && UUID.fromString(saved.removePrefix("urn:uuid:")).version() == 4)
            return saved
        }
        val value = "urn:uuid:${UUID.randomUUID()}"
        write(host, value.toByteArray(Charsets.US_ASCII))
        return value
    }

    fun read(): ChatGptAccount? {
        val raw = read(record) ?: return null
        require(raw.size in 29..262144 && raw[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, raw.copyOfRange(1, 13)))
        cipher.updateAAD(aad)
        val json = JSONObject(cipher.doFinal(raw, 13, raw.size - 13).toString(Charsets.UTF_8))
        val tokens = json.optJSONObject("tokens")?.let { value ->
            val items = value.getJSONArray("scopes")
            ChatGptOAuth.Tokens(value.getString("access"), value.getString("refresh"), value.getString("identity"),
                value.getLong("expires"), (0 until items.length()).map(items::getString).toSet())
        }
        return ChatGptAccount(json.getString("clientId"), json.getString("subject"), json.getString("email"),
            json.getString("name"), json.getString("model"), tokens)
    }

    fun save(value: ChatGptAccount) {
        val json = JSONObject().put("clientId", value.clientId).put("subject", value.subject).put("email", value.email)
            .put("name", value.name).put("model", value.model)
        value.tokens?.let {
            json.put("tokens", JSONObject().put("access", it.access).put("refresh", it.refresh)
                .put("identity", it.identity).put("expires", it.expiresAt).put("scopes", JSONArray(it.scopes.toList())))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(aad)
        val iv = cipher.iv
        require(iv.size == 12)
        write(record, byteArrayOf(1) + iv + cipher.doFinal(json.toString().toByteArray()))
    }

    fun clear() = record.delete()

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "ChatGPT credential key missing" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUnlockedDeviceRequired(true).build())
            generateKey()
        }
    }

    private fun read(file: AtomicFile): ByteArray? = try {
        file.readFully()
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    private fun write(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}
