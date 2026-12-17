package dev.silverhorn.fca.seamless.bitbucket.comments.ui.diff

import com.intellij.diff.DiffVcsDataKeys
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.diff.requests.DiffRequest
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.history.VcsRevisionNumber
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager

/**
 * What a two-sided commit diff shows, resolved from the VCS metadata the platform attaches
 * to each diff content ([DiffVcsDataKeys.REVISION_INFO]) — not from the window title.
 *
 * @property repo     Git repository the file belongs to
 * @property path     repository-relative path on the right (after) side, `/`-separated
 * @property srcPath  repository-relative path on the left side when the file was renamed/moved
 * @property fromHash full hash of the left revision (normally the parent); null for added files
 * @property toHash   full hash of the commit shown on the right side
 */
data class DiffCommitTarget(
    val repo: GitRepository,
    val path: String,
    val srcPath: String?,
    val fromHash: String?,
    val toHash: String
)

object DiffCommitResolver {

    private val log = logger<DiffCommitResolver>()
    private val FULL_SHA = Regex("^[0-9a-f]{40}$")

    /**
     * Returns the commit target for [request], or null when the diff does not show a committed
     * revision on the right side (local changes, shelf, plain file compare, …).
     */
    fun resolve(project: Project, request: DiffRequest): DiffCommitTarget? {
        val contents = (request as? ContentDiffRequest)?.contents ?: return null
        if (contents.size != 2) return null

        val left = revisionInfo(contents[0])
        val right = revisionInfo(contents[1]) ?: run {
            log.debug("Diff '${request.title}': right side has no VCS revision -> no Bitbucket comments")
            return null
        }

        val toHash = hashOf(right.second) ?: run {
            log.debug("Diff '${request.title}': right revision '${right.second?.asString()}' is not a commit hash")
            return null
        }
        val fromHash = left?.second?.let(::hashOf)

        val filePath = right.first ?: return null
        val repoManager = GitRepositoryManager.getInstance(project)
        val repo = repoManager.getRepositoryForFileQuick(filePath) ?: run {
            log.debug("No git repository found for '${filePath.path}'")
            return null
        }

        val path = relativize(repo, filePath) ?: return null
        val srcPath = left?.first?.let { relativize(repo, it) }?.takeIf { it != path }
        return DiffCommitTarget(repo, path, srcPath, fromHash, toHash)
    }

    private fun revisionInfo(content: DiffContent): com.intellij.openapi.util.Pair<FilePath, VcsRevisionNumber>? =
        content.getUserData(DiffVcsDataKeys.REVISION_INFO)

    private fun hashOf(revision: VcsRevisionNumber?): String? =
        revision?.asString()?.trim()?.lowercase()?.takeIf { FULL_SHA.matches(it) }

    private fun relativize(repo: GitRepository, filePath: FilePath): String? {
        val root = FileUtil.toSystemIndependentName(repo.root.path)
        val file = FileUtil.toSystemIndependentName(filePath.path)
        // getRelativePath respects the file system's case sensitivity (Windows!)
        val rel = FileUtil.getRelativePath(root, file, '/') ?: return null
        return rel.takeIf { it.isNotBlank() && it != "." && !it.startsWith("../") }
    }
}
