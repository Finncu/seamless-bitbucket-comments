package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.impl.VcsLogNavigationUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.PluginMetadata
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.NewCommentDetector
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings.BitbucketSettingsState
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.config.GitConfigUtil
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bitbucket Server has no API for "new comments in a repository", so this checks the user's own
 * most recent **pushed** commits (authored by `user.email`, reachable from a remote branch) one by
 * one and reports comments by other people that arrived since the last check.
 *
 * Cost: per commit 1 request for the changed files + 1 per file. Runs in the background.
 */
@Service(Service.Level.PROJECT)
class NewCommentsChecker(private val project: Project) {

    private val log = logger<NewCommentsChecker>()
    private val running = AtomicBoolean(false)

    internal data class MyCommit(val repo: GitRepository, val hash: String, val subject: String)

    /** Result of a dry run: what a check would report right now. */
    data class Preview(
        val commitsChecked: Int,
        val commitsLoaded: Int,
        /** new comments by others since the last check (all foreign comments when no baseline yet) */
        val newCount: Int,
        val baselineExists: Boolean,
        val problem: String? = null
    )

    /** Same computation as [check] but read-only: no state change, no notification. Background thread. */
    fun preview(indicator: ProgressIndicator?): Preview {
        val service = CommitCommentService.getInstance(project)
        val repos = GitRepositoryManager.getInstance(project).repositories.filter { service.resolveContext(it) != null }
        if (repos.isEmpty()) return Preview(0, 0, 0, false, "no Bitbucket repository in project")
        if (!service.ensureCurrentUser(repos.first(), force = true)) return Preview(0, 0, 0, false, "current user unknown")
        val commits = repos.flatMap { recentPushedCommits(it, BitbucketSettingsState.instance.recentCommitsToCheck) }
        val loaded = mutableMapOf<String, List<CommitComment>>()
        commits.forEachIndexed { i, commit ->
            indicator?.checkCanceled()
            indicator?.fraction = i.toDouble() / commits.size.coerceAtLeast(1)
            service.fetchCommitComments(commit.hash, commit.repo)?.let { loaded[commit.hash] = it }
        }
        val state = SeenCommentsState.getInstance(project).state
        val result = NewCommentDetector.detect(loaded, if (state.initialized) state.maxSeenIdByCommit else emptyMap()) {
            service.isCurrentUser(it.authorSlug, it.authorLogin)
        }
        return Preview(commits.size, loaded.size, result.newComments.values.sumOf { it.size }, state.initialized)
    }

    /**
     * Runs the check (blocking, background thread).
     * @param interactive when true, also reports "no new comments" and configuration problems
     */
    fun check(indicator: ProgressIndicator?, interactive: Boolean) {
        if (!running.compareAndSet(false, true)) return
        try {
            doCheck(indicator, interactive)
        } finally {
            running.set(false)
        }
    }

    private fun doCheck(indicator: ProgressIndicator?, interactive: Boolean) {
        val service = CommitCommentService.getInstance(project)
        val settings = BitbucketSettingsState.instance

        val repos = GitRepositoryManager.getInstance(project).repositories.filter { service.resolveContext(it) != null }
        if (repos.isEmpty()) {
            if (interactive) notify("No Bitbucket repository found in this project.", NotificationType.INFORMATION)
            return
        }
        // Without knowing who we are we cannot tell own comments from others' -> don't guess.
        if (!service.ensureCurrentUser(repos.first(), force = interactive)) {
            log.info("New-comments check skipped: current Bitbucket user unknown (token missing?)")
            if (interactive) notify("Could not determine your Bitbucket user — check the token in the settings.", NotificationType.WARNING)
            return
        }

        val commits = repos.flatMap { recentPushedCommits(it, settings.recentCommitsToCheck) }
        if (commits.isEmpty()) {
            if (interactive) notify("No pushed commits by you found.", NotificationType.INFORMATION)
            return
        }

        val loaded = mutableMapOf<String, List<CommitComment>>()
        commits.forEachIndexed { i, commit ->
            indicator?.checkCanceled()
            indicator?.text2 = "${commit.hash.take(8)} ${commit.subject}"
            indicator?.fraction = i.toDouble() / commits.size
            service.fetchCommitComments(commit.hash, commit.repo)?.let { loaded[commit.hash] = it }
        }

        val state = SeenCommentsState.getInstance(project).state
        val result = NewCommentDetector.detect(loaded, state.maxSeenIdByCommit) {
            service.isCurrentUser(it.authorSlug, it.authorLogin)
        }

        // Keep entries of commits that failed to load this time, so they don't re-report later.
        val failed = commits.map { it.hash }.filter { it !in loaded }
        state.maxSeenIdByCommit = HashMap(result.updatedSeen + failed.mapNotNull { h -> state.maxSeenIdByCommit[h]?.let { h to it } })

        if (!state.initialized) {
            state.initialized = true
            log.info("New-comments baseline stored for ${loaded.size} commit(s)")
            if (interactive) notify("Baseline stored for ${loaded.size} commit(s); from now on new comments are reported.", NotificationType.INFORMATION)
            return
        }

        CommentCountLoader.getInstance(project).reset()
        if (result.newComments.isEmpty()) {
            if (interactive) notify("No new comments on your last ${commits.size} pushed commit(s).", NotificationType.INFORMATION)
            return
        }
        notifyNewComments(commits.filter { it.hash in result.newComments }, result.newComments)
    }

