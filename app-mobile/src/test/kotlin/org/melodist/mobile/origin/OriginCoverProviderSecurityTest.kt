package org.melodist.mobile.origin

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class OriginCoverProviderSecurityTest {
    @Test
    fun `isAllowedPath restricts access to covers directory or registered image files`(
        @TempDir tempDir: Path,
    ) {
        val root = tempDir.toFile()
        val coversDir = File(root, "covers").apply { mkdirs() }
        val localCoversDir = File(root, "local_covers").apply { mkdirs() }
        val siblingDir = File(root, "covers_secret").apply { mkdirs() }
        val filesDir = File(root, "files").apply { mkdirs() }

        val validCover = File(coversDir, "album.webp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val validLocalCover = File(localCoversDir, "local_track.webp").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val nonImageInCovers = File(coversDir, "session.json").apply { writeText("{}") }
        val siblingPrefixAttack = File(siblingDir, "leak.jpg").apply { writeBytes(byteArrayOf(1)) }
        val privateFile = File(filesDir, "history.json").apply { writeText("{}") }
        val companionCover = File(root, "folder.jpg").apply { writeBytes(byteArrayOf(1, 2)) }

        val allowedDirs = listOf(coversDir, localCoversDir)

        assertTrue(OriginCoverProvider.isAllowedPath(validCover, allowedDirs))
        assertTrue(OriginCoverProvider.isAllowedPath(validLocalCover, allowedDirs))
        assertFalse(OriginCoverProvider.isAllowedPath(nonImageInCovers, allowedDirs))
        assertFalse(OriginCoverProvider.isAllowedPath(siblingPrefixAttack, allowedDirs))
        assertFalse(OriginCoverProvider.isAllowedPath(privateFile, allowedDirs))
        assertFalse(OriginCoverProvider.isAllowedPath(companionCover, allowedDirs))

        OriginCoverProvider.registerCoverFile(companionCover)
        assertTrue(OriginCoverProvider.isAllowedPath(companionCover, allowedDirs))
    }
}
