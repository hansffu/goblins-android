package io.github.hansffu.goblins

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.domain.Contact
import io.github.hansffu.goblins.domain.ServerEntry
import io.github.hansffu.goblins.persistence.HostsDatabase
import io.github.hansffu.goblins.persistence.SavedHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HostsDatabaseTest {
    @Test fun duplicateEditRollsBackAndRemovingLastDoesNotReseed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, HostsDatabase::class.java).build()
        try {
            val dao = db.hosts()
            val first = SavedHost(ServerEntry("one", "desk", "dev", "pin", algorithm = "ssh-ed25519"))
            val second = SavedHost(ServerEntry("two", "lab", "dev", "other"))
            val seed = listOf(first, second)
            assertEquals(seed, dao.load(seed))
            dao.pause("one", true)
            dao.record("one", 42, 3, 1)
            assertTrue(runCatching { dao.replace("two", second.copy(fingerprint = "pin")) }.isFailure)
            assertEquals(listOf(first.copy(contact = Contact(42, 3, 1), paused = true), second), dao.load(seed))
            dao.replace("one", null)
            dao.replace("two", null)
            assertTrue(dao.load(seed).isEmpty())
        } finally {
            db.close()
        }
    }
}
