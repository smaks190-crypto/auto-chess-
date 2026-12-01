package dev.nox.local

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class ChatGptOAuthTest {
    @Test
    fun authorizationUsesOfficialDynamicClientLoopbackAndPkce() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val callback = "http://127.0.0.1:49200/auth/callback"
        val uri = URI(ChatGptOAuth.authorizeUri(null, "urn:uuid:device", callback, "state", "nonce", verifier, null, null))
        val params = query(uri)
        assertEquals("auth.openai.com", uri.host)
        assertEquals("/api/accounts/authorize", uri.path)
        assertEquals("dynamic_agent_client", params["client_id"])
        assertEquals("N.O.X.", params["agent_name_hint"])
        assertEquals(callback, params["redirect_uri"])
        assertEquals("https://api.openai.com/v1", params["resource"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", params["code_challenge"])
        assertEquals("nonce", params["nonce"])
        assertEquals("state", params["state"])
        assertTrue(params["scope"]!!.split(' ').containsAll(
            listOf("openid", "profile", "email", "offline_access", "resource.invoke", "chatgpt.tokens.use.direct")
        ))
        assertFalse(uri.toString().contains(verifier))
    }

    @Test
    fun returningSignInUsesIssuedClientAndRetainsCallbackPath() {
        val uri = URI(ChatGptOAuth.authorizeUri("oaiapp_issued", "urn:uuid:device",
            "http://127.0.0.1:1234/auth/callback", "state", "nonce", "verifier", "id-hint", "test@example.com"))
        val params = query(uri)
        assertEquals("oaiapp_issued", params["client_id"])
        assertEquals("id-hint", params["id_token_hint"])
        assertEquals("test@example.com", params["login_hint"])
        assertFalse(params.containsKey("agent_name_hint"))
    }

    @Test
    fun callbackChecksFreshStateSourceAndClientIdentity() {
        fun read(path: String, client: String? = null) = ChatGptOAuth.callback(path, "expected", client)
        val accepted = read("/auth/callback?state=expected&code=an-auth-code&client_id=oaiapp_issued")
        assertEquals("an-auth-code", accepted?.code)
        assertEquals("oaiapp_issued", accepted?.clientId)
        assertEquals("oaiapp_issued", read("/auth/callback?state=expected&code=ok", "oaiapp_issued")?.clientId)
        assertNull(read("/auth/callback?state=wrong&error=access_denied"))
        assertNull(read("/auth/callback?state=expected&state=expected&code=ok&client_id=oaiapp_issued"))
        assertNull(read("https://unrelated.test/auth/callback?state=expected&code=ok"))
        assertNull(read("/callback?state=expected&code=an-auth-code&client_id=oaiapp_issued"))
        assertThrows(ChatGptOAuth.ConsentDenied::class.java) { read("/auth/callback?state=expected&error=access_denied") }
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) { read("/auth/callback?state=expected&code=ok") }
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) {
            read("/auth/callback?state=expected&code=ok&client_id=oaiapp_changed", "oaiapp_issued")
        }
    }

    @Test
    fun tokenExchangeRequiresGrantedScopesAndRotation() {
        val old = ChatGptOAuth.tokens(tokenResponse(), 1000)
        assertEquals(4600, old.expiresAt)
        val refreshed = tokenResponse().put("refresh_token", "replacement").apply {
            remove("scope")
            remove("id_token")
        }
        val new = ChatGptOAuth.tokens(refreshed, 4000, old)
        assertEquals("replacement", new.refresh)
        assertEquals(old.identity, new.identity)
        assertEquals(old.scopes, new.scopes)
        assertThrows(ChatGptOAuth.PermissionMissing::class.java) {
            ChatGptOAuth.tokens(tokenResponse().put("scope", "openid email offline_access resource.invoke"), 1000)
        }
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) {
            ChatGptOAuth.tokens(tokenResponse().apply { remove("refresh_token") }, 1000)
        }
        assertTrue(ChatGptOAuth.terminalRefresh(ChatGptOAuth.OAuthFailure("refresh_token_reused", 400)))
        assertFalse(ChatGptOAuth.terminalRefresh(ChatGptOAuth.OAuthFailure("", 503)))
    }

    @Test
    fun identitySignatureAndClaimsAreValidatedBeforeUse() {
        val claims = JSONObject().put("iss", ChatGptOAuth.ISSUER).put("aud", "oaiapp_issued").put("sub", "person")
            .put("iat", 900).put("exp", 2000).put("nonce", "fresh-nonce").put("email", "verified@example.com")
        val identity = ChatGptOAuth.validateIdentity(jwt(claims), "oaiapp_issued", "fresh-nonce", 1000, jwks)
        assertEquals("person", identity.subject)
        assertEquals("verified@example.com", identity.email)
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) {
            ChatGptOAuth.validateIdentity(jwt(claims), "oaiapp_issued", "wrong", 1000, jwks)
        }
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) {
            ChatGptOAuth.validateIdentity(jwt(claims), "oaiapp_other", "fresh-nonce", 1000, jwks)
        }
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) {
            ChatGptOAuth.validateIdentity(jwt(claims), "oaiapp_issued", "fresh-nonce", 2006, jwks)
        }
        val signed = jwt(claims).split('.')
        val tampered = signed[0] + "." + encode(claims.put("email", "changed@example.com").toString().toByteArray()) +
            "." + signed[2]
        assertThrows(ChatGptOAuth.InvalidResponse::class.java) {
            ChatGptOAuth.validateIdentity(tampered, "oaiapp_issued", "fresh-nonce", 1000, jwks)
        }
    }

    private fun tokenResponse() = JSONObject().put("token_type", "Bearer").put("access_token", "access-token")
        .put("refresh_token", "refresh-token").put("id_token", "identity-token").put("expires_in", 3600)
        .put("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct")

    private fun query(uri: URI): Map<String, String> = uri.rawQuery.split('&').associate {
        val (key, value) = it.split('=', limit = 2)
        key to URLDecoder.decode(value, "UTF-8")
    }

    companion object {
        private val pair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        private val rsa = pair.public as RSAPublicKey
        private val jwks = JSONObject().put("keys", JSONArray().put(JSONObject().put("kid", "test-key")
            .put("kty", "RSA").put("alg", "RS256").put("use", "sig")
            .put("n", encode(rsa.modulus.toByteArray())).put("e", encode(rsa.publicExponent.toByteArray()))))

        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun jwt(claims: JSONObject): String {
            val header = JSONObject().put("alg", "RS256").put("kid", "test-key")
            val signed = encode(header.toString().toByteArray()) + "." + encode(claims.toString().toByteArray())
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(pair.private)
                update(signed.toByteArray(Charsets.US_ASCII))
                sign()
            }
            return signed + "." + encode(signature)
        }
    }
}
