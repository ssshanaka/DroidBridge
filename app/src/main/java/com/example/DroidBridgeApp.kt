package com.example

import android.app.Application
import com.example.data.local.DroidBridgeDatabase
import com.example.data.preferences.BridgeSettingsStore
import com.example.data.repository.BridgeRepository
import com.example.service.BridgeCoordinator

class DroidBridgeApp : Application() {

    lateinit var repository: BridgeRepository
        private set

    lateinit var coordinator: BridgeCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        val database = DroidBridgeDatabase.getInstance(this)
        val settingsStore = BridgeSettingsStore(this)
        repository = BridgeRepository(database.droidBridgeDao(), settingsStore)
        coordinator = BridgeCoordinator(this, repository)
        coordinator.initializeOnAppLaunch()
    }
}
