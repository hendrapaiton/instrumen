package id.instrumen.core.network

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

/**
 * Konfigurasi JSON kontrak Orkestra (`01` §10): toleran terhadap field respons
 * baru, tidak mengirim null eksplisit, dan tidak menulis nilai default.
 */
@OptIn(ExperimentalSerializationApi::class)
val OrkestraJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}
