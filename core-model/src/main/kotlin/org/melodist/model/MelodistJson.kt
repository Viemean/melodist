package org.melodist.model

import kotlinx.serialization.json.Json

object MelodistJson {
    val default: Json = Json { ignoreUnknownKeys = true }

    val withDefaults: Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
}
