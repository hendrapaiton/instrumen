package id.instrumen.features.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetentionPolicyTest {

    private val nowMillis = 10L * 24 * 60 * 60 * 1000

    @Test
    fun cutoffsRespectRetentionDays() {
        val plan = RetentionPolicy.plan(
            nowMillis = nowMillis,
            usageRetentionDays = 7,
            responseRetentionDays = 2,
            embeddingHistoryEnabled = true,
            completionHistoryEnabled = true
        )
        assertEquals(3L * 24 * 60 * 60 * 1000, plan.usageCutoffMillis)
        assertEquals(8L * 24 * 60 * 60 * 1000, plan.responseCutoffMillis)
        assertEquals(3L * 24 * 60 * 60 * 1000, plan.embeddingCutoffMillis)
        assertEquals(3L * 24 * 60 * 60 * 1000, plan.completionCutoffMillis)
    }

    @Test
    fun optInOffYieldsNullCutoffs() {
        val plan = RetentionPolicy.plan(
            nowMillis = nowMillis,
            usageRetentionDays = 7,
            responseRetentionDays = 2,
            embeddingHistoryEnabled = false,
            completionHistoryEnabled = false
        )
        assertNull(plan.embeddingCutoffMillis)
        assertNull(plan.completionCutoffMillis)
    }

    @Test
    fun orphanFilesAreBinFilesWithoutMatchingStorageKey() {
        val orphans = orphanCredentialFiles(
            fileNames = listOf("known.bin", "a_b.bin", "ghost.bin", "catatan.txt"),
            storageKeys = listOf("known", "a/b")
        )
        assertEquals(listOf("ghost.bin"), orphans)
    }

    @Test
    fun orphanFilesEmptyInputsAreSafe() {
        assertEquals(emptyList<String>(), orphanCredentialFiles(emptyList(), emptyList()))
        assertEquals(
            listOf("x.bin"),
            orphanCredentialFiles(listOf("x.bin"), emptyList())
        )
    }
}
