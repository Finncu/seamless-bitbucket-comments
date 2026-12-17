package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.CommentPayload
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.ParentRefDto
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.UserDto
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.CommitCommentService
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.UserDirectory
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings.BitbucketSettingsState
import git4idea.repo.GitRepository
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JComponent
import javax.swing.JPanel

/** The commit a comment thread belongs to, plus a helper to run service calls off the EDT. */
class CommentTarget(val project: Project, val repo: GitRepository?, val commitHash: String) {

    val service: CommitCommentService get() = CommitCommentService.getInstance(project)

    /** Bitbucket user search for @-completion in composers (blocking; called by the completion thread). */
    val mentionSearch: (String) -> List<UserDto> = { prefix -> service.searchUsers(prefix, repo) }

    /** Runs [task] on a pooled thread and delivers its result on the EDT (also inside modal diff dialogs). */
    fun <T> async(task: () -> T, onDone: (T) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = task()
            ApplicationManager.getApplication().invokeLater({ onDone(result) }, ModalityState.any())
        }
    }
}

/**
 * A Bitbucket comment thread rendered as real Swing UI: avatar, author, relative time,
 * Markdown body, nested replies and Reply / Edit / Delete actions with inline editors.
 *
 * @param onThreadRemoved called when the root comment was deleted (the inlay should go away)
 */
