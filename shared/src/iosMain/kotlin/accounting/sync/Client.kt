package accounting.sync

import io.ktor.client.*
import io.ktor.client.engine.darwin.*

internal actual fun networkClient() = HttpClient(Darwin) { ledgerDefaults() }
