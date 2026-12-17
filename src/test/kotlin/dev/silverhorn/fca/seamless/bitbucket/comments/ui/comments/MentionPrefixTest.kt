package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MentionPrefixTest {

    private fun prefix(textWithCaret: String): String? {
        val offset = textWithCaret.indexOf('|')
        return MentionCompletionProvider.mentionPrefix(textWithCaret.replace("|", ""), offset)
    }

    @Test
    fun `prefix after at sign`() {
        assertEquals("jo", prefix("hey @jo|"))
        assertEquals("", prefix("@|"))
        assertEquals("j", prefix("line1\n@j| rest"))
    }

    @Test
    fun `no mention context`() {
        assertNull(prefix("hello|"))
        assertNull(prefix("mail me at john@doe|"))
        assertNull(prefix("@john doe|"))
    }

    @Test
    fun `quoted mention may contain spaces`() = assertEquals("\"John D", prefix("@\"John D|"))
}
