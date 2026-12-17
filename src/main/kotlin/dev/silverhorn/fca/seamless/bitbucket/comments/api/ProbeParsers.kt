package dev.silverhorn.fca.seamless.bitbucket.comments.api

import com.fasterxml.jackson.databind.JsonNode
import org.w3c.dom.Element
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Parsers for the responses used by the connection test's comment-source probes. */
object ProbeParsers {

    data class StreamEntry(val title: String, val updated: String)

    /** Entries of an Atom feed (Activity Streams). XXE-safe: DTDs and external entities are disabled. */
    fun parseAtomEntries(xml: String): List<StreamEntry> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
        val entries = doc.getElementsByTagNameNS("*", "entry")
        return (0 until entries.length).map { i ->
            val e = entries.item(i) as Element
            fun child(name: String) = e.getElementsByTagNameNS("*", name).item(0)?.textContent?.trim().orEmpty()
            StreamEntry(title = child("title").replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " "), updated = child("updated"))
        }
    }

    /** True for stream entries that are about comments (e.g. "Jane commented on commit abc123"). */
    fun isCommentEntry(entry: StreamEntry): Boolean = entry.title.contains("comment", ignoreCase = true)

    /**
     * Counts all comments (including nested replies) in a Bitbucket diff response requested with
     * `withComments=true`: `diffs[].lineComments[]` and `diffs[].fileComments[]`.
     */
    fun countDiffComments(diff: JsonNode): Int {
        fun countTree(comment: JsonNode): Int = 1 + (comment["comments"]?.sumOf { countTree(it) } ?: 0)
        return diff["diffs"]?.sumOf { d ->
            (d["lineComments"]?.sumOf { countTree(it) } ?: 0) + (d["fileComments"]?.sumOf { countTree(it) } ?: 0)
        } ?: 0
    }
}
