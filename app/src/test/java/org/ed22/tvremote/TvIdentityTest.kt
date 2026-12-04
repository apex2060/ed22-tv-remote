package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** CA-12 (Ryan t509u): the phone learns which TV record a saved TV is, over adb. */
class TvIdentityTest {
    private fun out(data: String) = "Broadcasting: Intent { cmp=org.ed22.holkiosk/.AdbSetupReceiver (has extras) }\nBroadcast completed: result=1, data=\"$data\"\n"

    @Test fun parse() {
        assertEquals(TvIdentity("c69wbgsc8cjyscrb", "kiosk_8Xo3Vg_x_c69wbgsc8cjyscrb"), TvIdentity.parse(out("device=c69wbgsc8cjyscrb;doc=kiosk_8Xo3Vg_x_c69wbgsc8cjyscrb")))
        assertEquals(TvIdentity("abc", ""), TvIdentity.parse(out("device=abc;doc=")))                                 // not paired yet
        assertNull(TvIdentity.parse("Broadcast completed: result=0, data=\"unknown step\""))                         // older TV app
        assertNull(TvIdentity.parse("Broadcast completed: result=0"))
        assertNull(TvIdentity.parse(out("device=abc;doc=kiosk_p_other")))                                            // doc must be this device's
        assertNull(TvIdentity.parse(out("device=a b;doc=")))
        assertNull(TvIdentity.parse(out("doc=kiosk_p_abc")))
        assertEquals("am broadcast -n org.ed22.holkiosk/.AdbSetupReceiver --es step identity", TvIdentity.COMMAND)
    }

    @Test fun storeAndMigrate() {
        val m = HashMap<String, String>()
        val s = TvStore({ m[it] }, { k, v -> m[k] = v }, { 1000L })
        m["tvs"] = """[{"host":"10.0.0.5","port":5555,"name":"Living Room","keys":"REMOTE","lastSeen":5}]"""   // saved before identities
        assertEquals("", s.active()!!.deviceId)
        s.identify("10.0.0.5", 5555, TvIdentity("dev1", "kiosk_p_dev1"))
        val tv = TvStore({ m[it] }, { k, v -> m[k] = v }).active()!!
        assertEquals("dev1", tv.deviceId); assertEquals("kiosk_p_dev1", tv.docId); assertEquals("Living Room", tv.name); assertEquals(SavedTv.Keys.REMOTE, tv.keys)
        s.identify("10.0.0.5", 5555, TvIdentity("dev1", ""))                       // unpaired answer keeps the known doc for the same device
        assertEquals("kiosk_p_dev1", s.active()!!.docId)
        s.identify("10.0.0.5", 5555, TvIdentity("dev2", ""))                       // another TV at that address now
        assertEquals("dev2", s.active()!!.deviceId); assertEquals("", s.active()!!.docId)
        s.identify("10.0.0.9", 5555, TvIdentity("x", ""))                          // unknown address: ignored
        assertEquals(1, s.all().size)
        s.rename(s.active()!!.id, "Den"); assertEquals("dev2", s.active()!!.deviceId)  // other edits keep it
    }
}
