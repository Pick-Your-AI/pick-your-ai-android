package ai.pickyour.core.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.MalformedInputException
import java.nio.file.AccessDeniedException
import java.nio.file.NoSuchFileException
import java.util.concurrent.TimeoutException

class AnalysisFailureBoundaryTest {
    private val secret = "backend-host.internal token=abc123"

    @Test
    fun transportFailuresMapToTypedRecoverableStates() {
        val expected = listOf(
            SocketTimeoutException(secret) to AnalysisFailure.TIMED_OUT,
            TimeoutException(secret) to AnalysisFailure.TIMED_OUT,
            UnknownHostException(secret) to AnalysisFailure.OFFLINE,
            ConnectException(secret) to AnalysisFailure.OFFLINE,
            NoRouteToHostException(secret) to AnalysisFailure.OFFLINE,
            FileNotFoundException(secret) to AnalysisFailure.NOT_FOUND,
            SecurityException(secret) to AnalysisFailure.UNAUTHORIZED,
            MalformedInputException(1) to AnalysisFailure.INVALID_INPUT,
            EOFException(secret) to AnalysisFailure.SERVICE_UNAVAILABLE,
            IOException(secret) to AnalysisFailure.SERVICE_UNAVAILABLE,
            IllegalStateException(secret) to AnalysisFailure.SERVICE_UNAVAILABLE,
        )
        for ((error, failure) in expected)
            assertEquals(failure, AnalysisFailureBoundary.classify(AdapterKind.TRANSPORT, error), error.javaClass.name)
    }

    @Test
    fun storageFailuresNeverClaimANetworkOutageOrSignIn() {
        val expected = listOf(
            NoSuchFileException(secret) to AnalysisFailure.NOT_FOUND,
            FileNotFoundException(secret) to AnalysisFailure.NOT_FOUND,
            AccessDeniedException(secret) to AnalysisFailure.STORAGE_UNAVAILABLE,
            UnknownHostException(secret) to AnalysisFailure.STORAGE_UNAVAILABLE,
            SecurityException(secret) to AnalysisFailure.STORAGE_UNAVAILABLE,
            MalformedInputException(1) to AnalysisFailure.INVALID_INPUT,
            IOException(secret) to AnalysisFailure.STORAGE_UNAVAILABLE,
            IllegalArgumentException(secret) to AnalysisFailure.STORAGE_UNAVAILABLE,
            TimeoutException(secret) to AnalysisFailure.TIMED_OUT,
        )
        for ((error, failure) in expected)
            assertEquals(failure, AnalysisFailureBoundary.classify(AdapterKind.STORAGE, error), error.javaClass.name)
    }

    @Test
    fun explicitClassificationWinsForEveryKindAndCarriesNoText() {
        for (kind in AdapterKind.entries) for (failure in AnalysisFailure.entries) {
            val error = ClassifiedFailureException(failure)
            assertEquals(failure, AnalysisFailureBoundary.classify(kind, error))
            assertNull(error.message)
            assertNull(error.cause)
            assertEquals(0, error.stackTrace.size)
            assertEquals("ClassifiedFailureException($failure)", error.toString())
        }
    }

    @Test
    fun classifiedStatesExposeNoThrowableText() {
        val failure = AnalysisFailureBoundary.classify(AdapterKind.TRANSPORT, IOException(secret))
        val state = AnalysisState.Failed(AnalysisCoordinator<String>().start(identity()), failure)
        assertFalse(state.toString().contains("backend-host"))
        assertFalse(state.toString().contains("abc123"))
        assertTrue(failure in AnalysisFailure.entries)
    }

    private fun identity() = AnalysisIdentity("draft", 1, "catalog", "graph", "rules", "prices")
}
