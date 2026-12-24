package com.youtubelite.app.update

import java.io.IOException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException

/** The releases as the site publishes them for feed readers. The files always have the same names. */
object ReleaseFeed {

    @Throws(IOException::class)
    fun parse(xml: String, downloadUrl: String): List<Release> {
        val entries = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml)))
                .getElementsByTagName("entry")
        } catch (e: SAXException) {
            throw IOException(e)
        }
        return (0 until entries.length).map { entries.item(it) as Element }.mapNotNull { entry ->
            val tag = entry.text("id").substringAfterLast('/')
            val version = SemVer.parse(tag) ?: return@mapNotNull null
            Release(
                version = tag.removePrefix("v"),
                notes = plainText(entry.text("content")),
                preRelease = version.isPreRelease,
                apkUrl = "$downloadUrl/$tag/${Release.APK_NAME}",
                checksumsUrl = "$downloadUrl/$tag/${Release.CHECKSUMS_NAME}"
            )
        }
    }

    private fun Element.text(tag: String): String = getElementsByTagName(tag).item(0)?.textContent.orEmpty()

    private fun plainText(html: String): String = html
        .replace(Regex("<h2.*?</h2>", RegexOption.DOT_MATCHES_ALL), "")
        .replace("<li>", "- ")
        .replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .replace(Regex("\n{3,}"), "\n\n").trim()
}
