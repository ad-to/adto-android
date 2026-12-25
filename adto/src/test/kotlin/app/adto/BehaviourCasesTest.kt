package app.adto

import android.app.Activity
import android.content.Intent
import app.adto.device.ReferrerStatus
import app.adto.device.StateFile
import app.adto.device.Store
import app.adto.device.StoreReferrer
import app.adto.internal.IsoTime
import app.adto.internal.Json
import app.adto.internal.LinkPipeline
import app.adto.internal.ReadResult
import app.adto.internal.Storage
import app.adto.internal.TransportFailure
import app.adto.internal.Wiring
import app.adto.internal.asObject
import app.adto.internal.settingsOwner
import app.adto.testing.BehaviourCase
import app.adto.testing.BehaviourFile
import app.adto.testing.BehaviourFormat
import app.adto.testing.BehaviourMatcher
import app.adto.testing.CaseFailure
import app.adto.testing.FakeAppStarts
import app.adto.testing.FakeTransport
import app.adto.testing.Fixtures
import app.adto.testing.FormatError
import app.adto.testing.Harness
import app.adto.testing.JsonObject
import app.adto.testing.SmallInstall
import app.adto.testing.SmallLinkReports
import app.adto.testing.SmallTelemetry
import app.adto.testing.WorkingSlots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What every AdTo SDK must do, as cases that each of them runs against its own
 * code. The README beside the file says where it is from.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BehaviourCasesTest {
    private val file = BehaviourFile(Fixtures.text("behaviour/behaviour-cases.json"))

    private fun ids(text: String) = text.trim().split(Regex("\\s+"))

    /** What has to be built before a case can pass. A case that passes has to leave the list. */
    private val waiting = listOf(
        "the registration of the install and the daily ping" to """
            consent-no-choice consent-no-during-registration consent-no-during-backoff early-slow-settings install-once
            install-offline-retry install-offline-foreground install-refused-keeps-waiting install-retry-after
            install-400-next-launch install-app-closed install-given-up-after-14-days install-13-days-tried-again
            ping-once-a-day ping-not-taken ping-server-day
        """,
        "the registration of the install, and what the stores know about it" to """
            consent-no-and-yes-during-referrer-read referrer-with-the-install referrer-click-beats-none
            referrer-sent-then-click referrer-five-later-reads referrer-late-first-one referrer-after-the-install
            referrer-claim-offline referrer-replayed-registration
        """,
        "the registration of the install, and customers and events" to """
            consent-no-while-batch-waits early-events early-calls-same-turn install-lost-by-server
            event-waits-for-the-install background-first-start background-start-then-closed background-start-installed
        """,
        "customers and events" to """
            consent-no-clears-and-lasts consent-no-not-saved consent-unreadable-yes consent-unreadable-logout
            install-lost-across-a-no identify-repeat identify-gender identify-unknown-method identify-logout
            identify-before-consent identify-logout-not-awaited event-resend event-503-kept-400-dropped event-seven-days
            event-twenty-at-once event-during-a-batch event-no-and-yes-during-a-batch event-amount-not-a-number
            clock-learned clock-refused-batch clock-small-gap
        """,
        "links and their reports" to """
            link-launch-delivered-twice link-waits-for-first-listener link-expires-after-60-seconds link-newest-waits
            link-delivered-in-order link-same-url-again link-slow-details link-parked-before-consent link-inside-the-app
            link-read-by-the-app clock-refused-link
        """,
        "links and their reports, and the registration of the install" to """
            early-link early-initial-link link-does-not-hold-the-start
        """,
        "links and their reports, and customers and events" to """
            consent-no-then-yes event-names-the-last-open
        """,
        "all of these parts" to """
            consent-config-off-then-yes
        """,
    ).flatMap { (needs, cases) -> ids(cases).map { it to needs } }.toMap()

    /** Of those that wait: they pass with [WorkingSlots] in the place of what is not built. */
    private val passWithTestSlots = ids(
        """
            consent-no-clears-and-lasts consent-no-not-saved consent-unreadable-logout early-slow-settings
            early-calls-same-turn install-lost-across-a-no identify-logout identify-logout-not-awaited event-resend
            event-503-kept-400-dropped event-seven-days event-twenty-at-once event-during-a-batch
            event-no-and-yes-during-a-batch event-waits-for-the-install clock-learned clock-refused-batch clock-small-gap
        """,
    )

    /** Of those that wait: they pass when the reports of a link are the smallest ones. */
    private val passWithTestReports = ids(
        """
            link-launch-delivered-twice link-waits-for-first-listener link-expires-after-60-seconds link-newest-waits
            link-delivered-in-order link-same-url-again link-slow-details link-parked-before-consent link-inside-the-app
            link-read-by-the-app clock-refused-link early-link early-initial-link consent-no-then-yes
        """,
    )

    /** What went wrong, or null. */
    private fun run(case: BehaviourCase, wiring: Wiring): String? = try {
        BehaviourRun(file, case, wiring).run()
        null
    } catch (e: CaseFailure) {
        e.message
    }

    @Test
    fun `every case for Android passes, or is known to wait for a part that is not built`() {
        val (mine, others) = file.cases.partition { "android" in it.platforms }
        others.forEach { println("not for Android: ${it.id}") }
        val problems = (waiting.keys - mine.map { it.id }.toSet()).map { "$it: there is no such case" }.toMutableList()
        for (case in mine) {
            val failure = run(case, Wiring())
            val needs = waiting[case.id]
            when {
                needs == null && failure != null -> problems += "${case.id}: $failure"
                needs != null && failure == null -> problems += "${case.id}: passes. Take it off the list of those that wait for $needs"
                needs != null -> println("waits for $needs: ${case.id}")
            }
        }
        println("${mine.size - waiting.size} of ${mine.size} cases pass")
        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun `cases about consent, the queue and the clock pass with the smallest slots`() {
        assertEquals("built by now: take them off", emptySet<String>(), passWithTestSlots.toSet() - waiting.keys)
        val problems = file.cases.filter { it.id in passWithTestSlots }.mapNotNull { case -> run(case, WorkingSlots.wiring)?.let { "${case.id}: $it" } }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun `cases about links pass with the smallest reports`() {
        assertEquals("built by now: take them off", emptySet<String>(), passWithTestReports.toSet() - waiting.keys)
        val wiring = Wiring(install = ::SmallInstall, links = { LinkPipeline(it, SmallLinkReports(it)) }, telemetry = ::SmallTelemetry)
        val problems = file.cases.filter { it.id in passWithTestReports }.mapNotNull { case -> run(case, wiring)?.let { "${case.id}: $it" } }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun `a name that the format does not have is an error`() {
        val text = Fixtures.text("behaviour/behaviour-cases.json")
        for ((good, bad) in listOf(
            "\"launch\": {}" to "\"lunch\": {}",
            "\"format\": 1" to "\"format\": 2",
            "\"\$count\"" to "\"\$counts\"",
            "\"set_enabled\": true" to "\"set_enabled\": \"true\"",
        )) {
            require(good in text)
            assertThrows(good, FormatError::class.java) { BehaviourFile(text.replaceFirst(good, bad)) }
        }
    }
}

/** One case, from an empty phone on. */
private class BehaviourRun(private val file: BehaviourFile, private val case: BehaviourCase, wiring: Wiring) {
    private class Sent(val request: FakeTransport.Sent) {
        val send = "$request"
        val body = request.text.ifEmpty { null }?.let(Json::read)
        val headers = request.request.headers.associate { (name, value) -> name.lowercase() to value }

        /** The SDK sends these when it needs them. They count only where a case lists them. */
        val isBackground get() = send == "GET /api/v1/sdk-config" || send == "POST /api/v1/device-ping" || send.startsWith("GET /api/v1/resolve/")

        override fun toString() = "$send $body"
    }

    /** What the SDK gave, and a case looks at bit by bit. */
    private class Log<T> {
        val unchecked = mutableListOf<T>()
        fun take() = unchecked.toList().also { unchecked.clear() }
    }

    /** A call the app made: its name, whether it must fail, and its error once it has ended. */
    private class Call(val name: String, val fails: Boolean, val ended: () -> Boolean, val error: () -> Throwable?)

    private val h = Harness(wiring)
    private val matcher = BehaviourMatcher()
    private val now get() = h.clock.wallMs()

    private val requests = Log<Sent>()
    private val links = mutableMapOf<String, Log<JsonObject>>()
    private val installs = mutableMapOf<String, Log<JsonObject>>()
    private val returned = mutableMapOf<String, Harness.Call<AdtoLinkClick?>>()
    private val calls = mutableListOf<Call>()

    private val answers = mutableMapOf<String, Any?>()
    private val answered = mutableMapOf<String, Int>()

    private var running = false
    private var screen: Activity? = null
    private var readsBefore = 0

    fun run() {
        // The case's clock starts at noon.
        h.clock.wallShiftMs = 2 * 3_600_000L
        h.device.deviceIdValue = "device-1"
        h.transport.answer = ::answer
        h.disk = object : Storage by h.storage {
            // A file that the SDK writes can be read.
            override fun write(file: StateFile, bytes: ByteArray) {
                h.storage.write(file, bytes)
                h.storage.failReads -= file
            }

            override fun read(file: StateFile): ReadResult = h.storage.read(file)
        }
        case.start["setup"]?.let { writeFiles(file.setups[it].asObject()!!) }
        writeFiles(case.start["files"].asObject().orEmpty())
        setAnswers(case.start["answers"].asObject().orEmpty())
        setReferrers(case.start["referrers"].asObject() ?: file.referrers)
        h.transport.serverAheadMs = (case.start["server_ahead"] as String?)?.let(BehaviourFormat::durationMs) ?: 0
        case.steps.forEachIndexed { i, step ->
            try {
                step(step)
                checkCalls()
            } catch (e: CaseFailure) {
                throw CaseFailure("step ${i + 1} (${BehaviourFormat.nameOf(step)}): ${e.message}")
            }
        }
        checkDeliveries()
        val left = requests.unchecked.filterNot { it.isBackground }
        if (left.isNotEmpty()) throw CaseFailure("sent and not expected: $left")
    }

    // --- the phone and the server ---

    private fun writeFiles(files: JsonObject) {
        for ((name, contents) in files) {
            val file = StateFile.entries.firstOrNull { it.fileName == name } ?: throw FormatError("unknown file $name")
            val special = contents.asObject().orEmpty()
            when {
                "\$write_fails" in special -> if (special["\$write_fails"] == true) h.storage.failWrites += file else h.storage.failWrites -= file
                "\$unreadable" in special -> {
                    h.storage.files.getOrPut(file) { ByteArray(0) }
                    if (special["\$unreadable"] == true) h.storage.failReads += file else h.storage.failReads -= file
                }
                else -> {
                    h.storage.failReads -= file
                    h.storage.put(
                        file,
                        when {
                            "\$text" in special -> special["\$text"] as String
                            // The cases do not say whose settings these are. They are those of the key that the case uses.
                            file == StateFile.SERVER_CONFIG && special["config"] != null -> Json.write(mapOf("owner" to settingsOwner(config(true))) + startValue(contents).asObject()!!)
                            contents is List<*> -> contents.joinToString("") { Json.write(startValue(it)) + "\n" }
                            else -> Json.write(startValue(contents))
                        },
                    )
                }
            }
        }
    }

    private fun startValue(value: Any?): Any? {
        if (value is List<*>) return value.map(::startValue)
        val fields = value.asObject() ?: return value
        fields["\$time"]?.let { return IsoTime.write(now + BehaviourFormat.durationMs(it as String)) }
        fields["\$day"]?.let { return BehaviourMatcher.day(now + BehaviourFormat.durationMs(it as String)) }
        return fields.mapValues { startValue(it.value) }
    }

    private fun setAnswers(changes: JsonObject) {
        for ((path, answer) in changes) {
            answered -= path
            if (answer == null) answers -= path else answers[path] = answer
        }
    }

    private fun setReferrers(referrers: JsonObject) {
        h.device.delays["storeReferrers"] = BehaviourFormat.durationMs(referrers["delay"] as String? ?: "0s")
        h.device.referrers.clear()
        for ((name, value) in referrers["stores"].asObject()!!) {
            val answer = value.asObject()!!
            h.device.referrers[Store.entries.first { it.wireName == name }] = StoreReferrer(
                status = ReferrerStatus.entries.firstOrNull { it.wireName == answer["status"] } ?: throw FormatError("unknown status ${answer["status"]}"),
                referrer = answer["referrer"] as String?,
                installBeginTime = (answer["install_begin_ts"] as Long?)?.times(1000),
                isInstaller = answer["installer"] == true,
                attempts = 1,
                waitMs = 5,
            )
        }
    }

    private fun isPath(pattern: String, path: String): Boolean {
        val parts = path.split('/')
        val wanted = pattern.split('/')
        return parts.size == wanted.size && wanted.indices.all { wanted[it] == "*" || wanted[it] == parts[it] }
    }

    /** The case's answer, else the file's: the exact path, then a pattern, then `*`. */
    private fun answerFor(path: String): JsonObject {
        for (table in listOf(answers, file.answers)) {
            val key = if (path in table) path else table.keys.firstOrNull { it != "*" && isPath(it, path) } ?: "*"
            val entry = table[key] ?: continue
            if (entry !is List<*>) return entry.asObject()!!
            val number = answered.getOrDefault(key, 0)
            answered[key] = number + 1
            return entry[number.coerceAtMost(entry.size - 1)].asObject()!!
        }
        throw FormatError("no answer for $path")
    }

    private fun answer(sent: FakeTransport.Sent): FakeTransport.Answer {
        requests.unchecked += Sent(sent)
        val answer = answerFor(sent.path)
        val delay = BehaviourFormat.durationMs(answer["delay"] as String? ?: "0s")
        if (answer["offline"] == true) return FakeTransport.Answer(0, "", delayMs = delay, failure = TransportFailure.CONNECTION)
        val headers = answer["headers"].asObject().orEmpty().mapValues { it.value as String }
        if (answer["checks_clock"] == true) {
            val signedAt = sent.header("x-adto-timestamp")!!.toLong() * 1000
            if (kotlin.math.abs(now + h.transport.serverAheadMs!! - signedAt) > 30 * 60_000) {
                return FakeTransport.Answer(401, """{"error":{"code":"stale_timestamp","message":"The clock is off"}}""", headers, delayMs = delay)
            }
        }
        // One that names no body has the file's own for that path.
        val source = if ("wire" in answer || "body" in answer) answer else file.answers.entries.first { it.key == "*" || isPath(it.key, sent.path) }.value.asObject()!!
        val body = (source["wire"] as String?)?.let(Fixtures::wire) ?: Json.write(source["body"])
        return FakeTransport.Answer((answer["status"] as Long? ?: 200).toInt(), body, headers, delayMs = delay)
    }

    private fun config(enabled: Boolean) = AdtoConfig.Builder(file.config["api_key"] as String)
        .baseUrl(file.config["base_url"] as String)
        .linkRootDomain(file.config["link_root_domain"] as String)
        .enabled(enabled)
        .build()

    // --- steps ---

    private fun step(step: JsonObject) {
        val name = BehaviourFormat.nameOf(step)
        val value = step[name]
        when (name) {
            "close" -> {
                checkDeliveries()
                h.end()
                running = false
                screen = null
                listOf(calls, returned.values).forEach { it.clear() }
                links.clear()
                installs.clear()
            }
            "background" -> h.starts.stopped()
            "foreground" -> screen?.let(h.starts::started) ?: open(null)
            "listen" -> for ((what, listener) in value.asObject()!!) listen(what, listener as String)
            "wait" -> h.advance(BehaviourFormat.durationMs(value as String))
            "answers" -> setAnswers(value.asObject()!!)
            "referrers" -> setReferrers(value.asObject()!!)
            "files" -> writeFiles(value.asObject()!!)
            "expect" -> return expect(value.asObject()!!)
            "together" -> {
                val parts = (value as List<*>).map { it.asObject()!! }
                parts.forEach(::call)
                parts.first()["launch"]?.let { firstScreen(it.asObject()!!) }
            }
            else -> {
                call(step)
                if (name == "launch") firstScreen(value.asObject()!!)
            }
        }
        h.settle()
    }

    private fun open(intent: Intent?) {
        screen = h.starts.activityCreated(intent ?: Intent(Intent.ACTION_MAIN)).also(h.starts::started)
    }

    private fun firstScreen(launch: JsonObject) {
        if (launch["background"] == true || launch["process"] != null) return
        val intent = (launch["link"] as String?)?.let(FakeAppStarts::link)
        if (launch["from_recents"] == true) intent!!.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        open(intent)
        if (launch["link_twice"] == true) Adto.onNewIntent(intent)
    }

    private fun answerCall(name: String, fails: Boolean, answer: Harness.Answer) {
        calls += Call(name, fails, { answer.isDone }, { answer.error })
    }

    private fun call(step: JsonObject) {
        val name = BehaviourFormat.nameOf(step)
        val value = step[name]
        val fields = value.asObject().orEmpty()
        val fails = step["fails"] == true
        fun text(key: String) = fields[key] as String?
        when (name) {
            "launch" -> {
                if (running) throw FormatError("launch: the app is already running")
                running = true
                readsBefore = h.device.reads.count { it == "storeReferrers" }
                h.device.mainProcess = fields["process"] == null
                h.start(config(enabled = fields["config"].asObject()?.get("enabled") != false))
                // The start throws nothing: what went wrong is told when asked.
                val report = h.call { Adto.diagnostics().startErrors }
                val expectsError = fails || fields["process"] != null
                calls += Call(name, expectsError, { report.isDone }) { if (report.isDone && report.result.isNotEmpty()) CaseFailure("${report.result}") else null }
            }
            "link" -> Adto.onNewIntent(FakeAppStarts.link(value as String))
            "handle_url" -> text("url")!!.let { url -> returned[text("as")!!] = h.call { Adto.handleUrl(url) } }
            "initial_link" -> returned[text("as")!!] = h.call { Adto.getInitialLink() }
            "set_enabled" -> answerCall(name, fails, h.setEnabled(value as Boolean))
            "logout" -> answerCall(name, fails, Harness.Answer().also { Adto.logout(it) })
            "flush" -> answerCall(name, fails, h.flush())
            "identify" -> Adto.identify(
                AdtoUser.Builder(text("customer_id")!!).name(text("name")).email(text("email")).phone(text("phone"))
                    .gender(text("gender")?.let { AdtoGender.valueOf(it.uppercase()) })
                    // A method that this SDK has no name for is one the app does not know.
                    .signInMethod(text("sign_in_method")?.let { method -> AdtoSignInMethod.entries.firstOrNull { it.wireName == method } })
                    .build(),
            )
            "track_event" -> repeat((fields["times"] as Long? ?: 1).toInt()) { Adto.trackEvent(text("name")!!, fields["data"].asObject()) }
            "track_conversion" -> Adto.trackConversion(
                AdtoConversion.Builder((fields["revenue"] as? Number)?.toDouble() ?: Double.NaN)
                    .currency(text("currency")).eventName(text("event_name")).transactionId(text("transaction_id"))
                    .store(text("store")?.let { wire -> AdtoStore.entries.first { it.wireName == wire } })
                    .transactionType(AdtoTransactionType.entries.first { it.wireName == (text("transaction_type") ?: "purchase") })
                    .build(),
            )
            else -> throw FormatError("unknown step \"$name\"")
        }
    }

    private fun listen(what: String, name: String) {
        if (name in links || name in installs) throw FormatError("listen: \"$name\" is already listening")
        if (what == "links") {
            val log = Log<JsonObject>().also { links[name] = it }
            Adto.addLinkClickListener { log.unchecked += it.asJson() }
        } else {
            val log = Log<JsonObject>().also { installs[name] = it }
            Adto.addInstallListener { log.unchecked += mapOf("matched" to it.matched, "install_id" to it.installId, "claim" to it.claim) }
        }
    }

    private fun AdtoLinkClick.asJson(): JsonObject =
        mapOf("url" to originalUrl, "slug" to slug, "username" to username, "in_app" to inApp, "resolved" to (linkResolution != null))

    // --- checks ---

    private fun expect(expected: JsonObject) {
        for ((what, value) in expected) {
            val fields = value.asObject().orEmpty()
            when (what) {
                "requests", "all_requests" -> expectRequests((value as List<*>).map { it.asObject()!! }, all = what == "all_requests")
                "links", "installs" -> for ((name, list) in fields) {
                    val log = (if (what == "links") links else installs)[name] ?: throw FormatError("nobody listens as \"$name\"")
                    matcher.check(list, log.take(), now, "$what.$name")
                }
                "returned" -> for ((name, click) in fields) {
                    val call = returned[name]?.takeIf { it.isDone } ?: throw CaseFailure("returned.$name: the call has not returned")
                    matcher.check(click, call.result?.asJson(), now, "returned.$name")
                }
                "enabled" -> matcher.check(value, h.now { Adto.isEnabled() }, now, what)
                "files" -> for ((name, contents) in fields) expectFile(name, contents)
                "referrer_reads" -> matcher.check(value, h.device.reads.count { it == "storeReferrers" } - readsBefore, now, what)
            }
        }
    }

    private fun expectRequests(expected: List<JsonObject>, all: Boolean) {
        val listed = expected.map { it["send"] as String }.toSet()
        val sent = requests.take().filter { all || !it.isBackground || it.send in listed }
        for (send in listed + sent.map { it.send }) {
            val want = expected.filter { it["send"] == send }
            val got = sent.filter { it.send == send }
            if (want.size != got.size) throw CaseFailure("$send: ${got.size} sent, expected ${want.size}: $got")
            got.forEachIndexed { i, request ->
                val at = if (got.size == 1) send else "$send no. ${i + 1}"
                want[i]["body"]?.let { matcher.check(it, request.body, request.request.atMs, "$at body") }
                want[i]["headers"]?.let { matcher.check(it, request.headers, request.request.atMs, "$at headers") }
            }
        }
    }

    private fun expectFile(name: String, expected: Any?) {
        val text = h.storage.text(StateFile.entries.firstOrNull { it.fileName == name } ?: throw FormatError("unknown file $name"))
        val special = expected.asObject().orEmpty()
        when {
            "\$absent" in special -> if (text != null) throw CaseFailure("$name is there: $text")
            "\$text" in special -> matcher.check(special["\$text"], text, now, name)
            expected is List<*> -> matcher.check(expected, text.orEmpty().lines().filter { it.isNotEmpty() }.map(Json::read), now, name)
            text == null -> throw CaseFailure("$name is not there")
            else -> matcher.check(expected, Json.readObject(text) ?: throw CaseFailure("$name is not JSON: $text"), now, name)
        }
    }

    /** A call that failed though the case does not say so, or did not though it does. */
    private fun checkCalls() {
        for (call in calls) {
            val error = call.error()
            if (!call.fails && error != null) throw CaseFailure("${call.name} failed: ${error.message}")
            if (call.fails && error == null) throw CaseFailure("${call.name} did not fail")
        }
        calls.removeAll { it.ended() }
    }

    private fun checkDeliveries() {
        for ((name, log) in links + installs) {
            if (log.unchecked.isNotEmpty()) throw CaseFailure("delivered to \"$name\" and not expected: ${log.unchecked}")
        }
    }
}
