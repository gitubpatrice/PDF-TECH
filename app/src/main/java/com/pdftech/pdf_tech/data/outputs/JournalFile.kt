package com.pdftech.pdf_tech.data.outputs

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Un journal de reprise (R-19) : une ligne par fait, ajoutée puis synchronisée. Rien ne s'y réécrit jamais, et une mort
 * pendant l'ajout ne peut perdre que la dernière ligne, dont le fait n'a pas eu lieu.
 */
internal class JournalFile(private val file: File) {
    fun append(fact: JSONObject) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { target ->
            target.write("$fact\n".toByteArray())
            target.fd.sync()
        }
    }

    /** Ce que [tell] tire des faits notés, sans la ligne qu'une mort a coupée ; nul si le journal n'est plus là, ou se tait. */
    fun <T : Any> read(tell: (List<JSONObject>) -> T?): T? = try {
        tell(file.readLines().mapNotNull(::parse))
    } catch (expected: IOException) {
        null
    } catch (expected: JSONException) {
        null
    }

    /** Faux si même la première ligne n'a pas été finie : aucun fait n'a donc suivi. */
    fun isStarted(): Boolean = '\n' in file.readText()

    fun exists(): Boolean = file.exists()

    fun delete() {
        file.delete()
    }

    private fun parse(line: String): JSONObject? = try {
        JSONObject(line)
    } catch (expected: JSONException) {
        null
    }
}
