package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.api.BitbucketApiException
import dev.silverhorn.fca.seamless.bitbucket.comments.api.ProbeParsers
import dev.silverhorn.fca.seamless.bitbucket.comments.api.client.BitbucketRestClient
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings.BitbucketConfigurable
import git4idea.repo.GitRepositoryManager

/**
 * "Test Connection" in the settings. Besides checking connectivity it probes which comment
 * sources the server offers (Activity Streams, diff-with-comments, likes) and runs a dry run of
 * the new-comments check. Every finding is also written to idea.log with the prefix
 * `[ConnectionTest]` so the results can be inspected in detail.
 */
class ConnectionTester(private val project: Project) {

    private val log = logger<ConnectionTester>()

    enum class Status { OK, WARN, FAIL, INFO }

    data class Line(val status: Status, val text: String)

    class Report {
        val lines = mutableListOf<Line>()
        fun add(status: Status, text: String) {
            lines += Line(status, text)
        }

        fun toHtml(): String = lines.joinToString("<br>", "<html>", "</html>") { line ->
            val mark = when (line.status) {
                Status.OK -> "<font color='#59A869'>✔</font>"
                Status.WARN -> "<font color='#D9A343'>!</font>"
                Status.FAIL -> "<font color='#E55B5B'>✘</font>"
                Status.INFO -> "<font color='#6E7781'>•</font>"
            }
            "$mark ${StringUtil.escapeXmlEntities(line.text)}"
        }
    }

    /**
     * @param tokenOverride token typed into the settings but not applied yet; null = stored token
     */
    fun run(indicator: ProgressIndicator, tokenOverride: String?): Report {
        val report = Report()
        fun step(text: String, fraction: Double) {
            indicator.checkCanceled()
            indicator.text = text
            indicator.fraction = fraction
        }

        // 1. Context + token -------------------------------------------------
        step("Resolving repository…", 0.0)
        val service = CommitCommentService.getInstance(project)
        val repo = GitRepositoryManager.getInstance(project).repositories.firstOrNull { service.resolveContext(it) != null }
        val ctx = service.resolveContext(repo) ?: return report.also {
            it.add(Status.FAIL, "No Bitbucket remote found in project '${project.name}' and no fallback configured.")
        }
        val token = tokenOverride?.takeIf { it.isNotBlank() } ?: BitbucketConfigurable.loadToken(ctx.serverUrl)
            ?: return report.also { it.add(Status.FAIL, "No Personal Access Token stored for ${ctx.host}.") }
        val client = BitbucketRestClient(ctx.serverUrl, ctx.projectKey, ctx.repoSlug, token)

        // 2. Connection / user ----------------------------------------------
        step("Connecting…", 0.1)
        val userName: String
        try {
            val user = client.getCurrentUser()
            userName = user.name.ifBlank { user.slug }
            report.add(Status.OK, "Connected to ${ctx.serverUrl} as ${user.displayName.ifBlank { user.slug }} (${user.slug})")
        } catch (ex: Exception) {
            report.add(Status.FAIL, "Connection to ${ctx.serverUrl} failed: ${describe(ex)}")
            return report.also { logReport(it) }
        }

        // 3. Repository -------------------------------------------------------
        step("Checking repository access…", 0.2)
        try {
            client.getRepositoryRaw()
            report.add(Status.OK, "Repository ${ctx.projectKey}/${ctx.repoSlug} accessible")
        } catch (ex: Exception) {
            report.add(Status.FAIL, "Repository ${ctx.projectKey}/${ctx.repoSlug} not accessible: ${describe(ex)}")
            return report.also { logReport(it) }
        }

        // 4. Activity stream ----------------------------------------------------
        step("Checking activity stream…", 0.3)
        probeActivityStream(client, userName, report)

        // 5. Diff with comments vs. per-file comments on one of my commits ------
        step("Checking comment sync…", 0.45)
        var sampleComment: Pair<String, Long>? = null
        val myCommits = repo?.let { NewCommentsChecker.getInstance(project).recentPushedCommits(it, 10) }.orEmpty()
        if (myCommits.isEmpty()) {
            report.add(Status.INFO, "Comment sync: no pushed commits by you to test with")
        } else {
            var tested = false
            for (commit in myCommits) {
                indicator.checkCanceled()
                val perFile = try {
                    client.getCommitChanges(commit.hash).map { it.path.toPathString() }.filter { it.isNotBlank() }
                        .take(CommitCommentService.MAX_FILES_TO_COUNT)
                        .flatMap { client.getFileComments(commit.hash, it) }
                } catch (ex: Exception) {
                    log.info("[ConnectionTest] per-file comments for ${commit.hash.take(8)} failed: ${describe(ex)}")
                    continue
                }
                if (perFile.isEmpty()) continue
                val perFileCount = perFile.sumOf { 1 + countReplies(it) }
                sampleComment = commit.hash to perFile.first().id
                try {
                    val diffCount = ProbeParsers.countDiffComments(client.getCommitDiffWithComments(commit.hash))
                    log.info("[ConnectionTest] ${commit.hash.take(8)}: diff endpoint $diffCount comments, per-file endpoint $perFileCount")
                    report.add(
                        if (diffCount == perFileCount) Status.OK else Status.WARN,
                        "Comment sync: fast mode ${if (diffCount == perFileCount) "supported" else "incomplete"} " +
                            "($diffCount of $perFileCount comments on ${commit.hash.take(8)})"
                    )
                } catch (ex: Exception) {
                    log.info("[ConnectionTest] diff with comments failed: ${describe(ex)}")
                    report.add(Status.INFO, "Comment sync: fast mode not available (${describe(ex)})")
                }
                tested = true
                break
            }
            if (!tested) report.add(Status.INFO, "Comment sync: none of your last ${myCommits.size} commits has comments to compare")
        }

        // 6. Likes ----------------------------------------------------------------
        step("Checking reactions…", 0.55)
        sampleComment?.let { (hash, id) ->
            try {
                val likes = client.getLikes(hash, id)
                report.add(Status.OK, "Reactions (likes) supported")
                log.info("[ConnectionTest] likes on comment $id: ${likes.size}")
            } catch (ex: BitbucketApiException) {
                report.add(Status.INFO, if (ex.statusCode == 404) "Reactions (likes): not available on this server" else "Reactions (likes): ${describe(ex)}")
            } catch (ex: Exception) {
                report.add(Status.INFO, "Reactions (likes): ${describe(ex)}")
            }
        }

        // 7. New comments (dry run of the startup check) -------------------------
        step("Looking for new comments…", 0.65)
        val preview = NewCommentsChecker.getInstance(project).preview(indicator)
        log.info("[ConnectionTest] new-comments preview: $preview")
        when {
            preview.problem != null -> report.add(Status.WARN, "New comments: ${preview.problem}")
            preview.baselineExists ->
                report.add(Status.OK, "Received ${preview.newCount} new comment${if (preview.newCount == 1) "" else "s"} for you " +
                    "(last ${preview.commitsChecked} pushed commits)")
            else ->
                report.add(Status.OK, "Received ${preview.newCount} comment${if (preview.newCount == 1) "" else "s"} from others on your " +
                    "last ${preview.commitsChecked} pushed commits")
        }

        indicator.fraction = 1.0
        return report.also { logReport(it) }
    }

