package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class TogetherPlaybackDriverTest {
    @Test fun youtubeBufferingNeverSendsTheRoomIntoThePauseDeadlock() {
        var room = TogetherState(connected = true, wanted = true)
        val statuses = mutableListOf<Pair<Boolean, Boolean>>()
        val driver = TogetherPlayback({ room }, { 0 }, { ready, buffering -> statuses.add(ready to buffering); true }, { 0 })
        driver.ready = true
        driver.youtube = true
        driver.report()
        driver.buffering = true
        driver.report()
        driver.buffering = false
        driver.report()
        assertEquals(listOf(true to false), statuses)
        driver.youtube = false
        driver.buffering = true
        driver.report()
        assertEquals(true to true, statuses.last())
        room = room.copy(wanted = false)
        driver.report()
        assertEquals(true to false, statuses.last())
    }

    @Test fun aRejectedPlayCommandIsRetriedWithoutReloadingAnAlreadyPlayingVideo() {
        val room = TogetherState(connected = true, timeline = SharedTimeline(0, 0, true))
        var clock = 10000L
        val commands = mutableListOf<Boolean>()
        val driver = TogetherPlayback({ room }, { 0 }, { _, _ -> true }, { clock })
        driver.ready = true
        driver.play = { commands.add(it) }
        driver.apply(room)
        clock += 1200
        driver.apply(room)
        assertEquals(listOf(true), commands)
        clock += 1500
        driver.apply(room)
        assertEquals(listOf(true, true), commands)
        driver.actualPlaying = true
        clock += 5000
        driver.apply(room)
        assertEquals(2, commands.size)
        driver.apply(room.copy(timeline = SharedTimeline(0, 0, false)))
        assertEquals(false, commands.last())
    }

    @Test fun reconnectResendsReadinessAndBufferingIsNotRetriedAsANewPlay() {
        var room = TogetherState(connected = true)
        val statuses = mutableListOf<Pair<Boolean, Boolean>>()
        val driver = TogetherPlayback({ room }, { 0 }, { a, b -> statuses.add(a to b); true }, { 10000 })
        driver.ready = true
        driver.report()
        room = room.copy(connected = false)
        driver.report()
        room = room.copy(connected = true)
        driver.report()
        assertEquals(2, statuses.size)
        assertFalse(retryTogetherPlay(true, false, true, 10000))
    }

    @Test fun aSharedReplaySeeksAnEndedClipEvenBelowTheDriftThreshold() {
        val room = TogetherState(connected = true, timeline = SharedTimeline(0, 0, true))
        val driver = TogetherPlayback({ room }, { 0 }, { _, _ -> true }, { 100 })
        val commands = mutableListOf<String>()
        driver.ready = true
        driver.ended = true
        driver.position = 500
        driver.duration = 500
        driver.seek = { commands += "seek $it" }
        driver.play = { commands += "play $it" }

        driver.apply(room)

        assertEquals(listOf("seek 0", "play true"), commands)
    }

    @Test fun aShortSharedSeekReachesBothPlayersEvenWhileBuffering() {
        val room = TogetherState(connected = true, wanted = true, seekRevision = 0,
            timeline = SharedTimeline(1000, 1000, true))
        val sought = List(2) { mutableListOf<Long>() }
        val players = sought.map { commands ->
            TogetherPlayback({ room }, { 1000 }, { _, _ -> true }, { 1000 }).apply {
                ready = true
                buffering = true
                position = 1000
                seek = { commands.add(it) }
            }
        }
        players.forEach { it.apply(room) }
        val afterSeek = room.copy(seekRevision = 1, timeline = SharedTimeline(1150, 1000, true))
        players.forEach { it.apply(afterSeek); it.apply(afterSeek) }
        assertEquals(listOf(listOf(1150L), listOf(1150L)), sought)
    }

    @Test fun readinessIsResentAfterTransportChangesWithoutAVisibleDisconnect() {
        var room = TogetherState(connected = true, transportEpoch = 1)
        val reports = mutableListOf<Boolean>()
        val driver = TogetherPlayback({ room }, { 0 }, { ready, _ -> reports.add(ready) }, { 0 })
        driver.ready = true
        driver.report()
        room = room.copy(transportEpoch = 2)
        driver.report()
        driver.report()
        assertEquals(listOf(true, true), reports)
    }

    @Test fun legacyRelayPositionJumpSeeksWithoutTreatingClockUpdatesAsSeeks() {
        val timeline = SharedTimeline(2000, 1000, true)
        val room = TogetherState(connected = true, timeline = timeline)
        val positions = mutableListOf<Long>()
        val driver = TogetherPlayback({ room }, { 1100 }, { _, _ -> true }, { 1000 })
        driver.ready = true
        driver.position = 2100
        driver.seek = { positions.add(it) }
        driver.apply(room)
        driver.apply(room.copy(timeline = SharedTimeline(2100, 1100, true)))
        assertTrue(positions.isEmpty())
        driver.apply(room.copy(timeline = SharedTimeline(2250, 1100, true)))
        assertEquals(listOf(2250L), positions)
    }

    @Test fun bothCallParticipantsFollowSharedViewWhileMediaStaysSelected() {
        val media = TogetherMedia("test", "youtube", "aqz-KE-bpKQ", "Video", 4000, false)
        val room = TogetherState(connected = true, media = media, callFullscreen = true, callViewSelected = true)
        for (standalone in listOf(true, false)) {
            assertTrue(room.showFullCall(standalone))
            assertFalse(room.copy(callFullscreen = false).showFullCall(standalone))
        }
        assertTrue(TogetherState().showFullCall(standalone = true))
        assertFalse(TogetherState(callViewSelected = true).showFullCall(standalone = true))
    }
}
