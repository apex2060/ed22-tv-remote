package org.ed22.tvremote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CA-12 phase 4: the child screen. */
class ChildModeTest {
    private fun tool(left: Any?, allowed: Boolean = true) = JSONObject("""{"toolId":"app:org.ed22.tvremote","studentId":"k1","data":{"tv":{"targets":{
        "kiosk_p_lr":{"path":"share/library/myItems/kiosk_p_lr","title":"Living Room","apps":[{"package":"com.google.android.youtube.tv","label":"YouTube"},{"package":"org.pbskids"}]},
        "kiosk_p_bd":{"path":"share/library/myItems/kiosk_p_bd","title":"Bedroom","apps":[{"package":"com.netflix.ninja","label":"Netflix"}]},
        "kiosk_p_x":{"path":"share/library/myItems/kiosk_p_x","title":"Garage","apps":[]}}}},
        "access":{"allowed":$allowed,"leftMs":${if (left == null) "null" else left}}}""")

    @Test fun answers() {
        assertEquals(ChildMode.Answer.Old, ChildMode.answer(null, null, null, null))                 // LE too old / not there
        assertEquals(ChildMode.Answer.Old, ChildMode.answer(false, "{}", "unknown_type", "x"))
        assertTrue(ChildMode.isParentMode(ChildMode.answer(false, "{}", "no_child", "")))
        assertTrue(ChildMode.isParentMode(ChildMode.Answer.Old))
        assertFalse(ChildMode.isParentMode(ChildMode.answer(false, "{}", "offline", "")))
        assertEquals("k1" to "Ana", ChildMode.child(ChildMode.answer(true, """{"studentId":"k1","name":"Ana"}""", "", "")))
        assertNull(ChildMode.child(ChildMode.answer(true, """{}""", "", "")))
        assertEquals("The tablet is offline. Connect to Wi-Fi and try again.", ChildMode.problem(ChildMode.Answer.Err("offline", "")))
    }

    @Test fun toolViewAndHeader() {
        val v = ChildMode.toolView(tool(2_700_000))
        assertEquals(listOf("Bedroom", "Living Room"), v.targets.map { it.title })                    // a TV with no apps is left out
        assertEquals(listOf("YouTube", "org.pbskids"), v.targets[1].apps.map { it.label })
        assertEquals("Ana · 45 min left", ChildMode.header("Ana", v))
        assertEquals("Ana · no limit", ChildMode.header("Ana", ChildMode.toolView(tool(null))))
        assertEquals("Ana · no TV time left now", ChildMode.header("Ana", ChildMode.toolView(tool(0))))
        assertEquals("Ana · no TV time left now", ChildMode.header("Ana", ChildMode.toolView(tool(600_000, allowed = false))))
        assertEquals("1 h 5 min", ChildMode.duration(3_900_000)); assertEquals("2 h", ChildMode.duration(7_200_000)); assertEquals("1 min", ChildMode.duration(1))
        assertTrue(ChildMode.toolView(JSONObject()).targets.isEmpty())
    }

    @Test fun trackFlag() {
        assertTrue(ChildMode.needsFlag(tool(null)))                                            // not set yet -> write it
        assertTrue(ChildMode.needsFlag(JSONObject("""{"data":{"leTrack":true}}""")))
        assertFalse(ChildMode.needsFlag(JSONObject("""{"data":{"leTrack":false}}""")))   // already set: no write (idempotent)
        val p = ChildMode.flagParams()
        assertEquals("leTrack", p.getString("name")); assertEquals(false, p.getBoolean("value")); assertEquals(2, p.length())
    }

