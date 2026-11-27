package com.ravkavdebug.parse

/**
 * Lookup tables, TABLE 	 KEY 	 VALUE:
 * - ravkav-strings.tsv: cardpeek's Rav-Kav tables (etc/ravkav-strings.lua, GPLv3), converted by
 *   tools/cardpeek_strings.py.
 * - gtfs.tsv: AGENCY, STOP and ROUTE from the Ministry of Transport GTFS feed, built by
 *   tools/gtfs_tables.py.
 */
object Lookup {
    private val tables: Map<String, Map<String, String>> by lazy {
        listOf("/ravkav-strings.tsv", "/gtfs.tsv").flatMap { res ->
            val stream = Lookup::class.java.getResourceAsStream(res) ?: return@flatMap emptyList()
            stream.bufferedReader(Charsets.UTF_8).useLines { lines -> lines.mapNotNull { l -> l.split('	').takeIf { it.size == 3 } }.toList() }
        }.groupBy({ it[0] }, { it[1] to it[2] }).mapValues { (_, v) -> v.toMap() }
    }

    /** GTFS stop name and city for a stop code, e.g. "יהודית · תל אביב יפו". */
    fun stop(code: Long): String? = get("STOP", code)?.let(::isolate)
    /** GTFS route for an operator's public line number: "A ⇄ B (+n more variants)". */
    fun route(agency: Long, line: Long): String? = get("ROUTE", "$agency.$line")?.let(::isolate)

    /**
     * Wraps Hebrew in Unicode first-strong isolates (U+2068 … U+2069) so that, inside an English
     * line, "name · city" keeps its own right-to-left order instead of the parts being swapped.
     */
    fun isolate(s: String): String = if (s.any { it in '\u0590'..'\u05FF' }) "\u2068$s\u2069" else s

    fun get(table: String, key: Long): String? = tables[table]?.get(key.toString())
    fun get(table: String, key: String): String? = tables[table]?.get(key)
    fun size(table: String): Int = tables[table]?.size ?: 0

    /** A name, unless the table only says "undefined" / repeats the number. */
    fun name(table: String, key: Long): String? =
        get(table, key)?.takeUnless { it.startsWith("undefined") || it == key.toString() }
}
