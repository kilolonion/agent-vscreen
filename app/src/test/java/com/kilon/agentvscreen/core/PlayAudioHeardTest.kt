package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #132: whether muting took is read from the audio service's players, not assumed from the app-op. */
class PlayAudioHeardTest {
    // Shaped as `dumpsys audio` prints it: the event log (not players) above the player list.
    private val dump = """
        |  playback activity as reported through PlayerBase:
        |  12-14 00:00:44:175 new player piid:16063 uid/pid:10270/24952 package:net.quetta.browser type:AAudio
        |  12-14 00:00:44:198 player piid:16063 event:started
        |  players:
        |  AudioPlaybackConfiguration piid:16063 deviceIds:[3] u/pid:10270/24952 type:AAudio state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 sessionId:3393 mutedState:none
        |  AudioPlaybackConfiguration piid:16071 deviceIds:[3] u/pid:10331/25011 type:android.media.AudioTrack state:started attr:AudioAttributes: usage=USAGE_GAME sessionId:3401 mutedState:none
        |  AudioPlaybackConfiguration piid:16080 deviceIds:[3] u/pid:10123/9001 type:android.media.AudioTrack state:started attr:AudioAttributes: usage=USAGE_MEDIA sessionId:3410 mutedState:streamVolume appOps
        |  AudioPlaybackConfiguration piid:16090 deviceIds:[3] u/pid:10124/9002 type:android.media.AudioTrack state:paused attr:AudioAttributes: usage=USAGE_MEDIA sessionId:3411 mutedState:none
        |  AudioPlaybackConfiguration piid:16095 deviceIds:[3] u/pid:10125/9003 type:android.media.AudioTrack state:started attr:AudioAttributes: usage=USAGE_MEDIA sessionId:3412 mutedState:opPlayAudio
        |  AudioPlaybackConfiguration piid:16099 deviceIds:[3] u/pid:1041/900 type:android.media.AudioTrack state:started attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION sessionId:0 mutedState:none
        """.trimMargin()

    @Test fun theEventLogIsNotAPlayerAndEveryMuteReasonIsRead() {
        val ps = PlayAudio.players(dump)!!
        assertEquals(listOf(16063, 16071, 16080, 16090, 16095, 16099), ps.map { it.piid })
        val muted = ps.first { it.piid == 16080 }
        assertEquals(setOf("streamVolume", "appOps"), muted.mutes)
        assertTrue(muted.opMuted) // the op is found after another reason too
        assertFalse(muted.heard)
        assertTrue(ps.first { it.piid == 16095 }.opMuted)
        assertFalse(ps.first { it.piid == 16090 }.heard) // paused
        assertTrue(ps.first { it.piid == 16063 }.heard)
    }

    @Test fun audibleMeansStartedAndNotReachedByTheOp() {
        assertEquals(true, PlayAudio.audible(dump, 10270))
        assertEquals(false, PlayAudio.audible(dump, 10123))
        assertEquals(false, PlayAudio.audible(dump, 10125))
        assertEquals(false, PlayAudio.audible(dump, 10124))
        assertNull(PlayAudio.audible("players:\n AudioPlaybackConfiguration piid:1 u/pid:10270/1 state:started\n", 10270))
        assertNull(PlayAudio.audible(dump, -1))
    }

    @Test fun heardNamesMutedButStillPlayingAndSoundFromAnotherPackage() {
        val byUid = PlayAudio.packagesByUid(
            """
            package:net.quetta.browser uid:10270
            package:cyou.joiplay.joiplay uid:10330
            package:cyou.joiplay.runtime.rpgmaker uid:10331
            package:com.example.muted uid:10123
            """.trimIndent())
        // The browser's op is ignore but its player still sounds; the game runtime is a package of its own (own uid)
        // that muting the launcher app did not reach; uid 1041 is no installed package and is left out.
        val heard = PlayAudio.heard(PlayAudio.players(dump)!!, byUid, setOf("net.quetta.browser", "cyou.joiplay.joiplay"))
        assertEquals(
            listOf(
                PlayAudio.Heard(10270, listOf("net.quetta.browser"), mutedButPlaying = true),
                PlayAudio.Heard(10331, listOf("cyou.joiplay.runtime.rpgmaker"), mutedButPlaying = false),
            ),
            heard)
    }

    @Test fun aMuteTookWhenTheRecordTheSystemGoesBySaysSo() {
        fun took(out: String) = PlayAudio.took(PlayAudio.parse(out))
        assertTrue(took("Uid mode: PLAY_AUDIO: ignore\nPLAY_AUDIO: ignore"))
        assertTrue("only the uid's record kept (#154)", took("Uid mode: PLAY_AUDIO: ignore\nNo operations."))
        assertTrue(took("PLAY_AUDIO: ignore; time=+1m ago"))
        assertFalse("the uid's record wins", took("Uid mode: PLAY_AUDIO: allow\nPLAY_AUDIO: ignore"))
        assertFalse(took("No operations.\nDefault mode: allow"))
    }

    @Test fun aCloneThatCannotBeMutedDoesNotUndoTheApp() {
        val before = VScreenShell.runner
        val asked = ArrayList<String>()
        // Two users have the app; the system refuses to touch the clone's record, or the app's own ([refused]).
        fun mute(refused: Int): VScreenMute.Change {
            asked.clear()
            VScreenShell.runner = { argv, _ ->
                val line = argv.joinToString(" ")
                asked += line
                val clone = "--user 999" in line
                val out = when {
                    line == "pm list users" -> "Users:\n\tUserInfo{0:Owner:c13} running\n\tUserInfo{999:Clone:4001010} running\n"
                    "list packages" in line -> "package:com.example.chat uid:" + if (clone) "99910123" else "10123"
                    " set " in line -> if (clone == (refused == 999)) "SecurityException: not allowed" else ""
                    " get " in line -> if (clone == (refused == 999)) "PLAY_AUDIO: allow" else "Uid mode: PLAY_AUDIO: ignore\nPLAY_AUDIO: ignore"
                    else -> ""
                }
                com.kilon.agentvscreen.host.ShizukuManager.ProcessResult(0, out, "")
            }
            return VScreenMute.mute("com.example.chat")
        }
        try {
            assertTrue("the app itself is quiet", mute(refused = 999).ok)
            assertTrue("the clone was tried", asked.any { "--user 999" in it && " set " in it })
            assertFalse(mute(refused = 0).ok)
            assertFalse("nothing is left half done", asked.any { "--user 999" in it && " set " in it })
        } finally { VScreenShell.runner = before }
    }

    @Test fun aSharedUidListsAllItsPackages() {
        val m = PlayAudio.packagesByUid("package:a.b uid:10500\npackage:c.d uid:10500\npackage:e.f\nnot a line\n")
        assertEquals(mapOf(10500 to listOf("a.b", "c.d")), m)
    }
}
