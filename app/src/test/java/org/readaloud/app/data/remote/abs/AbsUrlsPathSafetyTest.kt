package org.readaloud.app.data.remote.abs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review M3: server-provided ids/inos travel into `/api/items/{id}/file/{ino}`
 * URL paths (path-ENCODED) and into local file names (SANITIZED). Plain
 * numeric inodes and normal UUID ids stay byte-identical so existing ids and
 * downloads do not change; hostile values ("/", "..") can neither split nor
 * traverse a path.
 */
class AbsUrlsPathSafetyTest {

    @Test
    fun numericInodesStayByteIdentical() {
        assertEquals("34", AbsUrls.encodePathSegment("34"))
        assertEquals("99999999999999999999", AbsUrls.encodePathSegment("99999999999999999999"))
        assertEquals("34", AbsUrls.sanitizeFileNamePart("34"))
    }

    @Test
    fun normalIdsStayByteIdentical() {
        val uuid = "b0cd7203-1f06-406b-8bf8-aabbf15e97cc"
        assertEquals(uuid, AbsUrls.encodePathSegment(uuid))
        assertEquals("nfs-inode-abc", AbsUrls.encodePathSegment("nfs-inode-abc"))
        assertEquals(uuid, AbsUrls.sanitizeFileNamePart(uuid))
    }

    @Test
    fun slashesAndDotsArePercentEncodedAsOnePathSegment() {
        assertEquals("a%2Fb", AbsUrls.encodePathSegment("a/b"))
        assertEquals("%2E%2E", AbsUrls.encodePathSegment(".."))
        assertEquals("%2E%2E%2Fetc", AbsUrls.encodePathSegment("../etc"))
        assertFalse(AbsUrls.encodePathSegment("../etc").contains("/"))
        assertFalse(AbsUrls.encodePathSegment("../etc").startsWith("."))
    }

    @Test
    fun unicodeIsPercentEncodedUtf8() {
        assertEquals("%D0%B8%D0%BD%D0%BE", AbsUrls.encodePathSegment("ино"))
    }

    @Test
    fun fileNamePartsNeverContainSeparatorsOrTraversal() {
        assertEquals(".._.._etc_passwd", AbsUrls.sanitizeFileNamePart("../../etc/passwd"))
        assertEquals("a_b", AbsUrls.sanitizeFileNamePart("a/b"))
        // A value that would BE a traversal stays a single flat name.
        val dotdot = AbsUrls.sanitizeFileNamePart("..")
        assertFalse(dotdot.contains('/'))
        assertTrue(dotdot != ".." && dotdot != ".")
        // Round trip: a chapter id with a hostile ino becomes a safe file name.
        // Dots may remain INSIDE one flat name (no separators = no traversal);
        // only an exact "."/".." name is special and handled by the sanitizer.
        val hostile = AbsUrls.sanitizeFileNamePart("b0cd7203-1f06-406b-8bf8-aabbf15e97cc-../x")
        assertFalse(hostile.contains('/'))
        assertFalse(hostile == ".." || hostile == ".")
    }
}
