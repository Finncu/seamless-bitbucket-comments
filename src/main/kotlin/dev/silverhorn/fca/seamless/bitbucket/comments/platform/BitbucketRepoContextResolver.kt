package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings.BitbucketSettingsState
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import java.net.URI

/**
 * Resolved Bitbucket repository context required for REST calls.
 *
 * @property serverUrl  HTTP(S) base URL of the Bitbucket server incl. context path, e.g. `https://host/bitbucket`
 * @property projectKey Bitbucket project key, e.g. `PROJ` (or `~user` for personal repositories)
 * @property repoSlug   Bitbucket repository slug, e.g. `my-repo`
 */
data class BitbucketRepoContext(
    val serverUrl: String,
    val projectKey: String,
    val repoSlug: String
) {
    /** Host part of [serverUrl], lower-cased; used as credential key. */
    val host: String get() = BitbucketRepoContextResolver.hostOf(serverUrl)
}

/**
 * Resolves Bitbucket repository metadata from the Git remotes of the workspace
 * (i.e. `.git/config`), with a fallback to manually configured settings.
 *
 * Resolution order:
 * 1. Parse the remotes of all Git repositories (`origin` first).
 *    Project key and repo slug always come from the remote URL.
 * 2. The server URL is derived from the remote. For SSH remotes the SSH port is dropped and
 *    `https://<host>` is assumed. If [BitbucketSettingsState.serverUrl] is set it overrides the
 *    derived HTTP base URL (needed when the HTTP port/context path differs from the SSH host).
 * 3. If no remote can be parsed, all three values are taken from the settings.
 */
object BitbucketRepoContextResolver {

    private val log = logger<BitbucketRepoContextResolver>()

    /** Hosts that are definitely not a Bitbucket *Server* instance. */
    private val FOREIGN_HOSTS = setOf("github.com", "gitlab.com", "bitbucket.org", "dev.azure.com", "ssh.dev.azure.com")

    fun resolve(project: Project, settings: BitbucketSettingsState): BitbucketRepoContext? {
        val repos = GitRepositoryManager.getInstance(project).repositories
        return resolve(repos, settings)
    }

    /** Resolves the context for one specific repository (e.g. the repo a commit belongs to). */
    fun resolve(repo: GitRepository, settings: BitbucketSettingsState): BitbucketRepoContext? =
        resolve(listOf(repo), settings)

    private fun resolve(repos: Collection<GitRepository>, settings: BitbucketSettingsState): BitbucketRepoContext? {
        val remoteUrls = repos.flatMap { repo ->
            repo.remotes
                .sortedBy { if (it.name == "origin") 0 else 1 }
                .flatMap { it.urls + it.pushUrls }
        }.distinct()

        val candidates = remoteUrls.mapNotNull { url -> parseRemoteUrl(url)?.also { log.debug("Parsed Bitbucket remote '$url' -> $it") } }
        val override = settings.serverUrl.trim().trimEnd('/')

        if (candidates.isNotEmpty()) {
            if (override.isBlank()) return candidates.first()
            // Prefer the remote that lives on the configured host; otherwise the SSH host may simply
            // differ from the HTTP host (e.g. git.company vs. bitbucket.company) -> still apply override.
            val overrideHost = hostOf(override)
            val match = candidates.firstOrNull { it.host == overrideHost } ?: candidates.first()
            return match.copy(serverUrl = override)
        }

        if (override.isNotBlank() && settings.projectKey.isNotBlank() && settings.repoSlug.isNotBlank()) {
            return BitbucketRepoContext(override, settings.projectKey.trim(), settings.repoSlug.trim())
        }

        log.info("No Bitbucket remote found in ${remoteUrls.size} remote URL(s) and settings are incomplete")
        return null
    }

    // ── Remote URL parsing ──────────────────────────────────────────────────

    private val HTTP_REGEX = Regex("^(https?)://(?:[^@/]+@)?([^/:?#]+)(?::(\\d+))?(/[^?#]*)?(?:[?#].*)?$", RegexOption.IGNORE_CASE)
    private val SSH_REGEX = Regex("^(?:ssh|git\\+ssh|ssh\\+git)://(?:[^@/]+@)?([^/:]+)(?::\\d+)?/(.+)$", RegexOption.IGNORE_CASE)
    private val SCP_REGEX = Regex("^(?:[^@/:]+@)?([^/:]{2,}):(?!//)(.+)$")

