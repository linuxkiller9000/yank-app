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

    // The real feed, in the order the API actually returns it: every release tag
    // first, then the snapshot tags. A snapshot build must still find its next
    // snapshot, which means the feed's order cannot be trusted at all.
    @Test
    fun theRealFeedOrderStillFindsTheNextSnapshot() {
        val realOrder = listOf(
            release("0.5.0", false),
            release("0.4.3", false),
            release("0.4.2", false),
            release("snapshot-0.5.5", true),
            release("snapshot-0.5.4", true),
            release("snapshot-0.5.3", true),
            release("snapshot-0.5.2", true)
        )
        val (found, message) = UpdateChecker.choose(realOrder, "0.5.2-snapshot.1", snapshotBuild = true, skipped = "")
        assertEquals("wrong snapshot offered: $message", "snapshot-0.5.5", found?.version)
    }

    // Tags sort as text, not as versions: snapshot-0.3.9 comes before 0.3.13.
    @Test
    fun theNewestIsPickedByVersionNotByPosition() {
        val jumbled = listOf(
            release("snapshot-0.3.9", true),
            release("snapshot-0.3.13", true),
            release("snapshot-0.3.10", true)
        )
        val (found, message) = UpdateChecker.choose(jumbled, "0.3.8-snapshot.1", snapshotBuild = true, skipped = "")
        assertEquals("wrong snapshot offered: $message", "snapshot-0.3.13", found?.version)
    }

    // A tag says snapshot-0.5.5, the installed app says 0.5.5-snapshot.1: same build.
    @Test
    fun aBuildIsNotOfferedItselfUnderTheOtherName() {
        val same = listOf(release("snapshot-0.5.5", true))
        val (again, message) = UpdateChecker.choose(same, "0.5.5-snapshot.1", snapshotBuild = true, skipped = "")
        assertNull("offered itself as an update: $message", again)
        val newer = listOf(release("snapshot-0.5.6", true)) + same
        val (found, message2) = UpdateChecker.choose(newer, "0.5.5-snapshot.1", snapshotBuild = true, skipped = "")
        assertEquals("a real update was missed: $message2", "snapshot-0.5.6", found?.version)
    }
}
