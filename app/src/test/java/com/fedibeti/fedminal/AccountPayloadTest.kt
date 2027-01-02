package com.fedibeti.fedminal

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountPayloadTest {
    @Test fun registrationPayloadIncludesPasswordConfirmation() {
        val payload = registrationPayload("test_user", "correct-horse-battery", "correct-horse-battery")
        assertEquals("test_user", payload["username"])
        assertEquals("correct-horse-battery", payload["password"])
        assertEquals("correct-horse-battery", payload["confirmPassword"])
    }

    @Test fun registrationPayloadPreservesMismatchedConfirmationForServerValidation() {
        val payload = registrationPayload("test_user", "first-password-value", "different-password-value")
        assertEquals("different-password-value", payload["confirmPassword"])
    }
}
