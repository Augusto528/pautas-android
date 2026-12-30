package app.pautas.core.io

import app.pautas.core.model.*
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** MusicXML 4.0 (score-partwise). */
object MusicXml {
    // ------------------------------------------------------------ exportação

    private val KINDS = linkedMapOf("" to "major", "m" to "minor", "7" to "dominant", "7M" to "major-seventh", "m7" to "minor-seventh", "°" to "diminished", "°7" to "diminished-seventh", "+" to "augmented", "+7" to "augmented-seventh",
        "m7b5" to "half-diminished", "m(7M)" to "major-minor", "6" to "major-sixth", "m6" to "minor-sixth", "9" to "dominant-ninth", "7M(9)" to "major-ninth", "m9" to "minor-ninth", "11" to "dominant-11th", "m11" to "minor-11th", "13" to "dominant-13th", "sus2" to "suspended-second", "sus4" to "suspended-fourth", "5" to "power")

    private fun harmony(staff: Int, text: String): String {
        val (root, kind, bass) = Chords.parts(text)!!
        fun note(tag: String, s: String) = Chords.pitch(s).let { p -> "<$tag><$tag-step>${s[0]}</$tag-step>${if (p.alter != 0) "<$tag-alter>${p.alter}</$tag-alter>" else ""}</$tag>" }
        return "<harmony>${note("root", root)}<kind text=\"$kind\">${KINDS[kind] ?: "other"}</kind>${bass?.let { note("bass", it) } ?: ""}<staff>${staff + 1}</staff></harmony>"
    }

    private fun clef(staff: Int, c: Clef) = "<clef number=\"${staff + 1}\"><sign>${c.sign.xml}</sign>${if (c.sign == Sign.PERCUSSION) "" else "<line>${c.line}</line>"}${if (c.octave != 0) "<clef-octave-change>${c.octave}</clef-octave-change>" else ""}</clef>"

