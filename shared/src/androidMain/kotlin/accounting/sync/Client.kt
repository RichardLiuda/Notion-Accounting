package accounting.sync

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*

internal actual fun networkClient() =
    HttpClient(OkHttp) {
        ledgerDefaults()
        // Only Synchronizer can decide when a write with an uncertain outcome is safe to repeat.
        engine { config { retryOnConnectionFailure(false) } }
    }
