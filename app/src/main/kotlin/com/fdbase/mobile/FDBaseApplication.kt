package com.fdbase.mobile

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

class FDBaseApplication : Application() {
    val container: FdbAppContainer by lazy { FdbAppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container.crashHandler.install()
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    container.foregroundState.setForeground(true)
                }

                override fun onStop(owner: LifecycleOwner) {
                    container.foregroundState.setForeground(false)
                }
            },
        )
    }
}
