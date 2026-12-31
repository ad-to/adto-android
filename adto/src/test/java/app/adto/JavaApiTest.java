package app.adto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.net.Uri;
import app.adto.testing.Harness;
import app.adto.testing.RecordingSlots;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The whole API as an app in Java writes it. {@link JavaApiCoverageTest} fails when a call is missing here. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class JavaApiTest {
    private final RecordingSlots slots = new RecordingSlots();
    private final Harness harness = new Harness(slots.getWiring());

    private static final class Answer<T> implements AdtoCallback<T> {
        final List<T> values = new ArrayList<>();
        final List<AdtoError> errors = new ArrayList<>();

        @Override
        public void onSuccess(T value) {
            values.add(value);
        }

        @Override
        public void onError(AdtoError error) {
            errors.add(error);
        }
    }

    private static final class Done implements AdtoCompletion {
        int times;
        final List<AdtoError> errors = new ArrayList<>();

        @Override
        public void onComplete() {
            times++;
        }

        @Override
        public void onError(AdtoError error) {
            errors.add(error);
        }
    }

    private void only(Done done) {
        harness.settle();
        assertEquals(Collections.emptyList(), done.errors);
        assertEquals(1, done.times);
    }

    private <T> T only(Answer<T> answer) {
        harness.settle();
        assertEquals(Collections.emptyList(), answer.errors);
        assertEquals(1, answer.values.size());
        return answer.values.get(0);
    }

    private void start() {
        Adto.initialize(
                RuntimeEnvironment.getApplication(),
                new AdtoConfig.Builder(Harness.API_KEY)
                        .enabled(true)
                        .baseUrl("https://api.adto.app")
                        .linkRootDomain("adto.app")
                        .linkDomains(Arrays.asList("go.example.com"))
                        .collect(EnumSet.of(AdtoCollection.DEVICE_TIER, AdtoCollection.AD_ID))
                        .advertisingIdProvider(() -> new AdtoAdvertisingId("an id"))
                        .persistDeviceId(true)
                        .installReferrerTimeoutMs(3000)
                        .fbAppId("123")
                        .environment(AdtoEnvironment.TEST)
                        .debugLogging(true)
                        .build());
        harness.settle();
    }

    @Test
    public void everyCall() {
        start();

        Done off = new Done();
        Adto.setEnabled(false, off);
        only(off);
        Answer<Boolean> enabled = new Answer<>();
        Adto.isEnabled(enabled);
        assertEquals(false, only(enabled));
        Adto.setEnabled(true, null);

        Adto.identify(new AdtoUser.Builder("4711")
                .name("Sam")
                .email("sam@example.com")
                .phone("+2010000")
                .gender(AdtoGender.FEMALE)
                .signInMethod(AdtoSignInMethod.GOOGLE)
                .build());
        Adto.trackEvent("opened");
        Adto.trackEvent("opened", Collections.singletonMap("count", 3));
        Adto.trackScreenView("home");
        Adto.trackScreenView("item", Collections.singletonMap("id", "42"));
        Adto.trackConversion(new AdtoConversion.Builder(9.99)
                .currency("USD")
                .eventName("renewal")
                .productId("pro")
                .transactionId("GPA.1")
                .originalTransactionId("GPA.0")
                .store(AdtoStore.PLAY)
                .purchaseType(AdtoPurchaseType.SUBSCRIPTION)
                .quantity(1)
                .transactionType(AdtoTransactionType.PURCHASE)
                .metadata(Collections.singletonMap("plan", "year"))
                .build());
        Done flushed = new Done();
        Adto.flush(flushed);
        only(flushed);
        Adto.flush(null);
        Done loggedOut = new Done();
        Adto.logout(loggedOut);
        only(loggedOut);
        Adto.logout(null);

        Adto.onNewIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://demo.adto.app/x")));
        Answer<AdtoLinkClick> initial = new Answer<>();
        Adto.getInitialLink(initial);
        assertEquals("spring", only(initial).getSlug());
        Answer<AdtoLinkClick> handled = new Answer<>();
        Adto.handleUrl("https://demo.adto.app/spring", handled);
        assertEquals("demo", only(handled).getUsername());

        Answer<AdtoInstall> attribution = new Answer<>();
        Adto.getAttributionData(attribution);
        assertEquals("organic", only(attribution).getType());

        Answer<AdtoLink> created = new Answer<>();
        Adto.createLink(new AdtoLinkRequest.Builder("spring")
                .target("https://example.com")
                .metadata(Collections.singletonMap("screen", "sale"))
                .appId("1")
                .iosDeepLinkPath("sale")
                .androidDeepLinkPath("sale")
                .iosRedirectUrl("https://example.com/ios")
                .androidRedirectUrl("https://example.com/android")
                .fallbackUrl("https://example.com/other")
                .ogTitle("Sale")
                .ogDescription("Now")
                .ogImageUrl("https://example.com/i.png")
                .label("l")
                .campaign("c")
                .adgroup("a")
                .creative("v")
                .build(), created);
        assertEquals("https://demo.adto.app/spring", only(created).getUrl());
        Answer<AdtoLink> referral = new Answer<>();
        Adto.createReferralLink("4711", null, referral);
        assertNotNull(only(referral));
        Answer<AdtoLinkResolution> resolved = new Answer<>();
        Adto.resolveLink("demo", "spring", resolved);
        assertTrue(only(resolved).isPermanent());

        Answer<AdtoDiagnostics> diagnostics = new Answer<>();
        Adto.diagnostics(diagnostics);
        assertEquals(Collections.singletonList("a warning"), only(diagnostics).getWarnings());
        // One that takes anything fits every call.
        Answer<Object> anything = new Answer<>();
        Adto.diagnostics(anything);
        assertEquals(diagnostics.values, Collections.singletonList(only(anything)));

        assertEquals(
                Arrays.asList(
                        "install off", "claims off", "links off", "telemetry off",
                        "identify 4711", "event opened null", "event opened {count=3}", "screen home null", "screen item {id=42}",
                        "conversion 9.99", "flush", "flush", "logout", "logout", "arrive SYSTEM https://demo.adto.app/x",
                        "initialLink", "handleUrl https://demo.adto.app/spring", "attribution",
                        "createLink spring", "createReferralLink 4711 null", "resolveLink demo/spring", "diagnostics", "diagnostics"),
                slots.getCalls());
    }

    @Test
    public void listeners() {
        List<Object> heard = new ArrayList<>();
        AdtoCancellable links = Adto.addLinkClickListener(heard::add);
        AdtoCancellable installs = Adto.addInstallListener(install -> heard.add(install.getMatched()));
        assertNull(Adto.getCurrentInstall());
        assertNotNull(Adto.getLinkClicks());
        assertNotNull(Adto.getInstalls());
        start();
        harness.getSdk().post(core -> {
            core.deliver(slots.getInstall());
            core.getLinkListeners().tell(slots.getClick());
            return Unit.INSTANCE;
        });
        harness.settle();
        assertEquals(Arrays.asList(false, slots.getClick()), heard);
        assertEquals(slots.getInstall(), Adto.getCurrentInstall());
        links.cancel();
        installs.cancel();
    }

    @Test
    public void anError() {
        Answer<AdtoLink> answer = new Answer<>();
        Adto.createReferralLink("4711", "spring", answer);
        harness.settle();
        AdtoError error = answer.errors.get(0);
        assertEquals(AdtoError.Type.CONFIGURATION, error.getType());
        assertEquals("Adto is not initialized", error.getMessage());
        assertNull(error.getStatusCode());
        assertNull(error.getCode());
        assertNull(error.getRequestId());
        Map<String, Object> details = error.getDetails();
        assertNull(details);

        Done off = new Done();
        Adto.setEnabled(false, off);
        harness.settle();
        assertEquals(0, off.times);
        assertEquals("Adto is not initialized", off.errors.get(0).getMessage());
    }

    @Test
    public void whatAConfigurationSays() {
        AdtoConfig config = new AdtoConfig.Builder("key").linkDomains(Arrays.asList("go.example.com")).build();
        assertEquals("key", config.getApiKey());
        assertTrue(config.getEnabled());
        assertNull(config.getBaseUrl());
        assertNull(config.getLinkRootDomain());
        assertEquals(1, config.getLinkDomains().size());
        assertNull(config.getCollect());
        assertNull(config.getAdvertisingIdProvider());
        assertTrue(config.getPersistDeviceId());
        assertEquals(5000, config.getInstallReferrerTimeoutMs());
        assertNull(config.getFbAppId());
        assertNull(config.getEnvironment());
        assertEquals(false, config.getDebugLogging());
    }

    @Test
    public void anAdvertisingId() {
        AdtoAdvertisingId allowed = new AdtoAdvertisingId("an id");
        assertEquals("an id", allowed.getId());
        assertEquals(false, allowed.getLimited());
        AdtoAdvertisingId limited = new AdtoAdvertisingId(null, true);
        assertNull(limited.getId());
        assertTrue(limited.getLimited());
    }
}