    fun write(source: Score, ids: () -> Long): String {
        val score = source.inConcert(false).completed(ids)
        val sb = StringBuilder()
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun l(s: String) { sb.append(s).append('\n') }
        l("""<?xml version="1.0" encoding="UTF-8"?>""")
        l("""<!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 4.0 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">""")
        l("""<score-partwise version="4.0">""")
        l("<work><work-title>${esc(score.title)}</work-title></work>")
        l("""<identification><creator type="composer">${esc(score.composer)}</creator><encoding><software>Pautas</software></encoding></identification>""")
        l("<part-list>")
        score.parts.forEachIndexed { i, p ->
            l("""<score-part id="P${i + 1}"><part-name>${esc(p.name)}</part-name><part-abbreviation>${esc(p.inst.abbr)}</part-abbreviation>""")
            l("""<score-instrument id="P${i + 1}-I1"><instrument-name>${esc(p.inst.label)}</instrument-name></score-instrument>""")
            l("""<midi-instrument id="P${i + 1}-I1"><midi-channel>${if (p.inst.drums) 10 else i % 9 + 1}</midi-channel><midi-program>${p.inst.program + 1}</midi-program><volume>${(p.volume * 100).toInt()}</volume><pan>${((p.pan - .5f) * 180).toInt()}</pan></midi-instrument></score-part>""")
        }
        l("</part-list>")
        score.parts.forEachIndexed { pi, part ->
            l("""<part id="P${pi + 1}">""")
            val starts = part.staves.map { st -> st.spans.withIndex().groupBy { it.value.start } }
            val ends = part.staves.map { st -> st.spans.withIndex().groupBy { it.value.end } }
            val tieIn = HashMap<Pair<Int, Int>, Set<Pitch>>(); val words = HashMap<Triple<Int, Int, Int>, Boolean>()     // palavra ainda aberta, por pauta, voz e estrofe
            for (m in score.measures.indices) {
                val info = score.measures[m]
                l("""<measure number="${m + 1}"${if (info.length != null) " implicit=\"yes\"" else ""}>""")
                if (info.repeatStart || info.volta != null && info.volta != score.measures.getOrNull(m - 1)?.volta) {
                    sb.append("""<barline location="left">""")
                    if (info.volta != null && info.volta != score.measures.getOrNull(m - 1)?.volta) sb.append("""<ending number="${info.volta}" type="start"/>""")
                    if (info.repeatStart) sb.append("""<repeat direction="forward"/>""")
                    l("</barline>")
                }
                val clefs = part.staves.map { if (m == 0) it.clefs[0] else it.bars[m].clef }
                val time = info.time ?: if (m == 0) score.times[0] else null
                val key = if (m == 0 || info.key != null) score.writtenKey(part, m) else null
                if (m == 0 || time != null || key != null || clefs.any { it != null }) {
                    sb.append("<attributes>")
                    if (m == 0) sb.append("<divisions>$TPQ</divisions>")
                    key?.let { sb.append("<key><fifths>$it</fifths></key>") }
                    time?.let { sb.append("<time${if (it.symbol) if (it.unit == 2) " symbol=\"cut\"" else " symbol=\"common\"" else ""}><beats>${it.beats}</beats><beat-type>${it.unit}</beat-type></time>") }
                    if (m == 0) sb.append("<staves>${part.staves.size}</staves>")
                    clefs.forEachIndexed { i, c -> c?.let { sb.append(clef(i, it)) } }
                    if (m == 0 && part.inst.semis != 0) {
                        val o = part.inst.semis / 12
                        sb.append("<transpose><diatonic>${part.inst.steps - 7 * o}</diatonic><chromatic>${part.inst.semis - 12 * o}</chromatic>${if (o != 0) "<octave-change>$o</octave-change>" else ""}</transpose>")
                    }
                    l("</attributes>")
                }
                if (pi == 0 && (info.bpm != null || info.tempoText != null)) {
                    sb.append("""<direction placement="above">""")
                    info.tempoText?.let { sb.append("""<direction-type><words font-weight="bold">${esc(it)}</words></direction-type>""") }
                    info.bpm?.let { sb.append("<direction-type><metronome><beat-unit>quarter</beat-unit><per-minute>$it</per-minute></metronome></direction-type>") }
                    info.bpm?.let { sb.append("""<sound tempo="$it"/>""") }
                    l("</direction>")
                }
                if (pi == 0) info.rehearsal?.let { l("""<direction placement="above"><direction-type><rehearsal>${esc(it)}</rehearsal></direction-type></direction>""") }
                if (pi == 0) info.swing?.let { l("""<direction placement="above"><direction-type><words>${if (it) "Swing" else "Straight"}</words></direction-type><sound><swing>${if (it) "<first>2</first><second>1</second><swing-type>eighth</swing-type>" else "<straight/>"}</swing></sound></direction>""") }
                fun sign(type: String, sound: String) = l("""<direction placement="above"><direction-type>$type</direction-type><sound $sound/></direction>""")
                if (pi == 0 && info.segno) sign("<segno/>", "segno=\"segno\"")
                if (pi == 0 && info.coda) sign("<coda/>", "coda=\"coda\"")
                val cap = score.capacity(m)
                var back = 0
                part.staves.forEachIndexed { si, st ->
                    // claves no meio e cifras: avança até cada uma e volta ao início antes das notas da pauta
                    (st.bars[m].changes.map { it.tick to "<attributes>${clef(si, it.clef)}</attributes>" } + st.bars[m].chords.map { it.tick to harmony(si, it.text) }).sortedBy { it.first }.takeIf { it.isNotEmpty() }?.let { cs ->
                        if (back > 0) l("<backup><duration>$back</duration></backup>")
                        var at = 0
                        for ((tick, xml) in cs) { if (tick > at) l("<forward><duration>${tick - at}</duration></forward>"); at = tick; l(xml) }
                        back = at
                    }
                    st.bars[m].voices.forEachIndexed voices@{ vi, v ->
                        if (vi > 0 && v.isEmpty()) return@voices
                        if (back > 0) l("<backup><duration>$back</duration></backup>")
                        val tail = "<voice>${si * 4 + vi + 1}</voice>"
                        val staff = "<staff>${si + 1}</staff>"
                        if (v.isEmpty()) { l("<note><rest measure=\"yes\"/><duration>$cap</duration>$tail$staff</note>"); back = cap; return@voices }
                        v.forEachIndexed { ei, e ->
                            fun dir(place: String, body: String) = l("""<direction placement="$place"><direction-type>$body</direction-type>$tail$staff</direction>""")
                            e.text?.let { dir("above", """<words font-style="italic">${esc(it)}</words>""") }
                            e.dynamic?.let { dir("below", "<dynamics><${it.xml}/></dynamics>") }
                            starts[si][e.id].orEmpty().filter { it.value.type.wedge }.forEach { dir("below", """<wedge type="${it.value.type.name.lowercase()}" number="${it.index % 6 + 1}"/>""") }
                            starts[si][e.id].orEmpty().filter { it.value.type.octave != 0 }.forEach { dir(if (it.value.type.octave > 0) "above" else "below", """<octave-shift type="${if (it.value.type.octave > 0) "down" else "up"}" size="8" number="${it.index % 6 + 1}"/>""") }
                            for (g in e.graces) l("""<note><grace${if (e.graces.size == 1) " slash=\"yes\"" else ""}/>""" +
                                (if (part.inst.drums) "<unpitched><display-step>${"CDEFGAB"[g.step]}</display-step><display-octave>${g.octave}</display-octave></unpitched>"
                                else "<pitch><step>${"CDEFGAB"[g.step]}</step>${if (g.alter != 0) "<alter>${g.alter}</alter>" else ""}<octave>${g.octave}</octave></pitch>") + "$tail<type>${if (e.graces.size == 1) "eighth" else "16th"}</type>$staff</note>")
                            val lyric = e.lyrics.withIndex().filter { it.value.isNotEmpty() }.joinToString("") { (i, t) ->
                                val open = words.put(Triple(si, vi, i), t.endsWith("-") || t == "_" && words[Triple(si, vi, i)] == true) == true
                                """<lyric number="${i + 1}">""" + (if (t == "_") """<extend type="continue"/>""" else "<syllabic>${if (t.endsWith("-")) if (open) "middle" else "begin" else if (open) "end" else "single"}</syllabic><text>${esc(t.removeSuffix("-"))}</text>") + "</lyric>" }
                            val t = e.dur.tuplet
                            val from = tieIn[si to vi].orEmpty()
                            val shape = buildString {
                                append("<type>${e.dur.base.xml}</type>"); repeat(e.dur.dots) { append("<dot/>") }
                            }
                            val mod = t?.let { "<time-modification><actual-notes>${it.actual}</actual-notes><normal-notes>${it.normal}</normal-notes></time-modification>" } ?: ""
                            val shared = buildString {
                                if (t != null && v.getOrNull(ei - 1)?.dur?.tuplet?.id != t.id) append("""<tuplet type="start"/>""")
                                if (t != null && v.getOrNull(ei + 1)?.dur?.tuplet?.id != t.id) append("""<tuplet type="stop"/>""")
                                ends[si][e.id].orEmpty().filter { it.value.type == SpanType.SLUR }.forEach { append("""<slur type="stop" number="${it.index % 6 + 1}"/>""") }
                                starts[si][e.id].orEmpty().filter { it.value.type == SpanType.SLUR }.forEach { append("""<slur type="start" number="${it.index % 6 + 1}"/>""") }
                                val art = e.articulations.filter { it != Articulation.FERMATA && it != Articulation.TRILL }
                                if (Articulation.TRILL in e.articulations || e.tremolo > 0) append("<ornaments>${if (Articulation.TRILL in e.articulations) "<trill-mark/>" else ""}${if (e.tremolo > 0) "<tremolo type=\"single\">${e.tremolo}</tremolo>" else ""}</ornaments>")
                                if (art.isNotEmpty()) append("<articulations>${art.joinToString("") { "<${it.xml}/>" }}</articulations>")
                                if (Articulation.FERMATA in e.articulations) append("<fermata/>")
                            }
                            if (e.isRest) l("<note><rest/><duration>${e.ticks}</duration>$tail$shape$mod$staff${if (shared.isEmpty()) "" else "<notations>$shared</notations>"}</note>")
                            else e.notes.forEachIndexed { ni, n ->
                                val p = n.pitch
                                val stop = p in from
                                sb.append("<note>"); if (ni > 0) sb.append("<chord/>")
                                if (part.inst.drums) sb.append("<unpitched><display-step>${"CDEFGAB"[p.step]}</display-step><display-octave>${p.octave}</display-octave></unpitched>")
                                else sb.append("<pitch><step>${"CDEFGAB"[p.step]}</step>${if (p.alter != 0) "<alter>${p.alter}</alter>" else ""}<octave>${p.octave}</octave></pitch>")
                                sb.append("<duration>${e.ticks}</duration>")
                                if (stop) sb.append("""<tie type="stop"/>"""); if (n.tie) sb.append("""<tie type="start"/>""")
                                sb.append(tail).append(shape).append(mod)
                                if (part.inst.drums && Instrument.drumCross(p)) sb.append(if (p.diatonic == 39 && p.alter > 0) "<notehead>circle-x</notehead>" else "<notehead>x</notehead>")        // chimbal aberto
                                sb.append(staff)
                                val nots = (if (stop) """<tied type="stop"/>""" else "") + (if (n.tie) """<tied type="start"/>""" else "") + if (ni == 0) shared else ""
                                if (nots.isNotEmpty()) sb.append("<notations>$nots</notations>")
                                if (ni == 0) sb.append(lyric)
                                l("</note>")
                            }
                            ends[si][e.id].orEmpty().filter { it.value.type.wedge }.forEach { dir("below", """<wedge type="stop" number="${it.index % 6 + 1}"/>""") }
                            ends[si][e.id].orEmpty().filter { it.value.type.octave != 0 }.forEach { dir("below", """<octave-shift type="stop" size="8" number="${it.index % 6 + 1}"/>""") }
                            tieIn[si to vi] = e.notes.filter { it.tie }.map { it.pitch }.toSet()
                        }
                        back = v.sumOf { it.ticks }
                    }
                }
                if (pi == 0) {
                    if (info.fine) sign("<words>Fine</words>", "fine=\"yes\"")
                    if (info.toCoda) sign("<words>To Coda</words>", "tocoda=\"coda\"")
                    info.jump?.let { sign("<words>${it.label}</words>", if (it.segno) "dalsegno=\"segno\"" else "dacapo=\"yes\"") }
                }
                val closeVolta = info.volta != null && info.volta != score.measures.getOrNull(m + 1)?.volta
                if (info.repeatEnd || info.barline != Barline.NORMAL || closeVolta) {
                    sb.append("""<barline location="right">""")
                    if (info.repeatEnd || info.barline == Barline.FINAL) sb.append("<bar-style>light-heavy</bar-style>")
                    else if (info.barline == Barline.DOUBLE) sb.append("<bar-style>light-light</bar-style>")
                    if (closeVolta) sb.append("""<ending number="${info.volta}" type="stop"/>""")
                    if (info.repeatEnd) sb.append("""<repeat direction="backward"/>""")
                    l("</barline>")
                }
                l("</measure>")
            }
            l("</part>")
        }
        l("</score-partwise>")
        return sb.toString()
    }

    // ------------------------------------------------------------ importação

    class Result(val score: Score, val warnings: List<String>)

    /** Aceita .musicxml/.xml e .mxl (compactado). */
    fun read(data: ByteArray, ids: () -> Long): Result {
        val xml = if (data.size > 2 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte()) unzip(data) else data
        val doc = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().apply {
                setEntityResolver { _, _ -> InputSource(StringReader("")) }     // nunca busca DTD/entidades externas
                setErrorHandler(null)
            }.parse(xml.inputStream())
        } catch (e: Exception) { throw IOException("O arquivo não é um MusicXML válido", e) }
        if (doc.documentElement.tagName != "score-partwise") throw IOException("Só o formato MusicXML por partes (partwise) é aceito")
        return Reader(doc.documentElement, ids).read()
    }

