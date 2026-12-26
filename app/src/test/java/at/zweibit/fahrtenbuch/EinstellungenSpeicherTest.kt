package at.zweibit.fahrtenbuch

import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import at.zweibit.fahrtenbuch.data.EinstellungenSpeicher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Beschädigte Einstellungsdatei (Handy hart ausgegangen): Die App muss trotzdem starten. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EinstellungenSpeicherTest {
    @get:Rule
    val ordner = TemporaryFolder()
    private lateinit var datei: File
    private val erster = stringPreferencesKey("a_code")
    private val zweiter = stringPreferencesKey("b_orte")

    @Before
    fun vorbereiten() {
        datei = File(ordner.root, "einstellungen.preferences_pb")
    }

    private fun <T> mit(block: suspend (CoroutineScope) -> T): T = runBlocking {
        val job = Job()
        try {
            block(CoroutineScope(Dispatchers.IO + job))
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun lesen(): Preferences = mit { EinstellungenSpeicher.oeffnen(datei, it).data.first() }

    private fun schreiben() = mit { s ->
        val store = EinstellungenSpeicher.oeffnen(datei, s)
        store.edit { it[erster] = "geheim" }
        store.edit { it[zweiter] = "x".repeat(300) }
    }

    @Test
    fun `heile Datei bleibt ohne Hinweis`() {
        schreiben()
        val p = lesen()
        assertEquals("geheim", p[erster])
        assertNull(p[EinstellungenSpeicher.BESCHAEDIGT])
    }

    @Test
    fun `ohne Behandlung stuerzt eine genullte Datei ab - der gemeldete Fehler`() {
        datei.writeBytes(ByteArray(500))
        assertThrows(CorruptionException::class.java) {
            mit { s -> PreferenceDataStoreFactory.create(scope = s) { datei }.data.first() }
        }
    }

    @Test
    fun `genullte Datei beginnt leer mit Hinweis und bleibt danach benutzbar`() {
        val kaputt = ByteArray(500)
        datei.writeBytes(kaputt)
        val p = lesen()
        assertEquals(setOf(EinstellungenSpeicher.BESCHAEDIGT), p.asMap().keys)
        assertArrayEquals(kaputt, File(ordner.root, datei.name + ".defekt").readBytes())
        schreiben()
        assertEquals("geheim", lesen()[erster])
        assertEquals(true, lesen()[EinstellungenSpeicher.BESCHAEDIGT])
    }

    @Test
    fun `lesbare Eintraege am Anfang werden an jeder Schadstelle gerettet`() {
        schreiben()
        val heil = datei.readBytes()
        val vorne = mutableSetOf<Preferences.Key<*>>()
        for (ab in heil.indices step 7) {
            datei.writeBytes(heil.copyOf().also { it.fill(0, ab, it.size) } + ByteArray(8))
            val p = lesen()
            assertEquals("ab $ab", true, p[EinstellungenSpeicher.BESCHAEDIGT])
            // Nie halbe Werte übernehmen
            p[erster]?.let { assertEquals("geheim", it); vorne += erster }
            p[zweiter]?.let { assertEquals("x".repeat(300), it); vorne += zweiter }
        }
        assertTrue("mindestens der vordere Eintrag wird gerettet", vorne.isNotEmpty())
        assertEquals("keine Reste der Rettung", 2, ordner.root.listFiles()!!.size)
    }
}
