package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.storage.Store
import accounting.sync.Notion
import accounting.ui.Reminder
import android.app.Application
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.util.UUID

/** Non-exported harness. Never open the developer's own ledger, credentials or alarm list. */
class WindowTestActivity : MainActivity() {
    companion object {
        // Only the test APK can provide an in-process server and a disposable, pre-seeded store.
        internal var fixture: Pair<Store, (String) -> Notion>? = null
    }

    internal override val model: MobileModel by
        viewModels<IsolatedModel> {
            viewModelFactory {
                initializer {
                    IsolatedModel(application, intent.getBooleanExtra("test-legacy", false))
                }
            }
        }

    private class IsolatedModel(
        app: Application,
        private val legacy: Boolean,
        private val file: String = "window-test-${UUID.randomUUID()}.db",
        private val test: Pair<Store, (String) -> Notion>? = fixture,
    ) : MobileModel(app, test?.first ?: androidStore(app, file), notionClient = test?.second) {
        override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit

        override fun previousDatabase(): String? = if (legacy) "4".repeat(32) else null

        override fun previousSummary(weekly: Boolean) = false

        override fun secret(slot: String): String? =
            "fixture".takeIf { test != null && slot == "legacy" }

        override fun saveSecret(slot: String, value: String) = false

        override fun finishLegacyMigration(token: String) = error("Unexpected migration")

        override fun openNotionConnections() = error("Unexpected external navigation")

        override fun onCleared() {
            super.onCleared()
            getApplication<Application>().deleteDatabase(file)
        }
    }
}
