package com.fedibeti.fedminal

internal fun registrationPayload(username: String, password: String, confirmPassword: String): Map<String, String> = mapOf(
    "username" to username,
    "password" to password,
    "confirmPassword" to confirmPassword
)

internal fun redactCredentialCommand(command: String): String? {
    val normalized = command.trim().lowercase()
    return when {
        normalized.startsWith("/register") -> "/register [credentials hidden]"
        normalized.startsWith("/login") && normalized != "/login github" -> "/login [credentials hidden]"
        else -> null
    }
}
