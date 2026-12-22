package com.anon.sky.ai

import android.content.Context
import android.util.Base64
import com.anon.sky.core.AgentSafetyPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * GitHub REST client. The Personal Access Token is stored encrypted by
 * [SecureKeyStore]; owner/repo come from each agent step, so one connection
 * can work with every repository the token can access.
 */
class GitHubClient(private val context: Context, private val keyStore: SecureKeyStore) {
    fun isConfigured(): Boolean = keyStore.has(SecureKeyStore.GITHUB_TOKEN_SLOT)

    suspend fun testConnection(): Result<String> = call { token ->
        val response = api("GET", "/user", token, null)
        ensureOk(response, "Kullanıcı bilgisi alınamadı")
        val login = JSONObject(response.body).optString("login")
        "GitHub bağlandı: @$login"
    }

    suspend fun listRepos(): Result<String> = call { token ->
        val response = api(
            "GET",
            "/user/repos?per_page=50&sort=updated&affiliation=owner,collaborator,organization_member",
            token,
            null
        )
        ensureOk(response, "Depolar listelenemedi")
        val array = org.json.JSONArray(response.body)
        if (array.length() == 0) return@call "Erişilebilir depo bulunamadı."
        val lines = buildList {
            for (index in 0 until minOf(array.length(), 25)) {
                val repo = array.optJSONObject(index) ?: continue
                val visibility = if (repo.optBoolean("private")) "özel" else "açık"
                val description = repo.optString("description").takeIf { it.isNotBlank() && it != "null" }
                add(
                    "• ${repo.optString("full_name")} ($visibility, varsayılan: ${repo.optString("default_branch")})" +
                        if (description != null) " — ${description.take(70)}" else ""
                )
            }
        }
        "Depolar (${array.length()}):\n" + lines.joinToString("\n")
    }

