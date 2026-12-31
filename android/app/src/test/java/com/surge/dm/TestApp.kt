package com.surge.dm

import com.surge.dm.engine.Updates

/** Robolectric starts this one instead of [App], because of its name. Tests don't ask GitHub for a new version of Surge. */
class TestApp : App() {
    override fun onCreate() {
        Updates.byItself = false
        super.onCreate()
    }
}
