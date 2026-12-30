package id.instrumen.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppResultTest {
    @Test
    fun success_exposes_value_and_no_error() {
        val result: AppResult<Int> = AppResult.Success(42)

        assertEquals(42, result.getOrNull())
        assertNull(result.errorOrNull())
    }

    @Test
    fun failure_exposes_error_and_no_value() {
        val error = AppError(kind = AppError.Kind.NETWORK, message = "offline", requestId = "req-1")
        val result: AppResult<String> = AppResult.Failure(error)

        assertNull(result.getOrNull())
        assertTrue(result.errorOrNull() === error)
    }
}
