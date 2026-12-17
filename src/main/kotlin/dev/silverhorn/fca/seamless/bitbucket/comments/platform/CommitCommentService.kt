package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import dev.silverhorn.fca.seamless.bitbucket.comments.PluginMetadata
import dev.silverhorn.fca.seamless.bitbucket.comments.api.BitbucketApiException
import dev.silverhorn.fca.seamless.bitbucket.comments.api.client.BitbucketRestClient
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.CommentPayload
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitCommentSummary
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.AnchorMapper
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings.BitbucketConfigurable
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings.BitbucketSettingsState
import git4idea.repo.GitRepository
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.UserDto
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Project-scoped façade for all Bitbucket commit-comment operations.
 *
 * Every operation optionally takes the [GitRepository] the commit belongs to, so that
 * multi-repo projects talk to the right Bitbucket repository. Without a repo, the first
 * Bitbucket remote of the project is used.
 *
 * **Threading contract:** all methods doing network I/O are blocking and must be called
 * from a background thread.
 */
@Service(Service.Level.PROJECT)
class CommitCommentService(private val project: Project) {

    private val log = logger<CommitCommentService>()

    /** Show the "not configured" hint only once per project session. */
    private val missingTokenNotified = AtomicBoolean(false)

    // ── Context / client ────────────────────────────────────────────────────

    /** Resolves the Bitbucket context for [repo] (or the whole project). No I/O; callable from any thread. */
    fun resolveContext(repo: GitRepository? = null): BitbucketRepoContext? {
        val settings = BitbucketSettingsState.instance
        return repo?.let { BitbucketRepoContextResolver.resolve(it, settings) }
            ?: BitbucketRepoContextResolver.resolve(project, settings)
    }

    /** Web URL of a commit in Bitbucket, or null if no Bitbucket remote is known. */
    fun commitWebUrl(repo: GitRepository?, commitHash: String): String? {
        val ctx = resolveContext(repo) ?: return null
        val base = if (ctx.projectKey.startsWith("~")) "users/${ctx.projectKey.drop(1)}" else "projects/${ctx.projectKey}"
        return "${ctx.serverUrl}/$base/repos/${ctx.repoSlug}/commits/$commitHash"
    }

    private fun buildClient(repo: GitRepository?): BitbucketRestClient? {
        val context = resolveContext(repo) ?: run {
            log.info("Bitbucket context could not be resolved from git remotes or settings")
            return null
        }
        val token = BitbucketConfigurable.loadToken(context.serverUrl) ?: run {
            log.warn("No Bitbucket token stored for host '${context.host}'")
            notifyNotConfigured("No Personal Access Token stored for ${context.host}.")
            return null
        }
        return BitbucketRestClient(context.serverUrl, context.projectKey, context.repoSlug, token)
    }

    // ── Current user ────────────────────────────────────────────────────────

    /** Last failed attempt to resolve the user; avoids hammering whoami on every diff. */
    @Volatile
    private var userResolveFailedAt = 0L

    /**
     * Makes sure [BitbucketSettingsState.userSlug] / [BitbucketSettingsState.userName] are known
     * (via the whoami endpoint). Returns true when the user is known afterwards. Background thread only.
     */
    fun ensureCurrentUser(repo: GitRepository? = null, force: Boolean = false): Boolean {
        val settings = BitbucketSettingsState.instance
        if (!force && settings.userSlug.isNotBlank()) return true
        if (!force && System.currentTimeMillis() - userResolveFailedAt < 60_000) return false
        val client = buildClient(repo) ?: return false
        return try {
            val user = client.getCurrentUser()
            settings.userSlug = user.slug
            settings.userName = user.name.ifBlank { user.slug }
            log.info("Resolved Bitbucket user: slug=${user.slug} name=${settings.userName}")
            user.slug.isNotBlank()
        } catch (ex: Exception) {
            userResolveFailedAt = System.currentTimeMillis()
            log.warn("Could not resolve current Bitbucket user: ${ex.message}")
            false
        }
    }

    /** True when [authorSlug] / [authorLogin] belong to the authenticated user. False when unknown. */
    fun isCurrentUser(authorSlug: String, authorLogin: String = ""): Boolean {
        val s = BitbucketSettingsState.instance
        val mine = listOf(s.userSlug, s.userName).filter { it.isNotBlank() }
        if (mine.isEmpty()) return false
        return listOf(authorSlug, authorLogin).filter { it.isNotBlank() }.any { a -> mine.any { it.equals(a, ignoreCase = true) } }
    }

    // ── Read ────────────────────────────────────────────────────────────────

    /**
     * Fetches the comments anchored to one file of a commit (top-level comments with nested replies).
     * Returns null when the request failed or the plugin is not configured.
     */
    fun fetchFileComments(repo: GitRepository?, commitHash: String, path: String): List<CommitComment>? {
        val client = buildClient(repo) ?: return null
        ensureCurrentUser(repo) // needed for mention highlighting and the Edit/Delete fallback
        val userSlug = BitbucketSettingsState.instance.userSlug
        return guarded("Failed to load Bitbucket comments for ${commitHash.take(8)}") {
            client.getFileComments(commitHash, path).map { AnchorMapper.toDomain(it, userSlug) }
        }
    }

