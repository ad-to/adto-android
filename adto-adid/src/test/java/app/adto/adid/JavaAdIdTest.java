package app.adto.adid;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import app.adto.AdtoCollection;
import app.adto.AdtoConfig;
import java.util.EnumSet;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** As an app in Java writes it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class JavaAdIdTest {
    @Test
    public void theProviderInAConfiguration() {
        AdtoConfig config = new AdtoConfig.Builder("key")
                .advertisingIdProvider(AdtoAdId.provider(RuntimeEnvironment.getApplication()))
                .collect(EnumSet.of(AdtoCollection.OEM_REFERRERS, AdtoCollection.AD_ID))
                .build();
        assertNotNull(config.getAdvertisingIdProvider());
    }

    @Test
    public void nullThrowsNothing() {
        assertNull(AdtoAdId.provider(null).read());
    }
}
