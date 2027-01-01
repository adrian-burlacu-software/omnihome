package com.phoshdroid.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Main-thread index of live documents. Never holds an Activity or a guest process.
 * A task in Recents alone is not proof that its Linux client is still alive. */
internal class HomeWindowTasks {
    private val owners = mutableMapOf<String, Owner>()
    private val visible = MutableStateFlow<Set<String>>(emptySet())
    val running = visible.asStateFlow()

    fun taskFor(id: String): Int? = owners[id]?.task

    fun start(id: String, task: Int) = Owner(id, task).also {
        owners[id] = it
        visible.value -= id
    }

    inner class Owner(private val id: String, val task: Int) {
        fun presented() {
            if (owners[id] === this) visible.value += id
        }

        fun release() {
            if (owners[id] === this) {
                owners.remove(id)
                visible.value -= id
            }
        }
    }

    companion object {
        val live = HomeWindowTasks()
    }
}
