package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A stop is his decision, and it stops exactly the row he pressed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StopItemTest {

    @Test
    fun stoppingOneWaitingDownloadLeavesTheOthersAlone() {
        val first = Engine.enqueueChoice("https://www.youtube.com/watch?v=stop000001", Engine.Mode.VIDEO, null)
        val second = Engine.enqueueChoice("https://www.youtube.com/watch?v=stop000002", Engine.Mode.VIDEO, null)
        assertTrue("both links should have queued", first == 1 && second == 1)
        val target = Engine.snapshot().first { it.url.endsWith("stop000001") }
        val other = Engine.snapshot().first { it.url.endsWith("stop000002") }

        assertTrue("stopping a waiting download must be possible", Engine.stop(target.id))

        assertEquals(Engine.Status.FAILED, target.status)
        assertEquals("Stopped", target.detail)
        assertEquals("the other download must not be touched", Engine.Status.QUEUED, other.status)
        assertEquals("the other download must keep its reason", "Queued", other.detail)
    }
}
