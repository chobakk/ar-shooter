package com.arshooter.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Talks to the real online service (runs in CI, which has internet). Skipped until Online.DB is set. */
class OnlineLiveTest {
    @Test fun presenceInviteAndRelayRoundTrip() {
        assumeTrue(Online.ready)
        val a = "t" + Online.newId(); val b = "t" + Online.newId()
        val lat = 10.123456; val lon = 20.654321
        val bucket = Online.publish(a, "Tester", 3, lat, lon, null)
        try {
            val seen = Online.nearby(b, lat + 0.003, lon)
            val me = seen.first { it.id == a }
            assertEquals("Tester", me.name)
            assertEquals(Presence.blur(lat), me.lat, 1e-9)                       // only the blurred spot is stored
        } finally { Online.unpublish(a, bucket) }

        val room = Online.newId()
        Online.invite(b, a, "Tester", 3, room, Mode.ZOMBIES, lat, lon)
        val inv = Online.takeInvites(b).single()
        assertEquals(room, inv.room); assertEquals(Mode.ZOMBIES, inv.mode)
        assertTrue(Online.takeInvites(b).isEmpty())                              // taken once

        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        val host = Relay(room, Net.HOST_KEY) { from, line -> got.add("$from:$line") }
        val client = Relay(room, b) { from, line -> got.add("$from:$line") }
        Thread.sleep(1500)
        client.post(Net.HOST_KEY, "J")
        assertEquals("$b:J", got.poll(10, java.util.concurrent.TimeUnit.SECONDS))
        host.post(b, "I 1 0"); host.post(b, "E 1,0,0,0")
        assertEquals("host:I 1 0", got.poll(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("host:E 1,0,0,0", got.poll(10, java.util.concurrent.TimeUnit.SECONDS))
        host.closeRoom(); host.stop(); client.stop()
    }
}
