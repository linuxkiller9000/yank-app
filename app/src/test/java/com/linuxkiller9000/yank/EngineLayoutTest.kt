package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The device failed with "No module named 'encodings'" because PYTHONHOME pointed
 * at the unpack folder instead of the usr/ tree inside it. This pins the path
 * CPython is given to the layout the pack actually has.
 */
class EngineLayoutTest {

    @Test
    fun pythonHomeIsTheUsrTreeOfTheUnpackedPack() {
        val root = File("/data/user/0/com.linuxkiller9000.yank/no_backup/yank-engine")
        val home = Runner.pythonHomeFor(root)
        assertEquals(File(root, "python/usr"), home)
        // What CPython appends to PYTHONHOME when it looks for the standard library.
        assertEquals(
            File(root, "python/usr/lib/python3.12/encodings/__init__.py"),
            File(home, "lib/python3.12/encodings/__init__.py")
        )
        // The bug: pointing at the unpack folder lands one level too high.
        assertTrue(File(home, "lib/python3.12").path != File(root, "python/lib/python3.12").path)
    }
}
