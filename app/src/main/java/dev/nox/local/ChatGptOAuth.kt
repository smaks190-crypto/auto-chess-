package dev.nox.local

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

private typealias Form = Map<String, String>

internal object ChatGptOAuth {
    const val ISSUER = "https://auth.openai.com"
    const val RESOURCE = "https://api.openai.com/v1"
    const val DYNAMIC_CLIENT = "dynamic_agent_client"
    const val CALLBACK_PATH = "/auth/callback"
    private val inferenceScopes = setOf("resource.invoke", "chatgpt.tokens.use.direct", "offline_access")
    private val scope = (listOf("openid", "profile", "email") + inferenceScopes).joinToString(" ")
    private val clientPattern = Regex("[A-Za-z0-9._-]{1,256}")
    private val modelPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._:-]{0,99}")
    private val base64Url = Base64.getUrlEncoder().withoutPadding()
    private val random = SecureRandom()

    // These types are intentionally not data classes; default stringification must not reveal tokens.
    class Tokens(val access: String, val refresh: String, val identity: String, val expiresAt: Long, val scopes: Set<String>)
    class Identity(val subject: String, val email: String, val name: String)
    class Callback(val code: String, val clientId: String)
    class OAuthFailure(val code: String, val status: Int) : IOException("Ошибка авторизации ChatGPT")
    class ConsentDenied : IOException("Доступ к тарифу ChatGPT не предоставлен")
    class InvalidResponse : IOException("Некорректный ответ сервера авторизации")
    class PermissionMissing : IOException("Тариф ChatGPT не разрешил этому агенту использовать модели")

    fun randomValue(): String = base64Url.encodeToString(ByteArray(32).also(random::nextBytes))
    fun isModel(value: String): Boolean = modelPattern.matches(value)
    private fun isIssuedClient(value: String): Boolean = value != DYNAMIC_CLIENT && clientPattern.matches(value)
    private fun token(value: String): Boolean = value.length in 1..32768 && value.none { it.isWhitespace() || it.isISOControl() }

    fun authorizeUri(
        clientId: String?, hostId: String, redirect: String, state: String, nonce: String, verifier: String,
        idTokenHint: String?, emailHint: String?
    ): String {
        val fields = linkedMapOf(
            "client_id" to (clientId ?: DYNAMIC_CLIENT), "ext_agent_host_id" to hostId, "response_type" to "code",
            "redirect_uri" to redirect, "scope" to scope, "resource" to RESOURCE, "state" to state,
            "nonce" to nonce, "code_challenge_method" to "S256", "code_challenge" to challenge(verifier)
        )
        if (clientId == null) fields["agent_name_hint"] = "N.O.X."
        else {
            idTokenHint?.let { fields["id_token_hint"] = it }
            emailHint?.takeIf(String::isNotEmpty)?.let { fields["login_hint"] = it }
        }
        return "$ISSUER/api/accounts/authorize?" + form(fields)
    }

    fun challenge(verifier: String): String = base64Url.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
    )

    // Null means unsolicited/malformed input. The listener must keep waiting for the actual callback.
    fun callback(target: String, expectedState: String, client: String?): Callback? {
        val uri = runCatching { URI.create(target) }.getOrNull() ?: return null
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawPath != CALLBACK_PATH || uri.rawFragment != null) return null
        val values = mutableMapOf<String, String>()
        for (pair in uri.rawQuery?.split('&').orEmpty()) {
            val parts = pair.split('=', limit = 2)
            if (parts.size != 2) return null
            val (key, value) = runCatching { parts.map { URLDecoder.decode(it, "UTF-8") } }.getOrNull() ?: return null
            if (values.put(key, value) != null) return null
        }
        val state = values["state"] ?: return null
        if (!MessageDigest.isEqual(state.toByteArray(), expectedState.toByteArray())) return null
        if (values.containsKey("error")) throw ConsentDenied()
        val issued = values["client_id"] ?: client ?: throw InvalidResponse()
        if (!isIssuedClient(issued) || (client != null && client != issued)) throw InvalidResponse()
        val code = values["code"]?.takeIf(::token) ?: throw InvalidResponse()
        return Callback(code, issued)
    }

    fun exchange(callback: Callback, redirect: String, verifier: String): JSONObject = postToken(mapOf(
        "grant_type" to "authorization_code", "client_id" to callback.clientId, "code" to callback.code,
        "redirect_uri" to redirect, "code_verifier" to verifier, "resource" to RESOURCE
    ))

    fun refresh(clientId: String, refresh: String): JSONObject = postToken(mapOf(
        "grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to refresh, "resource" to RESOURCE
    ))

    fun revoke(clientId: String, refresh: String) {
        request("/api/accounts/oauth/revoke", mapOf("client_id" to clientId,
            "token" to refresh, "token_type_hint" to "refresh_token"))
    }

    fun terminalRefresh(error: OAuthFailure): Boolean = error.code in setOf(
        "invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
        "refresh_token_invalidated", "refresh_token_reused", "invalid_client"
    )

    fun tokens(response: JSONObject, now: Long, previous: Tokens? = null): Tokens {
        if (response.optString("token_type").lowercase(java.util.Locale.ROOT) != "bearer") throw InvalidResponse()
        val scopes = if (response.has("scope")) response.optString("scope").split(' ').filter(String::isNotBlank).toSet()
            else previous?.scopes.orEmpty()
        if (!scopes.containsAll(inferenceScopes)) throw PermissionMissing()
        val access = response.optString("access_token").takeIf(::token) ?: throw InvalidResponse()
        val refresh = response.optString("refresh_token").takeIf(::token) ?: throw InvalidResponse()
        val identity = if (response.has("id_token")) response.optString("id_token") else previous?.identity.orEmpty()
        if (!token(identity)) throw InvalidResponse()
        val lifetime = integer(response, "expires_in")?.takeIf { it in 1..86400 } ?: throw InvalidResponse()
        return Tokens(access, refresh, identity, now + lifetime, scopes)
    }

    fun identity(idToken: String, clientId: String, nonce: String?, now: Long): Identity {
        val keys = request("/.well-known/jwks.json")
        val jwks = runCatching { JSONObject(keys) }.getOrElse { throw InvalidResponse() }
        return validateIdentity(idToken, clientId, nonce, now, jwks)
    }

    fun validateIdentity(idToken: String, clientId: String, nonce: String?, now: Long, jwks: JSONObject): Identity {
        try {
            val parts = idToken.split('.')
            if (!token(idToken) || parts.size != 3) throw InvalidResponse()
            val decode = Base64.getUrlDecoder()
            val header = JSONObject(decode.decode(parts[0]).toString(Charsets.UTF_8))
            val kid = header.optString("kid")
            if (kid.isBlank() || header.optString("alg") != "RS256" || header.has("crit")) throw InvalidResponse()
            val keys = jwks.getJSONArray("keys")
            val matches = (0 until keys.length()).mapNotNull(keys::optJSONObject).filter { it.optString("kid") == kid }
            val key = matches.singleOrNull()?.takeIf {
                it.optString("kty") == "RSA" && it.optString("use", "sig") == "sig" && it.optString("alg", "RS256") == "RS256"
            } ?: throw InvalidResponse()
            val modulus = java.math.BigInteger(1, decode.decode(key.getString("n")))
            val exponent = java.math.BigInteger(1, decode.decode(key.getString("e")))
            if (modulus.bitLength() !in 2048..8192) throw InvalidResponse()
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
            val valid = Signature.getInstance("SHA256withRSA").run {
                initVerify(publicKey)
                update((parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII))
                verify(decode.decode(parts[2]))
            }
            if (!valid) throw InvalidResponse()

            val claims = JSONObject(decode.decode(parts[1]).toString(Charsets.UTF_8))
            val aud = claims.optJSONArray("aud")
            val audience = if (aud == null) claims.opt("aud") == clientId
                else (0 until aud.length()).any { aud.opt(it) == clientId }
            if (claims.opt("iss") != ISSUER || !audience) throw InvalidResponse()
            val authorizedParty = claims.opt("azp")
            if ((aud != null && aud.length() > 1 || authorizedParty != null) && authorizedParty != clientId)
                throw InvalidResponse()
            val exp = integer(claims, "exp") ?: throw InvalidResponse()
            val iat = integer(claims, "iat") ?: throw InvalidResponse()
            val nbf = integer(claims, "nbf")
            if (exp <= now - 5 || iat > now + 5 || iat >= exp || nbf != null && nbf > now + 5)
                throw InvalidResponse()
            if (nonce != null && claims.opt("nonce") != nonce) throw InvalidResponse()
            val subject = (claims.opt("sub") as? String)?.takeIf { it.isNotBlank() && it.length <= 512 }
                ?: throw InvalidResponse()
            return Identity(subject, profileText(claims, "email"), profileText(claims, "name"))
        } catch (_: Exception) {
            // Never return parser/crypto errors containing client identifiers, URLs, or raw claims.
            throw InvalidResponse()
        }
    }

    private fun profileText(claims: JSONObject, name: String): String =
        (claims.opt(name) as? String).orEmpty().filterNot(Char::isISOControl).take(256)

    private fun integer(json: JSONObject, key: String): Long? = when (val v = json.opt(key)) {
        is Long -> v
        is Int -> v.toLong()
        else -> null
    }

    private fun form(fields: Form): String = fields.entries.joinToString("&") { (k, v) ->
        URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
    }

    private fun postToken(fields: Form) = try {
        JSONObject(request("/api/accounts/oauth/token", fields))
    } catch (error: IOException) {
        throw error
    } catch (_: Exception) {
        throw InvalidResponse()
    }

    private fun request(path: String, fields: Form? = null): String {
        val conn = URI.create(ISSUER + path).toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            if (fields != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                val bytes = form(fields).toByteArray()
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            if (status != 200) {
                val code = runCatching { JSONObject(conn.errorStream?.use(::boundedRead).orEmpty()).optString("error") }
                    .getOrDefault("").takeIf { Regex("[a-z_]{1,60}").matches(it) }.orEmpty()
                throw OAuthFailure(code, status)
            }
            return conn.inputStream.use(::boundedRead)
        } finally {
            conn.disconnect()
        }
    }

    private fun boundedRead(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (output.size() + n > 262144) throw InvalidResponse()
            output.write(buffer, 0, n)
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
