package dev.moduled.manager.ui

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore

/** A foreground task owns this session even if the user dismisses the host Activity. */
object PatcherSession {
    private val store = ViewModelStore()

    fun get(application: Application): PatcherViewModel = ViewModelProvider(
        store, ViewModelProvider.AndroidViewModelFactory.getInstance(application),
    )[PatcherViewModel::class.java]
}