    suspend fun readFile(owner: String, repo: String, path: String): Result<String> = call { token ->
        val cleanPath = AgentSafetyPolicy.sanitizeWorkspacePath(path)
            ?: throw GitHubException("Dosya yolu geçersiz: ${path.take(80)}")
        val response = api("GET", repoPath(owner, repo, "contents/${encodePath(cleanPath)}"), token, null)
        when (response.code) {
            404 -> throw GitHubException("Dosya bulunamadı: $owner/$repo/$cleanPath")
            401, 403 -> throw GitHubException("GitHub erişimi reddedildi (${response.code}): ${extractMessage(response.body)}")
        }
        ensureOk(response, "Dosya okunamadı")
        val json = runCatching { JSONObject(response.body) }.getOrNull()
        if (json == null) {
            val array = runCatching { org.json.JSONArray(response.body) }.getOrNull()
                ?: throw GitHubException("GitHub yanıtı okunamadı.")
            val names = buildList {
                for (index in 0 until minOf(array.length(), 40)) {
                    val item = array.optJSONObject(index) ?: continue
                    add(item.optString("name") + if (item.optString("type") == "dir") "/" else "")
                }
            }
            return@call "Klasör içeriği ($owner/$repo/$cleanPath): ${names.joinToString(", ")}"
        }
        val encoded = json.optString("content").replace("\n", "")
        val size = json.optLong("size", 0L)
        if (json.optString("encoding") == "none" || (encoded.isBlank() && size > 0L)) {
            return@call "Dosya çok büyük ($size bayt): GitHub içerik API'si 1 MB üzerindeki dosyaların içeriğini vermez. $owner/$repo/$cleanPath"
        }
        val text = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8).take(14_000)
        "Dosya: $owner/$repo/$cleanPath ($size bayt, sha ${json.optString("sha").take(7)})\n$text"
    }

    suspend fun pushFile(
        owner: String,
        repo: String,
        path: String,
        content: String,
        message: String,
        branch: String = ""
    ): Result<String> = call { token ->
        val cleanPath = AgentSafetyPolicy.sanitizeWorkspacePath(path)
            ?: throw GitHubException("GitHub dosya yolu geçersiz: ${path.take(80)}")
        val targetBranch = branch.trim().ifBlank { defaultBranch(owner, repo, token) }
        val contentsUrl = repoPath(owner, repo, "contents/${encodePath(cleanPath)}")
        val existing = api("GET", "$contentsUrl?ref=${encode(targetBranch)}", token, null)
        val sha = when (existing.code) {
            200 -> runCatching { JSONObject(existing.body).optString("sha").takeIf { it.isNotBlank() } }.getOrNull()
            404 -> null
            else -> throw GitHubException("GitHub okuma hatası (${existing.code}): ${extractMessage(existing.body)}")
        }
        val body = JSONObject()
            .put("message", message.ifBlank { "Update $cleanPath" })
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .put("branch", targetBranch)
        if (sha != null) body.put("sha", sha)
        val put = api("PUT", contentsUrl, token, body.toString())
        ensureOk(put, "Dosya gönderilemedi")
        val commitSha = runCatching { JSONObject(put.body).optJSONObject("commit")?.optString("sha").orEmpty() }.getOrDefault("")
        "GitHub'a gönderildi: $cleanPath ($owner/$repo · $targetBranch" +
            (if (commitSha.isNotBlank()) " · commit ${commitSha.take(7)}" else "") + ")"
    }

    suspend fun listBranches(owner: String, repo: String): Result<String> = call { token ->
        val response = api("GET", repoPath(owner, repo, "branches?per_page=50"), token, null)
        ensureOk(response, "Branch listesi alınamadı")
        val array = org.json.JSONArray(response.body)
        val names = buildList { for (index in 0 until array.length()) add(array.optJSONObject(index)?.optString("name").orEmpty()) }
            .filter { it.isNotBlank() }
        "Branch'ler ($owner/$repo): ${names.joinToString(", ")}"
    }

    suspend fun createBranch(owner: String, repo: String, newBranch: String, fromBranch: String = ""): Result<String> = call { token ->
        val cleanNew = newBranch.trim()
        if (!BRANCH_PATTERN.matches(cleanNew) || cleanNew.contains("..")) {
            throw GitHubException("Branch adı geçersiz: ${newBranch.take(60)}")
        }
        val source = fromBranch.trim().ifBlank { defaultBranch(owner, repo, token) }
        val refResponse = api("GET", repoPath(owner, repo, "git/ref/heads/${encodeLoose(source)}"), token, null)
        if (refResponse.code == 404) throw GitHubException("Kaynak branch bulunamadı: $source")
        ensureOk(refResponse, "Kaynak branch okunamadı")
        val sha = JSONObject(refResponse.body).optJSONObject("object")?.optString("sha").orEmpty()
        if (sha.isBlank()) throw GitHubException("Kaynak branch SHA bilgisi alınamadı.")
        val body = JSONObject().put("ref", "refs/heads/$cleanNew").put("sha", sha)
        val created = api("POST", repoPath(owner, repo, "git/refs"), token, body.toString())
        if (created.code == 422) throw GitHubException("Branch zaten var veya ad geçersiz: $cleanNew")
        ensureOk(created, "Branch oluşturulamadı")
        "Branch oluşturuldu: $cleanNew (kaynak: $source, ${sha.take(7)})"
    }

    suspend fun createPullRequest(
        owner: String,
        repo: String,
        head: String,
        base: String,
        title: String,
        body: String = ""
    ): Result<String> = call { token ->
        val cleanHead = head.trim()
        val cleanBase = base.trim().ifBlank { defaultBranch(owner, repo, token) }
        if (cleanHead.isBlank()) throw GitHubException("Pull request için head branch gerekli.")
        val payload = JSONObject()
            .put("title", title.trim().ifBlank { "ANON SKY değişiklikleri" }.take(120))
            .put("head", cleanHead)
            .put("base", cleanBase)
            .put("body", body.take(2_000))
        val response = api("POST", repoPath(owner, repo, "pulls"), token, payload.toString())
        ensureOk(response, "Pull request oluşturulamadı")
        val json = JSONObject(response.body)
        "Pull request #${json.optInt("number")} oluşturuldu: ${json.optString("html_url")} ($cleanHead → $cleanBase)"
    }

    suspend fun listWorkflowRuns(owner: String, repo: String): Result<String> = call { token ->
        val response = api("GET", repoPath(owner, repo, "actions/runs?per_page=5"), token, null)
        ensureOk(response, "Actions çalışmaları okunamadı")
        val runs = JSONObject(response.body).optJSONArray("workflow_runs")
        if (runs == null || runs.length() == 0) return@call "Bu depoda henüz Actions çalışması yok."
        val lines = buildList {
            for (index in 0 until runs.length()) {
                val run = runs.optJSONObject(index) ?: continue
                add(
                    "• #${run.optInt("run_number")} ${run.optString("name")} · ${run.optString("status")}/" +
                        "${run.optString("conclusion").takeIf { it != "null" } ?: "-"} · branch ${run.optString("head_branch")}" +
                        " · ${run.optString("html_url")}"
                )
            }
        }
        "Actions çalışmaları ($owner/$repo):\n" + lines.joinToString("\n")
    }

    suspend fun dispatchWorkflow(owner: String, repo: String, workflow: String): Result<String> = call { token ->
        val clean = workflow.trim().ifBlank { throw GitHubException("Workflow dosya adı veya ID'si gerekli (örn. build.yml).") }
        val ref = defaultBranch(owner, repo, token)
        val response = api(
            "POST",
            repoPath(owner, repo, "actions/workflows/${encode(clean)}/dispatches"),
            token,
            JSONObject().put("ref", ref).toString()
        )
        if (response.code == 404) throw GitHubException("Workflow bulunamadı: $clean")
        if (response.code == 403 || response.code == 422) {
            throw GitHubException("Workflow tetiklenemedi (${response.code}): ${extractMessage(response.body)}")
        }
        ensureOk(response, "Workflow tetiklenemedi")
        "Workflow tetiklendi: $clean ($owner/$repo · $ref). Sonuçları görmek için GITHUB_ACTIONS değerini boş bırak."
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private suspend fun <T> call(block: (String) -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            val token = keyStore.get(SecureKeyStore.GITHUB_TOKEN_SLOT)
                ?: return@withContext Result.failure(
                    IllegalStateException("GitHub token kayıtlı değil. Bağlantılar → GitHub bölümünden ekle.")
                )
            Result.success(block(token))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(IllegalStateException(error.message ?: "GitHub bağlantı hatası."))
        }
    }

    private fun defaultBranch(owner: String, repo: String, token: String): String {
        val response = api("GET", repoPath(owner, repo, ""), token, null)
        ensureOk(response, "Depo bilgisi alınamadı")
        return JSONObject(response.body).optString("default_branch").ifBlank { "main" }
    }

    private fun repoPath(owner: String, repo: String, suffix: String): String {
        val base = "/repos/${encode(owner)}/${encode(repo)}"
        return if (suffix.isBlank()) base else "$base/$suffix"
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun encodePath(path: String): String = path.split('/').joinToString("/") { encode(it) }

    /** Encodes only spaces and '#', keeping '/' so branch names like feature/x work in git ref URLs. */
    private fun encodeLoose(value: String): String =
        value.replace("%", "%25").replace(" ", "%20").replace("#", "%23")

    private data class HttpResponse(val code: Int, val body: String)

    private fun ensureOk(response: HttpResponse, what: String) {
        if (response.code !in 200..299) {
            throw GitHubException("$what (${response.code}): ${extractMessage(response.body)}")
        }
    }

    private fun api(method: String, path: String, token: String, body: String?): HttpResponse {
        val connection = (URL("https://api.github.com$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ANON-SKY-Android")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText().take(80_000) }.orEmpty()
            return HttpResponse(code, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun extractMessage(body: String): String =
        runCatching { JSONObject(body).optString("message") }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.take(200) ?: "bilinmeyen hata"

    private class GitHubException(message: String) : Exception(message)

    private companion object {
        val BRANCH_PATTERN = Regex("[A-Za-z0-9._/-]{1,80}")
    }
}
