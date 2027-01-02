package com.fedibeti.fedminal

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountPayloadTest {
    @Test fun redactsCredentialsFromMalformedRegistrationCommands() {
        assertEquals("/register [credentials hidden]", redactCredentialCommand("/register user \"secret-pass\""))
    }

    @Test fun redactsCredentialsFromMalformedPasswordLoginCommands() {
        assertEquals("/login [credentials hidden]", redactCredentialCommand("/login user \"secret-pass\""))
        assertEquals(null, redactCredentialCommand("/login github"))
    }

    @Test fun kotlinFallbackTokenizerHandlesQuotedCredentials() {
        assertEquals(
            listOf("/register", "sample_user", "a long password with spaces", "a long password with spaces"),
            tokenizeTerminalCommand("/register sample_user \"a long password with spaces\" \"a long password with spaces\"")
        )
    }

    @Test fun kotlinFallbackTokenizerRejectsUnclosedQuotes() {
        assertEquals(null, tokenizeTerminalCommand("/login sample_user \"unfinished"))
    }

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