    /** `git log --remotes --author=<user.email> -n N` — the user's own commits that are already pushed. */
    internal fun recentPushedCommits(repo: GitRepository, limit: Int): List<MyCommit> {
        val email = runCatching { GitConfigUtil.getValue(project, repo.root, GitConfigUtil.USER_EMAIL) }.getOrNull()
        if (email.isNullOrBlank()) {
            log.info("No git user.email configured for ${repo.root.name}; skipping")
            return emptyList()
        }
        val handler = GitLineHandler(project, repo.root, GitCommand.LOG).apply {
            setSilent(true)
            addParameters(
                "--remotes", "--no-merges",
                "--author=<${email}>", "--regexp-ignore-case", "--fixed-strings",
                "-n", limit.coerceIn(1, 200).toString(),
                "--format=%H%x1f%s"
            )
        }
        val result = Git.getInstance().runCommand(handler)
        if (!result.success()) {
            log.warn("git log failed in ${repo.root.name}: ${result.errorOutputAsJoinedString}")
            return emptyList()
        }
        return result.output.mapNotNull { line ->
            val parts = line.split('\u001f', limit = 2)
            parts[0].trim().takeIf { it.length == 40 }?.let { MyCommit(repo, it, parts.getOrElse(1) { "" }) }
        }
    }

    private fun notifyNewComments(commits: List<MyCommit>, newComments: Map<String, List<CommitComment>>) {
        val total = newComments.values.sumOf { it.size }
        val lines = commits.take(MAX_LINES).joinToString("<br>") { commit ->
            val comments = newComments.getValue(commit.hash)
            val authors = comments.map { it.authorName.ifBlank { it.authorSlug } }.distinct().joinToString(", ")
            "<b>${commit.hash.take(8)}</b> ${StringUtil.escapeXmlEntities(StringUtil.shortenTextWithEllipsis(commit.subject, 50, 0))}" +
                " — ${comments.size} new (${StringUtil.escapeXmlEntities(authors)})"
        } + if (commits.size > MAX_LINES) "<br>… and ${commits.size - MAX_LINES} more commit(s)" else ""

        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup(PluginMetadata.NOTIFICATION_GROUP_ID)
            .createNotification(
                "$total new Bitbucket comment${if (total == 1) "" else "s"} on your commits",
                lines,
                NotificationType.INFORMATION
            )
        val service = CommitCommentService.getInstance(project)
        commits.take(MAX_ACTIONS).forEach { commit ->
            notification.addAction(NotificationAction.createSimple("Show ${commit.hash.take(8)} in Git log") {
                VcsLogNavigationUtil.jumpToRevisionAsync(project, commit.repo.root, HashImpl.build(commit.hash))
            })
        }
        commits.firstOrNull()?.let { first ->
            service.commitWebUrl(first.repo, first.hash)?.let { url ->
                notification.addAction(NotificationAction.createSimple("Open in Bitbucket") { BrowserUtil.browse(url) })
            }
        }
        notification.notify(project)
    }

    private fun notify(message: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(PluginMetadata.NOTIFICATION_GROUP_ID)
            .createNotification("Bitbucket comments", message, type)
            .notify(project)
    }

    companion object {
        private const val MAX_LINES = 5
        private const val MAX_ACTIONS = 2

        fun getInstance(project: Project): NewCommentsChecker = project.getService(NewCommentsChecker::class.java)

        /** Queues a background check with progress in the status bar. */
        fun runInBackground(project: Project, interactive: Boolean) {
            ProgressManager.getInstance().run(object : com.intellij.openapi.progress.Task.Backgroundable(
                project, "Checking Bitbucket for new comments", true
            ) {
                override fun run(indicator: ProgressIndicator) = getInstance(project).check(indicator, interactive)
            })
        }
    }
}
