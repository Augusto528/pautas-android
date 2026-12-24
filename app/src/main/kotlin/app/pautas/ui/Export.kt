package app.pautas.ui

import android.content.Context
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

fun export(context: Context, uri: Uri, kind: Export, score: Score, only: Int?, ids: () -> Long, progress: (Float) -> Unit) {
    val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("o destino não aceita gravação")
    out.buffered().use { o ->
        when (kind) {
            Export.PDF -> pdf(context, score.forPaper(only, ids), only, o)
            Export.XML -> o.write(MusicXml.write(score, ids).toByteArray())
            Export.MIDI -> o.write(Midi.write(score))
            Export.PROJECT -> o.write(Library.encode(score).toByteArray())
            Export.WAV -> SoundFont(loadFont(context), 44100).use { sf -> exportWav(Mixer(score, Performance.of(score), sf), 44100, progress = progress) { o.write(it) } }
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

/** Importa .musicxml, .xml, .mxl, .mid ou .pautas; devolve a partitura e avisos sobre o que ficou de fora. */
fun import(context: Context, uri: Uri): Pair<Score, List<String>> {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Importada"
    val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Não foi possível ler o arquivo")
    var n = 0L; val ids = { ++n }
    val title = name.substringBeforeLast('.')
    val head = data.copyOf(minOf(64, data.size)).decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    return when {
        head.startsWith("MThd") -> Midi.read(data, title, ids) to emptyList()
        head.startsWith("{") -> Library.decode(data.decodeToString()) to emptyList()
        else -> MusicXml.read(data, ids).let { r -> (if (r.score.title.isBlank()) r.score.copy(title = title) else r.score) to r.warnings }
    }
}
