package app.pautas.core.io

import app.pautas.core.model.Score
import java.security.MessageDigest

/** O que fazer com uma partitura repetida. */
enum class Repeat { SKIP, REPLACE, KEEP }

/** A partitura repetida de outra: [same] quando a música é a mesma, falso quando só o título é igual. */
class Twin<T>(val of: T, val same: Boolean)

/** Partituras já conhecidas, para achar as repetidas. Cada uma é aberta só quando preciso e não fica na memória. */
class Shelf<T>(items: List<T>, private val title: (T) -> String, private val load: (T) -> Score) {
    private inner class Book(val item: T) {
        val key = key(title(item))
        val bars by lazy { runCatching { load(item).measures.size }.getOrNull() }
        val print by lazy { runCatching { print(load(item)) }.getOrNull() }
    }
    private val books = items.mapTo(mutableListOf()) { Book(it) }

    fun add(item: T) { books += Book(item) }

    fun find(s: Score): Twin<T>? {
        val print by lazy { runCatching { print(s) }.getOrNull() }; val key = key(s.title)
        return books.firstOrNull { it.bars == s.measures.size && print != null && it.print == print }?.let { Twin(it.item, true) }
            ?: books.firstOrNull { key.isNotEmpty() && it.key == key }?.let { Twin(it.item, false) }
    }

    /** [title] ou, se já houver, "título (2)", "título (3)"... */
    fun free(title: String): String = generateSequence(1) { it + 1 }.map { if (it == 1) title else "${title.replace(Regex(" \\(\\d+\\)$"), "")} ($it)" }.first { t -> t.isBlank() || books.none { it.key == key(t) } }

    companion object {
        private fun key(t: String) = t.trim().lowercase()

        /** Impressão da música sem o título. Passa pelo MusicXML e volta, para o que ele não leva (anotações, identificadores) não contar como diferença. */
        fun print(s: Score): String {
            var n = 0L; val back = MusicXml.read(Library.xml(s.copy(title = ""))) { ++n }.score
            return MessageDigest.getInstance("SHA-256").digest(Library.xml(back.copy(title = ""))).joinToString("") { "%02x".format(it) }
        }
    }
}

/** Nomes de arquivo sem repetir, contando os que já existem no destino. */
class FileNames(taken: Collection<String> = emptyList()) {
    private val used = taken.mapTo(HashSet()) { it.lowercase() }
    private fun safe(t: String, other: String) = t.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim(' ', '.').take(80).ifEmpty { other }

    fun next(title: String, folder: String = ""): String {
        val path = (if (folder.isEmpty()) "" else safe(folder, "Pasta") + "/") + safe(title, "Partitura")
        return generateSequence(1) { it + 1 }.map { if (it == 1) path else "$path ($it)" }.first { used.add(it.lowercase()) }
    }
}
