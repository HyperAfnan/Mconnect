package dev.desx.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionTest {

    @Test
    fun parsesStableAndPrereleaseVersions() {
        val stable = UpdateVersion.parse("0.1.0")
        assertNotNull(stable)
        assertEquals(0, stable!!.major)
        assertEquals(1, stable.minor)
        assertEquals(0, stable.patch)
        assertTrue(stable.prerelease.isEmpty())

        val tagged = UpdateVersion.parse("v1.2.3")
        assertEquals(SemVer(1, 2, 3), tagged)

        val prerelease = UpdateVersion.parse("0.2.0-rc.1")
        assertEquals(SemVer(0, 2, 0, listOf("rc", "1")), prerelease)
    }

    @Test
    fun comparesSemverPrecedence() {
        val ordered = listOf(
            "1.0.0-alpha",
            "1.0.0-alpha.1",
            "1.0.0-alpha.beta",
            "1.0.0-beta",
            "1.0.0-beta.2",
            "1.0.0-beta.11",
            "1.0.0-rc.1",
            "1.0.0",
            "1.0.1",
            "1.1.0",
            "2.0.0"
        ).map { UpdateVersion.parse(it)!! }
        for (i in 0 until ordered.lastIndex) {
            assertTrue(
                "${ordered[i]} should be older than ${ordered[i + 1]}",
                ordered[i] < ordered[i + 1]
            )
        }
        assertTrue(UpdateVersion.parse("0.1.0-dev.abc123")!! < UpdateVersion.parse("0.1.0")!!)
    }

    @Test
    fun ignoresBuildMetadata() {
        assertEquals(0, UpdateVersion.parse("1.2.3+abc")!!.compareTo(UpdateVersion.parse("1.2.3+def")!!))
    }

    @Test
    fun derivesVersionCodeMatchingReleaseWorkflow() {
        assertEquals(100L, UpdateVersion.deriveVersionCode(UpdateVersion.parse("0.1.0")!!))
        assertEquals(10203L, UpdateVersion.deriveVersionCode(UpdateVersion.parse("1.2.3")!!))
        assertEquals(200L, UpdateVersion.deriveVersionCode(UpdateVersion.parse("0.2.0-rc.1")!!))
    }

    @Test
    fun detectsPrereleaseBuilds() {
        assertFalse(UpdateVersion.isPrerelease("0.1.0"))
        assertTrue(UpdateVersion.isPrerelease("0.1.0-dev.abc123"))
        assertTrue(UpdateVersion.isPrerelease("1.0.0-rc.2"))
        assertTrue(UpdateVersion.isPrerelease("nightly-2026"))
    }

    @Test
    fun rejectsMalformedVersions() {
        assertNull(UpdateVersion.parse(""))
        assertNull(UpdateVersion.parse("0.1"))
        assertNull(UpdateVersion.parse("latest"))
        assertNull(UpdateVersion.parse("v1.2.3.4"))
    }
}
