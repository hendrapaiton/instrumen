package id.instrumen.core.common

/**
 * Sumber waktu terpusat. Implementasi produksi membaca waktu dinding perangkat;
 * test menggunakan fake terdeterministik untuk TTL, retry-after, dan retensi.
 */
fun interface Clock {
    fun nowMillis(): Long
}

object SystemClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
