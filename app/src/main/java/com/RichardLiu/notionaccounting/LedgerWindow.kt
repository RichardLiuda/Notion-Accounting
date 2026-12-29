package com.RichardLiu.notionaccounting

import android.app.Application
import androidx.annotation.MainThread
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A tile can be the only window in this process. Share the writer and its sync queue even when an
 * activity is stopped or being recreated. The tile never installs activity callbacks.
 */
internal class LedgerWindow(application: Application) : AndroidViewModel(application) {
    private companion object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
        private var windows = 0
        private var closing: Job? = null

        @MainThread
        fun acquire(application: Application): MobileModel {
            closing?.cancel()
            closing = null
            val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            val model = ViewModelProvider(this, factory)[MobileModel::class.java]
            windows++
            return model
        }

        @MainThread
        fun release(model: MobileModel) {
            if (--windows != 0) return
            closing =
                model.viewModelScope.launch {
                    model.session.awaitPendingWrites()
                    if (windows == 0) viewModelStore.clear()
                }
        }
    }

    val model = acquire(application)

    override fun onCleared() = release(model)
}
