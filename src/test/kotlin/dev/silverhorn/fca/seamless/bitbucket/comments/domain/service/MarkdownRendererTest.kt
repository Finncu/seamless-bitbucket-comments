package dev.silverhorn.fca.seamless.bitbucket.comments.domain.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownRendererTest {

    private fun html(md: String, me: String = "") = MarkdownRenderer.toHtml(md, me)

    @Test
    fun `escapes html`() = assertEquals("<p>&lt;script&gt;x&lt;/script&gt; &amp; &quot;</p>", html("<script>x</script> & \""))

    @Test
    fun `paragraphs and line breaks`() = assertEquals("<p>a<br>b</p><p>c</p>", html("a\nb\n\nc"))

    @Test
    fun `bold italic strike`() =
        assertEquals("<p><b>bold</b> <i>it</i> <i>it2</i> <s>gone</s></p>", html("**bold** *it* _it2_ ~~gone~~"))

    @Test
    fun `snake_case and math are not italic`() = assertEquals("<p>my_var_name and 2 * 3 * 4</p>", html("my_var_name and 2 * 3 * 4"))

    @Test
    fun `inline code is not formatted`() = assertEquals("<p><code>**x** &lt;a&gt;</code></p>", html("`**x** <a>`"))

    @Test
    fun `fenced code block`() = assertEquals("<pre><code>val x = 1 &lt; 2\n  **y**</code></pre>", html("```kotlin\nval x = 1 < 2\n  **y**\n```"))

    @Test
    fun `links`() {
        assertEquals("<p><a href=\"https://a.b/c\">docs</a></p>", html("[docs](https://a.b/c)"))
        assertEquals("<p>see <a href=\"https://a.b/c?x=1\">https://a.b/c?x=1</a>.</p>", html("see https://a.b/c?x=1."))
    }

    @Test
    fun `javascript links are not rendered`() = assertFalse(html("[x](javascript:alert(1))").contains("<a"))

    @Test
    fun `lists`() {
        assertEquals("<ul><li>a</li><li><b>b</b></li></ul>", html("- a\n* **b**"))
        assertEquals("<ol><li>one</li><li>two</li></ol>", html("1. one\n2) two"))
    }

    @Test
    fun `heading and quote`() {
        assertEquals("<h3>Title</h3>", html("# Title"))
        assertEquals("<blockquote><p>quoted<br>more</p></blockquote>", html("> quoted\n> more"))
    }

    @Test
    fun `mentions show display names when known`() {
        val names = mapOf("jdoe" to "John Doe", "a b" to "Anna <B>")
        val out = MarkdownRenderer.toHtml("hi @jdoe and @\"a b\" and @unknown", "jdoe") { names[it] }
        assertTrue(out.contains("<span class=\"self-mention\">@John Doe</span>"), out)
        assertTrue(out.contains("<span class=\"mention\">@Anna &lt;B&gt;</span>"), out) // escaped
        assertTrue(out.contains("<span class=\"mention\">@unknown</span>"), out)
    }

    @Test
    fun `extracts mentioned logins`() =
        assertEquals(setOf("jdoe", "alice", "a b"), MarkdownRenderer.mentions("@jdoe @[~alice] @\"a b\" mail x@y.z"))

    @Test
    fun `mention token quotes special logins`() {
        assertEquals("jdoe", MarkdownRenderer.mentionToken("jdoe"))
        assertEquals("john.doe-1", MarkdownRenderer.mentionToken("john.doe-1"))
        assertEquals("\"John.Doe@corp\"", MarkdownRenderer.mentionToken("John.Doe@corp"))
    }

    @Test
    fun `mentions in all bitbucket forms`() {
        val out = html("hi @jdoe, @[~alice] and @\"bob\" - mail a@b.c", me = "JDoe")
        assertTrue(out.contains("<span class=\"self-mention\">@jdoe</span>"), out)
        assertTrue(out.contains("<span class=\"mention\">@alice</span>"), out)
        assertTrue(out.contains("<span class=\"mention\">@bob</span>"), out)
        assertTrue(out.contains("a@b.c"), out) // e-mail addresses are not mentions
    }
}
