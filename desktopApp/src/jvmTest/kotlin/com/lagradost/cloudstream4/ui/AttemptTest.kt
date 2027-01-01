package com.lagradost.cloudstream4.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AttemptTest {
    @Test
    fun ordinaryErrorsBecomeFailures() {
        val r = attempt<Int> { error("boom") }
        assertTrue(r.isFailure)
        assertEquals("boom", r.exceptionOrNull()?.message)
    }

    @Test
    fun cancellationIsNotReportedAsFailure() = runBlocking {
        var reported: Result<Unit>? = null
        val job = async { reported = attempt { awaitCancellation() } }
        delay(50)
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertEquals(null, reported) // a replaced search writes nothing
    }
}
