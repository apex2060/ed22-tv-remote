package org.ed22.tvremote

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** AE-24 emulator run (skipped unless TVR_EMU=host:port of a Google TV emulator's adb, e.g. localhost:5573). */
class RemoteSetupEmuTest {
    @Test fun againstEmulator() {
        val emu = System.getenv("TVR_EMU")
        assumeTrue(emu != null)
        val (h, p) = emu!!.split(':')
        val mode = System.getenv("TVR_MODE") ?: "service"
        DadbTv(h, p.toInt(), File(System.getenv("TVR_KEYDIR")!!)).use { t ->
            val t0 = System.currentTimeMillis()
            val r = RemoteSetup(t, Job(), useService = mode == "service").run()
            println("TVR_RESULT mode=$mode result=$r wall=${System.currentTimeMillis() - t0}ms")
            File(System.getenv("TVR_OUT") ?: "/tmp/tvr-result.txt").appendText("mode=$mode result=$r wall=${System.currentTimeMillis() - t0}ms\n")
        }
    }
}