    /**
     * Counts all comments of a commit (1 request for the changed files + 1 per file) for the
     * Git log badge and stores the result in the [CommentCache].
     *
     * - Commit unknown to Bitbucket (not pushed yet, HTTP 404) → summary with 0 comments.
     * - Commit with more than [MAX_FILES_TO_COUNT] changed files → incomplete summary (no badge),
     *   to avoid hundreds of requests while scrolling through big merges.
     * - Any other failure → null (caller retries later). Never notifies; this runs while painting.
     */
    fun loadCommitSummary(commitHash: String, repo: GitRepository?): CommitCommentSummary? {
        val client = buildClient(repo) ?: return null
        val userSlug = BitbucketSettingsState.instance.userSlug
        val summary = try {
            val paths = client.getCommitChanges(commitHash).map { it.path.toPathString() }.filter { it.isNotBlank() }
            if (paths.size > MAX_FILES_TO_COUNT) {
                CommitCommentSummary(commitHash, 0, 0, complete = false)
            } else {
                val all = paths.flatMap { client.getFileComments(commitHash, it) }.map { AnchorMapper.toDomain(it, userSlug) }
                CommitCommentSummary(commitHash, countAll(all), countMentions(all))
            }
        } catch (ex: BitbucketApiException) {
            if (ex.statusCode == 404) {
                CommitCommentSummary(commitHash, 0, 0)
            } else {
                log.debug("Counting comments of ${commitHash.take(8)} failed: HTTP ${ex.statusCode} ${ex.messages}")
                return null
            }
        } catch (ex: Exception) {
            log.debug("Counting comments of ${commitHash.take(8)} failed", ex)
            return null
        }
        CommentCache.instance.put(commitHash, summary)
        return summary
    }

    /**
     * All comments of a commit (top-level with replies), also refreshing the log badge cache.
     * Commit not on the server (404) → empty list. Other failures → null. Never notifies.
     */
    fun fetchCommitComments(commitHash: String, repo: GitRepository?): List<CommitComment>? {
        val client = buildClient(repo) ?: return null
        val userSlug = BitbucketSettingsState.instance.userSlug
        return try {
            val paths = client.getCommitChanges(commitHash).map { it.path.toPathString() }.filter { it.isNotBlank() }
            if (paths.size > MAX_FILES_TO_COUNT) return emptyList()
            val all = paths.flatMap { client.getFileComments(commitHash, it) }.map { AnchorMapper.toDomain(it, userSlug) }
            CommentCache.instance.put(commitHash, CommitCommentSummary(commitHash, countAll(all), countMentions(all)))
            all
        } catch (ex: BitbucketApiException) {
            if (ex.statusCode == 404) emptyList() else null.also { log.debug("Loading comments of ${commitHash.take(8)} failed: ${ex.messages}") }
        } catch (ex: Exception) {
            log.debug("Loading comments of ${commitHash.take(8)} failed", ex)
            null
        }
    }

    // ── Users (mention completion / display names) ──────────────────────────

    private val searchCache = ConcurrentHashMap<String, Pair<Long, List<UserDto>>>()

    /** Searches Bitbucket users for `@` completion (cached for a minute). Blocking; never notifies. */
    fun searchUsers(prefix: String, repo: GitRepository?): List<UserDto> {
        val key = prefix.lowercase()
        searchCache[key]?.let { (at, users) -> if (System.currentTimeMillis() - at < 60_000) return users }
        val client = buildClient(repo) ?: return emptyList()
        return try {
            client.searchUsers(prefix).also {
                UserDirectory.remember(it)
                searchCache[key] = System.currentTimeMillis() to it
            }
        } catch (ex: Exception) {
            log.debug("User search for '$prefix' failed", ex)
            emptyList()
        }
    }

    /** Looks up display names for mentioned logins not known yet. Returns true when something new was learned. */
    fun resolveUserNames(logins: Collection<String>, repo: GitRepository?): Boolean {
        val missing = logins.filter { !UserDirectory.isKnown(it) && !UserDirectory.isMarkedUnknown(it) }.distinct()
        if (missing.isEmpty()) return false
        val client = buildClient(repo) ?: return false
        var learned = false
        for (login in missing.take(20)) {
            val match = runCatching { client.searchUsers(login, limit = 5) }.getOrDefault(emptyList())
                .firstOrNull { it.name.equals(login, true) || it.slug.equals(login, true) }
            if (match != null) {
                UserDirectory.remember(listOf(match))
                learned = true
            } else {
                UserDirectory.markUnknown(login)
            }
        }
        return learned
    }

    // ── Likes ───────────────────────────────────────────────────────────────

    /** Like state of one comment. */
    data class LikeInfo(val count: Int, val likedByMe: Boolean, val names: List<String>)

    /** null = not known yet; false = the server has no comment-likes API (404) → hide the button. */
    @Volatile
    var likesSupported: Boolean? = null
        private set

