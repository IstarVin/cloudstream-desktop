package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.utils.Event

/** The app's main screen, for the events plugins raise on it. Nothing listens here. */
class MainActivity {
    companion object {
        val afterPluginsLoadedEvent = Event<Boolean>()
        val reloadHomeEvent = Event<Boolean>()
    }
}
