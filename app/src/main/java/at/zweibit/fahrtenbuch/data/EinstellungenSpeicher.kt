package at.zweibit.fahrtenbuch.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Datei der Einstellungen. Geht das Handy hart aus (Akku leer, erzwungener Neustart), kann sie beschädigt
 * zurückbleiben. Dann startet die App trotzdem: Lesbare Einträge werden übernommen, der Rest beginnt leer,
 * und [BESCHAEDIGT] sorgt für einen Hinweis. Die Fahrten liegen in der Datenbank und sind nicht betroffen.
 */
internal object EinstellungenSpeicher {
    val BESCHAEDIGT = booleanPreferencesKey("einstellungen_beschaedigt")

    @Volatile
    private var instanz: DataStore<Preferences>? = null

    /** Je Prozess darf es nur einen Speicher für die Datei geben. */
    fun holen(context: Context): DataStore<Preferences> = instanz ?: synchronized(this) {
        instanz ?: oeffnen(
            context.applicationContext.preferencesDataStoreFile("einstellungen"),
            CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ).also { instanz = it }
    }

    fun oeffnen(datei: File, scope: CoroutineScope): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { fehler ->
            Log.e("Fahrtenbuch", "Einstellungen beschädigt", fehler)
            // Darf nie scheitern, sonst ließe sich die App wieder nicht öffnen
            val gerettet = runCatching { retten(datei) }.getOrDefault(emptyPreferences())
            gerettet.toMutablePreferences().apply { this[BESCHAEDIGT] = true }
        },
        scope = scope,
        produceFile = { datei },
    )

    private fun retten(datei: File): Preferences {
        val inhalt = datei.readBytes()
        // Original aufheben, falls sich später doch noch etwas daraus lesen lässt
        runCatching { File(datei.parentFile, datei.name + ".defekt").writeBytes(inhalt) }
        for (ende in eintragsEnden(inhalt).asReversed()) {
            val p = runCatching { lesen(datei, inhalt.copyOf(ende)) }.getOrNull() ?: continue
            // Mitten im Text genullte Einträge wären unbrauchbar (z. B. Code der Online-Sicherung)
            return p.toMutablePreferences().apply {
                p.asMap().filterValues { it is String && '\u0000' in it }.keys.forEach { remove(it) }
            }
        }
        return emptyPreferences()
    }

    /** Enden der vollständigen Einträge am Dateianfang (Protobuf: Kennung 0x0A, Länge als Varint, Inhalt). */
    private fun eintragsEnden(b: ByteArray): List<Int> {
        val enden = mutableListOf<Int>()
        var pos = 0
        while (pos < b.size && b[pos] == 0x0A.toByte()) {
            pos++
            var laenge = 0L
            var schub = 0
            while (true) {
                if (pos >= b.size || schub > 28) return enden
                val x = b[pos++].toInt()
                laenge = laenge or ((x and 0x7F).toLong() shl schub)
                if (x and 0x80 == 0) break
                schub += 7
            }
            if (laenge > b.size - pos) return enden
            pos += laenge.toInt()
            enden += pos
        }
        return enden
    }

    private fun lesen(datei: File, inhalt: ByteArray): Preferences {
        val tmp = File.createTempFile("rettung", ".preferences_pb", datei.parentFile)
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            tmp.writeBytes(inhalt)
            return runBlocking { PreferenceDataStoreFactory.create(scope = scope) { tmp }.data.first() }
        } finally {
            scope.cancel()
            tmp.delete()
        }
    }
}
