package org.ed22.tvremote

import java.io.File

/** What the setup needs from adb (the real one is [DadbTv]; tests use a fake). */
interface Tv : AutoCloseable {
    /** Runs a shell command on the TV and returns its output (stdout + stderr). */
    fun shell(command: String): String
    /** Installs (or updates) an APK; returns the raw pm output ("Success" or the reason). */
    fun install(apk: File): String
}

/** What the setup needs from the phone: the download and the APK check. */
interface Phone {
    fun fetchText(url: String): String
    /** Downloads to a file; returns the file's sha256 (lowercase hex). */
    fun download(url: String, to: File): String
    /** Package name and signing certs' SHA-256 (lowercase hex) of an APK file, or null if it isn't a readable APK. */
    fun apkInfo(apk: File): Pair<String, List<String>>?
    /** Stops a download in progress (Cancel). */
    fun abort() {}
}

/** The user pressed Cancel / Back: not an error, nothing to show. */
class Cancelled : Exception("cancelled")

/** One run of the setup that can be cancelled at any moment: [cancel] closes whatever is open so blocked work ends at once. */
class Job {
    @Volatile var cancelled = false
        private set
    private val closers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    fun onCancel(close: () -> Unit) { closers += close; if (cancelled) runCatching(close) }
    fun cancel() { cancelled = true; closers.forEach { runCatching(it) } }
    fun check() { if (cancelled) throw Cancelled() }
}

enum class Step(val label: String) {
    CONNECT("Connect to the TV"),
    CHECK("Check the TV"),
    DOWNLOAD("Download the Ed22 TV app"),
    INSTALL("Install it on the TV"),
    OWNER("Put the Ed22 TV app in charge"),
    KEYS("Turn on the remote filter"),
    START("Start it"),
    REMOTE("Set up the remote"),
}

/**
 * The whole setup, in order. [onStep] is called when a step starts. Throws [Problem] with a plain message when a step fails;
 * running it again is safe (steps already done are skipped).
 */
class Setup(private val tv: () -> Tv, private val phone: Phone, private val manifestUrl: String, private val workDir: File,
            private val remote: (Tv, Job) -> RemoteSetup.Result = { t, j -> RemoteSetup(t, j).run() }) {

    /** How the last step went (it never fails the setup: the TV works without remote buttons, "Set up remote" tries again). */
    @Volatile var remoteResult: RemoteSetup.Result? = null
        private set

    fun run(job: Job = Job(), onStep: (Step) -> Unit) {
        try { steps(job, onStep) } catch (e: Exception) { if (job.cancelled) throw Cancelled() else throw e }
    }

    private fun steps(job: Job, onStep: (Step) -> Unit) {
        job.onCancel { phone.abort() }
        job.check()
        onStep(Step.CONNECT)
        tv().also { t -> job.onCancel { t.close() } }.use { t ->
            t.shell("echo ok").let { if (!it.contains("ok")) throw Problem("The TV answered, but not the way a TV should. Check the address.") }

            job.check()
            onStep(Step.CHECK)
            val owner = Plan.deviceOwner(t.shell("dumpsys device_policy"))
            val alreadyOurs = owner == Plan.TV_PACKAGE
            if (owner != null && !alreadyOurs) throw Problem(Plan.OTHER_OWNER)
            if (!alreadyOurs && Plan.accountCount(t.shell("dumpsys account")) > 0) throw Problem(Plan.HAS_ACCOUNT)
            val installed = Plan.installedVersion(t.shell("dumpsys package ${Plan.TV_PACKAGE}"))

            job.check()
            onStep(Step.DOWNLOAD)
            val manifest = Plan.parseManifest(phone.fetchText(manifestUrl))
            if (installed < manifest.versionCode) {
                workDir.mkdirs()
                val apk = File(workDir, "ed22-tv-${manifest.versionCode}.apk")
                val sha = phone.download(manifest.url, apk)
                val info = phone.apkInfo(apk)
                if (sha != manifest.sha256 || info == null || info.first != Plan.TV_PACKAGE || info.second.isEmpty() ||
                    info.second.any { it != Plan.TV_CERT_SHA256 }) {
                    apk.delete()
                    throw Problem(Plan.BAD_DOWNLOAD)
                }

                job.check()
            onStep(Step.INSTALL)
                val out = t.install(apk)
                apk.delete()
                Plan.installProblem(out)?.let { throw Problem(it) }
            }

            job.check()
            onStep(Step.OWNER)
            if (!alreadyOurs) {
                Plan.deviceOwnerProblem(t.shell("dpm set-device-owner ${Plan.TV_ADMIN}"))?.let { throw Problem(it) }
            }

            job.check()
            onStep(Step.KEYS)
            val merged = Plan.mergeAccessibility(t.shell("settings get secure enabled_accessibility_services"))
            t.shell("settings put secure enabled_accessibility_services $merged")
            t.shell("settings put secure accessibility_enabled 1")

            job.check()
            onStep(Step.START)
            t.shell("am start -n ${Plan.TV_ACTIVITY}")

            job.check()
            onStep(Step.REMOTE)
            remoteResult = remote(t, job)
        }
    }
}
