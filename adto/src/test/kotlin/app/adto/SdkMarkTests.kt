package app.adto

import app.adto.internal.SDK_IDENTITY
import app.adto.internal.SDK_MARK
import app.adto.internal.otherSdk
import app.adto.testing.Harness
import app.adto.testing.installHarness
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.robolectric.RuntimeEnvironment
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An app with two AdTo SDKs. The first one leaves a mark that the second one finds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SdkMarkTests {
    private val h = installHarness()
    private val mark get() = System.getProperty("app.adto.sdk")
    private val problems get() = h.now { Adto.diagnostics() }.startErrors

    @After
    fun forget() {
        System.clearProperty(SDK_MARK)
    }

    @Test
    fun `the start leaves a mark, and says nothing about it`() {
        assertNull(mark)
        h.start()
        assertEquals(SDK_IDENTITY, mark)
        assertEquals(emptyList<String>(), problems)
        assertEquals(emptyList<String>(), h.log.warnings)
    }

    @Test
    fun `with another SDK in the app this one does nothing, and says why`() {
        System.setProperty("app.adto.sdk", "flutter_adto/1.6.0")
        h.start()
        assertNull("it does not even look at the screens", h.sdk.appStarts)
        Adto.trackEvent("x")
        val off = h.setEnabled(false)
        h.advance(60_000)
        val problem = "Another AdTo SDK (flutter_adto/1.6.0) runs in this app already, and an app can have only one. AdTo did not start."
        assertEquals(listOf(problem), problems)
        assertEquals("printed too, once", 1, h.log.warnings.count { it == problem })
        assertEquals("Adto is not initialized", off.error?.message)
        assertFalse(h.now { Adto.isEnabled() })
        assertEquals("the files are the other one's", 0, h.storage.operations)
        assertEquals(emptyList<String>(), h.transport.paths)
        assertEquals("flutter_adto/1.6.0", mark)
    }

    @Test
    fun `of two that start at the same moment only one finds no mark`() {
        val names = listOf("one_adto/1", "two_adto/1")
        val together = CyclicBarrier(names.size)
        val threads = Executors.newFixedThreadPool(names.size)
        try {
            repeat(20_000) { round ->
                System.clearProperty(SDK_MARK)
                val found = names.map { name ->
                    threads.submit(Callable {
                        together.await()
                        otherSdk(name)
                    })
                }.map { it.get() }
                assertEquals("round $round", listOf(null, mark), found.sortedBy { it != null })
            }
        } finally {
            threads.shutdownNow()
        }
    }

    @Test
    fun `it does not take itself for another`() {
        h.start(AdtoConfig.Builder("").build())
        assertNull("it did not start, so another SDK would be the only one", mark)
        h.start(Harness.config().build())
        h.start()
        assertEquals("the empty key and the second call", 2, problems.size)
        assertFalse(problems.any { "Another" in it })
        h.relaunch()
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `in another process than the main one there is no mark`() {
        h.device.mainProcess = false
        h.start()
        assertNull(mark)
    }

    @Test
    fun `an SDK on top of this one is no other, whichever of the two leaves the mark`() {
        for (isFirst in listOf(false, true)) {
            h.end()
            if (isFirst) System.setProperty("app.adto.sdk", "wrapper_adto/2.0.0")
            h.sdk.initialize(RuntimeEnvironment.getApplication(), Harness.config().build(), "wrapper_adto/2.0.0")
            assertEquals(emptyList<String>(), problems)
            assertEquals("wrapper_adto/2.0.0", mark)
        }
    }
}
