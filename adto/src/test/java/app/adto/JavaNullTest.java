package app.adto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import app.adto.internal.Wiring;
import app.adto.testing.Harness;
import app.adto.testing.RecordingSlots;
import app.adto.testing.SentEventsKt;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * An app in Java that gives null wherever it can: nothing throws, nobody is signed out, and the
 * calls after it still work. {@link JavaApiCoverageTest} fails when a call is missing here.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class JavaNullTest {
    private final Harness harness = new Harness(new Wiring());
    private final Context context = RuntimeEnvironment.getApplication();

    /** Answers in words. */
    private static final class Answer<T> implements AdtoCallback<T> {
        final List<String> heard = new ArrayList<>();

        @Override
        public void onSuccess(T value) {
            heard.add("success " + value);
        }

        @Override
        public void onError(AdtoError error) {
            heard.add(error.getMessage());
        }
    }

    private AdtoConfig config(String key) {
        return new AdtoConfig.Builder(key)
                .baseUrl(null)
                .linkRootDomain(null)
                .linkDomains(null)
                .collect(null)
                .advertisingIdProvider(null)
                .fbAppId(null)
                .environment(null)
                .build();
    }

    private void start() {
        Adto.initialize(context, config(Harness.API_KEY));
        harness.getStarts().open();
        harness.settle();
    }

    private List<Object> sent(String field) {
        Adto.flush(null);
        harness.settle();
        List<Object> values = new ArrayList<>();
        for (Map<String, Object> event : SentEventsKt.getSentEvents(harness)) values.add(event.get(field));
        return values;
    }

    /** Every call that can take null, with null for one value after the other. */
    private void callEverythingWithNull() {
        AdtoLinkRequest request = new AdtoLinkRequest.Builder("spring")
                .target(null)
                .metadata(null)
                .appId(null)
                .iosDeepLinkPath(null)
                .androidDeepLinkPath(null)
                .iosRedirectUrl(null)
                .androidRedirectUrl(null)
                .fallbackUrl(null)
                .ogTitle(null)
                .ogDescription(null)
                .ogImageUrl(null)
                .label(null)
                .campaign(null)
                .adgroup(null)
                .creative(null)
                .build();
        Adto.setEnabled(true, null);
        Adto.isEnabled(null);
        Adto.identify(null);
        Adto.identify(new AdtoUser.Builder(null).name("Sam").build());
        Adto.trackEvent(null);
        Adto.trackEvent(null, null);
        Adto.trackEvent(null, Collections.singletonMap("a", 1));
        Adto.trackScreenView(null);
        Adto.trackScreenView(null, null);
        Adto.trackConversion(null);
        Adto.flush(null);
        Adto.addLinkClickListener(null).cancel();
        Adto.addInstallListener(null).cancel();
        Adto.onNewIntent(null);
        Adto.getInitialLink(null);
        Adto.handleUrl(null, null);
        Adto.handleUrl("https://demo.adto.app/spring", null);
        Adto.getAttributionData(null);
        Adto.createLink(null, null);
        Adto.createLink(request, null);
        Adto.createReferralLink(null, null, null);
        Adto.createReferralLink("4711", null, null);
        Adto.resolveLink(null, null, null);
        Adto.resolveLink("demo", "spring", null);
        Adto.diagnostics(null);
        harness.settle();
    }

    @Test
    public void nullForEverything() {
        start();
        Adto.identify(new AdtoUser.Builder("4711").name(null).email(null).phone(null).gender(null).signInMethod(null).build());
        callEverythingWithNull();
        assertEquals("nothing failed inside either", Collections.emptyList(), harness.getLog().getWarnings());

        Adto.trackEvent("after", null);
        Adto.trackEvent("null key", Collections.singletonMap(null, null));
        Adto.trackScreenView("screen", Collections.singletonMap(null, null));
        Adto.trackConversion(new AdtoConversion.Builder(1)
                .currency(null)
                .eventName(null)
                .productId(null)
                .transactionId(null)
                .originalTransactionId(null)
                .store(null)
                .purchaseType(null)
                .quantity(null)
                .transactionType(null)
                .metadata(null)
                .build());
        assertEquals(Arrays.asList(null, "after", "null key", "screen", "purchase"), sent("event_name"));
        assertEquals(Collections.nCopies(5, "4711"), sent("customer_id"));

        Adto.logout(null);
        Adto.trackEvent("nobody");
        List<Object> customers = sent("customer_id");
        assertEquals(6, customers.size());
        assertNull(customers.get(5));
    }

    @Test
    public void nullBeforeTheStart() {
        Adto.logout(null);
        Adto.setEnabled(false, null);
        callEverythingWithNull();
        start();
        Adto.trackEvent("after");
        assertEquals(Collections.singletonList("after"), sent("event_name"));
    }

    @Test
    public void aStartWithNull() {
        Adto.initialize(null, null);
        Adto.initialize(null, config(Harness.API_KEY));
        Adto.initialize(context, null);
        assertEquals(Collections.singletonList("Adto.initialize was called with null. AdTo did not start."), harness.getLog().getWarnings());
        Adto.initialize(context, config(null));
        assertEquals("The API key is empty. AdTo did not start.", harness.getLog().getWarnings().get(1));
        assertNotNull(config(null).toString());

        // None of them counts as the one start.
        start();
        Adto.trackEvent("after");
        assertEquals(Collections.singletonList("after"), sent("event_name"));
    }

    @Test
    public void whatACallWithNullAnswers() {
        start();
        String refused = "Adto was called with null where a value is needed";
        Answer<AdtoLinkClick> handled = new Answer<>();
        Adto.handleUrl(null, handled);
        Answer<AdtoLink> link = new Answer<>();
        Adto.createLink(null, link);
        Adto.createLink(new AdtoLinkRequest.Builder(null).build(), link);
        Adto.createReferralLink(null, "spring", link);
        Answer<AdtoLinkResolution> resolved = new Answer<>();
        Adto.resolveLink(null, "spring", resolved);
        Adto.resolveLink("demo", null, resolved);
        harness.settle();
        assertEquals(Collections.singletonList("success null"), handled.heard);
        assertEquals(Collections.nCopies(3, refused), link.heard);
        assertEquals(Collections.nCopies(2, refused), resolved.heard);
    }

    @Test
    public void aListenerThatIsNull() {
        // They stay: a value that comes must not look for them.
        Adto.addLinkClickListener(null);
        Adto.addInstallListener(null);
        start();
        Adto.addLinkClickListener(null);
        Adto.addInstallListener(null);
        List<Object> heard = new ArrayList<>();
        Adto.addLinkClickListener(heard::add);
        Adto.addInstallListener(heard::add);
        AdtoLinkClick click = new RecordingSlots().getClick();
        AdtoInstall install = new RecordingSlots().getInstall();
        harness.getSdk().post(core -> {
            core.getLinkListeners().tell(click);
            core.deliver(install);
            return Unit.INSTANCE;
        });
        harness.settle();
        assertEquals(Arrays.asList(click, install), heard);
        assertEquals(Collections.emptyList(), harness.getLog().getWarnings());
    }

    @Test
    public void nullAmongTheLinkDomains() {
        AdtoConfig config = new AdtoConfig.Builder("key").linkDomains(Arrays.asList(null, "go.example.com")).build();
        assertEquals(Collections.singletonList("go.example.com"), config.getLinkDomains());
        assertTrue(config(null).getLinkDomains().isEmpty());
    }
}
