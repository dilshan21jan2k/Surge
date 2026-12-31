package com.surge.dm

import com.surge.dm.util.FileNames
import com.surge.dm.engine.inWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    private fun name(cd: String?, url: String, original: String? = null, mime: String? = null) =
        FileNames.choose(cd, url, original ?: url, mime)

    private val uuidUrl = "https://s10.example.cc/download/aaae7221-6352-42de-a571-1b2c3d4e5f60"

    @Test fun headerWithBothForms() = assertEquals(
        "The.Mosquito.Bowl.2026.1080p.WEB.mkv",
        name("attachment; filename=\"The.Mosquito.Bowl.2026.1080p.WEB.mkv\"; filename*=UTF-8''The.Mosquito.Bowl.2026.1080p.WEB.mkv", uuidUrl),
    )

    @Test fun extendedUtf8() = assertEquals("Café Menu.pdf", name("attachment; filename*=UTF-8''Caf%C3%A9%20Menu.pdf", uuidUrl))

    @Test fun extendedWinsOverPlain() =
        assertEquals("Résumé.docx", name("attachment; filename=\"Resume.docx\"; filename*=utf-8'en'R%C3%A9sum%C3%A9.docx", uuidUrl))

    @Test fun inlineUnquoted() = assertEquals("report.pdf", name("inline; filename=report.pdf", uuidUrl))

    @Test fun noSpaces() = assertEquals("Song.mp3", name("attachment;filename=\"Song.mp3\"", uuidUrl))

    @Test fun quotedWithSemicolon() = assertEquals("a; b.zip", name("attachment; filename=\"a; b.zip\"; size=10", uuidUrl))

    @Test fun percentEncodedPlain() = assertEquals("My Movie.mp4", name("attachment; filename=\"My%20Movie.mp4\"", uuidUrl))

    @Test fun encodedWord() = assertEquals("My Song.mp3", name("attachment; filename=\"=?UTF-8?B?TXkgU29uZy5tcDM=?=\"", uuidUrl))

    @Test fun mojibake() = assertEquals("Café.pdf", name("attachment; filename=\"CafÃ©.pdf\"", uuidUrl))

    @Test fun pathStripped() = assertEquals("evil.txt", name("attachment; filename=\"../../evil.txt\"", uuidUrl))

    @Test fun nameInPath() = assertEquals(
        "The.Movie.2026.mkv",
        name(null, "https://s10.example.cc/dl/aaae7221-6352-42de-a571-1b2c3d4e5f60/The.Movie.2026.mkv"),
    )

    @Test fun nameInFolderBeforeId() =
        assertEquals("Show S01E02.mkv", name(null, "https://cdn.example.net/Show%20S01E02.mkv/aaae7221-6352"))

    @Test fun signedCloudLink() = assertEquals(
        "Clip.mp4",
        name(null, "https://bucket.example.com/obj/aaae7221?response-content-disposition=attachment%3B%20filename%3D%22Clip.mp4%22&X-Amz-Signature=abc"),
    )

    @Test fun fileQueryParam() = assertEquals("Setup v2.exe", name(null, "https://example.com/download.php?id=55&file=Setup%20v2.exe"))

    @Test fun scriptNameIgnored() = assertEquals("download.pdf", name(null, "https://example.com/get.php?id=5", mime = "application/pdf"))

    @Test fun redirectTargetHasName() = assertEquals(
        "Ubuntu 26.04.iso",
        FileNames.choose(null, "https://cdn.example.com/files/Ubuntu%2026.04.iso?token=x", "https://example.com/get/12345", null),
    )

    @Test fun idOnlyGetsExtensionFromType() =
        assertEquals("aaae7221-6352-42de-a571-1b2c3d4e5f60.mkv", name(null, uuidUrl, mime = "video/x-matroska"))

    @Test fun versionNumberIsNotExtension() = assertEquals("build-2.1.zip", name(null, "https://x.org/files/build-2.1", mime = "application/zip"))

    @Test fun longNameKeepsExtension() {
        val n = name("attachment; filename=\"${"a".repeat(300)}.mkv\"", uuidUrl)
        assertEquals(150, n.length)
        assertTrue(n.endsWith(".mkv"))
    }

    @Test fun linkHasName() {
        assertTrue(FileNames.linkHasName("https://x.org/a/video.mp4", null))
        assertFalse(FileNames.linkHasName(uuidUrl, uuidUrl))
    }

    /** Windows and Java say only the name of a server that they don't find. */
    @Test fun serverThatIsntFound() {
        fun said(e: Throwable) = e.inWords()
        val want = "Couldn't reach www.facebook.com. Check your internet connection."
        for (m in listOf("www.facebook.com", "No such host is known (www.facebook.com)", "www.facebook.com: Name or service not known")) assertEquals(want, said(java.net.UnknownHostException(m)))
        assertEquals(want, said(java.io.IOException("x", java.net.UnknownHostException("www.facebook.com"))))
        assertEquals("Couldn't reach the server. Check your internet connection.", said(java.net.UnknownHostException()))
        assertEquals("Request rejected (HTTP 400)", said(java.io.IOException("Request rejected (HTTP 400)")))
    }
}