    /** Loads likes for [commentIds]. Returns null when likes are unsupported or loading failed. */
    fun fetchLikes(repo: GitRepository?, commitHash: String, commentIds: List<Long>): Map<Long, LikeInfo>? {
        if (likesSupported == false || commentIds.isEmpty()) return null
        val client = buildClient(repo) ?: return null
        return try {
            commentIds.associateWith { id ->
                val users = client.getLikes(commitHash, id)
                LikeInfo(
                    count = users.size,
                    likedByMe = users.any { isCurrentUser(it.slug, it.name) },
                    names = users.map { it.displayName.ifBlank { it.slug } }
                )
            }.also { likesSupported = true }
        } catch (ex: BitbucketApiException) {
            if (ex.statusCode == 404) {
                likesSupported = false
                log.info("Bitbucket comment-likes API not available on this server -> like button hidden")
            } else {
                log.debug("Loading likes failed: HTTP ${ex.statusCode} ${ex.messages}")
            }
            null
        } catch (ex: Exception) {
            log.debug("Loading likes failed", ex)
            null
        }
    }

    /** Likes or un-likes a comment. Returns true on success (errors are notified). */
    fun setLiked(repo: GitRepository?, commitHash: String, commentId: Long, liked: Boolean): Boolean {
        val client = buildClient(repo) ?: return false
        return guarded(if (liked) "Failed to like comment" else "Failed to remove like") {
            if (liked) client.like(commitHash, commentId) else client.unlike(commitHash, commentId)
            true
        } ?: false
    }

    // ── Write ───────────────────────────────────────────────────────────────

    /** Posts a new comment (inline, reply or commit-level). Returns null on error (already notified). */
    fun postComment(commitHash: String, payload: CommentPayload, repo: GitRepository? = null): CommitComment? {
        val client = buildClient(repo) ?: return null
        return guarded("Failed to post Bitbucket comment") {
            val dto = client.postComment(commitHash, payload)
            invalidate(commitHash)
            AnchorMapper.toDomain(dto, BitbucketSettingsState.instance.userSlug)
        }
    }

    /** Updates the text of a comment. Returns null on error (already notified). */
    fun updateComment(commitHash: String, commentId: Long, version: Int, newText: String, repo: GitRepository? = null): CommitComment? {
        val client = buildClient(repo) ?: return null
        return guarded("Failed to update Bitbucket comment") {
            val dto = client.updateComment(commitHash, commentId, version, newText)
            invalidate(commitHash)
            AnchorMapper.toDomain(dto, BitbucketSettingsState.instance.userSlug)
        }
    }

    /** Deletes a comment. Returns true on success. */
    fun deleteComment(commitHash: String, commentId: Long, version: Int, repo: GitRepository? = null): Boolean {
        val client = buildClient(repo) ?: return false
        return guarded("Failed to delete Bitbucket comment") {
            client.deleteComment(commitHash, commentId, version)
            invalidate(commitHash)
            true
        } ?: false
    }

    /** Warms the cache for commits that are not cached yet. */
    fun warmCache(commitHashes: List<String>) {
        commitHashes.filterNot { CommentCache.instance.contains(it) }.forEach { loadCommitSummary(it, null) }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private inline fun <T> guarded(errorTitle: String, notify: Boolean = true, block: () -> T): T? =
        try {
            block()
        } catch (ex: BitbucketApiException) {
            log.warn("$errorTitle: HTTP ${ex.statusCode} ${ex.messages}")
            if (notify) notifyError(errorTitle, ex.messages)
            null
        } catch (ex: Exception) {
            log.warn(errorTitle, ex)
            if (notify) notifyError(errorTitle, listOf(ex.message ?: ex.javaClass.simpleName))
            null
        }

    private fun invalidate(commitHash: String) {
        CommentCache.instance.invalidate(commitHash)
        CommentCountLoader.getInstance(project).commitChanged(commitHash)
    }

    private fun countAll(comments: List<CommitComment>): Int =
        comments.sumOf { 1 + countAll(it.children) }

    private fun countMentions(comments: List<CommitComment>): Int =
        comments.sumOf { (if (it.containsMention) 1 else 0) + countMentions(it.children) }

    private fun notifyError(title: String, messages: List<String>) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(PluginMetadata.NOTIFICATION_GROUP_ID)
            .createNotification(title, messages.joinToString("<br>"), NotificationType.ERROR)
            .notify(project)
    }

    private fun notifyNotConfigured(message: String) {
        if (!missingTokenNotified.compareAndSet(false, true)) return
        NotificationGroupManager.getInstance()
            .getNotificationGroup(PluginMetadata.NOTIFICATION_GROUP_ID)
            .createNotification("Bitbucket comments not configured", message, NotificationType.WARNING)
            .addAction(NotificationAction.createSimpleExpiring("Open settings") {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, BitbucketConfigurable::class.java)
            })
            .notify(project)
    }

    companion object {
        /** Commits with more changed files are not counted for the log badge. */
        const val MAX_FILES_TO_COUNT = 150

        fun getInstance(project: Project): CommitCommentService =
            project.getService(CommitCommentService::class.java)
    }
}
