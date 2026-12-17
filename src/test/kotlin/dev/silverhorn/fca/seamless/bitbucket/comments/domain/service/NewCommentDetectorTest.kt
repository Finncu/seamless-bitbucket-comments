package dev.silverhorn.fca.seamless.bitbucket.comments.domain.service

import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NewCommentDetectorTest {

    private fun c(id: Long, author: String, vararg children: CommitComment) = CommitComment(
        id = id, version = 0, text = "t$id", authorSlug = author, authorName = author, createdDate = 0,
        anchor = null, parentId = null, children = children.toList(), containsMention = false
    )

    private val isMine: (CommitComment) -> Boolean = { it.authorSlug == "me" }

    @Test
    fun `only comments above the seen id and not mine are new`() {
        val comments = mapOf("a" to listOf(c(10, "alice", c(12, "me"), c(15, "bob")), c(20, "carol")))
        val r = NewCommentDetector.detect(comments, mapOf("a" to 12L), isMine)
        assertEquals(listOf(15L, 20L), r.newComments["a"]!!.map { it.id })
        assertEquals(20L, r.updatedSeen["a"])
    }

    @Test
    fun `unknown commit reports all foreign comments`() {
        val r = NewCommentDetector.detect(mapOf("b" to listOf(c(3, "alice"), c(4, "me"))), emptyMap(), isMine)
        assertEquals(listOf(3L), r.newComments["b"]!!.map { it.id })
        assertEquals(4L, r.updatedSeen["b"])
    }

    @Test
    fun `nothing new and stale entries are pruned`() {
        val r = NewCommentDetector.detect(mapOf("a" to listOf(c(5, "alice"))), mapOf("a" to 5L, "old" to 99L), isMine)
        assertTrue(r.newComments.isEmpty())
        assertEquals(mapOf("a" to 5L), r.updatedSeen)
    }

    @Test
    fun `seen id never goes backwards when a comment was deleted`() {
        val r = NewCommentDetector.detect(mapOf("a" to emptyList()), mapOf("a" to 42L), isMine)
        assertEquals(42L, r.updatedSeen["a"])
    }
}
