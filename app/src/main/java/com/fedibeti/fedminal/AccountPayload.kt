package com.fedibeti.fedminal

internal fun registrationPayload(username: String, password: String, confirmPassword: String): Map<String, String> = mapOf(
    "username" to username,
    "password" to password,
    "confirmPassword" to confirmPassword
)
