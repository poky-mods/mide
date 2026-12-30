package dev.mide.app.data.git

import dev.mide.app.data.auth.SecureTokenStore
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class GitHubUser(
    val login: String,
    val name: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
)

@Serializable
data class GitHubRepo(
    val id: Long,
    val name: String,
    @SerialName("full_name") val fullName: String,
    @SerialName("clone_url") val cloneUrl: String,
    @SerialName("default_branch") val defaultBranch: String = "main",
    val `private`: Boolean = false,
    val description: String? = null,
    val owner: GitHubOwner,
)

@Serializable
data class GitHubOwner(val login: String)

@Singleton
class GitHubApi @Inject constructor(private val tokens: SecureTokenStore) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val client = HttpClient(OkHttp) {
        install(ContentNegotiation) { json(json) }
    }

    private suspend fun token(): String =
        tokens.get(SecureTokenStore.GITHUB_TOKEN)
            ?: throw IllegalStateException("Not signed in to GitHub")

    private fun baseHeaders() = mapOf(
        "Accept" to "application/vnd.github+json",
        "X-GitHub-Api-Version" to "2022-11-28",
    )

    suspend fun authenticatedUser(overrideToken: String? = null): GitHubUser {
        val t = overrideToken ?: token()
        return client.get("https://api.github.com/user") {
            header("Authorization", "Bearer $t")
            baseHeaders().forEach { (k, v) -> header(k, v) }
        }.body()
    }

    suspend fun listRepos(page: Int = 1, perPage: Int = 50): List<GitHubRepo> =
        client.get("https://api.github.com/user/repos") {
            header("Authorization", "Bearer ${token()}")
            baseHeaders().forEach { (k, v) -> header(k, v) }
            url.parameters.apply {
                set("sort", "updated")
                set("per_page", perPage.toString())
                set("page", page.toString())
            }
        }.body()

    suspend fun getRepo(owner: String, name: String): GitHubRepo =
        client.get("https://api.github.com/repos/$owner/$name") {
            header("Authorization", "Bearer ${token()}")
            baseHeaders().forEach { (k, v) -> header(k, v) }
        }.body()

    suspend fun branchNames(owner: String, name: String): List<String> =
        client.get("https://api.github.com/repos/$owner/$name/branches") {
            header("Authorization", "Bearer ${token()}")
            baseHeaders().forEach { (k, v) -> header(k, v) }
            url.parameters.set("per_page", "100")
        }.body<List<GitHubBranchName>>().map { it.name }

    @Serializable
    data class GitHubBranchName(val name: String)

    suspend fun createRepo(
        name: String,
        description: String = "",
        isPrivate: Boolean = true,
    ): GitHubRepo = client.post("https://api.github.com/user/repos") {
        header("Authorization", "Bearer ${token()}")
        baseHeaders().forEach { (k, v) -> header(k, v) }
        contentType(ContentType.Application.Json)
        setBody(CreateRepoRequest(name, description, isPrivate))
    }.body()

    @Serializable
    private data class CreateRepoRequest(
        val name: String,
        val description: String,
        val `private`: Boolean,
        val auto_init: Boolean = true,
    )
}
