package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The channel rule: a snapshot build is offered the next snapshot, a stable build
 * only ever sees stable releases. His 0.5.1 snapshot was told there was nothing to
 * update while a newer snapshot sat published, so this is the case that matters.
 */
class ChannelTest {

    private fun release(version: String, prerelease: Boolean) =
        UpdateChecker.Release(
            version = version,
            apkUrl = "https://example.invalid/$version.apk",
            notes = "",
            prerelease = prerelease,
            sizeBytes = 1,
            apkName = "yank-$version-arm64.apk"
        )

    // Exactly the order the GitHub API returns: newest first.
    private val feed = listOf(
        release("snapshot-0.5.2", true),
        release("snapshot-0.5.1", true),
        release("0.5.0", false),
        release("0.4.3", false)
    )

    @Test
    fun snapshotBuildSeesTheNextSnapshot() {
        val (found, message) = UpdateChecker.choose(feed, "0.5.1-snapshot.1", snapshotBuild = true, skipped = "")
        assertNotNull("a snapshot build found no update: $message", found)
        assertEquals("snapshot-0.5.2", found!!.version)
    }

    @Test
    fun snapshotBuildIsNotStuckOnItsOwnVersion() {
        val (found, message) = UpdateChecker.choose(feed, "0.5.2-snapshot.1", snapshotBuild = true, skipped = "")
        assertNull("a snapshot build was offered itself: $message", found)
    }

    @Test
    fun stableBuildNeverSeesASnapshot() {
        val (found, message) = UpdateChecker.choose(feed, "0.5.0", snapshotBuild = false, skipped = "")
        assertNull("a stable build was offered a snapshot: ${found?.version}", found)
    }

    @Test
    fun stableBuildStillSeesAStableUpdate() {
        val newer = listOf(release("snapshot-0.6.0", true), release("0.5.1", false)) + feed
        val (found, _) = UpdateChecker.choose(newer, "0.5.0", snapshotBuild = false, skipped = "")
        assertEquals("0.5.1", found?.version)
    }

    @Test
    fun snapshotPublishedWithoutTheFlagStillReachesSnapshotBuilds() {
        val unflagged = listOf(release("snapshot-0.5.2", false)) + feed.drop(1)
        val (found, _) = UpdateChecker.choose(unflagged, "0.5.1-snapshot.1", snapshotBuild = true, skipped = "")
        assertEquals("snapshot-0.5.2", found?.version)
    }
}
