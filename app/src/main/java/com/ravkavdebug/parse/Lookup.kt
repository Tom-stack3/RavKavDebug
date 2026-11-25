package com.ravkavdebug.parse

/**
 * Cardpeek's Rav-Kav lookup tables (etc/ravkav-strings.lua, GPLv3), converted by
 * tools/cardpeek_strings.py into the resource ravkav-strings.tsv: TABLE \t KEY \t VALUE.
 */
object Lookup {
    private val tables: Map<String, Map<String, String>> by lazy {
        val stream = Lookup::class.java.getResourceAsStream("/ravkav-strings.tsv") ?: return@lazy emptyMap()
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.mapNotNull { l -> l.split('\t').takeIf { it.size == 3 } }
                .groupBy({ it[0] }, { it[1] to it[2] })
                .mapValues { (_, v) -> v.toMap() }
        }
    }

    fun get(table: String, key: Long): String? = tables[table]?.get(key.toString())
    fun get(table: String, key: String): String? = tables[table]?.get(key)
    fun size(table: String): Int = tables[table]?.size ?: 0

    /** A name, unless the table only says "undefined" / repeats the number. */
    fun name(table: String, key: Long): String? =
        get(table, key)?.takeUnless { it.startsWith("undefined") || it == key.toString() }
}