    @Test fun selectedTv() {
        val t = ChildMode.toolView(tool(null)).targets          // Bedroom kiosk_p_bd, Living Room kiosk_p_lr
        fun tv(name: String = "", dev: String = "", doc: String = "") = SavedTv("10.0.0.5", 5555, name, SavedTv.Keys.REMOTE, 0, dev, doc)
        assertEquals(listOf("Living Room"), ChildMode.forSelected(t, tv(name = "Bedroom", doc = "kiosk_p_lr")).map { it.title })   // by id, never by name
        assertEquals(listOf("Bedroom"), ChildMode.forSelected(t, tv(dev = "bd")).map { it.title })                                   // kiosk_<owner>_<deviceId>
        assertEquals(emptyList<String>(), ChildMode.forSelected(t, tv(name = "Living Room", dev = "zz", doc = "kiosk_p_zz")).map { it.title })   // known TV, no apps here
        // fallback only without an identity (older TV app, not reached since)
        assertEquals(listOf("Living Room"), ChildMode.forSelected(t, tv(name = " living room ")).map { it.title })
        assertEquals(2, ChildMode.forSelected(t, tv()).size)
        assertEquals(1, ChildMode.forSelected(t.take(1), tv(name = "x")).size)
        assertEquals(2, ChildMode.forSelected(t, null).size)
    }

    @Test fun send() {
        val t = ChildMode.toolView(tool(null)).targets[1]
        val p = ChildMode.sendParams(t, "com.google.android.youtube.tv", "k1", 2_700_000)
        assertEquals("share/library/myItems/kiosk_p_lr", p.getString("target")); assertEquals("k1", p.getString("studentId"))
        val c = p.getJSONObject("command")
        assertEquals("open", c.getString("type")); assertEquals("com.google.android.youtube.tv", c.getString("package")); assertEquals(2_700_000L, c.getLong("limitMs")); assertEquals("k1", c.getString("studentId"))
        assertTrue(ChildMode.sendParams(t, "a.b", "k1", null).getJSONObject("command").isNull("limitMs"))
        assertEquals("No TV time left now.", ChildMode.sendError(ChildMode.Answer.Err("limit", "")))
        assertEquals("That app is not on this child's list for this TV.", ChildMode.sendError(ChildMode.Answer.Err("denied", "That app is not on this child's list for this TV.")))
    }

    @Test fun results() {
        fun r(state: String, why: String = "") = JSONObject().put("state", state).put("why", why)
        assertEquals("YouTube is open for 45 min.", ChildMode.resultText(r("ok"), "YouTube", 2_700_000, false))
        assertEquals("YouTube is open.", ChildMode.resultText(r("ok"), "YouTube", null, false))
        assertEquals("TV is in use by Ben", ChildMode.resultText(r("failed", "TV is in use by Ben"), "YouTube", null, false))
        assertEquals("Update the TV app, then try again.", ChildMode.resultText(r("failed", "com.google.android.youtube.tv is not in an open window"), "YouTube", null, false))
        assertEquals("YouTube isn't on your list for this TV any more.", ChildMode.resultText(r("failed", "x is not on Ana's list for this TV"), "YouTube", null, false))
        assertEquals("The TV couldn't open YouTube (could not open x).", ChildMode.resultText(r("failed", "could not open x"), "YouTube", null, false))
        assertNull(ChildMode.resultText(r("waiting"), "YouTube", null, false))
        assertEquals("The TV didn't answer. Is it on?", ChildMode.resultText(r("waiting"), "YouTube", null, true))
        assertEquals("The TV didn't answer. Is it on?", ChildMode.resultText(null, "YouTube", null, true))
    }

    // CA-12 (Ryan t517u): the remote keys under the tiles while the child has a session on the TV

    private val path = "share/library/myItems/kiosk_p_lr"
    private fun cs(active: Boolean = true, sid: String = "k1", until: Any? = null) =
        JSONObject("""{"active":$active,"studentId":"$sid","studentName":"Ana","package":"a.b","startedAt":1000,"until":${until ?: "null"}}""")
    private fun ok(cs: JSONObject?) = ChildMode.Answer.Ok(JSONObject().put("state", "waiting").put("why", "").put("childSession", cs ?: JSONObject.NULL))

