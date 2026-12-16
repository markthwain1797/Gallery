package org.fossify.gallery.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class OriginRulesTest {
    private val local = OriginRules.index(listOf("IMG_1.jpg" to 100L, "only_here.jpg" to 5L, "same.jpg" to 7L))
    private val remote = OriginRules.index(listOf("img_1.JPG" to 100L, "only_there.jpg" to 9L, "same.jpg" to 8L))

    private fun kind(isRemote: Boolean, name: String, size: Long, nameOnly: Boolean = false) =
        OriginRules.kindOf(isRemote, name, size, local, remote, nameOnly)

    @Test
    fun localFileWithServerCopyIsBoth() = assertEquals(OriginKind.BOTH, kind(false, "IMG_1.jpg", 100))

    @Test
    fun remoteFileWithLocalCopyIsBoth() = assertEquals(OriginKind.BOTH, kind(true, "img_1.JPG", 100))

    @Test
    fun nameMatchIsCaseInsensitive() = assertEquals(OriginKind.BOTH, kind(false, "img_1.jpg", 100))

    @Test
    fun filesWithoutCounterpart() {
        assertEquals(OriginKind.LOCAL, kind(false, "only_here.jpg", 5))
        assertEquals(OriginKind.REMOTE, kind(true, "only_there.jpg", 9))
    }

    @Test
    fun differentSizeIsNotTheSameFile() {
        assertEquals(OriginKind.LOCAL, kind(false, "same.jpg", 7))
        assertEquals(OriginKind.REMOTE, kind(true, "same.jpg", 8))
    }

    @Test
    fun nameOnlyModeIgnoresTheSize() {
        assertEquals(OriginKind.BOTH, kind(false, "same.jpg", 7, nameOnly = true))
    }

    @Test
    fun unknownSizeCountsAsMatch() = assertEquals(OriginKind.BOTH, kind(false, "same.jpg", 0))
}
