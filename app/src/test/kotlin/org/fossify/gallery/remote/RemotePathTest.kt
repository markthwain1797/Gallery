package org.fossify.gallery.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RemotePathTest {
    @Test
    fun buildJoinsAccountAndDavPath() {
        assertEquals("/webdav~/home/Photos/2024", RemotePath.build("home", "/Photos/2024"))
        assertEquals("/webdav~/home/Photos", RemotePath.build("home", "Photos/"))
        assertEquals("/webdav~/home", RemotePath.build("home", "/"))
    }

    @Test
    fun buildRejectsSlashInAccountId() {
        try {
            RemotePath.build("a/b", "/x")
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun parseSplitsAccountAndDavPath() {
        assertEquals("home" to "/Photos/a.jpg", RemotePath.parse("/webdav~/home/Photos/a.jpg"))
        assertEquals("home" to "/", RemotePath.parse("/webdav~/home"))
        assertEquals("home", RemotePath.accountId("/webdav~/home/x"))
        assertEquals("/x", RemotePath.davPath("/webdav~/home/x"))
    }

    @Test
    fun parentWalksUpToTheAccountRoot() {
        assertEquals("/webdav~/home/Photos/2024", RemotePath.parent("/webdav~/home/Photos/2024/a.jpg"))
        assertEquals("/webdav~/home", RemotePath.parent("/webdav~/home/Photos"))
        assertEquals("/webdav~/home", RemotePath.parent("/webdav~/home"))
    }

    @Test
    fun nameIsTheLastSegment() {
        assertEquals("a.jpg", RemotePath.name("/webdav~/home/Photos/a.jpg"))
        assertEquals("Photos", RemotePath.name("/webdav~/home/Photos/"))
    }

    @Test
    fun remoteDetectionAndHiddenFiles() {
        assertTrue(RemotePath.isRemote("/webdav~/home/x"))
        assertFalse(RemotePath.isRemote("/storage/emulated/0/DCIM/x.jpg"))
        assertTrue(RemotePath.isHidden(".upload-1.tmp"))
        assertFalse(RemotePath.isHidden("a.jpg"))
    }
}
