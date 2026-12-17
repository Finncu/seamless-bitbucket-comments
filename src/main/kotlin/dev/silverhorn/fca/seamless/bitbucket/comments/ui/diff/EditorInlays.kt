package dev.silverhorn.fca.seamless.bitbucket.comments.ui.diff

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorEmbeddedComponentManager
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Embeds real Swing components as block inlays below (or above) an editor line.
 *
 * The component gets the width of the visible editor area (capped at [MAX_WIDTH]) and its
 * height follows its preferred height, so word-wrapped HTML and growing text fields work.
 */
object EditorInlays {

    private val MAX_WIDTH get() = JBUI.scale(900)

    /**
     * Adds [component] below [line] (0-based) of [editor]. The inlay is disposed together with
     * [parent]; disposing the returned inlay removes the component.
     */
    fun addBelowLine(editor: EditorEx, line: Int, component: JComponent, parent: Disposable, above: Boolean = false): Inlay<*>? {
        val document = editor.document
        if (document.lineCount == 0) return null
        val safeLine = line.coerceIn(0, document.lineCount - 1)
        val offset = if (above) document.getLineStartOffset(safeLine) else document.getLineEndOffset(safeLine)

        val wrapper = WidthTrackingWrapper(editor, component)
        val inlay = EditorEmbeddedComponentManager.getInstance().addComponent(
            editor,
            wrapper,
            EditorEmbeddedComponentManager.Properties(
                EditorEmbeddedComponentManager.ResizePolicy.none(),
                null,
                /* relatesToPrecedingText = */ !above,
                /* showAbove = */ above,
                /* priority = */ 0,
                offset
            )
        ) ?: return null

        Disposer.register(parent, inlay)
        Disposer.register(inlay, wrapper)
        return inlay
    }

    /**
     * Wrapper that sizes the embedded component to the editor's visible width and re-validates
     * whenever the viewport is resized or the content's preferred height changes (word wrap).
     */
    private class WidthTrackingWrapper(
        private val editor: EditorEx,
        private val content: JComponent
    ) : JPanel(BorderLayout()), Disposable {

        private var lastContentHeight = -1

        private val viewportListener = object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = relayout()
        }

        init {
            isOpaque = false
            border = JBUI.Borders.empty(4, 0, 6, 0)
            add(content, BorderLayout.CENTER)
            editor.scrollPane.viewport.addComponentListener(viewportListener)
        }

        private fun availableWidth(): Int {
            val viewportWidth = editor.scrollPane.viewport.width
            val usable = viewportWidth - JBUI.scale(36) // leave room for the vertical scrollbar / right margin
            return usable.coerceIn(JBUI.scale(260), MAX_WIDTH)
        }

        override fun getPreferredSize(): Dimension {
            val insets = insets
            return Dimension(availableWidth(), content.preferredSize.height + insets.top + insets.bottom)
        }

        override fun doLayout() {
            super.doLayout()
            // After the content has been laid out at its final width, word-wrapped text may need
            // a different height -> trigger one more validation round.
            val h = content.preferredSize.height
            if (h != lastContentHeight) {
                lastContentHeight = h
                SwingUtilities.invokeLater { relayout() }
            }
        }

        fun relayout() {
            invalidate()
            content.invalidate()
            parent?.revalidate()
            revalidate()
            repaint()
        }

        override fun dispose() {
            editor.scrollPane.viewport.removeComponentListener(viewportListener)
        }
    }
}
