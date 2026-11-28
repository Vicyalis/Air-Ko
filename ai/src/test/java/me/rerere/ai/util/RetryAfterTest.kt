package me.rerere.ai.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetryAfterTest {
    @Test
    fun secondsAreConvertedToMilliseconds() {
        assertEquals(5_000L, parseRetryAfterMillis("5"))
        assertEquals(0L, parseRetryAfterMillis("0"))
    }

    @Test
    fun invalidValuesReturnNull() {
        assertNull(parseRetryAfterMillis(null))
        assertNull(parseRetryAfterMillis(""))
        assertNull(parseRetryAfterMillis("not-a-date"))
        assertNull(parseRetryAfterMillis("-3"))
    }

    @Test
    fun largeValuesAreCapped() {
        assertEquals(MAX_RETRY_AFTER_MS, parseRetryAfterMillis("3600"))
    }
}
