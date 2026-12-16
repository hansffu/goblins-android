package io.github.hansffu.goblins

import androidx.room.Room
import io.github.hansffu.goblins.persistence.tailnetMigration
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.domain.Contact
import io.github.hansffu.goblins.domain.ServerEntry
import io.github.hansffu.goblins.persistence.HostsDatabase
import io.github.hansffu.goblins.persistence.SavedHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HostsDatabaseTest {
    @Test fun migratingSavedHostsKeepsDirectRouteAndTrust() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "hosts-migration-${java.util.UUID.randomUUID()}.db"
        try {
            context.openOrCreateDatabase(name, 0, null).use {
                it.execSQL("""CREATE TABLE SavedHost (id TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL,
                    user TEXT NOT NULL, fingerprint TEXT NOT NULL, keyAlias TEXT, algorithm TEXT,
                    paused INTEGER NOT NULL DEFAULT 0, time INTEGER, goblins INTEGER, waiting INTEGER)""")
                it.execSQL("CREATE UNIQUE INDEX index_SavedHost_label ON SavedHost(label)")
                it.execSQL("CREATE UNIQUE INDEX index_SavedHost_fingerprint ON SavedHost(fingerprint)")
                it.execSQL("CREATE TABLE Initialized (version INTEGER NOT NULL PRIMARY KEY)")
                it.execSQL("INSERT INTO SavedHost VALUES ('1','desk','dev','pin','alias','rsa',1,42,3,1)")
                it.version = 2
            }
            val db = Room.databaseBuilder(context, HostsDatabase::class.java, name)
                .addMigrations(tailnetMigration).build()
            try {
                val row = db.hosts().all().single()
                assertEquals(ServerEntry("1", "desk", "dev", "pin", "alias", "rsa"), row.entry())
                assertTrue(row.paused)
                assertEquals(Contact(42, 3, 1), row.contact)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun duplicateEditRollsBackAndRemovingLastDoesNotReseed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, HostsDatabase::class.java).build()
        try {
            val dao = db.hosts()
            val first = SavedHost(ServerEntry("one", "desk", "dev", "pin", algorithm = "ssh-ed25519", embedded = true))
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
