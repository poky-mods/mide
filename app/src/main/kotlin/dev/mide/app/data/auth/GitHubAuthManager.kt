package dev.mide.app.data.auth

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import dev.mide.app.BuildConfig
import dev.mide.app.data.git.GitHubApi
import dev.mide.app.data.git.GitHubUser
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.formUrlEncode
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.ResponseTypeValues
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DeviceCode(
    val userCode: String,
    val verificationUri: String,
    val deviceCode: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int,
)

@Serializable
private data class DeviceCodeResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    val interval: Int = 5,
    @SerialName("expires_in") val expiresIn: Int = 900,
)

@Serializable
private data class DeviceTokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    val scope: String? = null,
)

@Singleton
class GitHubAuthManager @Inject constructor(
    private val context: Context,
    private val tokens: SecureTokenStore,
    private val api: GitHubApi,
) {
    private val accountPrefs: SharedPreferences =
        context.getSharedPreferences("mide_github_account", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val http = HttpClient(OkHttp)
    private val redirectUri = Uri.parse(BuildConfig.GITHUB_OAUTH_REDIRECT)
    private val authConfig = AuthorizationServiceConfiguration(
        Uri.parse("https://github.com/login/oauth/authorize"),
        Uri.parse("https://github.com/login/oauth/access_token"),
    )

    private val _account = MutableStateFlow<GitHubUser?>(loadCachedAccount())
    val account: StateFlow<GitHubUser?> = _account

    private val pendingVerifiers = mutableMapOf<String, String>()

    fun isSignedIn(): Boolean = tokens.has(SecureTokenStore.GITHUB_TOKEN)

    fun currentToken(): String? = tokens.get(SecureTokenStore.GITHUB_TOKEN)

    private fun loadCachedAccount(): GitHubUser? {
        val login = accountPrefs.getString("login", null) ?: return null
        return GitHubUser(login, accountPrefs.getString("name", null), accountPrefs.getString("avatar", null))
    }

    private fun cacheAccount(user: GitHubUser) {
        accountPrefs.edit()
            .putString("login", user.login)
            .putString("name", user.name)
            .putString("avatar", user.avatarUrl)
            .apply()
        _account.value = user
    }

    /** OAuth 2.0 Authorization Code + PKCE via Custom Tabs (RFC 8252). */
    fun createAuthorizationIntent(): Intent {
        val verifier = CodeVerifierUtil.generateRandomCodeVerifier()
        val challenge = CodeVerifierUtil.deriveCodeVerifierChallenge(verifier)
        val request = AuthorizationRequest.Builder(
            authConfig,
            BuildConfig.GITHUB_CLIENT_ID,
            ResponseTypeValues.CODE,
            redirectUri,
        )
            .setScope("repo read:user")
            .setCodeVerifier(verifier, challenge, "S256")
            .build()
        val state = request.state ?: error("AppAuth did not generate a state")
        pendingVerifiers[state] = verifier
        val service = AuthorizationService(context)
        return service.getAuthorizationRequestIntent(request).also { service.dispose() }
    }

    suspend fun handleAuthorizationResponse(response: AuthorizationResponse): GitHubUser =
        withContext(Dispatchers.IO) {
            val service = AuthorizationService(context)
            try {
                val tokenResponse = suspendCancellableCoroutine<net.openid.appauth.TokenResponse> { cont ->
                    service.performTokenRequest(response.createTokenExchangeRequest()) { token, ex ->
                        if (ex != null) cont.resumeWithException(ex)
                        else if (token != null) cont.resume(token)
                        else cont.resumeWithException(IllegalStateException("Empty token response"))
                    }
                }
                val accessToken = tokenResponse.accessToken
                    ?: throw IllegalStateException("GitHub returned no access token")
                tokens.save(SecureTokenStore.GITHUB_TOKEN, accessToken)
                tokenResponse.refreshToken?.let {
                    tokens.save("${SecureTokenStore.GITHUB_TOKEN}_refresh", it)
                }
                val user = api.authenticatedUser(accessToken)
                cacheAccount(user)
                user
            } finally {
                service.dispose()
                pendingVerifiers.remove(response.state)
            }
        }

    fun handleAuthorizationError(ex: AuthorizationException?): String =
        ex?.errorDescription ?: ex?.error ?: "GitHub authorization failed"

    /** OAuth Device Flow — useful when Custom Tabs redirect isn't available. */
    suspend fun startDeviceFlow(): DeviceCode = withContext(Dispatchers.IO) {
        val body = Parameters.build {
            append("client_id", BuildConfig.GITHUB_CLIENT_ID)
            append("scope", "repo read:user")
        }.formUrlEncode()
        val text = http.post("https://github.com/login/device/code") {
            accept(ContentType.Application.Json)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(body)
        }.bodyAsText()
        val parsed = json.decodeFromString<DeviceCodeResponse>(text)
        DeviceCode(
            userCode = parsed.userCode,
            verificationUri = parsed.verificationUri,
            deviceCode = parsed.deviceCode,
            intervalSeconds = parsed.interval.coerceAtLeast(5),
            expiresInSeconds = parsed.expiresIn,
        )
    }

    suspend fun pollDeviceFlow(device: DeviceCode): GitHubUser = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + device.expiresInSeconds * 1000L
        var interval = device.intervalSeconds
        while (System.currentTimeMillis() < deadline) {
            delay(interval * 1000L)
            val body = Parameters.build {
                append("client_id", BuildConfig.GITHUB_CLIENT_ID)
                append("device_code", device.deviceCode)
                append("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            }.formUrlEncode()
            val text = http.post("https://github.com/login/oauth/access_token") {
                accept(ContentType.Application.Json)
                contentType(ContentType.Application.FormUrlEncoded)
                setBody(body)
            }.bodyAsText()
            val parsed = json.decodeFromString<DeviceTokenResponse>(text)
            when (parsed.error) {
                null -> {
                    val token = parsed.accessToken
                        ?: throw IllegalStateException("GitHub returned no access token")
                    tokens.save(SecureTokenStore.GITHUB_TOKEN, token)
                    parsed.refreshToken?.let { tokens.save("${SecureTokenStore.GITHUB_TOKEN}_refresh", it) }
                    val user = api.authenticatedUser(token)
                    cacheAccount(user)
                    return@withContext user
                }
                "authorization_pending" -> continue
                "slow_down" -> interval += 5
                else -> throw IllegalStateException(parsed.errorDescription ?: parsed.error)
            }
        }
        throw IllegalStateException("Device authorization expired. Start again.")
    }

    /** Personal Access Token fallback (fine-grained PAT with Contents: read/write). */
    suspend fun signInWithPat(pat: String): GitHubUser = withContext(Dispatchers.IO) {
        val user = api.authenticatedUser(pat.trim())
        tokens.save(SecureTokenStore.GITHUB_TOKEN, pat.trim())
        cacheAccount(user)
        user
    }

    fun signOut() {
        tokens.delete(SecureTokenStore.GITHUB_TOKEN)
        tokens.delete("${SecureTokenStore.GITHUB_TOKEN}_refresh")
        tokens.delete(SecureTokenStore.GITHUB_AUTH_STATE)
        accountPrefs.edit().clear().apply()
        _account.value = null
    }
}
