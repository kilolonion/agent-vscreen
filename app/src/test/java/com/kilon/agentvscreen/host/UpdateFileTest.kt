package com.kilon.agentvscreen.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFileTest {
    @Test fun aReleaseKeepsWhatGitHubStatesOfItsFile() {
        val r = Updates.parse("""[{"tag_name":"v9.9.9-beta1","body":"n","prerelease":true,"assets":[{"name":"x.toolpkg","size":1,"url":"https://api/1"},
            {"name":"a.apk","size":57976197,"digest":"sha256:BA78","url":"https://api/2","browser_download_url":"https://x/a.apk"}]}]""").single()
        assertEquals(57_976_197L, r.size); assertEquals("ba78", r.sha256); assertEquals("https://api/2", r.asset)
        val back = Updates.Release.of(r.json())
        assertEquals(listOf(r.version, r.notes, r.apk, r.size, r.sha256, r.prerelease, r.asset), listOf(back.version, back.notes, back.apk, back.size, back.sha256, back.prerelease, back.asset))
        val bare = Updates.Release.of(Updates.Release("1", "", "", "p", null, false).json())
        assertEquals(listOf(null, null, null), listOf(bare.apk, bare.sha256, bare.asset))
    }

    @Test fun theNotesAreThoseOfEveryVersionInBetween() {
        val log = "# 版本\n\n## 2.2.0-beta2（versionCode 131）\n\nnext two\n\n## 2.2.0-beta1（versionCode 130）\n\nnext one\n\n## 2.1.1（versionCode 121）\n\nwhole\n\n### 细节\n\nmore\n\n" +
            "## 2.1.1-beta6 (versionCode 120)\n\nsix\n\n## 2.1.1-beta5 (versionCode 119)\n\nfive\n\n## 2.1.0 (versionCode 114)\n\nold\n"
        assertEquals("six", Updates.since(log, "2.1.1-beta5", "2.1.1-beta6"))
        assertEquals("## 2.1.1-beta6\n\nsix\n\n## 2.1.1-beta5\n\nfive", Updates.since(log, "2.1.0", "2.1.1-beta6"))
        assertEquals("a finished version speaks for its betas", "whole\n\n### 细节\n\nmore", Updates.since(log, "2.1.0", "2.1.1"))
        assertEquals("## 2.2.0-beta2\n\nnext two\n\n## 2.2.0-beta1\n\nnext one\n\n## 2.1.1\n\nwhole\n\n### 细节\n\nmore", Updates.since(log, "2.1.1-beta5", "2.2.0-beta2"))
        assertEquals("", Updates.since(log, "2.2.0-beta2", "2.2.0-beta2"))
        val real = java.io.File("../docs/CHANGELOG.md").readText()
        assertTrue(Updates.since(real, "2.1.1-beta4", "2.1.1-beta5").contains("#157"))
        assertFalse(Updates.since(real, "2.1.0", "2.1.1-beta5").contains("versionCode"))
    }

    @Test fun aFinishedVersionSpeaksForItsBetasInTheAppToo() {
        val c = com.kilon.agentvscreen.Changes
        assertEquals("from the last full release", listOf("2.1.1"), c.userReleasesSince(114, 126).map { it.versionName })
        assertEquals("from one of its betas", listOf("2.1.1"), c.userReleasesSince(120, 126).map { it.versionName })
        assertEquals("before it was finished", listOf(125, 124), c.userReleasesSince(123, 125).map { it.versionCode })
        assertEquals(setOf("2.1.1"), c.agentItemsSince(114, 126).map { it.first.versionName }.toSet())
        assertEquals("the names of betas are still known", "2.1.1-beta11", c.versionNameOf(125))
    }
}
