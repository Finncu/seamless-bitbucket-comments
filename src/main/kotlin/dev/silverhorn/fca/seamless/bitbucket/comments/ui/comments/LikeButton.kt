package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import com.intellij.icons.AllIcons
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.CommitCommentService.LikeInfo
import java.awt.Cursor
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent

/**
 * Thumbs-up toggle with counter. Hidden until [update] provides the like state.
 * Clicking flips the state optimistically and calls [onToggle]; [onToggle]'s callback
 * reports success, otherwise the previous state is restored.
 */
class LikeButton(
    private val onToggle: (liked: Boolean, done: (success: Boolean) -> Unit) -> Unit
) : JBLabel() {

    private var info: LikeInfo? = null
    private var busy = false

    /** Currently displayed like state (null while unknown). */
    val state: LikeInfo? get() = info

    init {
        isVisible = false
        font = JBFont.small()
        iconTextGap = JBUI.scale(3)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = toggle()
        })
    }

    fun update(newInfo: LikeInfo?) {
        info = newInfo
        isVisible = newInfo != null
        if (newInfo == null) return
        icon = if (newInfo.likedByMe) AllIcons.Ide.LikeSelected else AllIcons.Ide.Like
        text = if (newInfo.count > 0) newInfo.count.toString() else ""
        foreground = if (newInfo.likedByMe) JBUI.CurrentTheme.Link.Foreground.ENABLED else UIUtil.getContextHelpForeground()
        toolTipText = when {
            newInfo.names.isEmpty() -> "Like"
            else -> "<html>${if (newInfo.likedByMe) "Unlike" else "Like"}<br>Liked by ${newInfo.names.joinToString(", ")}</html>"
        }
        revalidate()
        repaint()
    }

    private fun toggle() {
        val current = info ?: return
        if (busy) return
        busy = true
        val liked = !current.likedByMe
        val me = "You"
        update(
            current.copy(
                likedByMe = liked,
                count = (current.count + if (liked) 1 else -1).coerceAtLeast(0),
                names = if (liked) current.names + me else current.names - me
            )
        )
        onToggle(liked) { success ->
            busy = false
            if (!success) update(current)
        }
    }
}
