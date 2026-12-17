package dev.silverhorn.fca.seamless.bitbucket.comments.ui.vcslog

import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.JBUI
import com.intellij.vcs.log.CommitId
import com.intellij.vcs.log.VcsLogDataKeys
import dev.silverhorn.fca.seamless.bitbucket.comments.PluginMetadata
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.CommentPayload
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.CommitCommentService
import dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments.CommentComposer
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import java.awt.Dimension
import javax.swing.JComponent

/** Shared logic: the single selected commit in the Git log and its repository. */
private fun selectedCommit(e: AnActionEvent): Pair<CommitId, GitRepository?>? {
    val project = e.project ?: return null
    val commits = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION)?.commits ?: return null
    val commit = commits.singleOrNull() ?: return null
    return commit to GitRepositoryManager.getInstance(project).getRepositoryForRootQuick(commit.root)
}

private fun isBitbucketCommit(e: AnActionEvent): Boolean {
    val project = e.project ?: return false
    val (_, repo) = selectedCommit(e) ?: return false
    return CommitCommentService.getInstance(project).resolveContext(repo) != null
}

/** Git log context menu: "Add Bitbucket Comment…" — a commit-level (general) comment. */
class AddCommitCommentAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = isBitbucketCommit(e)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val (commit, repo) = selectedCommit(e) ?: return
        val hash = commit.hash.asString()

        val dialog = CommitCommentDialog(project, hash, repo)
        if (!dialog.showAndGet()) return
        val text = dialog.text.trim().ifEmpty { return }

        object : Task.Backgroundable(project, "Posting Bitbucket comment…", false) {
            override fun run(indicator: ProgressIndicator) {
                val service = CommitCommentService.getInstance(project)
                val created = service.postComment(hash, CommentPayload(text = text), repo) ?: return // error already notified
                val url = service.commitWebUrl(repo, hash)
                val notification = NotificationGroupManager.getInstance()
                    .getNotificationGroup(PluginMetadata.NOTIFICATION_GROUP_ID)
                    .createNotification("Comment posted on ${hash.take(8)}", created.text.take(120), NotificationType.INFORMATION)
                if (url != null) notification.addAction(NotificationAction.createSimpleExpiring("Open in Bitbucket") { BrowserUtil.browse(url) })
                notification.notify(project)
            }
        }.queue()
    }
}

/** Git log context menu: "Open Commit in Bitbucket". */
class OpenCommitInBitbucketAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = isBitbucketCommit(e)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val (commit, repo) = selectedCommit(e) ?: return
        CommitCommentService.getInstance(project).commitWebUrl(repo, commit.hash.asString())?.let(BrowserUtil::browse)
    }
}

/** Dialog with the same multi-line composer used in the diff (Ctrl+Enter = OK). */
private class CommitCommentDialog(project: Project, hash: String, repo: GitRepository?) : DialogWrapper(project, true) {

    private val composer = CommentComposer(
        project = project,
        submitText = "Comment",
        placeholder = "Comment on the whole commit… (Markdown supported)",
        onSubmit = { doOKAction() },
        onCancel = { doCancelAction() },
        mentionSearch = { prefix -> CommitCommentService.getInstance(project).searchUsers(prefix, repo) }
    ).apply { hideButtons() }

    val text: String get() = composer.text

    init {
        title = "Bitbucket Comment on ${hash.take(8)}"
        setOKButtonText("Comment")
        init()
        composer.requestTextFocus()
    }

    override fun createCenterPanel(): JComponent = composer.apply {
        preferredSize = Dimension(JBUI.scale(520), JBUI.scale(180))
    }

    override fun getPreferredFocusedComponent(): JComponent = composer.textField

    override fun doValidate() = if (composer.text.isBlank()) com.intellij.openapi.ui.ValidationInfo("Comment must not be empty") else null
}
