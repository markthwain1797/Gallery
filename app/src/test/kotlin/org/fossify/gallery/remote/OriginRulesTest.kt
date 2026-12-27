package org.fossify.gallery.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class OriginRulesTest {
    private val local = OriginRules.index(listOf("IMG_1.jpg", "only_here.jpg"))
    private val remote = OriginRules.index(listOf("img_1.JPG", "only_there.jpg"))

    private fun kind(isRemote: Boolean, name: String) = OriginRules.kindOf(isRemote, name, local, remote)

    @Test
    fun localFileWithServerCopyIsBoth() = assertEquals(OriginKind.BOTH, kind(false, "IMG_1.jpg"))

    @Test
    fun remoteFileWithLocalCopyIsBoth() = assertEquals(OriginKind.BOTH, kind(true, "img_1.JPG"))

    @Test
    fun nameMatchIsCaseInsensitive() = assertEquals(OriginKind.BOTH, kind(false, "img_1.jpg"))

    @Test
    fun filesWithoutCounterpart() {
        assertEquals(OriginKind.LOCAL, kind(false, "only_here.jpg"))
        assertEquals(OriginKind.REMOTE, kind(true, "only_there.jpg"))
    }
}
