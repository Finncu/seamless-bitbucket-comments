package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.ui.TextFieldWithAutoCompletionListProvider
import com.intellij.util.ui.JBUI
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.UserDto
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.service.MarkdownRenderer

/**
 * `@` completion for Bitbucket users inside the comment editor.
 *
 * Typing `@jo` searches Bitbucket (via [search]) and offers "John Doe  @jdoe". Accepting inserts the
 * login after the `@` (quoted when it has special characters), which is what Bitbucket uses to
 * notify the mentioned user. The rendered comment later shows the display name again.
 */
class MentionCompletionProvider(
    private val search: (prefix: String) -> List<UserDto>
) : TextFieldWithAutoCompletionListProvider<UserDto>(emptyList()) {

    /** Text between the `@` and the caret; null when the caret is not inside a mention. */
    override fun getPrefix(text: String, offset: Int): String? = mentionPrefix(text, offset)

    override fun getItems(prefix: String?, cached: Boolean, parameters: CompletionParameters?): Collection<UserDto> {
        if (prefix == null) return emptyList()
        return search(prefix.removePrefix("\""))
    }

    override fun getLookupString(item: UserDto): String = MarkdownRenderer.mentionToken(item.name.ifBlank { item.slug })

    override fun createLookupBuilder(item: UserDto): LookupElementBuilder {
        val login = item.name.ifBlank { item.slug }
        return LookupElementBuilder.create(item, getLookupString(item))
            .withLookupStrings(listOfNotNull(item.displayName.takeIf { it.isNotBlank() }, item.slug, item.emailAddress.takeIf { it.isNotBlank() }))
            .withPresentableText(item.displayName.ifBlank { login })
            .withTailText("  @$login", true)
            .withTypeText(item.emailAddress, true)
            .withIcon(InitialsAvatarIcon(item.displayName.ifBlank { login }, item.slug.ifBlank { login }, JBUI.scale(16)))
    }

    override fun isDumbAware(): Boolean = true

    companion object {
        /** Pure helper (tested): prefix after `@` up to [offset], or null when not in a mention. */
        fun mentionPrefix(text: String, offset: Int): String? {
            if (offset <= 0 || offset > text.length) return null
            val at = text.lastIndexOf('@', offset - 1)
            if (at < 0) return null
            if (at > 0 && (text[at - 1].isLetterOrDigit() || text[at - 1] == '`')) return null // e-mail address / code
            val prefix = text.substring(at + 1, offset)
            if (prefix.any { it.isWhitespace() } && !prefix.startsWith("\"")) return null
            if (prefix.length > 40) return null
            return prefix
        }
    }
}
