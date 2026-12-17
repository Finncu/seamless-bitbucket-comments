package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.UserDto
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitComment
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory directory of Bitbucket users seen so far (comment authors, search results),
 * keyed by lower-cased login name **and** slug. Used to show display names for `@mentions`.
 */
object UserDirectory {

    private val byKey = ConcurrentHashMap<String, UserDto>()

    /** Keys that were looked up on the server without result (avoid repeated lookups). */
    private val unknown = ConcurrentHashMap.newKeySet<String>()

    fun remember(users: Collection<UserDto>) {
        for (u in users) {
            if (u.displayName.isBlank()) continue
            listOf(u.name, u.slug).filter { it.isNotBlank() }.forEach {
                byKey[it.lowercase()] = u
                unknown.remove(it.lowercase())
            }
        }
    }

    fun rememberAuthors(comments: Collection<CommitComment>) {
        remember(comments.flatMap { c ->
            listOf(UserDto(name = c.authorLogin, slug = c.authorSlug, displayName = c.authorName)) +
                c.children.map { UserDto(name = it.authorLogin, slug = it.authorSlug, displayName = it.authorName) }
        })
        comments.forEach { rememberAuthors(it.children) }
    }

    fun displayName(login: String): String? = byKey[login.lowercase()]?.displayName

    fun isKnown(login: String) = byKey.containsKey(login.lowercase())

    fun markUnknown(login: String) {
        unknown.add(login.lowercase())
    }

    fun isMarkedUnknown(login: String) = login.lowercase() in unknown
}
