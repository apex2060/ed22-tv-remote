package org.ed22.tvremote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AE-21 (Ryan t824u): the child screen's buttons are commands on the TV's Firestore doc, not adb keys. */
class TvDocTest {
    private val path = "share/library/myItems/kiosk_p1_dev1"
    private val now = 1_796_436_000_000L

    /** Same JSON whatever the key order. */
    private fun same(expected: String, actual: JSONObject) = assertEquals(JSONObject(expected).toMap(), actual.toMap())

    private fun ok(json: String) = ChildMode.Answer.Ok(JSONObject(json))

    @Test fun everyButtonIsTheSameCommandTheWebRemoteSends() {
        fun c(k: Key, muted: Boolean? = null) = TvDoc.command(k, muted)!!
        same("""{"type":"key","keys":["DPAD_UP"]}""", c(Key.UP))
        same("""{"type":"key","keys":["DPAD_DOWN"]}""", c(Key.DOWN))
        same("""{"type":"key","keys":["DPAD_LEFT"]}""", c(Key.LEFT))
        same("""{"type":"key","keys":["DPAD_RIGHT"]}""", c(Key.RIGHT))
        same("""{"type":"key","keys":["DPAD_CENTER"]}""", c(Key.OK))
        same("""{"type":"key","keys":["BACK"]}""", c(Key.BACK))
        same("""{"type":"key","keys":["HOME"]}""", c(Key.HOME))
        same("""{"type":"media","action":"toggle"}""", c(Key.PLAY_PAUSE))
        same("""{"type":"volume","delta":1}""", c(Key.VOL_UP))
        same("""{"type":"volume","delta":-1}""", c(Key.VOL_DOWN))
    }

    @Test fun muteSendsTheOppositeOfWhatTheTvSaid() {
        assertEquals(true, TvDoc.command(Key.MUTE, null)!!.getBoolean("mute"))     // not known: mute
        assertEquals(true, TvDoc.command(Key.MUTE, false)!!.getBoolean("mute"))
        assertEquals(false, TvDoc.command(Key.MUTE, true)!!.getBoolean("mute"))
        assertEquals(true, TvDoc.mutedAfter(TvDoc.command(Key.MUTE, false)!!))
        assertEquals(false, TvDoc.mutedAfter(TvDoc.command(Key.MUTE, true)!!))
        assertNull(TvDoc.mutedAfter(TvDoc.command(Key.VOL_UP, null)!!))
        assertNull(TvDoc.mutedAfter(TvDoc.command(Key.UP, null)!!))
    }

    @Test fun aChildGetsNoPowerKeyAndNoStampOfTheirOwn() {
        assertNull(TvDoc.command(Key.POWER, null))
        // every command is only what the TV accepts: id / at / by are Little Explorer's stamp, so none of them is set here
        for (k in Key.values()) TvDoc.command(k, null)?.let { assertTrue(it.keySet().none { f -> f in setOf("id", "at", "by", "studentId", "limitMs", "checkedBy") }) }
    }

    @Test fun requestParams() {
        val cmd = TvDoc.command(Key.UP, null)!!
        val p = TvDoc.sendParams(path, cmd)
        assertEquals(path, p.getString("target")); assertEquals("key", p.getJSONObject("command").getString("type")); assertFalse(p.has("studentId"))
        same("""{"target":"$path","id":"123"}""", TvDoc.resultParams(path, "123"))
        same("""{"target":"$path"}""", TvDoc.statusParams(path))
    }

    @Test fun statusComesFromTheDoc() {
        val s = TvDoc.status(ok("""{"hasStatus":true,"lastSeen":${now - 60_000},"window":{"open":true,"until":null},"keyService":{"paired":true},"muted":true,"volume":35}"""), now)!!
        assertEquals(true, s.online); assertEquals(true, s.windowOpen); assertEquals(true, s.keysSetUp); assertEquals(true, s.muted); assertEquals(35, s.volume)
        assertNull(TvDoc.note(s))
        assertEquals(false, TvDoc.status(ok("""{"hasStatus":true,"lastSeen":${now - 21 * 60_000}}"""), now)!!.online)       // 20 min like /me's dot
        assertEquals(true, TvDoc.status(ok("""{"hasStatus":true,"lastSeen":${now - 20 * 60_000}}"""), now)!!.online)
        val empty = TvDoc.status(ok("""{"hasStatus":false,"stale":false}"""), now)!!
        assertNull(empty.online); assertNull(empty.windowOpen); assertNull(empty.muted); assertNull(TvDoc.note(empty))     // not known: no complaint
        assertNull(TvDoc.status(ok("""{"state":"waiting","why":"","childSession":null}"""), now))                         // a getCommandResult answer
        assertNull(TvDoc.status(ChildMode.Answer.Old, now)); assertNull(TvDoc.status(ChildMode.Answer.Err("offline", ""), now))
    }

