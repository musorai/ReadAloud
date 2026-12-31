// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
    fun fileNamePartsNeutralizeSeparatorsButKeepEverythingElse() {
        // Only '/', '\\' and control characters are replaced.
        assertEquals("a_b", AbsUrls.sanitizeFileNamePart("a/b"))
        assertEquals("a_b", AbsUrls.sanitizeFileNamePart("a\\b"))
        assertEquals(".._.._etc_passwd", AbsUrls.sanitizeFileNamePart("../../etc/passwd"))
        assertEquals("_", AbsUrls.sanitizeFileNamePart(".."))
        assertEquals("_", AbsUrls.sanitizeFileNamePart("."))
        assertEquals("a_b_c", AbsUrls.sanitizeFileNamePart("a\u0000b\u0007c"))

        // An IA id with ':' and spaces stays byte-identical.
        val iaId = "catalog.libsyn.com:Some Show Episode 12"
        assertEquals(iaId, AbsUrls.sanitizeFileNamePart(iaId))
        // Two non-ASCII names of equal length must stay DISTINCT (review:
        // the first sanitizer folded both to the same "____" name, so the
        // download worker resumed chapter 2 from chapter 1's file).
        val prolog = AbsUrls.sanitizeFileNamePart("id:Пролог.mp3")
        val epilog = AbsUrls.sanitizeFileNamePart("id:Эпилог.mp3")
        assertEquals("id:Пролог.mp3", prolog)
        assertEquals("id:Эпилог.mp3", epilog)
        assertTrue(prolog != epilog)
    }
}
