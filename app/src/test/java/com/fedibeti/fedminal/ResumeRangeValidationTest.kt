package com.fedibeti.fedminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ResumeRangeValidationTest {
    @Test fun acceptsMatchingRangeAndLength() {
        validateResumeRange("bytes 100-199/500","100",100L,500L)
    }

    @Test fun acceptsUnknownTotalWhenRangeIsValid() {
        validateResumeRange("bytes 100-199/*","100",100L,500L)
    }

    @Test fun rejectsMalformedRange() {
        assertThrows(IllegalStateException::class.java) { validateResumeRange("bytes 100-199","100",100L,500L) }
    }

    @Test fun rejectsWrongResumeOffset() {
        assertThrows(IllegalStateException::class.java) { validateResumeRange("bytes 99-199/500","101",100L,500L) }
    }

    @Test fun rejectsMismatchedTotalSize() {
        assertThrows(IllegalStateException::class.java) { validateResumeRange("bytes 100-199/600","100",100L,500L) }
    }

    @Test fun rejectsInconsistentResponseLength() {
        assertThrows(IllegalStateException::class.java) { validateResumeRange("bytes 100-199/500","99",100L,500L) }
    }

    @Test fun rejectsNonNumericResponseLength() {
        assertThrows(IllegalStateException::class.java) { validateResumeRange("bytes 100-199/500","unknown",100L,500L) }
    }
}
