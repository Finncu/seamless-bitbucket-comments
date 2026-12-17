package dev.silverhorn.fca.seamless.bitbucket.comments.domain.service

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.CommentDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CommentPermissionsMappingTest {

    private val mapper = jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    @Test
    fun `maps permittedOperations and author login from bitbucket json`() {
        val json = """
            {"id": 7, "version": 1, "text": "hi",
             "author": {"name": "John.Doe@corp", "slug": "john.doe_corp", "displayName": "John Doe"},
             "permittedOperations": {"editable": false, "transitionable": true, "deletable": true},
             "comments": [{"id": 8, "text": "reply", "author": {"slug": "me"}}]}
        """.trimIndent()
        val c = AnchorMapper.toDomain(mapper.readValue<CommentDto>(json), "me")

        assertEquals("John.Doe@corp", c.authorLogin)
        assertEquals(false, c.canEdit)
        assertEquals(true, c.canDelete)
        // Reply without permittedOperations: unknown -> UI falls back to author comparison
        assertNull(c.children.single().canEdit)
        assertNull(c.children.single().canDelete)
    }
}
