package dev.silverhorn.fca.seamless.bitbucket.comments.ui.diff

import com.intellij.diff.FrameDiffTool
import com.intellij.diff.tools.simple.SimpleDiffViewer
import com.intellij.diff.tools.util.side.OnesideTextDiffViewer
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.CommentPayload
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.FileType
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.AnchorMapper
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.DiffChangeType
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.EditorSide
import dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments.CommentComposer
import dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments.CommentTarget
import dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments.CommentThreadPanel

/**
 * Owns all Bitbucket UI inside one text diff viewer (side-by-side, or one-sided for added files): hover "+" gutters, comment threads
 * and new-comment composers. Disposed together with the viewer.
 */
class DiffCommentController(
    private val project: Project,
    private val viewer: FrameDiffTool.DiffViewer,
    private val diff: DiffCommitTarget
) : Disposable {

    private val log = logger<DiffCommentController>()
    private val target = CommentTarget(project, diff.repo, diff.toHash)

    /** Open "new comment" composers keyed by side + line, so a second click just focuses. */
    private val openComposers = mutableMapOf<Pair<EditorSide, Int>, Pair<Inlay<*>, CommentComposer>>()

    fun install() {
        Disposer.register(viewer, this)
        editor(EditorSide.LEFT)?.let { ed -> HoverAddCommentGutter.install(ed, this) { line -> openComposer(EditorSide.LEFT, line) } }
        editor(EditorSide.RIGHT)?.let { ed -> HoverAddCommentGutter.install(ed, this) { line -> openComposer(EditorSide.RIGHT, line) } }
        loadComments()
    }

    // ── Loading existing comments ───────────────────────────────────────────

    private fun loadComments() {
        target.async({
            target.service.fetchFileComments(diff.repo, diff.toHash, diff.path)
        }) { comments ->
            if (Disposer.isDisposed(this) || comments == null) return@async
            val relevant = comments.filter { c ->
                val p = c.anchor?.path ?: return@filter false
                p == diff.path || p == diff.srcPath
            }
            log.debug("Showing ${relevant.size} Bitbucket thread(s) for ${diff.path}@${diff.toHash.take(8)}")
            relevant.forEach(::addThread)
        }
    }

    private fun addThread(comment: CommitComment) {
        val anchor = comment.anchor
        val side = if (anchor?.fileType == FileType.FROM) EditorSide.LEFT else EditorSide.RIGHT
        val editor = editor(side) ?: return
        val line = anchor?.line
        var inlay: Inlay<*>? = null
        val panel = CommentThreadPanel(target, comment) { inlay?.let(Disposer::dispose) }
        inlay = if (line == null) {
            EditorInlays.addBelowLine(editor, 0, panel, this, above = true) // file-level comment: top of file
        } else {
            EditorInlays.addBelowLine(editor, (line - 1).coerceAtLeast(0), panel, this)
        }
    }

    // ── New comments ────────────────────────────────────────────────────────

    private fun openComposer(side: EditorSide, line: Int) {
        val key = side to line
        openComposers[key]?.let { (_, composer) -> composer.requestTextFocus(); return }
        val editor = editor(side) ?: return

        lateinit var composer: CommentComposer
        var inlay: Inlay<*>? = null
        fun close() {
            openComposers.remove(key)
            inlay?.let(Disposer::dispose)
        }
        composer = CommentComposer(
            project = project,
            onSubmit = { text -> submitNewComment(side, line, text, composer) { created -> close(); addThread(created) } },
            onCancel = { close() },
            mentionSearch = target.mentionSearch
        )
        val wrapped = javax.swing.JPanel(java.awt.BorderLayout()).apply {
            isOpaque = false
            border = com.intellij.util.ui.JBUI.Borders.empty(6, 10)
            add(composer)
        }
        inlay = EditorInlays.addBelowLine(editor, line, wrapped, this) ?: return
        openComposers[key] = inlay to composer
        composer.requestTextFocus()
    }

    private fun submitNewComment(side: EditorSide, line: Int, text: String, composer: CommentComposer, onCreated: (CommitComment) -> Unit) {
        val payload = CommentPayload(
            text = text,
            anchor = AnchorMapper.toAnchorPayload(
                editorSide = side,
                diffChange = changeTypeAt(side, line),
                lineNumber = line + 1, // Bitbucket lines are 1-based
                filePath = diff.path,
                srcFilePath = diff.srcPath,
                fromHash = diff.fromHash,
                toHash = diff.toHash
            )
        )
        composer.setBusy(true, "Posting…")
        target.async({ target.service.postComment(diff.toHash, payload, diff.repo) }) { created ->
            if (Disposer.isDisposed(this)) return@async
            if (created == null) composer.setBusy(false, "Failed — see notification") else onCreated(created)
        }
    }

    /** ADDED / REMOVED when the line lies in a change of the diff on that side, otherwise CONTEXT. */
    private fun changeTypeAt(side: EditorSide, line: Int): DiffChangeType {
        // One-sided viewer = file added (right) or removed (left): every line is a change.
        if (viewer is OnesideTextDiffViewer) return if (side == EditorSide.LEFT) DiffChangeType.DELETED else DiffChangeType.INSERTED
        val simple = viewer as? SimpleDiffViewer ?: return DiffChangeType.EQUAL
        val diffSide = if (side == EditorSide.LEFT) Side.LEFT else Side.RIGHT
        val inChange = simple.diffChanges.any { line >= it.getStartLine(diffSide) && line < it.getEndLine(diffSide) }
        return when {
            !inChange -> DiffChangeType.EQUAL
            side == EditorSide.LEFT -> DiffChangeType.DELETED
            else -> DiffChangeType.INSERTED
        }
    }

    private fun editor(side: EditorSide): EditorEx? = when (viewer) {
        is TwosideTextDiffViewer -> if (side == EditorSide.LEFT) viewer.editor1 else viewer.editor2
        is OnesideTextDiffViewer -> viewer.editor.takeIf { (viewer.side == Side.LEFT) == (side == EditorSide.LEFT) }
        else -> null
    }

    override fun dispose() {
        openComposers.clear()
    }
}
