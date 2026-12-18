package app.aemu.core

import org.junit.Assert.assertEquals
import org.junit.Test

class VmBackupTest {
    @Test fun libraryLayoutFollowsRestoredIds() {
        val layout = """{"top":["abc123","folder:x"],"folders":{"folder:x":{"name":"Samsung","open":true,"roms":["def456"]}}}"""
        val out = VmBackup.remapIds(layout, mapOf("abc123" to "abc123", "def456" to "zz9tst"))
        assertEquals(layout.replace("def456", "zz9tst"), out)
    }

    @Test fun unchangedIdsKeepTheLayout() {
        val layout = """{"top":["abc123"]}"""
        assertEquals(layout, VmBackup.remapIds(layout, mapOf("abc123" to "abc123")))
    }
}
