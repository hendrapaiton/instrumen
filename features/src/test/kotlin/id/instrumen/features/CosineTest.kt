package id.instrumen.features

import id.instrumen.features.domain.cosineSimilarity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CosineTest {

    @Test
    fun identicalVectorsCosineIsOne() {
        val result = cosineSimilarity(floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 2f, 3f))
        assertTrue(result.toString(), result != null)
        assertEquals(1.0, result!!, 1e-6)
    }

    @Test
    fun orthogonalVectorsCosineIsZero() {
        val result = cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f))
        assertEquals(0.0, result!!, 1e-6)
    }

    @Test
    fun oppositeVectorsCosineIsMinusOne() {
        val result = cosineSimilarity(floatArrayOf(1f, 2f), floatArrayOf(-1f, -2f))
        assertEquals(-1.0, result!!, 1e-6)
    }

    @Test
    fun zeroVectorIsUndefined() {
        assertNull(cosineSimilarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)))
        assertNull(cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 0f)))
    }

    @Test
    fun dimensionMismatchIsUndefined() {
        assertNull(cosineSimilarity(floatArrayOf(1f, 2f), floatArrayOf(1f, 2f, 3f)))
        assertNull(cosineSimilarity(floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 2f)))
    }

    @Test
    fun nonFiniteIsUndefined() {
        assertNull(cosineSimilarity(floatArrayOf(Float.NaN, 1f), floatArrayOf(1f, 1f)))
        assertNull(cosineSimilarity(floatArrayOf(1f, 1f), floatArrayOf(Float.POSITIVE_INFINITY, 1f)))
    }
}
