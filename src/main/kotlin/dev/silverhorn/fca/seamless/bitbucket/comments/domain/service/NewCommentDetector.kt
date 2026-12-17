package dev.silverhorn.fca.seamless.bitbucket.comments.domain.service

import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment

/**
 * Finds comments that are new since the last check.
 *
 * A comment is new when its id is above the highest id seen for that commit and it was not
 * written by the current user. Commits never seen before count everything (except own comments)
 * as new — they were pushed after the last check, so all their comments arrived since then.
 */
object NewCommentDetector {

    data class Result(
        /** commit hash → new comments (flattened, oldest first); only commits with new comments */
        val newComments: Map<String, List<CommitComment>>,
        /** updated "highest seen id" map for exactly the checked commits (prunes old entries) */
        val updatedSeen: Map<String, Long>
    )

    fun detect(
        commentsByCommit: Map<String, List<CommitComment>>,
        previouslySeen: Map<String, Long>,
        isMine: (CommitComment) -> Boolean
    ): Result {
        val newComments = mutableMapOf<String, List<CommitComment>>()
        val updatedSeen = mutableMapOf<String, Long>()
        for ((hash, roots) in commentsByCommit) {
            val all = flatten(roots)
            val seen = previouslySeen[hash] ?: 0L
            val fresh = all.filter { it.id > seen && !isMine(it) }.sortedBy { it.id }
            if (fresh.isNotEmpty()) newComments[hash] = fresh
            updatedSeen[hash] = maxOf(seen, all.maxOfOrNull { it.id } ?: 0L)
        }
        return Result(newComments, updatedSeen)
    }

    fun flatten(roots: List<CommitComment>): List<CommitComment> =
        roots.flatMap { listOf(it) + flatten(it.children) }
}
