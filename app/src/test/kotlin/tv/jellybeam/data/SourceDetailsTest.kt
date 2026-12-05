package tv.jellybeam.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceDetailsTest {
    @Test fun preservesOriginWhileRecognizingOnlyExplicitFilenameTags() {
        val name = originalBasename("/library/movies/Example.2160p.HDR.HEVC.DTS-HDMA-Group.iso")
        assertEquals("Example.2160p.HDR.HEVC.DTS-HDMA-Group.iso", name)
        assertEquals(listOf("4K", "ISO", "HDR", "HEVC", "DTS-HD MA"), filenameTags(name))
        assertEquals(emptyList<String>(), filenameTags("Example.S01E01.mkv"))
    }

    @Test fun pathAndUrlSecretsNeverBecomeDisplayText() {
        assertNull(originalBasename("https://cdn.invalid/signed/path"))
        assertNull(originalBasename("/library/name.mp4?token=example"))
        assertNull(originalBasename("/library/title.strm"))
        assertEquals("video.mp4", originalBasename("X:\\folder\\video.mp4"))
    }
}
