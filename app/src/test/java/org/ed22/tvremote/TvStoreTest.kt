package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The saved TV list: migration of the one old TV, found / worked / rename / forget, switching. */
class TvStoreTest {
    private val mem = HashMap<String, String>()
    private var t = 1_000_000L
    private fun store() = TvStore({ mem[it] }, { k, v -> mem[k] = v }, { t })

    @Test fun nothingSavedMeansNoTv() {
        assertEquals(emptyList<SavedTv>(), store().all()); assertNull(store().active())
    }

    @Test fun oldSingleTvBecomesTheFirstEntry() {
        mem["last"] = "192.168.1.54"
        val s = store()
        val l = s.all()
        assertEquals(1, l.size)
        assertEquals("192.168.1.54", l[0].host); assertEquals(5555, l[0].port); assertEquals(SavedTv.Keys.ALLOWED, l[0].keys)
        assertEquals("192.168.1.54", s.active()?.host)
        assertEquals("192.168.1.54", mem["last"])                  // still there for the Setup box
        assertEquals(l, store().all())                              // stable: read again from the new list
    }

    @Test fun oldTvWithAPortKeepsIt() {
        mem["last"] = "10.0.0.7:5556"
        assertEquals(5556, store().active()?.port); assertEquals("10.0.0.7:5556", mem["last"])
    }

    @Test fun junkInLastIsNotATv() { mem["last"] = "not an ip"; assertEquals(emptyList<SavedTv>(), store().all()) }

    @Test fun setupAddsAndActivates() {
        val s = store()
        s.worked("192.168.1.54", 5555, SavedTv.Keys.REMOTE, makeActive = true)
        t += 5000
        s.worked("192.168.1.60", 5555, SavedTv.Keys.ALLOWED, makeActive = true)
        assertEquals(listOf("192.168.1.54:5555", "192.168.1.60:5555"), s.all().map { it.id })
        assertEquals("192.168.1.60", s.active()?.host); assertEquals("192.168.1.60", mem["last"])
        s.select("192.168.1.54:5555")
        assertEquals("192.168.1.54", s.active()?.host); assertEquals("192.168.1.54", mem["last"])
    }

    @Test fun selectingAnUnknownTvChangesNothing() {
        val s = store(); s.worked("192.168.1.54", 5555, SavedTv.Keys.ALLOWED, true)
        s.select("1.2.3.4:5555"); assertEquals("192.168.1.54", s.active()?.host)
    }

    @Test fun foundTvsAreRememberedButDoNotTakeOver() {
        val s = store()
        s.worked("192.168.1.54", 5555, SavedTv.Keys.ALLOWED, makeActive = true)
        s.found("192.168.1.99", 5555)
        assertEquals(2, s.all().size)
        assertEquals("192.168.1.54", s.active()?.host)
        assertEquals(SavedTv.Keys.FOUND, s.all()[1].keys)
        s.found("192.168.1.99", 5555); assertEquals(2, s.all().size)    // no duplicate
    }

    @Test fun firstFoundTvBecomesActiveWhenThereIsNone() {
        val s = store(); s.found("192.168.1.99", 5555); assertEquals("192.168.1.99", s.active()?.host)
    }

    @Test fun keyStateNeverGoesDownAndSeenMovesUp() {
        val s = store()
        s.worked("192.168.1.54", 5555, SavedTv.Keys.REMOTE, true)
        t += 60_000; s.worked("192.168.1.54", 5555, SavedTv.Keys.ALLOWED)      // a plain key press
        assertEquals(SavedTv.Keys.REMOTE, s.all()[0].keys); assertEquals(t, s.all()[0].lastSeen)
        t += 60_000; s.found("192.168.1.54", 5555)
        assertEquals(SavedTv.Keys.REMOTE, s.all()[0].keys); assertEquals(t, s.all()[0].lastSeen)
    }

    @Test fun renameAndBlankGoesBack() {
        val s = store(); s.worked("192.168.1.54", 5555, SavedTv.Keys.ALLOWED, true)
        val id = "192.168.1.54:5555"
        s.rename(id, "  Living room  "); assertEquals("Living room", s.all()[0].label)
        s.rename(id, "   "); assertEquals("TV at 192.168.1.54", s.all()[0].label)
        s.rename(id, "x".repeat(100)); assertEquals(TvStore.MAX_NAME, s.all()[0].name.length)
        assertEquals(id, s.active()?.id)
    }

    @Test fun forgetMovesActiveToTheFirstLeft() {
        val s = store()
        s.worked("192.168.1.54", 5555, SavedTv.Keys.ALLOWED, true)
        s.worked("192.168.1.60", 5555, SavedTv.Keys.ALLOWED, true)
        s.forget("192.168.1.60:5555")
        assertEquals("192.168.1.54", s.active()?.host); assertEquals("192.168.1.54", mem["last"])
        s.forget("192.168.1.54:5555")
        assertNull(s.active()); assertEquals("", mem["last"]); assertEquals(emptyList<SavedTv>(), store().all())
    }

    @Test fun forgettingAllDoesNotBringTheOldTvBack() {
        mem["last"] = "192.168.1.54"
        val s = store(); s.all(); s.forget("192.168.1.54:5555")
        assertEquals(emptyList<SavedTv>(), store().all())
    }

    @Test fun forgettingANonActiveTvKeepsActive() {
        val s = store()
        s.worked("192.168.1.54", 5555, SavedTv.Keys.ALLOWED, true)
        s.found("192.168.1.99", 5555)
        s.forget("192.168.1.99:5555"); assertEquals("192.168.1.54", s.active()?.host)
    }

    @Test fun describe() {
        val tv = SavedTv("192.168.1.54", 5555, "", SavedTv.Keys.REMOTE, 1_000_000L)
        assertEquals("Remote on · seen 5 min ago", TvStore.describe(tv, 1_000_000L + 5 * 60_000))
        assertEquals("Found, not set up yet", TvStore.describe(tv.copy(keys = SavedTv.Keys.FOUND, lastSeen = 0), 9))
        assertEquals("seen just now", TvStore.ago(10_000)); assertEquals("seen 3 h ago", TvStore.ago(3 * 3_600_000L)); assertEquals("seen 3 days ago", TvStore.ago(3 * 86_400_000L))
    }
}
