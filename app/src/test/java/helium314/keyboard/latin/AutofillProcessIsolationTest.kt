// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillProcessIsolationTest {
    @Test fun ttsAndVoiceWorkerProcessesSkipFullKeyboardStartup() {
        assertTrue(App.isTtsWorkerProcessName("test.keyboard:tts", "test.keyboard"))
        assertFalse(App.shouldInitializeKeyboardStack("test.keyboard:tts", "test.keyboard"))
        assertTrue(App.isVoiceWorkerProcessName("test.keyboard:voice", "test.keyboard"))
        assertFalse(App.shouldInitializeKeyboardStack("test.keyboard:voice", "test.keyboard"))
    }

    @Test fun autofillProcessDoesNotInitializeKeyboardStack() {
        assertTrue(App.isAutofillWorkerProcessName("test.keyboard:autofill", "test.keyboard"))
        assertFalse(App.shouldInitializeKeyboardStack("test.keyboard:autofill", "test.keyboard"))
        assertTrue(App.shouldInitializeKeyboardStack("test.keyboard", "test.keyboard"))
        assertTrue(App.shouldInitializeKeyboardStack("unknown.process", "test.keyboard"))
    }
}
