package dev.silverhorn.fca.seamless.bitbucket.comments.ui.diff

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.DumbAwareAction
import javax.swing.Icon

/**
 * Shows a single **+** gutter icon on the line under the mouse (like GitHub/GitLab review UIs)
 * instead of one highlighter per line. Works for every line of the file and survives scrolling.
 *
 * @param onAdd called with the 0-based line when the icon is clicked
 */
class HoverAddCommentGutter private constructor(
    private val editor: EditorEx,
    private val onAdd: (line: Int) -> Unit
) : EditorMouseMotionListener, EditorMouseListener, Disposable {

    private var highlighter: RangeHighlighter? = null
    private var currentLine = -1

    override fun mouseMoved(e: EditorMouseEvent) {
        if (e.inlay != null) return // hovering an embedded comment: keep the current icon
        val line = e.logicalPosition.line
        if (line == currentLine) return
        showAt(line)
    }

    private fun showAt(line: Int) {
        clear()
        if (line < 0 || line >= editor.document.lineCount) return
        currentLine = line
        highlighter = editor.markupModel.addLineHighlighter(line, HighlighterLayer.LAST, null).apply {
            gutterIconRenderer = AddCommentIcon(line)
        }
    }

    private fun clear() {
        highlighter?.dispose()
        highlighter = null
        currentLine = -1
    }

    override fun dispose() = clear()

    private inner class AddCommentIcon(private val line: Int) : GutterIconRenderer() {
        override fun getIcon(): Icon = AllIcons.General.InlineAdd
        override fun getTooltipText(): String = "Add Bitbucket comment"
        override fun getAlignment(): Alignment = Alignment.LEFT
        override fun isNavigateAction(): Boolean = true
        override fun getClickAction(): AnAction = object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) = onAdd(line)
        }
        override fun equals(other: Any?) = other is AddCommentIcon && other.line == line
        override fun hashCode() = line
    }

    companion object {
        fun install(editor: EditorEx, parent: Disposable, onAdd: (line: Int) -> Unit) {
            val gutter = HoverAddCommentGutter(editor, onAdd)
            editor.addEditorMouseMotionListener(gutter, parent)
            editor.addEditorMouseListener(gutter, parent)
            com.intellij.openapi.util.Disposer.register(parent, gutter)
        }
    }
}
