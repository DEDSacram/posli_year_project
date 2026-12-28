package cz.bazar.android.util

import android.content.Context
import java.io.File

/**
 * Data čekající na výsledek jiné obrazovky (např. export, než uživatel v systémovém
 * dialogu vybere, kam ho uložit). Když se mezitím obrazovka znovu vytvoří (otočení
 * telefonu, systém aplikaci na pozadí ukončí), proměnná v paměti by se ztratila —
 * soubor v cache aplikace přežije. Do `Bundle` se velká data dávat nesmí
 * (limit ~1 MB, jinak `TransactionTooLargeException`).
 */
object PendingFile {

    private fun file(context: Context, key: String): File =
        File(File(context.cacheDir, "pending").apply { mkdirs() }, key)

    fun put(context: Context, key: String, bytes: ByteArray) {
        file(context, key).writeBytes(bytes)
    }

    /** Vrátí data a soubor smaže; null, když nic nečeká. */
    fun take(context: Context, key: String): ByteArray? {
        val f = file(context, key)
        if (!f.exists()) return null
        return try {
            f.readBytes()
        } catch (_: Exception) {
            null
        } finally {
            f.delete()
        }
    }

    fun clear(context: Context, key: String) {
        file(context, key).delete()
    }
}