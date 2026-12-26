package app.adto.example

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import app.adto.Adto
import app.adto.AdtoConversion
import app.adto.AdtoLink
import app.adto.AdtoLinkRequest
import app.adto.AdtoUser
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** One screen: a button for each call of the SDK, and below them what came in. */
class MainActivity : Activity() {
    private val app get() = application as SampleApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Where the next view goes. */
    private lateinit var content: LinearLayout
    private var show: () -> Unit = {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = column()
        val calls = content
        val answers = column()
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(scrolling(calls), LinearLayout.LayoutParams(MATCH_PARENT, 0, 3f))
                addView(View(context).apply { setBackgroundColor(Color.LTGRAY) }, MATCH_PARENT, dp(1))
                addView(scrolling(answers), LinearLayout.LayoutParams(MATCH_PARENT, 0, 2f))
            },
        )

        text("AdTo sample", size = 24f)
        text("$packageName · ${BuildConfig.LINK_HOST} · ${BuildConfig.BUILD_TYPE}")
        collectionSwitch()

        title("Customer")
        val customer = field("Customer id", "customer-a")
        buttons(
            "Identify" to { act("Identify") { Adto.identify(AdtoUser.Builder(customer.value).build()) } },
            "Log out" to { act("Log out") { Adto.logout() } },
        )

        title("Events")
        val value = field("Value in EUR", "4.99", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        buttons(
            "Event" to { act("Event sample_event") { Adto.trackEvent("sample_event", mapOf("source" to "sample", "count" to 1)) } },
            "Screen view" to { act("Screen view sample_screen") { Adto.trackScreenView("sample_screen") } },
        )
        buttons(
            "Conversion" to { conversion(value.value) },
            "Send now" to { act("Send now") { Adto.flush() } },
        )

        title("Links")
        val slug = field("Slug (empty: a new one)", "")
        val link = field("Link", "")
        buttons(
            "Create link" to { created(link) { Adto.createLink(sampleLink(slug.value)) } },
            "Referral link" to { created(link) { Adto.createReferralLink(customer.value) } },
        )
        buttons(
            "Copy" to { copy(link.value) },
            "Open" to { open(link.value) },
        )
        buttons(
            "Handle in app" to { answer("Handle in app") { if (Adto.handleUrl(link.value) == null) "not an AdTo link" else "yes" } },
            "Resolve" to { resolve(link.value) },
        )

        title("Ask the SDK")
        buttons(
            "Attribution" to { answer("Attribution") { Adto.getAttributionData() } },
            "Current install" to { answer("Current install") { Adto.currentInstall } },
        )
        buttons(
            "First link" to { answer("First link") { Adto.getInitialLink() } },
            "Diagnostics" to { diagnostics() },
        )

        content = answers
        title("What came in (UTC)")
        val notes = text("", selectable = true)
        show = { notes.text = app.notes.joinToString("\n\n") }
        app.onNote = show
        show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A link that opens the app while it runs. The same one again within 10 seconds counts as one tap.
        Adto.onNewIntent(intent)
    }

    override fun onDestroy() {
        // A new screen can be there already.
        if (app.onNote === show) app.onNote = null
        scope.cancel()
        super.onDestroy()
    }

    // --- the calls ---

    private fun collectionSwitch() {
        @Suppress("UseSwitchCompatOrMaterialCode") // No other library for one switch.
        val switch = Switch(this).apply {
            text = "Collection"
            isEnabled = false
        }
        content.addView(switch, MATCH_PARENT, dp(48))
        if (BuildConfig.ADTO_KEY.isEmpty()) return
        scope.launch {
            var saved = Adto.isEnabled()
            switch.isChecked = saved
            switch.isEnabled = true
            switch.setOnCheckedChangeListener { _, on ->
                if (on == saved) return@setOnCheckedChangeListener
                switch.isEnabled = false
                act("Collection ${if (on) "on" else "off"}") {
                    try {
                        Adto.setEnabled(on)
                    } finally {
                        // What holds now, also when the call failed.
                        saved = Adto.isEnabled()
                        switch.isChecked = saved
                        switch.isEnabled = true
                    }
                }
            }
        }
    }

    private fun conversion(value: String) {
        val revenue = value.toDoubleOrNull() ?: return app.note("The value is not a number")
        // A real app has the id from the store. With it, a purchase that is reported twice counts once.
        val id = "sample-${UUID.randomUUID()}"
        act("Conversion $revenue EUR, $id") {
            Adto.trackConversion(
                AdtoConversion.Builder(revenue).currency("EUR").eventName("sample_purchase").productId("sample").transactionId(id).build(),
            )
        }
    }

    private fun sampleLink(slug: String) = AdtoLinkRequest.Builder(slug.ifEmpty { "sample-${UUID.randomUUID().toString().take(8)}" })
        .androidDeepLinkPath("products/42")
        .iosDeepLinkPath("products/42")
        .metadata(mapOf("product_id" to 42, "color" to "blue", "sizes" to listOf("s", "m")))
        .ogTitle("AdTo sample")
        .campaign("sample")
        .build()

    private fun created(field: EditText, create: suspend () -> AdtoLink) = answer("New link") {
        create().also { field.setText(it.url) }
    }

    private fun resolve(link: String) {
        val address = Uri.parse(link)
        val username = usernameOf(address.host)
        val slug = address.pathSegments.firstOrNull()
        if (username == null || slug == null) return app.note("This is no link: https://<name>.adto.app/<slug>")
        answer("Resolve") { Adto.resolveLink(username, slug) }
    }

    private fun copy(link: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", link))
        app.note("Copied")
    }

    /** As a tap in another app: Android decides who opens it. */
    private fun open(link: String) = act("Open $link") {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun diagnostics() {
        if (BuildConfig.ADTO_KEY.isEmpty()) return app.note("Diagnostics: no SDK key, so the SDK was not started")
        answer("Diagnostics") {
            val found = Adto.diagnostics()
            if (found.isOk) "all right" else (found.startErrors + found.warnings).joinToString("\n") { "- $it" }
        }
    }

    /** For a call without an answer. */
    private fun act(name: String, call: suspend () -> Unit) = answer(name) {
        call()
        "done"
    }

    private fun answer(name: String, call: suspend () -> Any?) {
        scope.launch {
            try {
                val value = call()
                app.note("$name: ${value ?: "nothing"}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.note("$name failed: $e")
            }
        }
    }

    // --- the screen ---

    private val EditText.value get() = text.toString().trim()

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(16))
    }

    private fun scrolling(view: View) = ScrollView(this).apply { addView(view) }

    private fun title(text: String) {
        text(text, size = 18f).setPadding(0, dp(12), 0, dp(4))
    }

    private fun text(text: String, size: Float = 14f, selectable: Boolean = false) = TextView(this).also {
        it.text = text
        it.textSize = size
        it.setTextIsSelectable(selectable)
        content.addView(it, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun field(label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS): EditText {
        val name = text(label, size = 12f)
        return EditText(this).also {
            it.id = View.generateViewId()
            name.labelFor = it.id
            it.inputType = type
            it.setText(value)
            content.addView(it, MATCH_PARENT, dp(48))
        }
    }

    private fun buttons(vararg buttons: Pair<String, () -> Unit>) {
        val row = LinearLayout(this)
        for ((name, action) in buttons) {
            val button = Button(this).apply {
                text = name
                isAllCaps = false
                setOnClickListener { action() }
            }
            row.addView(button, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        content.addView(row, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

private const val LINKS = ".adto.app"

/** The account whose links are on [host]. Null for one that is not AdTo's own: it does not say whose it is. */
internal fun usernameOf(host: String?): String? =
    host?.lowercase()?.takeIf { it.endsWith(LINKS) }?.removeSuffix(LINKS)?.ifEmpty { null }
