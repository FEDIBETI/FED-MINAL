package com.fedibeti.fedminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadValidationTest {
    @Test fun sanitizesPathSeparatorsAndInvalidCharacters() {
        assertEquals("folder_name_test_.zip", sanitizeAssetFileName("folder/name:test?.zip"))
    }

    @Test fun trimsWhitespaceFromAssetName() {
        assertEquals("release.apk", sanitizeAssetFileName("  release.apk  "))
    }

    @Test fun replacesBlankOrDotNamesWithSafeFallback() {
        assertEquals("download.bin", sanitizeAssetFileName("  "))
        assertEquals("download.bin", sanitizeAssetFileName(".."))
        assertEquals("download.bin", sanitizeAssetFileName("."))
    }

    @Test fun acceptsMatchingSha256Digest() {
        validateSha256Digest("sha256:"+"a".repeat(64),"a".repeat(64))
    }

    @Test fun ignoresUnsupportedDigestAlgorithms() {
        validateSha256Digest("sha512:unsupported","anything")
    }

    @Test fun rejectsMalformedSha256Digest() {
        assertThrows(IllegalStateException::class.java) {
            validateSha256Digest("sha256:xyz","a".repeat(64))
        }
    }

    @Test fun rejectsSha256Mismatch() {
        assertThrows(IllegalStateException::class.java) {
            validateSha256Digest("sha256:"+"a".repeat(64),"b".repeat(64))
        }
    }
}