    @Test fun whatTheChildIsToldOutsideTheirWindow() {
        assertEquals("The TV isn't open for you right now.", TvDoc.note(TvDoc.status(ok("""{"hasStatus":true,"lastSeen":$now,"window":{"open":false,"until":null},"keyService":{"paired":true}}"""), now)))
        assertEquals("The TV looks off or not connected. Check that the TV is on.", TvDoc.note(TvDoc.status(ok("""{"hasStatus":true,"lastSeen":${now - 3_600_000},"window":{"open":false}}"""), now)))
        assertEquals("The remote isn't set up on this TV yet. Ask a parent.", TvDoc.note(TvDoc.status(ok("""{"hasStatus":true,"lastSeen":$now,"window":{"open":true},"keyService":{"paired":false}}"""), now)))
    }

    @Test fun statusFallsBackToGetCommandResultOnAnOlderLittleExplorer() {
        val asked = ArrayList<String>()
        val old = { type: String, p: JSONObject -> asked += type; if (type == "getTvStatus") ChildMode.Answer.Old else ok("""{"state":"waiting","childSession":{"active":true}}""") }
        val a = TvDoc.statusVia(old, path)
        assertEquals(listOf("getTvStatus", "getCommandResult"), asked); assertTrue(ChildMode.statusOf(a)!!.getBoolean("active"))
        asked.clear()
        val current = { type: String, _: JSONObject -> asked += type; ok("""{"hasStatus":true,"childSession":{"active":false}}""") }
        TvDoc.statusVia(current, path)
        assertEquals(listOf("getTvStatus"), asked)
        val err = { _: String, _: JSONObject -> ChildMode.Answer.Err("offline", "") as ChildMode.Answer }
        assertTrue(TvDoc.statusVia(err, path) is ChildMode.Answer.Err)         // an error is not an old LE: no second call
    }

    @Test fun theSessionStillEndsFromAStatusAnswer() {
        val s = ChildMode.Session(path, null, now)
        val running = ok("""{"hasStatus":true,"childSession":{"active":true,"studentId":"k1","until":null}}""")
        val ended = ok("""{"hasStatus":true,"childSession":{"active":false,"studentId":"k1"}}""")
        assertEquals(s, ChildMode.next(s, running, "k1", now + 60_000))
        assertNull(ChildMode.next(s, ended, "k1", now + ChildMode.GRACE_MS + 1))
    }

    @Test fun answersToAButton() {
        assertEquals("", TvDoc.resultText(JSONObject("""{"state":"ok","why":""}"""), false))
        assertNull(TvDoc.resultText(JSONObject("""{"state":"waiting","why":""}"""), false))
        assertNull(TvDoc.resultText(null, false))
        assertEquals("The TV didn't answer. Is it on?", TvDoc.resultText(JSONObject("""{"state":"waiting"}"""), true))
        assertEquals("The TV didn't answer. Is it on?", TvDoc.resultText(null, true))
        // outside the child's window the TV says this (HOL Kiosk AdbKeys): the child sees a plain line, no adb / USB debugging talk
        assertEquals("The TV isn't open for you right now.", TvDoc.resultText(JSONObject("""{"state":"failed","why":"keys only work while a window is open"}"""), false))
        assertEquals("The TV isn't open for you right now.", TvDoc.resultText(JSONObject("""{"state":"failed","why":"window ended"}"""), false))
        assertEquals("Update the TV app, then try again.", TvDoc.resultText(JSONObject("""{"state":"failed","why":"unknown type media"}"""), false))
        assertEquals("The TV couldn't do that.", TvDoc.resultText(JSONObject("""{"state":"failed","why":""}"""), false))
        assertEquals("The TV couldn't do that (adb is not listening).", TvDoc.resultText(JSONObject("""{"state":"failed","why":"adb is not listening"}"""), false))
    }

    @Test fun sendErrors() {
        assertEquals("The tablet is offline. Connect to Wi-Fi and try again.", TvDoc.sendError(ChildMode.Answer.Err("offline", "")))
        assertEquals("Firestore denied it", TvDoc.sendError(ChildMode.Answer.Err("denied", "Firestore denied it")))
        assertEquals("That TV said no.", TvDoc.sendError(ChildMode.Answer.Err("denied", "")))
        assertEquals("Couldn't send it. Try again.", TvDoc.sendError(ChildMode.Answer.Err("error", "x")))
        assertEquals("Update Little Explorer, then try again.", TvDoc.sendError(ChildMode.Answer.Old))
    }
}
