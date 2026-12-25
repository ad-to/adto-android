package app.adto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import app.adto.device.StateFile;
import app.adto.internal.TransportFailure;
import app.adto.internal.Wiring;
import app.adto.testing.FakeAppStarts;
import app.adto.testing.FakeTransport;
import app.adto.testing.Fixtures;
import app.adto.testing.Harness;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Whatever happens to a call that has a callback, the app hears of it once, on the main thread, and
 * not before the call has returned. {@link JavaApiCoverageTest} fails when a call is missing here.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class JavaAnswersTest {
    private final Harness harness = new Harness(new Wiring());
    private final List<Heard> calls = new ArrayList<>();

    /** One call, and what the app heard of it. */
    private final class Heard implements AdtoCallback<Object>, AdtoCompletion {
        final String name;
        int successes;
        int errors;
        boolean onMain = true;

        Heard(String name) {
            this.name = name;
            calls.add(this);
        }

        @Override
        public void onSuccess(Object value) {
            successes++;
            onMain &= harness.isOnMain();
        }

        @Override
        public void onComplete() {
            onSuccess(null);
        }

        @Override
        public void onError(AdtoError error) {
            errors++;
            onMain &= harness.isOnMain();
        }

        @Override
        public String toString() {
            return name + ": " + successes + " successes, " + errors + " errors" + (onMain ? "" : ", not on the main thread");
        }
    }

    private void callEverything() {
        int before = calls.size();
        Adto.isEnabled(new Heard("isEnabled"));
        Adto.getInitialLink(new Heard("getInitialLink"));
        Adto.handleUrl("https://demo.adto.app/spring", new Heard("handleUrl"));
        Adto.handleUrl("https://example.com", new Heard("handleUrl, of no link"));
        Adto.getAttributionData(new Heard("getAttributionData"));
        Adto.createLink(new AdtoLinkRequest.Builder("spring").build(), new Heard("createLink"));
        Adto.createReferralLink("4711", null, new Heard("createReferralLink"));
        Adto.resolveLink("demo", "spring", new Heard("resolveLink"));
        Adto.diagnostics(new Heard("diagnostics"));
        Adto.trackEvent("opened");
        Adto.flush(new Heard("flush"));
        Adto.logout(new Heard("logout"));
        for (Heard call : calls.subList(before, calls.size())) {
            assertEquals("in place: " + call, 0, call.successes + call.errors);
        }
    }

    private void setEnabled(boolean enabled) {
        Adto.setEnabled(enabled, new Heard("setEnabled " + enabled));
    }

    private void start(boolean enabled) {
        Adto.initialize(RuntimeEnvironment.getApplication(), Harness.Companion.config().enabled(enabled).build());
    }

    private void openWithLink() {
        FakeAppStarts starts = harness.getStarts();
        starts.started(starts.activityCreated(FakeAppStarts.Companion.link("https://demo.adto.app/spring"), false));
        harness.settle();
    }

    /** Each call has been answered, and time brings no second answer. */
    private void allAnsweredOnce(String when) {
        harness.advance(120_000);
        assertTrue(calls.size() >= 11);
        for (Heard call : calls) {
            assertEquals(when + ", " + call, 1, call.successes + call.errors);
            assertTrue(when + ", " + call, call.onMain);
        }
        calls.clear();
    }

    private int errorsOf(String name) {
        int errors = 0;
        for (Heard call : calls) if (call.name.equals(name)) errors += call.errors;
        return errors;
    }

    @Test
    public void withoutAStart() {
        callEverything();
        setEnabled(true);
        harness.settle();
        for (String name : new String[] {"setEnabled true", "getAttributionData", "createLink", "createReferralLink", "resolveLink"}) {
            assertEquals(name, 1, errorsOf(name));
        }
        assertEquals(0, errorsOf("diagnostics") + errorsOf("isEnabled") + errorsOf("flush") + errorsOf("logout") + errorsOf("getInitialLink") + errorsOf("handleUrl"));
        allAnsweredOnce("before the start");
        Adto.initialize(RuntimeEnvironment.getApplication(), new AdtoConfig.Builder("").build());
        callEverything();
        allAnsweredOnce("after a start that failed");
    }

    @Test
    public void whenAllGoesWell() {
        harness.getTransport().answer("/api/v1/attribution", Fixtures.INSTANCE.wire("attribution"));
        start(true);
        callEverything();
        openWithLink();
        allAnsweredOnce("before the first screen");
        callEverything();
        setEnabled(true);
        allAnsweredOnce("while the app is open");
    }

    @Test
    public void withCollectionOff() {
        start(false);
        openWithLink();
        callEverything();
        allAnsweredOnce("before the app has asked the user");
        setEnabled(true);
        setEnabled(false);
        callEverything();
        allAnsweredOnce("after a no");
        harness.end();
        harness.getStorage().put(StateFile.SDK_STATE, "");
        start(true);
        openWithLink();
        callEverything();
        allAnsweredOnce("while the choice cannot be read");
    }

    @Test
    public void whenTheServerRefusesOrIsNotThere() {
        harness.getTransport().fail("*", TransportFailure.CONNECTION);
        start(true);
        openWithLink();
        callEverything();
        allAnsweredOnce("without a connection");
        for (int status : new int[] {204, 302, 404, 500}) {
            harness.getTransport().setAnswer(sent -> new FakeTransport.Answer(status, "", Collections.emptyMap(), true, 0, null));
            callEverything();
            allAnsweredOnce("status " + status);
        }
    }

    @Test
    public void whenTheAnswerNeverComes() {
        start(true);
        openWithLink();
        harness.getTransport().hold("*");
        harness.getDevice().hold("deviceId");
        callEverything();
        allAnsweredOnce("with a server that does not answer");
    }

    /** At every place between the steps of the calls. */
    @Test
    public void whenANoComesMeanwhile() {
        for (int steps = 0; steps <= 20; steps++) {
            harness.end();
            harness.getStorage().getFiles().clear();
            start(true);
            openWithLink();
            harness.end();
            start(true);
            openWithLink();
            callEverything();
            harness.onLineAfter(steps, core -> {
                setEnabled(false);
                setEnabled(true);
                return Unit.INSTANCE;
            });
            allAnsweredOnce("a no after " + steps + " steps");
        }
    }

    @Test
    public void whenTheDiskFails() {
        start(true);
        openWithLink();
        harness.getStorage().getFailWrites().addAll(EnumSet.allOf(StateFile.class));
        harness.getStorage().getFailDeletes().addAll(EnumSet.allOf(StateFile.class));
        setEnabled(false);
        setEnabled(true);
        harness.settle();
        assertEquals(1, errorsOf("setEnabled false"));
        assertEquals(1, errorsOf("setEnabled true"));
        callEverything();
        allAnsweredOnce("with a full disk");
    }
}
