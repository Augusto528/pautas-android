package app.pautas.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.FileProvider
import app.pautas.audio.SoundFont
import app.pautas.audio.loadFont
import app.pautas.core.io.Library
import app.pautas.core.io.Midi
import app.pautas.core.io.MusicXml
import app.pautas.core.layout.Engraver
import app.pautas.core.model.Score
import app.pautas.core.model.completed
import app.pautas.core.playback.Mixer
import app.pautas.core.playback.Performance
import app.pautas.core.playback.exportWav
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread

enum class Export(val label: String, val ext: String, val mime: String) {
    PDF("PDF para impressão", "pdf", "application/pdf"),
    XML("MusicXML, para outros editores", "musicxml", "application/vnd.recordare.musicxml+xml"),
    MIDI("MIDI", "mid", "audio/midi"),
    WAV("Áudio WAV", "wav", "audio/x-wav"),
    PROJECT("Projeto Pautas, para backup", "pautas", "application/octet-stream"),
}

fun export(context: Context, uri: Uri, kind: Export, score: Score, only: Int?, ids: () -> Long, chords: Boolean = true, progress: (Float) -> Unit) =
    write(context, context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("o destino não aceita gravação"), kind, score, only, ids, chords, progress)

/** Nome de arquivo da partitura ou da parte avulsa. */
fun fileName(score: Score, kind: Export, only: Int?) = (score.title.ifBlank { "Partitura" } + (only?.takeIf { kind == Export.PDF }?.let { " - ${score.parts[it].name}" } ?: "")).replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(80) + ".${kind.ext}"

/** Prepara o arquivo numa pasta temporária do app; [send] o entrega. */
fun prepare(context: Context, name: String, block: (OutputStream) -> Unit): File {
    val dir = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
    return File(dir, name).also { f -> f.outputStream().use(block) }
}

/** Abre a lista do Android com WhatsApp, e-mail e os outros apps que recebem arquivos. */
fun send(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri(file.name, uri)
    context.startActivity(Intent.createChooser(i, "Compartilhar ${file.name}"))
}

fun write(context: Context, out: OutputStream, kind: Export, score: Score, only: Int?, ids: () -> Long, chords: Boolean, progress: (Float) -> Unit) {
    out.buffered().use { o ->
        when (kind) {
            Export.PDF -> pdf(context, score.forPaper(only, ids), only, o)
            Export.XML -> o.write(MusicXml.write(score, ids).toByteArray())
            Export.MIDI -> o.write(Midi.write(score))
            Export.PROJECT -> o.write(Library.encode(score).toByteArray())
            Export.WAV -> SoundFont(loadFont(context), 44100).use { sf -> exportWav(Mixer(score, Performance.of(score), sf).also { it.chords = chords }, 44100, progress = progress) { o.write(it) } }
        }
    }
}

/** A parte avulsa vai para o músico: sempre nas alturas escritas do instrumento. */
private fun Score.forPaper(only: Int?, ids: () -> Long) = (if (only == null) this else inConcert(false)).completed(ids)

/** Abre a tela de impressão do Android. */
fun print(context: Context, score: Score, only: Int?, ids: () -> Long) {
    val s = score.forPaper(only, ids); val name = score.title.ifBlank { "Partitura" }
    val a4 = PrintAttributes.MediaSize.ISO_A4
    context.getSystemService(PrintManager::class.java).print(name, object : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, done: LayoutResultCallback, extras: Bundle?) =
            done.onLayoutFinished(PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), false)
        override fun onWrite(pages: Array<out PageRange>, to: ParcelFileDescriptor, cancel: CancellationSignal, done: WriteResultCallback) {
            thread { try { FileOutputStream(to.fileDescriptor).let { pdf(context, s, only, it); it.flush() }; done.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) } catch (e: Exception) { Log.e("Pautas", "imprimir", e); done.onWriteFailed(e.message) } }
        }
    }, PrintAttributes.Builder().setMediaSize(if (score.landscape) a4.asLandscape() else a4.asPortrait()).build())
}

private fun pdf(context: Context, score: Score, only: Int?, out: OutputStream) {
    val layout = Engraver(score, only).layout()
    val painter = PagePainter(context)
    val k = score.spaceMm / 25.4f * 72                 // espaços de pauta → pontos
    val doc = PdfDocument()
    try {
        layout.pages.forEachIndexed { i, p ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(Math.round(p.w * k), Math.round(p.h * k), i + 1).create())
            page.canvas.scale(k, k)
            painter.draw(page.canvas, p.prims, PagePainter.PRINT, PagePainter.PRINT)
            doc.finishPage(page)
        }
        doc.writeTo(out)
    } finally { doc.close() }
}

/** O que chegou de um arquivo: a partitura a abrir, quando é uma só, e o que dizer a quem importou. */
class Arrival(val open: String?, val notice: String?)

/** Importa para a biblioteca .musicxml, .xml, .mxl, .mid, .pautas ou um .zip com várias partituras. */
fun import(context: Context, uri: Uri, library: Library, folder: String): Arrival {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Importada"
    val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Não foi possível ler o arquivo")
    var n = 0L; val ids = { ++n }
    val title = name.substringBeforeLast('.')
    val head = data.copyOf(minOf(64, data.size)).decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    if (Library.isPack(data)) library.unpack(data).let { (n, w) ->
        if (n == 0) throw IOException("nenhuma partitura do arquivo pôde ser lida")
        return Arrival(null, (if (n == 1) "Uma partitura importada." else "$n partituras importadas.") + remarks(w))
    }
    val (score, warnings) = when {
        head.startsWith("MThd") -> Midi.read(data, title, ids) to emptyList()
        head.startsWith("{") -> Library.decode(data.decodeToString()) to emptyList()
        else -> MusicXml.read(data, ids).let { r -> (if (r.score.title.isBlank()) r.score.copy(title = title) else r.score) to r.warnings }
    }
    return Arrival(library.create(score, folder), if (warnings.isEmpty()) null else "Partitura importada, com ressalvas:" + remarks(warnings))
}

private fun remarks(l: List<String>) = if (l.isEmpty()) "" else "\n\n" + l.take(12).joinToString("\n") { "• $it" } + if (l.size > 12) "\n• e mais ${l.size - 12}" else ""
