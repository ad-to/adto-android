package app.adto.device

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The names that Flutter and React Native use on Android. Once an app is out,
 * its users' install state lives under them: never change one to make this pass.
 */
class StateFileTest {
    @Test
    fun `the folder and the files keep their names`() {
        assertEquals("adto", StateFile.FOLDER)
        assertEquals(
            listOf(
                ".adto_install.json",
                ".adto_sdk_config.json",
                ".adto_sdk_state.json",
                ".adto_logout.json",
                ".adto_event_queue.jsonl",
            ),
            StateFile.entries.map { it.fileName },
        )
    }
}
