package io.github.krlooo.nebula

import android.app.Application

class NebulaApp : Application() {
    /** Replaced by tests, which have no Android keystore. */
    lateinit var graph: AppGraph

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}