class CommentThreadPanel(
    private val target: CommentTarget,
    private var root: CommitComment,
    private val onThreadRemoved: () -> Unit
) : JPanel(VerticalLayout(JBUI.scale(8))) {

    private var replyingTo: Long? = null
    private var editing: Long? = null
    private val userSlug: String get() = BitbucketSettingsState.instance.userSlug

    /** Like state per comment id (filled asynchronously) and the buttons currently shown. */
    private val likes = mutableMapOf<Long, CommitCommentService.LikeInfo>()
    private val likeButtons = mutableMapOf<Long, LikeButton>()

    /** Body panes currently shown (re-rendered when mention display names arrive). */
    private val bodies = mutableListOf<CommentBodyPane>()

    init {
        isOpaque = false
        border = JBUI.Borders.empty(8, 10, 8, 10)
        UserDirectory.rememberAuthors(listOf(root))
        rebuild()
        loadLikes()
        resolveMentionNames()
    }

    /** Looks up display names of mentioned users that are not known yet, then re-renders the bodies. */
    private fun resolveMentionNames() {
        val logins = bodies.flatMap { it.mentionedLogins }.toSet()
        if (logins.all { UserDirectory.isKnown(it) || UserDirectory.isMarkedUnknown(it) }) return
        target.async({ target.service.resolveUserNames(logins, target.repo) }) { learned ->
            if (learned) bodies.forEach { it.refresh() }
        }
    }

    private fun allIds(c: CommitComment = root): List<Long> = listOf(c.id) + c.children.flatMap { allIds(it) }

    private fun loadLikes() {
        if (target.service.likesSupported == false) return
        val ids = allIds().filter { it !in likes }
        if (ids.isEmpty()) return
        target.async({ target.service.fetchLikes(target.repo, target.commitHash, ids) }) { loaded ->
            if (loaded == null) return@async
            likes.putAll(loaded)
            loaded.forEach { (id, info) -> likeButtons[id]?.update(info) }
        }
    }

    private fun likeButton(c: CommitComment): LikeButton {
        val button = LikeButton { liked, done ->
            target.async({ target.service.setLiked(target.repo, target.commitHash, c.id, liked) }) { ok ->
                done(ok)
                // Keep the confirmed state so a later rebuild (reply/edit) shows it.
                likeButtons[c.id]?.state?.let { likes[c.id] = it }
            }
        }
        button.update(likes[c.id])
        likeButtons[c.id] = button
        return button
    }

    // ── Rounded background ──────────────────────────────────────────────────

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(10)
            g2.color = BACKGROUND
            g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            g2.color = BORDER
            g2.stroke = BasicStroke(1f)
            g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }

    // ── Rendering ───────────────────────────────────────────────────────────

    private fun rebuild(focusComposer: Boolean = false) {
        removeAll()
        likeButtons.clear()
        bodies.clear()
        findEditComposer = null
        var composerToFocus: CommentComposer? = null
        fun addComment(c: CommitComment, depth: Int) {
            add(commentRow(c, depth))
            if (replyingTo == c.id) {
                val composer = replyComposer(c)
                add(indented(composer, depth + 1))
                composerToFocus = composer
            }
            c.children.forEach { addComment(it, depth + 1) }
        }
        addComment(root, 0)
        if (editing != null) composerToFocus = composerToFocus ?: findEditComposer
        revalidate()
        repaint()
        if (focusComposer) composerToFocus?.requestTextFocus()
    }

    private var findEditComposer: CommentComposer? = null

    private fun commentRow(c: CommitComment, depth: Int): JComponent {
        val row = JPanel(BorderLayout(JBUI.scale(8), JBUI.scale(2))).apply { isOpaque = false }

        row.add(JBLabel(InitialsAvatarIcon(c.authorName.ifBlank { c.authorSlug }, c.authorSlug)).apply {
            verticalAlignment = JBLabel.TOP
        }, BorderLayout.WEST)

        val content = JPanel(VerticalLayout(JBUI.scale(2))).apply { isOpaque = false }
        content.add(header(c))
        if (editing == c.id) {
            val composer = CommentComposer(
                project = target.project,
                initialText = c.text,
                submitText = "Save",
                onSubmit = { text -> saveEdit(c, text) },
                onCancel = { editing = null; rebuild() },
                mentionSearch = target.mentionSearch
            )
            findEditComposer = composer
            content.add(composer)
        } else {
            content.add(CommentBodyPane(c.text, userSlug, UserDirectory::displayName).also { bodies += it })
        }
        row.add(content, BorderLayout.CENTER)
        return indented(row, depth)
    }

    private fun header(c: CommitComment): JComponent {
        val left = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false }
        left.add(JBLabel(c.authorName.ifBlank { c.authorSlug }).apply { font = JBFont.label().asBold() })
        val time = buildString {
            append("  ·  ").append(DateFormatUtil.formatPrettyDateTime(c.createdDate))
            if (c.isEdited) append("  ·  edited")
        }
        left.add(JBLabel(time).apply { foreground = UIUtil.getContextHelpForeground() })

        val actions = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(10), 0)).apply { isOpaque = false }
        if (target.service.likesSupported != false) actions.add(likeButton(c))
        actions.add(link("Reply") { replyingTo = c.id; editing = null; rebuild(focusComposer = true) })
        if (canEdit(c)) {
            actions.add(link("Edit") { editing = c.id; replyingTo = null; rebuild(focusComposer = true) })
        }
        if (canDelete(c)) {
            actions.add(link("Delete") { delete(c) })
        }

        return JPanel(BorderLayout()).apply {
            isOpaque = false
            add(left, BorderLayout.CENTER)
            add(actions, BorderLayout.EAST)
        }
    }

    private fun replyComposer(parent: CommitComment) = CommentComposer(
        project = target.project,
        submitText = "Reply",
        placeholder = "Reply… (Markdown supported)",
        onSubmit = { text -> postReply(parent, text) },
        onCancel = { replyingTo = null; rebuild() },
        mentionSearch = target.mentionSearch
    )

    private fun indented(c: JComponent, depth: Int): JComponent {
        if (depth == 0) return c
        val indent = JBUI.scale(16) * depth.coerceAtMost(MAX_INDENT_DEPTH)
        return JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.compound(
                JBUI.Borders.emptyLeft(indent - JBUI.scale(8)),
                JBUI.Borders.customLineLeft(BORDER),
                JBUI.Borders.emptyLeft(JBUI.scale(8) - 1)
            )
            add(c, BorderLayout.CENTER)
        }
    }

    private fun link(text: String, action: () -> Unit) = ActionLink(text) { action() }.apply {
        font = JBFont.small()
    }

    /**
     * Edit/Delete visibility: the server's `permittedOperations` win; if the server did not send
     * them, only the author gets the actions. Unknown user → hidden (never offer actions that fail).
     */
    private fun canEdit(c: CommitComment): Boolean = c.canEdit ?: isAuthor(c)

    private fun canDelete(c: CommitComment): Boolean = c.canDelete ?: isAuthor(c)

    private fun isAuthor(c: CommitComment): Boolean = target.service.isCurrentUser(c.authorSlug, c.authorLogin)

    // ── Actions ─────────────────────────────────────────────────────────────

    private fun postReply(parent: CommitComment, text: String) {
        val composer = findComposer() ?: return
        composer.setBusy(true, "Posting…")
        target.async({
            target.service.postComment(target.commitHash, CommentPayload(text = text, parent = ParentRefDto(parent.id)), target.repo)
        }) { created ->
            if (created == null) {
                composer.setBusy(false, "Failed — see notification")
                return@async
            }
            root = root.update(parent.id) { it.copy(children = it.children + created) } ?: root
            if (target.service.likesSupported == true) likes[created.id] = CommitCommentService.LikeInfo(0, false, emptyList())
            replyingTo = null
            rebuild()
        }
    }

    private fun saveEdit(c: CommitComment, text: String) {
        val composer = findEditComposer ?: return
        composer.setBusy(true, "Saving…")
        target.async({
            target.service.updateComment(target.commitHash, c.id, c.version, text, target.repo)
        }) { updated ->
            if (updated == null) {
                composer.setBusy(false, "Failed — see notification")
                return@async
            }
            root = root.update(c.id) { old -> updated.copy(children = old.children) } ?: root
            editing = null
            rebuild()
        }
    }

    private fun delete(c: CommitComment) {
        if (c.children.isNotEmpty()) {
            Messages.showInfoMessage(this, "Bitbucket does not allow deleting a comment that has replies.", "Delete Comment")
            return
        }
        val ok = Messages.showYesNoDialog(this, "Delete this comment?", "Delete Comment", Messages.getQuestionIcon()) == Messages.YES
        if (!ok) return
        target.async({
            target.service.deleteComment(target.commitHash, c.id, c.version, target.repo)
        }) { deleted ->
            if (!deleted) return@async
            if (c.id == root.id) {
                onThreadRemoved()
            } else {
                root = root.update(c.id) { null } ?: root
                rebuild()
            }
        }
    }

    private fun findComposer(): CommentComposer? {
        fun search(c: java.awt.Container): CommentComposer? {
            for (child in c.components) {
                if (child is CommentComposer) return child
                if (child is java.awt.Container) search(child)?.let { return it }
            }
            return null
        }
        return search(this)
    }

    private companion object {
        const val MAX_INDENT_DEPTH = 4
        val BACKGROUND = JBColor(0xF7F8FA, 0x2B2D30)
        val BORDER = JBColor.namedColor("Review.ChatItem.BubblePanel.Border", JBColor(0xDFE1E5, 0x43454A))
    }
}

/**
 * Returns a copy of this tree in which the comment with [id] is replaced by [transform]'s result
 * (null removes it). Returns null when this node itself was removed.
 */
internal fun CommitComment.update(id: Long, transform: (CommitComment) -> CommitComment?): CommitComment? {
    if (this.id == id) return transform(this)
    return copy(children = children.mapNotNull { it.update(id, transform) })
}
