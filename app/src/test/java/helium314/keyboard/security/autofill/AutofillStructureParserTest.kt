// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillStructureParserTest {
    @Test fun acceptsAtMostOneCandidateForEachCredentialField() {
        assertFalse(AutofillStructureParser.hasAmbiguousFieldCandidates(0, 0))
        assertFalse(AutofillStructureParser.hasAmbiguousFieldCandidates(1, 1))
        assertFalse(AutofillStructureParser.hasAmbiguousFieldCandidates(0, 1))
        assertTrue(AutofillStructureParser.hasAmbiguousFieldCandidates(2, 1))
        assertTrue(AutofillStructureParser.hasAmbiguousFieldCandidates(1, 2))
    }
}