    /**
     * Parses Bitbucket Server remote URL shapes, e.g.:
     * - `https://host/scm/PROJ/repo.git`, `https://user@host:8443/bitbucket/scm/proj/repo.git`
     * - `https://host/projects/PROJ/repos/repo/browse`
     * - `ssh://git@host:7999/proj/repo.git`, `ssh://host/~user/repo.git`
     * - `git@host:PROJ/repo.git`
     *
     * Returns null for anything that does not look like a Bitbucket Server remote.
     */
    internal fun parseRemoteUrl(rawUrl: String): BitbucketRepoContext? {
        val url = rawUrl.trim()
        if (url.isBlank()) return null
        return parseHttp(url) ?: parseSsh(url) ?: parseScpLike(url)
    }

    private fun parseHttp(url: String): BitbucketRepoContext? {
        val m = HTTP_REGEX.matchEntire(url) ?: return null
        val scheme = m.groupValues[1].lowercase()
        val host = m.groupValues[2].lowercase()
        val port = m.groupValues[3]
        val path = m.groupValues[4].trimEnd('/')
        if (host in FOREIGN_HOSTS) return null

        val segments = path.split('/').filter { it.isNotEmpty() }
        val base = buildString {
            append(scheme).append("://").append(host)
            if (port.isNotEmpty() && !isDefaultPort(scheme, port)) append(':').append(port)
        }

        // .../scm/{project}/{repo}.git
        val scmIdx = segments.indexOfLast { it.equals("scm", ignoreCase = true) }
        if (scmIdx >= 0 && segments.size == scmIdx + 3) {
            return build(base + contextPath(segments, scmIdx), segments[scmIdx + 1], segments[scmIdx + 2])
        }

        // .../projects/{project}/repos/{repo}[/browse...]  or  .../users/{user}/repos/{repo}
        val projIdx = segments.indexOfFirst { it.equals("projects", true) || it.equals("users", true) }
        if (projIdx >= 0 && segments.size >= projIdx + 4 && segments[projIdx + 2].equals("repos", true)) {
            val key = if (segments[projIdx].equals("users", true)) "~" + segments[projIdx + 1] else segments[projIdx + 1]
            return build(base + contextPath(segments, projIdx), key, segments[projIdx + 3])
        }
        return null
    }

    private fun parseSsh(url: String): BitbucketRepoContext? {
        val m = SSH_REGEX.matchEntire(url) ?: return null
        return fromSshPath(m.groupValues[1], m.groupValues[2])
    }

    private fun parseScpLike(url: String): BitbucketRepoContext? {
        if (url.contains("://")) return null
        val m = SCP_REGEX.matchEntire(url) ?: return null
        return fromSshPath(m.groupValues[1], m.groupValues[2])
    }

    /** SSH remotes carry no HTTP info: the SSH port is dropped and `https://host` is assumed. */
    private fun fromSshPath(rawHost: String, rawPath: String): BitbucketRepoContext? {
        val host = rawHost.lowercase()
        if (host in FOREIGN_HOSTS) return null
        val segments = rawPath.trim('/').split('/').filter { it.isNotEmpty() }
            .let { if (it.size == 3 && it[0].equals("scm", true)) it.drop(1) else it }
        if (segments.size != 2) return null
        return build("https://$host", segments[0], segments[1])
    }

    private fun build(serverUrl: String, rawKey: String, rawSlug: String): BitbucketRepoContext? {
        val slug = rawSlug.removeSuffix(".git").removeSuffix(".GIT")
        if (rawKey.isBlank() || slug.isBlank()) return null
        // Project keys are upper-case in Bitbucket; personal projects (~user) keep the user name as-is.
        val key = if (rawKey.startsWith("~")) rawKey else rawKey.uppercase()
        return BitbucketRepoContext(serverUrl, key, slug)
    }

    private fun contextPath(segments: List<String>, untilIdx: Int): String =
        if (untilIdx == 0) "" else "/" + segments.subList(0, untilIdx).joinToString("/")

    private fun isDefaultPort(scheme: String, port: String) =
        (scheme == "https" && port == "443") || (scheme == "http" && port == "80")

    /** Lower-cased host of an URL, or the input itself when it cannot be parsed. */
    fun hostOf(url: String): String =
        runCatching { URI(url.trim()).host }.getOrNull()?.lowercase()
            ?: url.trim().substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
}
