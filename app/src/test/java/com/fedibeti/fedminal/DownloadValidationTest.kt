package com.fedibeti.fedminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadValidationTest {

    @Test fun acceptsOnlyCompleteHttpResponseForFreshDownload() {
        validateInitialDownloadResponse(200)
    }

    @Test fun rejectsPartialAndUnsuccessfulHttpResponsesForFreshDownload() {
        for (status in listOf(201, 204, 206, 301, 404, 500)) {
            assertThrows(IllegalStateException::class.java) {
                validateInitialDownloadResponse(status)
            }
        }
    }

    @Test fun acceptsMatchingInitialDownloadLength() {
        validateInitialDownloadLength("500",500L)
    }

    @Test fun acceptsMissingInitialDownloadLength() {
        validateInitialDownloadLength(null,500L)
    }

    @Test fun acceptsKnownLengthWhenAssetSizeIsUnknown() {
        validateInitialDownloadLength("500",0L)
    }

    @Test fun rejectsMismatchedInitialDownloadLength() {
        assertThrows(IllegalStateException::class.java) {
            validateInitialDownloadLength("499",500L)
        }
    }

    @Test fun rejectsMalformedOrNegativeInitialDownloadLength() {
        for (length in listOf("unknown","-1")) {
            assertThrows(IllegalStateException::class.java) {
                validateInitialDownloadLength(length,0L)
            }
        }
    }

    @Test fun acceptsValidResumeRangeWithMatchingLength() {
        validateResumeRange("bytes 500-999/1000", "500", 500L, 1000L)
    }

    @Test fun acceptsValidResumeRangeWithoutContentLength() {
        validateResumeRange("bytes 500-999/1000", null, 500L, 1000L)
    }

    @Test fun rejectsResumeRangeWithWrongStartOffset() {
        assertThrows(IllegalStateException::class.java) {
            validateResumeRange("bytes 499-999/1000", "501", 500L, 1000L)
        }
    }

    @Test fun rejectsResumeRangeWithMismatchedTotalSize() {
        assertThrows(IllegalStateException::class.java) {
            validateResumeRange("bytes 500-999/1200", "500", 500L, 1000L)
        }
    }

    @Test fun rejectsResumeRangeWhoseEndExceedsTotalSize() {
        assertThrows(IllegalStateException::class.java) {
            validateResumeRange("bytes 500-1000/1000", "501", 500L, 1000L)
        }
    }

    @Test fun rejectsMalformedResumeRange() {
        assertThrows(IllegalStateException::class.java) {
            validateResumeRange("500-999/1000", "500", 500L, 1000L)
        }
    }

    @Test fun rejectsInconsistentResumeContentLength() {
        assertThrows(IllegalStateException::class.java) {
            validateResumeRange("bytes 500-999/1000", "499", 500L, 1000L)
        }
    }

    @Test fun rejectsResumeRangeLengthOverflow() {
        assertThrows(IllegalStateException::class.java) {
            validateResumeRange("bytes 0-9223372036854775807/*", null, 0L, 0L)
        }
    }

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

    @Test fun replacesControlCharactersAndTrimsTrailingDots() {
        assertEquals("release_.zip", sanitizeAssetFileName("release\u0000.zip..."))
    }

    @Test fun limitsSanitizedAssetNamesToAReasonableLength() {
        assertEquals(180, sanitizeAssetFileName("a".repeat(250)).length)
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
    @Test fun acceptsProgressWithinExpectedSize() {
        validateDownloadProgress(500L,500L)
        validateDownloadProgress(200L,500L)
    }

    @Test fun rejectsProgressBeyondExpectedSize() {
        assertThrows(IllegalStateException::class.java) { validateDownloadProgress(501L,500L) }
    }

    @Test fun acceptsUnknownExpectedSize() {
        validateDownloadProgress(1234L,0L)
    }

    @Test fun rejectsNegativeProgress() {
        assertThrows(IllegalStateException::class.java) { validateDownloadProgress(-1L,500L) }
    }

    @Test fun acceptsExactCompletedDownload() {
        validateCompletedDownload(500L,500L)
    }

    @Test fun rejectsIncompleteCompletedDownload() {
        assertThrows(IllegalStateException::class.java) { validateCompletedDownload(499L,500L) }
    }

    @Test fun calculatesEtaUsingCeilingSeconds() {
        assertEquals(10L, calculateEtaSeconds(100L, 0L, 10L))
        assertEquals(1L, calculateEtaSeconds(100L, 91L, 10L))
        assertEquals(0L, calculateEtaSeconds(100L, 100L, 10L))
        assertEquals(0L, calculateEtaSeconds(100L, 120L, 10L))
    }

    @Test fun unknownEtaInputsReturnUnavailable() {
        assertEquals(-1L, calculateEtaSeconds(0L, 0L, 10L))
        assertEquals(-1L, calculateEtaSeconds(100L, 0L, 0L))
        assertEquals(-1L, calculateEtaSeconds(100L, -1L, 10L))
    }

    @Test fun formatsEtaInReadableUnits() {
        assertEquals("0s", formatDuration(0L))
        assertEquals("59s", formatDuration(59L))
        assertEquals("1m", formatDuration(60L))
        assertEquals("1h 1m", formatDuration(3661L))
        assertEquals("1d 1h", formatDuration(90061L))
    }

    @Test fun formatsUnknownEtaAsUnavailable() {
        assertEquals("—", formatDuration(-1L))
    }

    @Test fun rejectsEmptyCompletedDownload() {
        assertThrows(IllegalStateException::class.java) { validateCompletedDownload(0L,0L) }
    }

}
