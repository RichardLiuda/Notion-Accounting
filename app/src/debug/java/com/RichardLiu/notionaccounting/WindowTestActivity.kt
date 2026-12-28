package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.ui.Reminder
import android.app.Application
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.util.UUID

/** Non-exported harness. Never open the developer's own ledger, credentials or alarm list. */
class WindowTestActivity : MainActivity() {
    internal override val model: MobileModel by viewModels<IsolatedModel> {
        viewModelFactory {
            initializer { IsolatedModel(application, intent.getBooleanExtra("test-legacy", false)) }
        }
    }

    private class IsolatedModel(
        app: Application,
        private val legacy: Boolean,
        private val file: String = "window-test-${UUID.randomUUID()}.db",
    ) : MobileModel(app, androidStore(app, file)) {
        override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit

        override fun previousDatabase(): String? = if (legacy) "4".repeat(32) else null

        override fun previousSummary(weekly: Boolean) = false

        override fun secret(slot: String): String? = null

        override fun saveSecret(slot: String, value: String) = false

        override fun finishLegacyMigration(token: String) = error("Unexpected migration")

        override fun openNotionConnections() = error("Unexpected external navigation")

        override fun onCleared() {
            super.onCleared()
            getApplication<Application>().deleteDatabase(file)
        }
    }
}
