package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HomeWindowTasksTest {
    @Test fun `a second tap can reuse startup but Running waits for an actual frame`() {
        val tasks = HomeWindowTasks()
        val calc = tasks.start("calc", 21)
        assertEquals(21, tasks.taskFor("calc"))
        assertEquals(emptySet<String>(), tasks.running.value)
        calc.presented()
        val write = tasks.start("write", 22)
        write.presented()
        assertEquals(setOf("calc", "write"), tasks.running.value)
        calc.release()
        assertNull(tasks.taskFor("calc"))
        assertEquals(setOf("write"), tasks.running.value)
        assertEquals(22, tasks.taskFor("write"))
    }

    @Test fun `late callbacks from a removed task cannot affect a new session with the same ID`() {
        val tasks = HomeWindowTasks()
        val old = tasks.start("write", 32)
        old.presented()
        val new = tasks.start("write", 32)
        old.presented()
        assertEquals(emptySet<String>(), tasks.running.value)
        new.presented()
        old.release()
        assertEquals(32, tasks.taskFor("write"))
        assertEquals(setOf("write"), tasks.running.value)
        new.release()
        new.presented()
        assertNull(tasks.taskFor("write"))
        assertEquals(emptySet<String>(), tasks.running.value)
    }
}
