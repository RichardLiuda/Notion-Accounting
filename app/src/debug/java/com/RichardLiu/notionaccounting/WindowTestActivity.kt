package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.ui.Reminder
import android.app.Application
import java.util.UUID

/** Non-exported harness. Never open the developer's own ledger, credentials or alarm list. */
class WindowTestActivity : MainActivity() {
    private val database = "window-test-${UUID.randomUUID()}.db"

    internal override val model: MobileModel by lazy {
        IsolatedModel(application, database, intent.getBooleanExtra("test-legacy", false))
    }

    private class IsolatedModel(app: Application, file: String, private val legacy: Boolean) :
        MobileModel(app, androidStore(app, file)) {
        override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit

        override fun previousDatabase(): String? = if (legacy) "4".repeat(32) else null

        override fun previousSummary(weekly: Boolean) = false

        override fun secret(slot: String): String? = null

        override fun saveSecret(slot: String, value: String) = false

        override fun finishLegacyMigration(token: String) = error("Unexpected migration")

        override fun openNotionConnections() = error("Unexpected external navigation")
    }

    override fun onDestroy() {
        super.onDestroy()
        model.session.close()
        application.deleteDatabase(database)
    }
}
