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
    PARTS("PDF com todas as partes, uma depois da outra", "pdf", "application/pdf"),
    XML("MusicXML, para outros editores", "musicxml", "application/vnd.recordare.musicxml+xml"),
    MIDI("MIDI", "mid", "audio/midi"),
    WAV("Áudio WAV", "wav", "audio/x-wav"),
    PROJECT("Projeto Pautas, para backup", "pautas", "application/octet-stream"),
}

fun export(context: Context, uri: Uri, kind: Export, score: Score, only: Int?, ids: () -> Long, chords: Boolean = true, progress: (Float) -> Unit) =
    write(context, context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("o destino não aceita gravação"), kind, score, only, ids, chords, progress)

/** Nome de arquivo da partitura ou da parte avulsa. */
fun fileName(score: Score, kind: Export, only: Int?) = (score.title.ifBlank { "Partitura" } + (if (kind == Export.PARTS) " - partes" else only?.takeIf { kind == Export.PDF }?.let { " - ${score.parts[it].name}" } ?: "")).replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(80) + ".${kind.ext}"

/** Prepara os arquivos numa pasta temporária do app; [send] os entrega. */
fun prepare(context: Context, files: List<Pair<String, (OutputStream) -> Unit>>): List<File> {
    val dir = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
    return files.map { (name, block) -> File(dir, name).also { f -> f.outputStream().use(block) } }
}

/** Abre a lista do Android com Drive, WhatsApp, e-mail e os outros apps que recebem arquivos. */
fun send(context: Context, files: List<File>, mime: String) {
    val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
    val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).putExtra(Intent.EXTRA_SUBJECT, files[0].nameWithoutExtension)
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    i.setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).clipData = ClipData.newRawUri(files[0].name, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    context.startActivity(Intent.createChooser(i, "Compartilhar ${if (files.size == 1) files[0].name else "${files.size} partituras"}"))
}

fun write(context: Context, out: OutputStream, kind: Export, score: Score, only: Int?, ids: () -> Long, chords: Boolean, progress: (Float) -> Unit) {
    out.buffered().use { o ->
        when (kind) {
            Export.PDF -> pdf(context, score.forPaper(only, ids), listOf(only), o)
            Export.PARTS -> pdf(context, score.forPaper(0, ids), score.parts.indices.toList(), o, progress)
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
            thread { try { FileOutputStream(to.fileDescriptor).let { pdf(context, s, listOf(only), it); it.flush() }; done.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) } catch (e: Exception) { Log.e("Pautas", "imprimir", e); done.onWriteFailed(e.message) } }
        }
    }, PrintAttributes.Builder().setMediaSize(if (score.landscape) a4.asLandscape() else a4.asPortrait()).build())
}

/** Um só PDF com a partitura geral (nulo) ou cada parte de [which], na ordem. */
private fun pdf(context: Context, score: Score, which: List<Int?>, out: OutputStream, progress: (Float) -> Unit = {}) {
    val painter = PagePainter(context); val doc = PdfDocument(); var n = 0
    try {
        which.forEachIndexed { i, only -> for (p in Engraver(score, only).layout().pages) {
            val k = (if (score.landscape) 297 else 210) / 25.4f * 72 / p.w      // espaços de pauta → pontos
            val page = doc.startPage(PdfDocument.PageInfo.Builder(Math.round(p.w * k), Math.round(p.h * k), ++n).create())
            page.canvas.scale(k, k)
            painter.draw(page.canvas, p.prims, PagePainter.PRINT, PagePainter.PRINT)
            doc.finishPage(page)
        }; progress((i + 1f) / which.size) }
        doc.writeTo(out)
    } finally { doc.close() }
}