    /** Conteúdo de um zip, com limite de tamanho. */
    fun entries(data: ByteArray): Map<String, ByteArray> {
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(data.inputStream()).use { z ->
            var total = 0L
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
                while (true) {
                    val n = z.read(buf); if (n < 0) break
                    total += n; if (total > 200_000_000) throw IOException("Arquivo compactado grande demais")
                    out.write(buf, 0, n)
                }
                files[e.name] = out.toByteArray()
            }
        }
        return files
    }

    private fun unzip(data: ByteArray): ByteArray {
        val files = entries(data)
        val root = files["META-INF/container.xml"]?.decodeToString()?.let { Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
        return files[root] ?: files.entries.firstOrNull { !it.key.startsWith("META-INF") && (it.key.endsWith(".xml") || it.key.endsWith(".musicxml")) }?.value
            ?: throw IOException("O arquivo .mxl não contém partitura")
    }

    private fun Element.kids(name: String? = null): List<Element> = buildList {
        var n: Node? = firstChild
        while (n != null) { if (n is Element && (name == null || n.tagName == name)) add(n); n = n.nextSibling }
    }
    private fun Element.kid(name: String) = kids(name).firstOrNull()
    private fun Element.path(vararg p: String): Element? = p.fold(this as Element?) { e, n -> e?.kid(n) }
    private fun Element.str(vararg p: String) = path(*p)?.textContent?.trim()
    private fun Element.int(vararg p: String) = str(*p)?.toDoubleOrNull()?.toInt()

    private class Reader(private val root: Element, private val ids: () -> Long) {
        private val warn = LinkedHashSet<String>()
        private val measures = mutableListOf<Measure>()
        /** Nos nossos arquivos o número diz qual das quatro vozes é, mesmo que as anteriores estejam vazias. */
        private val own = root.str("identification", "encoding", "software") == "Pautas"

        fun read(): Result {
            val parts = root.kids("part")
            if (parts.isEmpty()) throw IOException("A partitura não tem partes")
            val n = parts.maxOf { it.kids("measure").size }
            repeat(n) { measures += Measure() }
            // Primeiro as informações globais, que as partes consultam.
            val out = parts.map { part(it, n) }
            if (measures[0].time == null) measures[0] = measures[0].copy(time = TimeSig(4, 4))
            val title = root.str("work", "work-title") ?: root.str("movement-title") ?: ""
            val composer = root.kid("identification")?.kids("creator")?.let { c -> (c.firstOrNull { it.getAttribute("type") == "composer" } ?: c.firstOrNull())?.textContent?.trim() } ?: ""
            // salto indicado só pelo som: o destino é o que a partitura tiver
            if (measures.any { it.jump == Jump.DC || it.jump == Jump.DS } && measures.any { it.toCoda }) for (i in measures.indices) measures[i].let { x -> if (x.jump == Jump.DC) measures[i] = x.copy(jump = Jump.DC_CODA) else if (x.jump == Jump.DS) measures[i] = x.copy(jump = Jump.DS_CODA) }
            return Result(Score(title, composer, measures.toList(), out), warn.toList())
        }

        private class VoiceBuf { val evs = mutableListOf<Event>(); var at = 0 }

        private fun part(el: Element, count: Int): Part {
            val def = root.kid("part-list")?.kids("score-part")?.firstOrNull { it.getAttribute("id") == el.getAttribute("id") }
            val ms = el.kids("measure"); val lead = root.kid("part") === el
            val firstAttr = ms.firstOrNull()?.kid("attributes")
            val nStaves = (firstAttr?.int("staves") ?: 1).coerceIn(1, 4)
            val tr = ms.firstNotNullOfOrNull { it.path("attributes", "transpose") }
            val semis = (tr?.int("chromatic") ?: 0) + 12 * (tr?.int("octave-change") ?: 0)
            val percussion = ms.firstNotNullOfOrNull { it.path("attributes", "clef", "sign") }?.textContent == "percussion"
            val name = def?.str("part-name").orEmpty()
            val prog = (def?.int("midi-instrument", "midi-program") ?: 1) - 1
            val inst = pick(name, def?.str("score-instrument", "instrument-name").orEmpty(), prog, semis, nStaves, percussion)
            if (inst.semis != semis && !inst.drums) warn += "Transposição de \"$name\" convertida para ${inst.label}"
            val shift = if (inst.drums) 0 else semis - inst.semis

            val staves = List(nStaves) { mutableListOf<Bar>() }
            val clef0 = arrayOfNulls<Clef>(nStaves)
            val clefPending = arrayOfNulls<Clef>(nStaves)
            val spans = List(nStaves) { mutableListOf<Span>() }
            val open = HashMap<String, Pair<SpanType, Long>>()
            var div = 1
            var time = TimeSig(4, 4)
            var tuplet: Tuplet? = null; var tupLeft = 0
            val pendingWedge = mutableListOf<Triple<Int, SpanType, String>>()

            for (mi in 0 until count) {
                val me = ms.getOrNull(mi)
                val voices = List(nStaves) { LinkedHashMap<String, VoiceBuf>() }
                var cur = 0; var maxAt = 0
                var dyn: Dynamic? = null; var dynStaff = 0; var words: String? = null
                var last: Pair<VoiceBuf, IntRange>? = null        // eventos da última nota: mais de um quando a duração foi partida
                tuplet = null
                val lastId = arrayOfNulls<Long>(nStaves)
                val graces = HashMap<String, MutableList<Pitch>>()
                val middle = List(nStaves) { java.util.TreeMap<Int, Clef>() }; val chords = List(nStaves) { java.util.TreeMap<Int, String>() }
                for (c in me?.kids().orEmpty()) when (c.tagName) {
                    "attributes" -> {
                        c.int("divisions")?.let { div = it.coerceAtLeast(1) }
                        c.kid("time")?.let { t ->
                            val b = t.str("beats")?.split("+")?.sumOf { it.trim().toIntOrNull() ?: 0 }; val u = t.int("beat-type")
                            if (b != null && u != null && b in 1..64 && u in listOf(1, 2, 4, 8, 16, 32)) {
                                time = TimeSig(b, u, t.getAttribute("symbol").let { it == "common" || it == "cut" })
                                measures[mi] = measures[mi].copy(time = time)
                            } else warn += "Fórmula de compasso não reconhecida no compasso ${mi + 1}"
                        }
                        c.int("key", "fifths")?.let { f ->
                            if (!inst.drums) (-7..7).sortedBy { Math.abs(it) }.firstOrNull { Instrument.writtenKey(it, semis) == f }?.let { k ->
                                if (measures[mi].key == null) measures[mi] = measures[mi].copy(key = k)
                            }
                        }
                        for (k in c.kids("clef")) {
                            val s = ((k.getAttribute("number").toIntOrNull() ?: 1) - 1).coerceIn(0, nStaves - 1)
                            val cl = clef(k.str("sign"), k.int("line"), k.int("clef-octave-change") ?: 0)
                            if (cl == null) warn += "Clave não suportada no compasso ${mi + 1}"
                            else if (mi == 0 && clef0[s] == null) clef0[s] = cl
                            else if (cur == 0) clefPending[s] = cl
                            else middle[s][cur] = cl
                        }
                    }
                    "harmony" -> chord(c)?.let { t -> chords[((c.int("staff") ?: 1) - 1).coerceIn(0, nStaves - 1)][(cur + Math.round((c.str("offset")?.toDoubleOrNull() ?: 0.0) * TPQ / div).toInt()).coerceAtLeast(0)] = t } ?: run { if (c.str("kind") != "none") warn += "Cifra não reconhecida no compasso ${mi + 1}" }
                    "backup" -> cur = (cur - ticks(c, div)).coerceAtLeast(0)
                    "forward" -> { cur += ticks(c, div); maxAt = maxOf(maxAt, cur) }
                    "sound" -> { swing(c, mi); c.getAttribute("tempo").toDoubleOrNull()?.let { setTempo(mi, it) }; navigate(c, "", mi) }
                    "barline" -> barline(c, mi)
                    "direction" -> {
                        val st = ((c.int("staff") ?: 1) - 1).coerceIn(0, nStaves - 1)
                        c.kid("sound")?.getAttribute("tempo")?.toDoubleOrNull()?.let { setTempo(mi, it) }
                        val said = c.kids("direction-type").flatMap { it.kids("words") }.joinToString(" ") { it.textContent.trim() }
                        c.kid("sound")?.let { swing(it, mi) }
                        val moved = navigate(c.kid("sound"), said, mi) || c.path("sound", "swing") != null
                        c.kids("direction-type").firstNotNullOfOrNull { it.str("rehearsal") }?.takeIf { it.isNotEmpty() }?.let { measures[mi] = measures[mi].copy(rehearsal = it.take(8)) }
                        if (c.kid("sound") == null) for (dt in c.kids("direction-type")) { if (dt.kid("segno") != null) measures[mi] = measures[mi].copy(segno = true)
                            // sem dizer o que é, o sinal no meio do compasso é a saída; no começo, a própria coda
                            if (dt.kid("coda") != null) measures[mi] = if (cur > 0) measures[mi].copy(toCoda = true) else measures[mi].copy(coda = true) }
                        for (dt in c.kids("direction-type")) for (d in dt.kids()) when (d.tagName) {
                            "dynamics" -> d.kids().firstOrNull()?.let { x -> Dynamic.entries.firstOrNull { it.xml == x.tagName }?.let { dyn = it; dynStaff = st } ?: run { warn += "Dinâmica \"${x.tagName}\" ignorada" } }
                            "words" -> if (moved) {} else if (cur == 0 && (c.kid("sound")?.hasAttribute("tempo") == true || lead && c.kid("staff") == null && d.getAttribute("font-weight") == "bold" && measures[mi].tempoText == null)) measures[mi] = measures[mi].copy(tempoText = d.textContent.trim().ifEmpty { null })
                                else words = d.textContent.trim().ifEmpty { null }
                            "metronome" -> d.str("per-minute")?.toDoubleOrNull()?.let { bpm ->
                                val unit = Base.entries.firstOrNull { it.xml == d.str("beat-unit") } ?: Base.QUARTER
                                setTempo(mi, bpm * Duration(unit, d.kids("beat-unit-dot").size).ticks / TPQ)
                            }
                            "wedge" -> {
                                val key = "w$st-${d.getAttribute("number")}"
                                when (d.getAttribute("type")) {
                                    "crescendo" -> pendingWedge += Triple(st, SpanType.CRESCENDO, key)
                                    "diminuendo" -> pendingWedge += Triple(st, SpanType.DIMINUENDO, key)
                                    "stop" -> { val o = open.remove(key); val e = lastId[st]; if (o != null && e != null && o.second != e) spans[st] += Span(o.first, o.second, e) }
                                }
                            }
                            "octave-shift" -> {
                                val key = "o$st-${d.getAttribute("number")}"
                                when (d.getAttribute("type")) {
                                    "down", "up" -> if (d.getAttribute("size").ifEmpty { "8" } == "8") pendingWedge += Triple(st, if (d.getAttribute("type") == "down") SpanType.OTTAVA_UP else SpanType.OTTAVA_DOWN, key) else warn += "Linha de duas oitavas (15ma) ignorada: as notas aparecem na altura real"
                                    "stop" -> { val o = open.remove(key); val e = lastId[st]; if (o != null && e != null) spans[st] += Span(o.first, o.second, e) }
                                }
                            }
                            else -> {}
                        }
                    }
                    "note" -> {
                        if (c.kid("grace") != null) { pitch(c, inst, shift, mi)?.let { graces.getOrPut(c.str("voice") ?: "1") { mutableListOf() } += it }; continue }
                        if (c.kid("cue") != null) { warn += "Notas guia foram ignoradas"; last = null; if (c.kid("chord") == null) { cur += ticks(c, div); maxAt = maxOf(maxAt, cur) }; continue }
                        val lyrics = c.kids("lyric").associate { y -> ((y.getAttribute("number").toIntOrNull() ?: 1) - 1).coerceIn(0, 9) to
                            (y.kids("text").joinToString(" ") { it.textContent.trim() }.replace(Regex("[\\s-]+"), "\u00a0").let { t -> if (t.isEmpty()) (if (y.kid("extend") != null) "_" else "") else if (y.str("syllabic") in listOf("begin", "middle")) "$t-" else t }) }
                            .let { m -> List((m.keys.maxOrNull() ?: -1) + 1) { m[it].orEmpty() } }
                        val st = ((c.int("staff") ?: 1) - 1).coerceIn(0, nStaves - 1)
                        val len = ticks(c, div)
                        val pitch = pitch(c, inst, shift, mi)
                        val tie = c.kids("tie").any { it.getAttribute("type") == "start" } || c.kid("notations")?.kids("tied")?.any { it.getAttribute("type") == "start" } == true
                        if (c.kid("chord") != null) {
                            val (buf, r) = last ?: continue
                            if (pitch != null) for (i in r) buf.evs[i] = buf.evs[i].let { e -> e.copy(notes = (e.notes + Note(pitch, tie || i < r.last)).distinctBy { it.pitch.diatonic to it.pitch.alter }.sortedBy { it.pitch }) }
                            continue
                        }
                        val buf = voices[st].getOrPut(c.str("voice") ?: "1") { VoiceBuf() }
                        val whole = c.kid("rest")?.getAttribute("measure") == "yes" || pitch == null && c.str("type") == null && len >= time.ticks
                        if (cur < buf.at) { warn += "Notas sobrepostas na mesma voz no compasso ${mi + 1} foram ignoradas"; cur += len; last = null; continue }
                        if (cur > buf.at) { buf.evs += restsAt(buf.at, cur, ids); buf.at = cur }
                        if (whole) { cur += len; maxAt = maxOf(maxAt, cur); last = null; if (buf.at > 0) { buf.evs += restsAt(buf.at, cur, ids); buf.at = cur }; continue }
                        // figura
                        val nots = c.kids("notations")
                        val act = c.int("time-modification", "actual-notes"); val nor = c.int("time-modification", "normal-notes")
                        val base = Base.entries.firstOrNull { it.xml == c.str("type") }
                        val dots = c.kids("dot").size
                        var durs: List<Duration>
                        if (base != null && base.ordinal + dots <= Base.N64.ordinal && act != null && nor != null && act in 2..32 && nor in 1..32 && act != nor) {
                            if (tuplet == null || tuplet!!.actual != act) { tuplet = Tuplet(act, nor, ids()); tupLeft = base.ticks * nor }
                            durs = listOf(Duration(base, dots, tuplet))
                            tupLeft -= durs[0].ticks
                            val explicit = nots.any { n -> n.kids("tuplet").any { it.getAttribute("type") == "stop" } }
                            if (explicit || tupLeft <= 0) tuplet = null
                        } else { durs = if (base != null && base.ordinal + dots <= Base.N64.ordinal) listOf(Duration(base, dots)) else Duration.split(len)
                            if (durs.sumOf { it.ticks } != len && base != null) durs = Duration.split(len) }
                        if (durs.isEmpty()) { cur += len; last = null; continue }
                        val arts = buildSet {
                            for (nn in nots) {
                                if (nn.kid("fermata") != null) add(Articulation.FERMATA)
                                if (nn.path("ornaments", "trill-mark") != null) add(Articulation.TRILL)
                                nn.kids("articulations").flatMap { it.kids() }.forEach { a -> Articulation.entries.firstOrNull { it.xml == a.tagName }?.let { add(it) } ?: run { warn += "Articulação \"${a.tagName}\" ignorada" } }
                            }
                        }
                        val trem = nots.firstNotNullOfOrNull { n -> n.path("ornaments", "tremolo")?.takeIf { it.getAttribute("type") in listOf("", "single") }?.textContent?.trim()?.toIntOrNull() }?.coerceIn(0, 3) ?: 0
                        val id = ids()
                        durs.forEachIndexed { i, d ->
                            buf.evs += Event(if (i == 0) id else ids(), d, listOfNotNull(pitch?.let { Note(it, tie || i < durs.lastIndex) }),
                                if (i == 0) arts else emptySet(), if (i == 0 && dyn != null && dynStaff == st) dyn else null, if (i == 0) words else null,
                                if (i == 0 && pitch != null) graces.remove(c.str("voice") ?: "1").orEmpty().take(6) else emptyList(), if (i == 0 && pitch != null) lyrics else emptyList(), if (pitch == null) 0 else trem)
                        }
                        if (dynStaff == st) dyn = null
                        words = null
                        last = if (pitch == null) null else buf to buf.evs.size - durs.size..buf.evs.lastIndex
                        lastId[st] = id
                        pendingWedge.filter { it.first == st }.forEach { open[it.third] = it.second to id; pendingWedge.remove(it) }
                        for (sl in nots.flatMap { it.kids("slur") }) {
                            val key = "s$st-${sl.getAttribute("number").ifEmpty { "1" }}"
                            when (sl.getAttribute("type")) {
                                "start" -> open["$key+"] = SpanType.SLUR to id
                                "stop" -> open.remove(key)?.let { spans[st] += Span(SpanType.SLUR, it.second, id) }
                            }
                        }
                        // um fim e um início com o mesmo número na mesma nota: o início só vale depois
                        open.keys.filter { it.endsWith("+") }.forEach { k -> open[k.dropLast(1)] = open.remove(k)!! }
                        cur += durs.sumOf { it.ticks }; buf.at = cur; maxAt = maxOf(maxAt, cur)
                    }
                    else -> {}
                }
                if (graces.isNotEmpty()) warn += "Apoggiaturas no fim do compasso ${mi + 1}, sem nota depois, foram ignoradas"
                volta?.let { measures[mi] = measures[mi].copy(volta = it) }   // casa de vários compassos
                val cap = time.ticks
                // compasso mais comprido que a fórmula, ou que o encurtado por outra parte: cresce em vez de perder notas
                val sung = voices.maxOf { v -> v.values.filter { b -> b.evs.any { !it.isRest } }.maxOfOrNull { it.at } ?: 0 }; val was = measures[mi].length
                val len = if (sung > cap) minOf(sung, 4 * cap) else if (me != null && maxAt in 1 until cap && (mi == 0 || me.getAttribute("implicit") == "yes")) maxAt else if (was != null) sung else 0
                if (len > (was ?: 0)) measures[mi] = measures[mi].copy(length = len)
                voices.forEachIndexed { s, map ->
                    val vs = (if (own && map.keys.all { it.toIntOrNull() != null }) map.entries.groupBy { (it.key.toInt() - 1).mod(4) }.let { g -> List((g.keys.maxOrNull() ?: -1) + 1) { g[it]?.first()?.value ?: VoiceBuf() } } else map.values).map { b -> if (b.evs.all { it.isRest && it.articulations.isEmpty() && it.dynamic == null && it.text == null }) emptyList() else fit(b.evs, maxOf(cap, measures[mi].length ?: 0), mi) }
                        .let { l -> if (own) l.dropLastWhile { it.isEmpty() } else l.filter { it.isNotEmpty() } }
                    if (vs.size > 4) warn += "Mais de quatro vozes no compasso ${mi + 1}"
                    // clave escrita na barra final já é a do compasso seguinte
                    val full = measures[mi].length ?: cap; val (inside, next) = middle[s].entries.partition { it.key < full }
                    staves[s] += Bar(vs.take(4).ifEmpty { listOf(emptyList()) }, clefPending[s], inside.map { ClefChange(it.key, it.value) }, chords[s].filter { it.key < full }.map { ChordAt(it.key, it.value) }); clefPending[s] = next.lastOrNull()?.value
                }
            }
            return Part(ids(), inst.id, name.ifBlank { inst.label }, staves.mapIndexed { i, b -> Staff(clef0[i] ?: inst.clefs.getOrElse(i) { inst.clefs[0] }, b, spans[i]) },
                volume = ((def?.int("midi-instrument", "volume") ?: 80) / 100f).coerceIn(0f, 1f), pan = ((def?.int("midi-instrument", "pan") ?: 0) / 180f + .5f).coerceIn(0f, 1f))
        }

        /** O texto que o programa mostrava ou, sem ele, o do tipo do acorde. */
        private fun chord(e: Element): String? {
            fun note(a: String, b: String, c: String) = e.str(a, b)?.let { s -> s + (e.str(a, c)?.toDoubleOrNull()?.toInt() ?: 0).let { if (it < 0) "b".repeat(-it) else "#".repeat(it) } }
            val root = note("root", "root-step", "root-alter") ?: return null; val bass = note("bass", "bass-step", "bass-alter")?.let { "/$it" } ?: ""
            e.kid("kind")?.getAttribute("text")?.let { t -> Chords.clean(root + t + bass)?.let { if (t.isNotEmpty()) return it } }
            val more = e.kids("degree").filter { it.str("degree-type") != "subtract" }.mapNotNull { d -> d.int("degree-value")?.let { v -> when (d.int("degree-alter") ?: 0) { 0 -> ""; 1 -> "#"; else -> "b" } + v } }
            return KINDS.entries.firstOrNull { it.value == e.str("kind") }?.let { Chords.clean(root + it.key + (if (more.isEmpty()) "" else more.joinToString(",", "(", ")")) + bass) }
        }

        private fun fit(evs: List<Event>, cap: Int, m: Int): List<Event> {
            var t = 0
            val out = evs.takeWhile { t += it.ticks; t <= cap }
            if (out.size < evs.size) warn += "Compasso ${m + 1} tinha notas além da fórmula; o excesso foi cortado"
            return out
        }

        /** Sinais de percurso, pelo som indicado ou, sem ele, pelo que está escrito. Devolve se [said] era um deles. */
        private fun navigate(sound: Element?, said: String, m: Int): Boolean {
            val t = said.lowercase().replace(Regex("[\\s.]+"), " ").trim(); fun has(a: String) = sound?.hasAttribute(a) == true
            val ds = has("dalsegno") || Regex("(d ?s|dal segno)( al (fine|coda).*)?").matches(t)
            val dc = has("dacapo") || Regex("(d ?c|da capo)( al (fine|coda).*)?").matches(t)
            val fine = has("fine") || t == "fine"; val out = has("tocoda") || Regex("(to|para a|al) coda").matches(t)
            var x = measures[m]
            if (has("segno")) x = x.copy(segno = true); if (has("coda")) x = x.copy(coda = true)
            if (fine) x = x.copy(fine = true); if (out) x = x.copy(toCoda = true)
            if (ds || dc) x = x.copy(jump = when { "fine" in t -> if (ds) Jump.DS_FINE else Jump.DC_FINE; "coda" in t -> if (ds) Jump.DS_CODA else Jump.DC_CODA; else -> if (ds) Jump.DS else Jump.DC })
            measures[m] = x
            return ds || dc || fine || out
        }

        private fun swing(sound: Element, m: Int) { sound.kid("swing")?.let { s -> measures[m] = measures[m].copy(swing = s.kid("straight") == null && (s.int("first") ?: 2) > (s.int("second") ?: 1)) } }

        private fun setTempo(m: Int, bpm: Double) { if (measures[m].bpm == null && bpm in 5.0..600.0) measures[m] = measures[m].copy(bpm = bpm) }

        private fun barline(c: Element, m: Int) {
            val rep = c.kid("repeat")?.getAttribute("direction")
            var x = measures[m]
            if (rep == "forward") x = x.copy(repeatStart = true)
            if (rep == "backward") x = x.copy(repeatEnd = true)
            c.kid("ending")?.let { e -> if (e.getAttribute("type") == "start") { volta = e.getAttribute("number").trim().takeWhile { it.isDigit() }.toIntOrNull() }; if (volta != null) x = x.copy(volta = volta); if (e.getAttribute("type") != "start") volta = null }
            if (rep == null) when (c.str("bar-style")) { "light-heavy" -> x = x.copy(barline = Barline.FINAL); "light-light" -> x = x.copy(barline = Barline.DOUBLE) }
            measures[m] = x
        }
        private var volta: Int? = null

        private fun ticks(e: Element, div: Int) = Math.round((e.str("duration")?.toDoubleOrNull() ?: 0.0) * TPQ / div).toInt()

        private fun pitch(c: Element, inst: Instrument, shift: Int, m: Int): Pitch? {
            c.kid("unpitched")?.let { u -> return Pitch("CDEFGAB".indexOf(u.str("display-step") ?: "B").coerceAtLeast(0), u.int("display-octave") ?: 4).let { if (it.diatonic == 39 && c.str("notehead") == "circle-x") it.copy(alter = 1) else it } }
            val p = c.kid("pitch") ?: return null
            val r = Pitch("CDEFGAB".indexOf(p.str("step") ?: "C").coerceAtLeast(0), p.int("octave") ?: 4, (p.int("alter") ?: 0).coerceIn(-2, 2))
            return if (shift == 0) r else Pitch.ofMidi(r.midi + shift)
        }

        private fun clef(sign: String?, line: Int?, oct: Int): Clef? = Sign.entries.firstOrNull { it.xml == sign }?.let { s ->
            if (s == Sign.PERCUSSION) Clef.PERCUSSION else if ((line ?: s.usual) !in 1..5 || oct !in -1..1) null else Clef(s, line ?: s.usual, oct)
        }

        private fun pick(name: String, iname: String, prog: Int, semis: Int, staves: Int, perc: Boolean): Instrument {
            if (perc) return Instrument.byId("drums")
            val all = Instrument.all.filter { !it.drums }
            val clean = name.replace(Regex(" \\d+$"), "")
            return all.firstOrNull { (it.label == iname || it.label == clean) && it.semis == semis }
                ?: all.filter { it.semis == semis }.minByOrNull { Math.abs(it.program - prog) * 4 + if (it.clefs.size == staves) 0 else 1 }?.takeIf { Math.abs(it.program - prog) <= 3 }
                ?: all.minBy { Math.abs(it.program - prog) * 4 + if (it.clefs.size == staves) 0 else 1 }
        }
    }
}
