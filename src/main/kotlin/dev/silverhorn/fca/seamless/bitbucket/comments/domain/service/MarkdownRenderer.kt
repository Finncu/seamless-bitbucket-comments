package dev.silverhorn.fca.seamless.bitbucket.comments.domain.service

/**
 * Minimal, dependency-free Markdown → HTML converter for Bitbucket comment texts,
 * producing HTML 3.2-ish markup that Swing's `HTMLEditorKit` can render.
 *
 * Supported: fenced code blocks, inline code, **bold**, *italic* / _italic_, ~~strike~~,
 * [links](url), bare URLs, headings, bullet / numbered lists, block quotes, hard line breaks
 * and user mentions (`@user`, `@"user name"`, `@[~user]`).
 *
 * All input is HTML-escaped first, so comment text can never inject markup.
 */
object MarkdownRenderer {

    /** CSS class names the UI layer styles. */
    const val MENTION_CLASS = "mention"
    const val SELF_MENTION_CLASS = "self-mention"

    /**
     * @param displayNameOf resolves a mentioned login to a display name (shown instead of the login);
     *                      null keeps `@login`
     */
    fun toHtml(markdown: String, currentUserSlug: String = "", displayNameOf: (String) -> String? = { null }): String {
        val previous = nameResolver.get()
        nameResolver.set(displayNameOf)
        try {
            return render(markdown, currentUserSlug)
        } finally {
            nameResolver.set(previous)
        }
    }

    /** Logins mentioned in raw comment text (`@user`, `@"user name"`, `@[~user]`). */
    fun mentions(markdown: String): Set<String> =
        MENTION.findAll(escape(markdown)).map { m -> unescape(m.groupValues.drop(1).first { it.isNotEmpty() }) }.toSet()

    /** The text to insert for a mention of [login]: `@login`, or `@"login"` when it has special characters. */
    fun mentionToken(login: String): String =
        if (login.matches(Regex("[\\w][\\w.\\-]*"))) login else "\"$login\""

    private val nameResolver = ThreadLocal<(String) -> String?>()

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun render(markdown: String, currentUserSlug: String): String {
        val out = StringBuilder()
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        val paragraph = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraph.isEmpty()) return
            out.append("<p>").append(paragraph.joinToString("<br>") { inline(it, currentUserSlug) }).append("</p>")
            paragraph.clear()
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.startsWith("```") -> {
                    flushParagraph()
                    val code = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) code += lines[i++]
                    out.append("<pre><code>").append(code.joinToString("\n") { escape(it) }).append("</code></pre>")
                }
                trimmed.isEmpty() -> flushParagraph()
                HEADING.matches(trimmed) -> {
                    flushParagraph()
                    val m = HEADING.matchEntire(trimmed)!!
                    val level = (m.groupValues[1].length + 2).coerceAtMost(6) // render small: # -> h3
                    out.append("<h$level>").append(inline(m.groupValues[2], currentUserSlug)).append("</h$level>")
                }
                BULLET.matches(line) || NUMBERED.matches(line) -> {
                    flushParagraph()
                    val ordered = NUMBERED.matches(line)
                    val tag = if (ordered) "ol" else "ul"
                    out.append("<$tag>")
                    while (i < lines.size && (if (ordered) NUMBERED else BULLET).matches(lines[i])) {
                        val item = (if (ordered) NUMBERED else BULLET).matchEntire(lines[i])!!.groupValues[1]
                        out.append("<li>").append(inline(item, currentUserSlug)).append("</li>")
                        i++
                    }
                    out.append("</$tag>")
                    continue
                }
                trimmed.startsWith(">") -> {
                    flushParagraph()
                    val quote = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        quote += lines[i].trim().removePrefix(">").removePrefix(" ")
                        i++
                    }
                    out.append("<blockquote>").append(render(quote.joinToString("\n"), currentUserSlug)).append("</blockquote>")
                    continue
                }
                else -> paragraph += line
            }
            i++
        }
        flushParagraph()
        return out.toString()
    }

    // ── Inline formatting ───────────────────────────────────────────────────

    private val HEADING = Regex("^(#{1,6})\\s+(.+)$")
    private val BULLET = Regex("^\\s*[-*+]\\s+(.+)$")
    private val NUMBERED = Regex("^\\s*\\d+[.)]\\s+(.+)$")

    private val INLINE_CODE = Regex("`([^`]+)`")
    private val LINK = Regex("\\[([^\\]]+)]\\((https?://[^\\s)]+)\\)")
    private val BARE_URL = Regex("(?<![\"'=>])\\bhttps?://[^\\s<]+[^\\s<.,;:!?)\\]'\"]")
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__")
    private val ITALIC = Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])|(?<![_\\w])_(?!\\s)(.+?)(?<!\\s)_(?![_\\w])")
    private val STRIKE = Regex("~~(.+?)~~")
    private val MENTION = Regex("(?<![\\w@])@(?:\\[~([\\w.\\-]+)]|&quot;([^&]+?)&quot;|([\\w][\\w.\\-]*[\\w]|\\w))")

    internal fun inline(raw: String, currentUserSlug: String): String {
        // 1. Protect inline code spans from further formatting.
        val codeSpans = mutableListOf<String>()
        var text = escape(raw).replace(INLINE_CODE) { m ->
            codeSpans += "<code>${m.groupValues[1]}</code>"
            "\u0000${codeSpans.size - 1}\u0000"
        }
        // 2. Links (explicit first, then bare URLs), protected like code spans.
        text = text.replace(LINK) { m ->
            codeSpans += "<a href=\"${m.groupValues[2]}\">${m.groupValues[1]}</a>"
            "\u0000${codeSpans.size - 1}\u0000"
        }
        text = text.replace(BARE_URL) { m ->
            codeSpans += "<a href=\"${m.value}\">${m.value}</a>"
            "\u0000${codeSpans.size - 1}\u0000"
        }
        // 3. Emphasis.
        text = text.replace(BOLD) { "<b>${it.groupValues[1].ifEmpty { it.groupValues[2] }}</b>" }
        text = text.replace(STRIKE) { "<s>${it.groupValues[1]}</s>" }
        text = text.replace(ITALIC) { "<i>${it.groupValues[1].ifEmpty { it.groupValues[2] }}</i>" }
        // 4. Mentions.
        text = text.replace(MENTION) { m ->
            val user = m.groupValues.drop(1).first { it.isNotEmpty() }
            val cls = if (currentUserSlug.isNotBlank() && user.equals(currentUserSlug, ignoreCase = true)) SELF_MENTION_CLASS else MENTION_CLASS
            val shown = nameResolver.get()?.invoke(unescape(user))?.let(::escape) ?: user
            "<span class=\"$cls\">@$shown</span>"
        }
        // 5. Restore protected spans.
        return text.replace(Regex("\u0000(\\d+)\u0000")) { codeSpans[it.groupValues[1].toInt()] }
    }

    fun escape(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            else -> append(c)
        }
    }
}
