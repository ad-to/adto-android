package app.adto.internal

import app.adto.AdtoConversion
import app.adto.AdtoUser
import java.util.UUID

/** What makes an `identify` event the same as another one. */
private val IDENTITY = listOf("customer_id", "name", "email", "phone", "gender", "sign_in_method")

/**
 * Customers and events. An event is complete when it is stored: it names the
 * customer, the last link and the session of the moment the app reported it,
 * whenever it is sent. Under a no the queue and the state take nothing.
 */
internal class Telemetry(private val core: Core) : TelemetrySlot {
    private val state = core.state
    private val log = core.parts.log
    private val sender = EventSender(core)

    /** One for each process. */
    private val sessionId = UUID.randomUUID().toString()

    /** The next screen names it as the one before. */
    private var lastScreen: String? = null

    override fun collectionOff() {
        lastScreen = null
    }

    override fun identify(user: AdtoUser) {
        val gender = user.gender?.wireName
        val method = user.signInMethod?.wireName
        val event = given(
            "type" to "identify",
            "customer_id" to user.customerId,
            "name" to user.name,
            "email" to user.email,
            "phone" to user.phone,
            "gender" to gender,
            "sign_in_method" to method,
        )
        // As every AdTo SDK writes it, so that an app that moves from one to another sends nothing again. What came
        // later is left out when it is not given, but with a method the gender keeps its place.
        val key = Json.write(
            buildList {
                add(user.customerId)
                add(user.name)
                add(user.email)
                add(user.phone)
                if (gender != null || method != null) add(gender)
                if (method != null) add(method)
            },
        )
        if (key == state.lastIdentify) return
        // Without a choice about collection the event may expire before it is ever sent, so no key is saved. A repeat is
        // left out then while the event waits for the choice, but not after a logout. After a yes it is stored once more:
        // the one that waits may be too old to be sent.
        val waits = !core.enabled && state.customerId == user.customerId && isLastQueued(event)
        // Three steps, as the process may end between any two. The customer comes first, so that no later event names the
        // one before, and without a key. The event comes before its key: it is sent twice then, and not never.
        if (state.customerId != user.customerId || state.lastIdentify != null) state.setCustomer(user.customerId, identifyKey = null)
        if (!waits) add(event)
        if (core.enabled && isLastQueued(event)) state.setCustomer(user.customerId, identifyKey = key)
    }

    private fun isLastQueued(identify: Map<String, Any?>): Boolean {
        val last = core.events.last("identify") ?: return false
        return IDENTITY.all { last[it] == identify[it] }
    }

    override fun trackEvent(name: String, data: Map<String, Any?>?) =
        add(given("type" to "custom", "event_name" to name, "metadata" to data))

    override fun trackConversion(conversion: AdtoConversion) {
        // A price that could not be read. Zero would be a wrong amount.
        if (!conversion.revenue.isFinite()) return log.debug { "A conversion is dropped: its revenue is not a number" }
        val type = conversion.transactionType
        add(
            given(
                "type" to "conversion",
                "event_name" to (conversion.eventName ?: type.wireName),
                "revenue" to conversion.revenue,
                "currency" to conversion.currency,
                "product_id" to conversion.productId,
                "transaction_id" to conversion.transactionId,
                "original_transaction_id" to conversion.originalTransactionId,
                "store" to conversion.store?.wireName,
                "purchase_type" to conversion.purchaseType?.wireName,
                "quantity" to conversion.quantity,
                "transaction_type" to type.wireName,
                "metadata" to conversion.metadata,
            ),
        )
    }

    override fun trackScreenView(name: String, params: Map<String, Any?>?) {
        if (core.denied) return
        val screen = screenName(name)
        if (screen.isEmpty()) return log.debug { "A screen view is dropped: it has no name" }
        val metadata = given("previous_screen" to lastScreen, "params" to params)
        lastScreen = screen
        add(given("type" to "screen_view", "event_name" to screen, "metadata" to metadata.ifEmpty { null }))
    }

    /** [event] with everything that holds at this moment. */
    private fun add(event: Map<String, Any?>) {
        if (event["metadata"] === TOO_MUCH_DATA) return log.debug { "An event is dropped: its data takes too long to read" }
        val open = state.lastOpen
        core.events.add(
            given("customer_id" to state.customerId) + event + given(
                "client_timestamp" to IsoTime.write(core.parts.clock.wallMs()),
                EVENT_CLOCK_GAP to core.serverClock.gapToRecordMs(),
                "open_slug" to open?.slug,
                "open_click_id" to open?.clickId,
                "open_at" to open?.let { IsoTime.write(it.openedAtMs) },
                OPEN_CLOCK_GAP to open?.clockGapMs,
                "session_id" to sessionId,
            ),
        )
    }

    /** The customer is forgotten at once. What is sent then still names them: each event has its own customer. */
    override fun logout(reply: Reply<Unit>) {
        // The first screen of the next customer does not name it.
        lastScreen = null
        if (state.unreadable) state.noteLogout() else state.setCustomer(null, identifyKey = null)
        flush(reply)
    }

    override fun flush(reply: Reply<Unit>) = core.events.flush { reply.success(Unit) }

    override suspend fun sendBatch(batch: List<Map<String, Any?>>, generation: Int): BatchOutcome = sender.send(batch, generation)
}

/** The fields that have a value. */
private fun given(vararg fields: Pair<String, Any?>): Map<String, Any?> = fields.filter { it.second != null }.toMap()
