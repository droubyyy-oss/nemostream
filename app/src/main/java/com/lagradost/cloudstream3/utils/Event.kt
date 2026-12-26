package com.lagradost.cloudstream3.utils

/** See CloudStreamApp.kt. */
class Event<T> {
    private val observers = mutableSetOf<(T) -> Unit>()

    val size: Int get() = observers.size

    operator fun plusAssign(observer: (T) -> Unit) { synchronized(observers) { observers.add(observer) } }

    operator fun minusAssign(observer: (T) -> Unit) { synchronized(observers) { observers.remove(observer) } }

    /** One extension's failure must not reach the others or the app. */
    operator fun invoke(value: T) {
        synchronized(observers) { observers.toList() }.forEach { observer ->
            try { observer(value) } catch (t: Throwable) { android.util.Log.w("Cs3", "event: $t") }
        }
    }
}
