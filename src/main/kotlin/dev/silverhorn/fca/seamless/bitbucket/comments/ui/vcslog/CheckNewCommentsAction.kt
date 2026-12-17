package dev.silverhorn.fca.seamless.bitbucket.comments.ui.vcslog

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.NewCommentsChecker

/** Git menu / Git log: "Check Bitbucket for New Comments" — runs the check on demand. */
class CheckNewCommentsAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        NewCommentsChecker.runInBackground(project, interactive = true)
    }
}
