package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon

/** Round avatar with the author's initials on a colour derived from their slug (no network). */
class InitialsAvatarIcon(name: String, key: String, private val sizePx: Int = JBUI.scale(22)) : Icon {

    private val initials = name.split(' ', '.', '_', '-').filter { it.isNotBlank() }
        .let { parts -> if (parts.size >= 2) "${parts.first()[0]}${parts.last()[0]}" else name.take(2) }
        .uppercase()

    private val color = PALETTE[Math.floorMod(key.lowercase().hashCode(), PALETTE.size)]

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g2.color = color
            g2.fillOval(x, y, sizePx, sizePx)
            g2.font = JBFont.small().asBold().deriveFont(sizePx * 0.42f)
            g2.color = Color.WHITE
            val fm = g2.fontMetrics
            val tx = x + (sizePx - fm.stringWidth(initials)) / 2
            val ty = y + (sizePx - fm.height) / 2 + fm.ascent
            g2.drawString(initials, tx, ty)
        } finally {
            g2.dispose()
        }
    }

    override fun getIconWidth() = sizePx
    override fun getIconHeight() = sizePx

    private companion object {
        val PALETTE = listOf(
            JBColor(Color(0x3574F0), Color(0x3574F0)),
            JBColor(Color(0x5FB865), Color(0x4E8F52)),
            JBColor(Color(0xE08855), Color(0xC77642)),
            JBColor(Color(0x9B6BD6), Color(0x8259B8)),
            JBColor(Color(0xD65C8A), Color(0xB84B74)),
            JBColor(Color(0x2FA6A0), Color(0x268985)),
            JBColor(Color(0xC9A227), Color(0xA6851E))
        )
    }
}
