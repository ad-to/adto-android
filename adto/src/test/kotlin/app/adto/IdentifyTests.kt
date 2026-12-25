package app.adto

import app.adto.device.StateFile
import app.adto.internal.Json
import app.adto.internal.Wiring
import app.adto.internal.string
import app.adto.testing.Harness
import app.adto.testing.SmallInstall
import app.adto.testing.SmallLinks
import app.adto.testing.sentEvents
import app.adto.testing.storedEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Who the customer is: what `identify` sends and saves, and what a logout and the choice about collection do to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdentifyTests {
    private var h = newHarness()

    private fun newHarness() = Harness(Wiring(install = ::SmallInstall, links = ::SmallLinks))

    private val noChoice = Harness.config().enabled(false).build()
    private val events = "/api/v1/events"

    private fun open(config: AdtoConfig = Harness.config().build()) {
        h.start(config)
        h.starts.open()
        h.settle()
    }

    private fun openAgain(config: AdtoConfig = Harness.config().build()) {
        h.end()
        open(config)
    }

    private fun identify(
        id: String,
        name: String? = null,
        email: String? = null,
        phone: String? = null,
        gender: AdtoGender? = null,
        method: AdtoSignInMethod? = null,
    ) = Adto.identify(AdtoUser.Builder(id).name(name).email(email).phone(phone).gender(gender).signInMethod(method).build())

    private fun logout() = Harness.Answer().also { Adto.logout(it) }

    private fun setEnabled(enabled: Boolean) = h.setEnabled(enabled).also { h.settle() }

    private fun flush() = h.flush().also { h.settle() }

    private fun identifies() = h.sentEvents.filter { it["type"] == "identify" }

    private fun saved() = Json.readObject(h.storage.text(StateFile.SDK_STATE) ?: "{}")!!

    // --- what is sent, and what counts as a repeat ---

    @Test
    fun `the event carries what the app gave, and nothing for the rest`() {
        open()
        identify("cust-1", gender = AdtoGender.FEMALE)
        identify("cust-2", "Ada", "ada@example.com", "+49 30 1", AdtoGender.MALE, AdtoSignInMethod.GOOGLE)
        identify("cust-3")
        flush()
        val always = setOf("type", "client_timestamp", "session_id", "client_event_id")
        assertEquals(
            listOf(
                mapOf("customer_id" to "cust-1", "gender" to "f"),
                mapOf(
                    "customer_id" to "cust-2", "name" to "Ada", "email" to "ada@example.com", "phone" to "+49 30 1",
                    "gender" to "m", "sign_in_method" to "google",
                ),
                mapOf("customer_id" to "cust-3"),
            ),
            identifies().map { it - always },
        )
    }

    @Test
    fun `the event carries every sign-in method by its name on the wire`() {
        open()
        AdtoSignInMethod.entries.forEach { identify("cust-1", method = it) }
        flush()
        assertEquals(
            listOf("email", "google", "apple", "facebook", "github", "phone", "guest", "other"),
            identifies().map { it["sign_in_method"] },
        )
    }

    @Test
    fun `a repeat is skipped, and a change of any value is sent`() {
        open()
        val calls = listOf<() -> Unit>(
            { identify("cust-1") },
            { identify("cust-2") },
            { identify("cust-2", name = "Ada") },
            { identify("cust-2", email = "Ada") },
            { identify("cust-2", phone = "Ada") },
            { identify("cust-2", gender = AdtoGender.FEMALE) },
            { identify("cust-2", gender = AdtoGender.MALE) },
            { identify("cust-2", gender = AdtoGender.MALE, method = AdtoSignInMethod.APPLE) },
            { identify("cust-2", method = AdtoSignInMethod.APPLE) },
            { identify("cust-2", method = AdtoSignInMethod.GOOGLE) },
            { identify("cust-2") },
            { identify("cust-1") },
        )
        for (call in calls) repeat(3) { call() }
        flush()
        assertEquals(calls.size, identifies().size)
        assertEquals(listOf("cust-1", "cust-2"), identifies().map { it["customer_id"] }.distinct())
    }

    @Test
    fun `the values are saved as every AdTo SDK writes them`() {
        open()
        fun savedAs(expected: String, call: () -> Unit) {
            call()
            h.settle()
            assertEquals(expected, saved()["last_identify"])
        }
        savedAs("""["cust-1","Ada",null,null]""") { identify("cust-1", name = "Ada") }
        savedAs("""["cust-1","Ada",null,null,"f"]""") { identify("cust-1", name = "Ada", gender = AdtoGender.FEMALE) }
        savedAs("""["cust-1","Ada",null,null,null,"google"]""") { identify("cust-1", name = "Ada", method = AdtoSignInMethod.GOOGLE) }
        savedAs("""["a/b","Zoë \"Z\"\n","z@example.com","+1","m","phone"]""") {
            identify("a/b", "Zoë \"Z\"\n", "z@example.com", "+1", AdtoGender.MALE, AdtoSignInMethod.PHONE)
        }
    }

    @Test
    fun `what an earlier version saved is still the last one`() {
        for ((key, gender) in listOf("""["cust-1","Ada",null,null]""" to null, """["cust-1","Ada",null,null,"f"]""" to AdtoGender.FEMALE)) {
            h = newHarness()
            h.storage.put(StateFile.SDK_STATE, Json.write(mapOf("customer_id" to "cust-1", "last_identify" to key)))
            open()
            identify("cust-1", name = "Ada", gender = gender)
            flush()
            assertEquals(key, 0, identifies().size)
            identify("cust-1", name = "Ada", gender = gender, method = AdtoSignInMethod.APPLE)
            flush()
            assertEquals("apple", identifies().single()["sign_in_method"])
        }
    }

    @Test
    fun `the last one is known after a new start, until a logout`() {
        open()
        identify("cust-1", gender = AdtoGender.FEMALE)
        flush()
        assertEquals(1, identifies().size)

        openAgain()
        identify("cust-1", gender = AdtoGender.FEMALE)
        flush()
        assertEquals(0, identifies().size)

        logout()
        identify("cust-1", gender = AdtoGender.FEMALE)
        flush()
        assertEquals("f", identifies().single()["gender"])
    }

    @Test
    fun `one that failed to send is sent after a new start, and a repeat is still skipped`() {
        open()
        h.transport.answer(events, 503, "{}")
        identify("cust-1", method = AdtoSignInMethod.PHONE)
        flush()
        val refused = identifies().single()

        h.transport.answer(events, "{}")
        openAgain()
        identify("cust-1", method = AdtoSignInMethod.PHONE)
        flush()
        assertEquals(refused["client_event_id"], identifies().single()["client_event_id"])
        assertEquals("phone", identifies().single()["sign_in_method"])
    }

    @Test
    fun `one that could not be stored is sent when it is repeated`() {
        h.storage.put(StateFile.EVENT_QUEUE, "")
        h.storage.failReads += StateFile.EVENT_QUEUE
        open()
        identify("cust-1", name = "Ada")
        h.settle()
        h.storage.failReads.clear()
        h.starts.comeBack()
        h.settle()
        Adto.trackEvent("x")
        identify("cust-1", name = "Ada")
        flush()
        assertEquals("the customer is known all the same", listOf("cust-1", "cust-1"), h.sentEvents.map { it["customer_id"] })
        assertEquals("Ada", identifies().single()["name"])
    }

    /** The process ends in each write of [call], and [then] runs after a new start with the number of the write. */
    private fun cutEachWrite(count: Int, config: AdtoConfig = Harness.config().build(), before: () -> Unit, call: () -> Unit, then: (Int) -> Unit) {
        for (write in 1..count) {
            h = newHarness()
            open(config)
            before()
            h.settle()
            val done = h.storage.operations
            h.storage.cutOperation = done + write
            call()
            h.settle()
            assertTrue("there is a write $write", h.storage.operations >= done + write)
            openAgain(config)
            then(write)
        }
    }

    @Test
    fun `whenever the process ends in it, no later event names the customer before, and a repeat sends it`() {
        cutEachWrite(3, before = { identify("A") }, call = { identify("B", name = "Ada") }) { write ->
            Adto.trackEvent("later")
            flush()
            // Cut in the first write, the call never happened.
            assertEquals("write $write", if (write == 1) "A" else "B", h.sentEvents.last()["customer_id"])
            identify("B", name = "Ada")
            flush()
            assertTrue("write $write", identifies().count { it["customer_id"] == "B" } in 1..2)
            val before = identifies().size
            identify("B", name = "Ada")
            flush()
            assertEquals("write $write", before, identifies().size)
        }
    }

    @Test
    fun `whenever the process ends in a change of the values, a change back is sent`() {
        cutEachWrite(3, before = { identify("A", name = "old") }, call = { identify("A", name = "new") }) { write ->
            identify("A", name = "old")
            flush()
            assertEquals("write $write", "old", identifies().lastOrNull()?.get("name") ?: "old")
            if (write > 1) assertTrue("write $write", identifies().isNotEmpty())
        }
    }

    // --- before the app has a choice about collection ---

    @Test
    fun `without a choice a repeat waits once, and a change waits too`() {
        open(noChoice)
        repeat(3) { identify("cust-1", name = "Ada", gender = AdtoGender.FEMALE) }
        repeat(2) { identify("cust-1", name = "Ada", gender = AdtoGender.MALE) }
        h.settle()
        assertEquals(listOf("f", "m"), h.storedEvents.map { it["gender"] })
        assertNull("it may never be sent", saved()["last_identify"])
        setEnabled(true)
        assertEquals(listOf("f", "m"), identifies().map { it["gender"] })
    }

    @Test
    fun `without a choice each change of the gender or the method is kept, also a change back`() {
        open(noChoice)
        val (f, m) = AdtoGender.FEMALE to AdtoGender.MALE
        val (google, apple) = AdtoSignInMethod.GOOGLE to AdtoSignInMethod.APPLE
        for ((method, gender) in listOf(google to f, google to f, google to m, apple to m, google to m, null to m, null to m, null to null)) {
            identify("A", method = method, gender = gender)
        }
        setEnabled(true)
        assertEquals(
            listOf("google" to "f", "google" to "m", "apple" to "m", "google" to "m", null to "m", null to null),
            identifies().map { it["sign_in_method"] to it["gender"] },
        )
    }

    @Test
    fun `without a choice a change of any other value is kept too`() {
        open(noChoice)
        repeat(2) { identify("A") }
        repeat(2) { identify("A", name = "x") }
        repeat(2) { identify("A", name = "x", email = "x") }
        repeat(2) { identify("A", name = "x", email = "x", phone = "x") }
        h.settle()
        val given = h.storedEvents.map { event -> listOf("name", "email", "phone").filter { it in event } }
        assertEquals(listOf(emptyList(), listOf("name"), listOf("name", "email"), listOf("name", "email", "phone")), given)
    }

    @Test
    fun `a repeat right after the yes is stored once more, and then skipped`() {
        open(noChoice)
        identify("A")
        h.setEnabled(true)
        repeat(3) { identify("A") }
        h.settle()
        flush()
        assertEquals(2, identifies().size)
    }

    @Test
    fun `one that got too old before the yes is sent again`() {
        // Before the first screen it is still in the queue then, and leaves it unsent.
        for (screen in listOf(true, false)) {
            h = newHarness()
            h.start(noChoice)
            if (screen) h.starts.open()
            identify("A")
            h.advance(8 * 86_400_000L)
            h.setEnabled(true)
            identify("A")
            h.settle()
            if (!screen) {
                assertEquals(2, h.storedEvents.size)
                h.starts.open()
            }
            flush()
            assertEquals("a screen before it: $screen", 1, identifies().size)
        }
    }

    @Test
    fun `without a choice the last customer counts, also when the process ended in the call`() {
        cutEachWrite(2, noChoice, before = { identify("A") }, call = { identify("B") }) { write ->
            identify("A")
            Adto.trackEvent("later")
            h.settle()
            assertEquals("write $write", if (write == 1) listOf("A", "A") else listOf("A", "A", "A"), h.storedEvents.map { it["customer_id"] })
        }
    }

    @Test
    fun `without a choice each customer is kept, also after a change back`() {
        open(noChoice)
        for ((id, gender) in listOf("A" to AdtoGender.FEMALE, "B" to AdtoGender.MALE, "A" to AdtoGender.FEMALE, "A" to AdtoGender.FEMALE)) {
            identify(id, gender = gender)
        }
        Adto.trackEvent("cart")
        setEnabled(true)
        assertEquals(listOf("A" to "f", "B" to "m", "A" to "f", "A" to null), h.sentEvents.map { it["customer_id"] to it["gender"] })
    }

    @Test
    fun `without a choice a repeat is found in the stored events after a new start`() {
        open(noChoice)
        identify("A", method = AdtoSignInMethod.GOOGLE)
        h.settle()
        openAgain(noChoice)
        identify("A", method = AdtoSignInMethod.GOOGLE)
        identify("A", method = AdtoSignInMethod.APPLE)
        assertEquals(emptyList<String>(), h.transport.paths)
        setEnabled(true)
        assertEquals(listOf("google", "apple"), identifies().map { it["sign_in_method"] })
    }

    @Test
    fun `without a choice a logout is not undone by the event that still waits`() {
        open(noChoice)
        identify("A")
        logout()
        Adto.trackEvent("between")
        identify("A")
        Adto.trackEvent("after")
        setEnabled(true)
        assertEquals(listOf("A", null, "A", "A"), h.sentEvents.map { it["customer_id"] })
        assertEquals(2, identifies().size)
    }

    // --- a no, a yes, and a choice that cannot be read ---

    @Test
    fun `a no drops it, and one under a no is not kept for later`() {
        open(noChoice)
        identify("A", gender = AdtoGender.FEMALE)
        setEnabled(false)
        identify("A", gender = AdtoGender.MALE)
        h.settle()
        assertEquals(emptyList<Any>(), h.storedEvents)
        assertEquals(mapOf<String, Any?>("enabled" to false), saved())
        setEnabled(true)
        assertEquals(emptyList<Any>(), h.sentEvents)
        assertNull(h.onLine { it.state.customerId })
    }

    @Test
    fun `after a no and a yes the same values are sent again, over a new start too`() {
        for (newStart in listOf(false, true)) {
            h = newHarness()
            open()
            identify("A", gender = AdtoGender.FEMALE)
            flush()
            // One more is on its way to the line as the no comes.
            identify("A", gender = AdtoGender.MALE)
            setEnabled(false)
            assertEquals(mapOf<String, Any?>("enabled" to false), saved())
            if (newStart) openAgain()
            identify("A", gender = AdtoGender.FEMALE)
            setEnabled(true)
            h.transport.sent.clear()
            identify("A", gender = AdtoGender.FEMALE)
            flush()
            assertEquals("f", identifies().single()["gender"])
        }
    }

    @Test
    fun `a second yes changes nothing`() {
        open()
        setEnabled(true)
        identify("A")
        setEnabled(true)
        identify("A")
        Adto.trackEvent("x")
        flush()
        assertEquals(listOf("identify" to "A", "custom" to "A"), h.sentEvents.map { it["type"] to it["customer_id"] })
    }

    @Test
    fun `while the choice cannot be read it is dropped`() {
        h.storage.put(StateFile.SDK_STATE, "")
        open()
        identify("A", gender = AdtoGender.FEMALE)
        h.settle()
        assertEquals("", h.storage.text(StateFile.SDK_STATE))
        assertNull(h.storage.text(StateFile.EVENT_QUEUE))
        setEnabled(true)
        Adto.trackEvent("x")
        flush()
        assertNull(h.sentEvents.single()["customer_id"])
    }

    // --- logout ---

    @Test
    fun `a logout sends what is queued for the customer, and then nobody is known`() {
        open()
        identify("A", method = AdtoSignInMethod.EMAIL)
        Adto.trackEvent("before")
        val done = logout()
        Adto.trackEvent("after")
        h.settle()
        assertTrue(done.isDone)
        flush()
        assertEquals(listOf("A", "A", null), h.sentEvents.map { it["customer_id"] })
        assertNull(saved()["customer_id"])
        assertNull(saved()["last_identify"])
    }

    @Test
    fun `a sign-in right after a logout stays, though the logout still sends`() {
        open()
        identify("A")
        val answer = h.transport.hold(events)
        val done = logout()
        identify("B")
        Adto.trackEvent("of B")
        h.settle()
        assertFalse(done.isDone)
        answer.release()
        h.settle()
        assertTrue(done.isDone)
        flush()
        assertEquals(listOf("A", "B", "B"), h.sentEvents.map { it["customer_id"] })
        assertEquals("B", saved()["customer_id"])
        openAgain()
        assertEquals("B", h.onLine { it.state.customerId })
    }

    @Test
    fun `a process that ends while the logout sends does not know the customer any more`() {
        open()
        identify("A")
        val answer = h.transport.hold(events)
        logout()
        h.settle()
        h.end()
        answer.release()
        open()
        Adto.trackEvent("x")
        flush()
        assertEquals(listOf("identify" to "A", "custom" to null), h.sentEvents.map { it["type"] to it["customer_id"] })
    }

    @Test
    fun `a logout is not forgotten when the disk fails once`() {
        // Each operation on the disk, from the logout to the next start.
        for (failing in 1..4) {
            h = newHarness()
            open()
            identify("A")
            flush()
            h.storage.failOperation = h.storage.operations + failing
            logout()
            h.settle()
            assertNull(h.onLine { it.state.customerId })
            openAgain()
            assertNull("operation $failing", h.onLine { it.state.customerId })
        }
    }

    @Test
    fun `a logout while the state cannot be read or saved is noted, and the next start knows nobody`() {
        val state = """{"enabled":true,"customer_id":"A","last_identify":"[\"A\",null,null,null]"}"""
        for (unreadable in listOf(true, false)) {
            h = newHarness()
            h.storage.put(StateFile.SDK_STATE, state)
            val fails = if (unreadable) h.storage.failReads else h.storage.failWrites
            fails += StateFile.SDK_STATE
            open()
            val done = logout()
            h.settle()
            assertTrue(done.isDone)
            assertEquals("{}", h.storage.text(StateFile.LOGOUT))
            assertEquals(state, h.storage.text(StateFile.SDK_STATE))
            fails.clear()
            openAgain()
            identify("A")
            flush()
            assertEquals("the same values are sent again", 1, identifies().size)
            assertNull(h.storage.text(StateFile.LOGOUT))
        }
    }

    @Test
    fun `a logout under a no changes nothing and answers`() {
        open()
        setEnabled(false)
        val before = h.storage.operations
        val done = logout()
        h.settle()
        assertTrue(done.isDone)
        assertNull(done.error)
        assertEquals(before, h.storage.operations)
        assertNull(h.storage.text(StateFile.LOGOUT))
    }

    @Test
    fun `an event names the customer of the moment it was reported`() {
        open()
        Adto.trackEvent("nobody")
        identify("A")
        Adto.trackEvent("of A")
        identify("B")
        Adto.trackEvent("of B")
        logout()
        Adto.trackEvent("nobody again")
        flush()
        // The first one was the logout's.
        flush()
        val custom = h.sentEvents.filter { it["type"] == "custom" }
        assertEquals(listOf(null, "A", "B", null), custom.map { it.string("customer_id") })
    }
}