    /**
     * Tries several auth/filter variants of the Activity Streams servlet, logs the raw response head
     * of each and reports the first variant that returns entries.
     */
    private fun probeActivityStream(client: BitbucketRestClient, userName: String, report: Report) {
        data class Variant(val label: String, val filter: Boolean, val basicUser: String?)
        val variants = listOf(
            Variant("token, project filter", true, null),
            Variant("basic auth, project filter", true, userName),
            Variant("basic auth, no filter", false, userName)
        )
        val outcomes = mutableListOf<String>()
        for (v in variants) {
            try {
                val raw = client.getActivityStream(filterByProject = v.filter, basicAuthUser = v.basicUser)
                log.info("[ConnectionTest] activity stream (${v.label}) raw head: ${raw.take(600).replace(Regex("\\s+"), " ")}")
                val entries = ProbeParsers.parseAtomEntries(raw)
                val commentEntries = entries.filter(ProbeParsers::isCommentEntry)
                log.info("[ConnectionTest] activity stream (${v.label}): ${entries.size} entries, ${commentEntries.size} about comments")
                entries.take(10).forEach { log.info("[ConnectionTest]   stream entry: ${it.updated} | ${it.title}") }
                outcomes += "${v.label}: ${entries.size}"
                if (entries.isNotEmpty()) {
                    report.add(
                        if (commentEntries.isNotEmpty()) Status.OK else Status.INFO,
                        "Activity feed: ${entries.size} recent events, ${commentEntries.size} comment events (${v.label})"
                    )
                    return
                }
            } catch (ex: Exception) {
                log.info("[ConnectionTest] activity stream (${v.label}) failed: ${describe(ex)}")
                outcomes += "${v.label}: ${describe(ex)}"
            }
        }
        report.add(Status.INFO, "Activity feed: no events (${outcomes.joinToString("; ")})")
    }

    private fun countReplies(c: dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.CommentDto): Int =
        c.comments.sumOf { 1 + countReplies(it) }

    private fun describe(ex: Exception): String = when (ex) {
        is BitbucketApiException -> "HTTP ${ex.statusCode}${ex.messages.firstOrNull()?.let { " – ${it.take(120)}" } ?: ""}"
        else -> ex.message?.take(120) ?: ex.javaClass.simpleName
    }

    private fun logReport(report: Report) {
        report.lines.forEach { log.info("[ConnectionTest] ${it.status}: ${it.text}") }
    }
}
