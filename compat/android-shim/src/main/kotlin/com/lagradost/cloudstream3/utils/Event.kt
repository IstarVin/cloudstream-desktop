package com.lagradost.cloudstream3.utils

/** The app's listener list. */
class Event<T> {
    private val observers = java.util.concurrent.CopyOnWriteArraySet<(T) -> Unit>()

    operator fun plusAssign(observer: (T) -> Unit) {
        observers.add(observer)
    }

    operator fun minusAssign(observer: (T) -> Unit) {
        observers.remove(observer)
    }

    operator fun invoke(value: T) {
        observers.forEach { it(value) }
    }
}
