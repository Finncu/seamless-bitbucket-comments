package dev.silverhorn.fca.seamless.bitbucket.comments.ui.diff

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffExtension
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.tools.util.side.OnesideTextDiffViewer
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer
import com.intellij.openapi.diagnostic.logger
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.CommitCommentService

/**
 * Hooks Bitbucket commit comments into text diff viewers that show a committed revision
 * (Git log, "Show Diff" of a commit, file history, …).
 *
 * Commit hash and file path come from [DiffCommitResolver] (VCS metadata on the diff contents),
 * so this works regardless of how the diff window is titled. Diffs of local changes are skipped.
 *
 * Registered in `plugin.xml` as `<diff.DiffExtension>`.
 */
class CommitDiffExtension : DiffExtension() {

    private val log = logger<CommitDiffExtension>()

    override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
        if (viewer !is TwosideTextDiffViewer && viewer !is OnesideTextDiffViewer) return
        val project = context.project ?: return

        val target = DiffCommitResolver.resolve(project, request) ?: return
        if (CommitCommentService.getInstance(project).resolveContext(target.repo) == null) {
            log.debug("No Bitbucket remote for repo ${target.repo.root.name} -> comments disabled in diff")
            return
        }

        log.debug("Bitbucket comments enabled for ${target.path} @ ${target.toHash.take(8)} (from ${target.fromHash?.take(8)})")
        DiffCommentController(project, viewer, target).install()
    }
}