    @Test fun sessionFromTheTvStatus() {
        assertEquals(ChildMode.Session(path, null, 5_000), ChildMode.fromStatus(cs(), "k1", path, 5_000))              // no limit
        assertEquals(ChildMode.Session(path, 9_000, 5_000), ChildMode.fromStatus(cs(until = 9_000), "k1", path, 5_000))
        assertNull(ChildMode.fromStatus(cs(until = 5_000), "k1", path, 5_000))                                         // time is up
        assertNull(ChildMode.fromStatus(cs(active = false), "k1", path, 5_000))                                        // ended
        assertNull(ChildMode.fromStatus(cs(sid = "k2"), "k1", path, 5_000))                                            // another child's
        assertNull(ChildMode.fromStatus(null, "k1", path, 5_000))                                                      // no session
        assertNull(ChildMode.fromStatus(JSONObject(), "k1", path, 5_000))
        assertEquals(cs().toString(), ChildMode.statusOf(ok(cs()))?.toString()); assertNull(ChildMode.statusOf(ok(null)))
        assertNull(ChildMode.statusOf(ChildMode.Answer.Old))
        val t = ChildMode.toolView(tool(null)).targets
        val a = ChildMode.firstActive(t, { x -> ok(if (x.title == "Living Room") cs() else null) }, "k1", 5_000)
        assertEquals(path, a?.path)
        assertNull(ChildMode.firstActive(t, { ok(cs(sid = "k2")) }, "k1", 5_000))                                      // not this child's: no keys
        assertNull(ChildMode.firstActive(t, { ChildMode.Answer.Old }, "k1", 5_000))                                    // an old LE: tiles only
        assertEquals("0", ChildMode.statusParams(t[1]).getString("id")); assertEquals(path, ChildMode.statusParams(t[1]).getString("target"))
    }

    @Test fun sessionAfterAnOpen() {
        assertEquals(ChildMode.Session(path, 2_705_000, 5_000), ChildMode.opened(path, 2_700_000, 5_000))
        assertEquals(ChildMode.Session(path, null, 5_000), ChildMode.opened(path, null, 5_000))
    }

    @Test fun sessionEndsAndKeysHide() {
        val s = ChildMode.opened(path, 600_000, 0)
        assertEquals(s, ChildMode.next(s, ok(cs(until = 600_000)), "k1", 30_000))                                      // the TV still shows it
        assertEquals(s, ChildMode.next(s, ok(null), "k1", 10_000))                                                     // just opened: the TV may not have written it yet
        assertNull(ChildMode.next(s, ok(null), "k1", ChildMode.GRACE_MS))                                              // the TV shows none -> hide
        assertNull(ChildMode.next(s, ok(cs(active = false)), "k1", 60_000))                                            // ended (child left / time up)
        assertNull(ChildMode.next(s, ok(cs(sid = "k2")), "k1", 60_000))                                                // another child took it
        assertEquals(s, ChildMode.next(s, ChildMode.Answer.Err("offline", ""), "k1", 60_000))                          // no answer: the clock decides
        assertEquals(s, ChildMode.next(s, ChildMode.Answer.Old, "k1", 60_000))
        assertNull(ChildMode.next(s, ChildMode.Answer.Err("offline", ""), "k1", 600_000))                              // time is up
        assertNull(ChildMode.next(s, ok(cs()), "k1", 700_000))
        val free = ChildMode.opened(path, null, 0)
        assertEquals(free, ChildMode.next(free, ok(cs()), "k1", 9_999_999))                                            // no limit: only the TV ends it
        assertNull(ChildMode.next(free, ok(null), "k1", 9_999_999))
    }

    @Test fun playPauseKey() {
        assertEquals(85, Key.PLAY_PAUSE.code)    // KEYCODE_MEDIA_PLAY_PAUSE
    }
}
