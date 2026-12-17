package dev.silverhorn.fca.seamless.bitbucket.comments.ui.vcslog

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.vcs.log.ui.table.GraphTableModel
import com.intellij.vcs.log.ui.table.VcsLogCellRenderer
import com.intellij.vcs.log.ui.table.VcsLogGraphTable
import com.intellij.vcs.log.ui.table.column.VcsLogCustomColumn
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitCommentSummary
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.CommentCountLoader
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.JTable
import javax.swing.table.TableCellRenderer

/**
 * "Comments" column in the Git log: a speech-bubble badge with the number of Bitbucket comments
 * on the commit, plus an accent "@n" badge when comments mention you.
 *
 * Values come from [CommentCountLoader]; painting never blocks. Toggle the column via the
 * log's eye icon → "Show Columns" → "Comments".
 */
class CommentCountColumn : VcsLogCustomColumn<CommitCommentSummary?> {

    override val id: String = "sbc.commentCount"
    override val localizedName: String = "Comments"
    override val isDynamic: Boolean = true
    override val isResizable: Boolean = false

    override fun isEnabledByDefault(): Boolean = true

    override fun getValue(model: GraphTableModel, row: Int): CommitCommentSummary? {
        val id = model.getId(row) ?: return null
        val commitId = runCatching { model.logData.getCommitId(id) }.getOrNull() ?: return null
        return CommentCountLoader.getInstance(model.logData.project).summary(commitId.hash.asString(), commitId.root)
    }

    override fun getStubValue(model: GraphTableModel): CommitCommentSummary? = null

    override fun createTableCellRenderer(table: VcsLogGraphTable): TableCellRenderer {
        CommentCountLoader.registerTable(table)
        return CommentBadgeRenderer()
    }
}

/** Paints the badge; opaque so row selection/striping looks right. */
internal class CommentBadgeRenderer : JComponent(), TableCellRenderer, VcsLogCellRenderer {

    /** Enough for "[💬 12] [@3]"; the log uses this as the column's default width. */
    override fun getPreferredWidth(table: JTable): Int = JBUI.scale(78)


    private var summary: CommitCommentSummary? = null
    private var selected = false
    private var rowBackground: Color = UIUtil.getTableBackground()
    private var rowForeground: Color = UIUtil.getTableForeground()

    init {
        isOpaque = true
    }

    override fun getTableCellRendererComponent(
        table: JTable, value: Any?, isSelected: Boolean, hasFocus: Boolean, row: Int, column: Int
    ): Component {
        summary = value as? CommitCommentSummary
        selected = isSelected
        // Take the colours the log uses for this row (selection, hover, striping).
        // Let the log apply its own row styling (selection, hover, highlighters) to this component.
        if (table is VcsLogGraphTable) {
            background = null
            foreground = null
            table.applyHighlighters(this, row, column, hasFocus, isSelected)
            rowBackground = background ?: if (isSelected) table.selectionBackground else table.background
            rowForeground = foreground ?: if (isSelected) table.selectionForeground else UIUtil.getTableForeground()
        } else {
            rowBackground = if (isSelected) table.selectionBackground else table.background
            rowForeground = if (isSelected) table.selectionForeground else UIUtil.getTableForeground()
        }
        toolTipText = summary?.takeIf { it.complete && it.totalCount > 0 }?.let { s ->
            buildString {
                append("${s.totalCount} Bitbucket comment").append(if (s.totalCount == 1) "" else "s")
                if (s.hasMentions) append(" · ${s.mentionCount} mention").append(if (s.mentionCount == 1) "" else "s").append(" of you")
            }
        }
        return this
    }

    override fun paintComponent(g: Graphics) {
        g.color = rowBackground
        g.fillRect(0, 0, width, height)

        val s = summary ?: return
        if (!s.complete || s.totalCount == 0) return

        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g2.font = JBFont.small()
            val fm = g2.fontMetrics
            val padH = JBUI.scale(5)
            val gap = JBUI.scale(3)
            val bubble = JBUI.scale(10)
            val badgeH = fm.height + JBUI.scale(2)
            val y = (height - badgeH) / 2
            var x = JBUI.scale(4)

            // Comment count: [bubble n]
            val countText = s.totalCount.toString()
            val countW = padH + bubble + gap + fm.stringWidth(countText) + padH
            g2.color = if (selected) withAlpha(rowForeground, 40) else BADGE_BG
            g2.fill(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), countW.toFloat(), badgeH.toFloat(), badgeH.toFloat(), badgeH.toFloat()))
            val fg = if (selected) rowForeground else BADGE_FG
            paintBubble(g2, x + padH, y + (badgeH - bubble) / 2, bubble, fg)
            g2.color = fg
            g2.drawString(countText, x + padH + bubble + gap, y + (badgeH - fm.height) / 2 + fm.ascent)
            x += countW + gap

            // Mentions: [@n] in accent colour
            if (s.hasMentions) {
                val mentionText = "@${s.mentionCount}"
                val mentionW = padH + fm.stringWidth(mentionText) + padH
                g2.color = MENTION_BG
                g2.fill(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), mentionW.toFloat(), badgeH.toFloat(), badgeH.toFloat(), badgeH.toFloat()))
                g2.color = Color.WHITE
                g2.font = JBFont.small().asBold()
                g2.drawString(mentionText, x + padH, y + (badgeH - fm.height) / 2 + fm.ascent)
            }
        } finally {
            g2.dispose()
        }
    }

    /** Small outlined speech bubble. */
    private fun paintBubble(g2: Graphics2D, x: Int, y: Int, size: Int, color: Color) {
        val w = size.toFloat()
        val h = size * 0.78f
        val r = size * 0.3f
        val path = Path2D.Float().apply {
            append(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), w, h, r, r), false)
            moveTo(x + w * 0.25f, y + h)
            lineTo(x + w * 0.2f, y + size.toFloat())
            lineTo(x + w * 0.5f, y + h)
        }
        g2.color = color
        g2.stroke = BasicStroke(JBUI.scale(1).toFloat() * 1.2f)
        g2.draw(path)
    }

    private fun withAlpha(c: Color, alpha: Int) = Color(c.red, c.green, c.blue, alpha)

    private companion object {
        val BADGE_BG = JBColor(Color(0xE7EAF0), Color(0x3A3D41))
        val BADGE_FG = JBColor(Color(0x494B57), Color(0xCED0D6))
        val MENTION_BG = JBColor(Color(0x3574F0), Color(0x3574F0))
    }
}
