package com.rpve.oneclick

import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationValidatorTest {
    @Test
    fun webhookRequiresHttps() {
        val result = DestinationValidator.validate(
            DestinationDraft("hook", DestinationType.WEBHOOK, "http://example.test/upload", "", ""),
        )
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun ftpUrlIsAcceptedForExplicitLegacySupport() {
        val result = DestinationValidator.validate(
            DestinationDraft("legacy", DestinationType.FTP, "ftp://example.test/path", "user", "secret"),
        )
        assertTrue(result is ValidationResult.Valid)
    }

    @Test
    fun transientHttpErrorsCanBeRetriedButAuthErrorsCannot() {
        assertTrue(UploadErrorPolicy.isRetryableHttp(503))
        assertTrue(!UploadErrorPolicy.isRetryableHttp(401))
    }
}
