package dev.silverhorn.fca.seamless.bitbucket.comments.api

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProbeParsersTest {

    @Test
    fun `parses atom entries and detects comment entries`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><title type="html">&lt;a href="x"&gt;Jane Doe&lt;/a&gt; commented on commit abc1234</title><updated>2026-12-17T10:00:00Z</updated></entry>
              <entry><title>John pushed to refs/heads/main</title><updated>2026-12-17T09:00:00Z</updated></entry>
            </feed>
        """.trimIndent()
        val entries = ProbeParsers.parseAtomEntries(xml)
        assertEquals(2, entries.size)
        assertEquals("Jane Doe commented on commit abc1234", entries[0].title)
        assertEquals(listOf(true, false), entries.map(ProbeParsers::isCommentEntry))
    }

    @Test
    fun `rejects doctype (xxe)`() {
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///c:/windows/win.ini">]><feed>&e;</feed>"""
        assertFailsWith<Exception> { ProbeParsers.parseAtomEntries(evil) }
    }

    @Test
    fun `counts line and file comments with replies in diff`() {
        val json = jacksonObjectMapper().readTree(
            """{"diffs":[
                 {"lineComments":[{"id":1,"comments":[{"id":2,"comments":[]}]}],"fileComments":[{"id":3}]},
                 {"hunks":[]},
                 {"lineComments":[{"id":4}]}
               ]}"""
        )
        assertEquals(4, ProbeParsers.countDiffComments(json))
        assertTrue(ProbeParsers.countDiffComments(jacksonObjectMapper().readTree("{}")) == 0)
    }
}
