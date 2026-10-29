package dev.droidlab.app.server

import dev.droidlab.app.server.routes.chunkAdmission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChunkAdmissionTest {
    private val mb = 1024L * 1024

    @Test
    fun `a fresh upload is admitted`() {
        assertNull(chunkAdmission(inThisUpload = 0, pendingElsewhere = 0))
    }

    @Test
    fun `an upload may not grow past the APK limit`() {
        assertNull(chunkAdmission(inThisUpload = 380 * mb, pendingElsewhere = 0))
        assertEquals(413, chunkAdmission(inThisUpload = 390 * mb, pendingElsewhere = 0)?.status)
    }

    @Test
    fun `uncommitted chunks across uploads are capped`() {
        assertNull(chunkAdmission(inThisUpload = 100 * mb, pendingElsewhere = 600 * mb))
        assertEquals(507, chunkAdmission(inThisUpload = 100 * mb, pendingElsewhere = 700 * mb)?.status)
    }
}
