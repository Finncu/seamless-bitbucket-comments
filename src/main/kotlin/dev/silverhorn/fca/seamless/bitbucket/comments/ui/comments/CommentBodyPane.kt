package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import com.intellij.ide.BrowserUtil
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.MarkdownRenderer
import java.awt.Color
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent
import javax.swing.text.html.HTMLDocument

/**
 * Read-only, word-wrapping HTML pane showing a comment's Markdown text.
 * Colours are derived from the current Look & Feel, so light and dark themes both work.
 */
class CommentBodyPane(
    private val markdown: String,
    private val currentUserSlug: String,
    private val displayNameOf: (String) -> String? = { null }
) : JEditorPane() {

    /** Logins mentioned in this comment (for resolving display names). */
    val mentionedLogins: Set<String> = MarkdownRenderer.mentions(markdown)

    /** Re-renders, e.g. after display names of mentioned users became known. */
    fun refresh() {
        text = html()
        revalidate()
        repaint()
    }

    private fun html() = "<html><body>${MarkdownRenderer.toHtml(markdown, currentUserSlug, displayNameOf)}</body></html>"


    init {
        val kit = HTMLEditorKitBuilder().withWordWrapViewFactory().build()
        editorKit = kit
        val doc = kit.createDefaultDocument() as HTMLDocument
        styleRules().forEach { doc.styleSheet.addRule(it) }
        document = doc

        isEditable = false
        isOpaque = false
        border = JBUI.Borders.empty()
        putClientProperty(HONOR_DISPLAY_PROPERTIES, true)
        font = JBFont.label()
        text = html()

        addHyperlinkListener { e ->
            if (e.eventType == HyperlinkEvent.EventType.ACTIVATED) e.url?.let { BrowserUtil.browse(it) }
        }
    }

    private fun styleRules(): List<String> {
        val fg = hex(UIUtil.getLabelForeground())
        val muted = hex(UIUtil.getContextHelpForeground())
        val link = hex(JBUI.CurrentTheme.Link.Foreground.ENABLED)
        val codeBg = hex(JBColor(Color(0xEEF0F3), Color(0x2B2D30)))
        val selfMentionBg = hex(JBColor(Color(0xFFF1C2), Color(0x5A4A1E)))
        val mono = "JetBrains Mono, Consolas, Menlo, monospace"
        val size = JBFont.label().size
        return listOf(
            "body { color: $fg; font-size: ${size}pt; margin: 0; }",
            "p { margin-top: 0; margin-bottom: 4px; }",
            "h3, h4, h5, h6 { margin-top: 2px; margin-bottom: 4px; }",
            "a { color: $link; }",
            "code { font-family: $mono; background-color: $codeBg; }",
            "pre { font-family: $mono; background-color: $codeBg; margin-top: 2px; margin-bottom: 4px; padding: 4px; }",
            "ul, ol { margin-top: 0; margin-bottom: 4px; margin-left: 16px; }",
            "blockquote { color: $muted; margin-left: 4px; padding-left: 8px; border-left-width: 3px; border-left-style: solid; border-left-color: $muted; }",
            ".${MarkdownRenderer.MENTION_CLASS} { color: $link; font-weight: bold; }",
            ".${MarkdownRenderer.SELF_MENTION_CLASS} { color: $link; font-weight: bold; background-color: $selfMentionBg; }"
        )
    }

    private fun hex(c: Color) = "#" + ColorUtil.toHex(c)
}
