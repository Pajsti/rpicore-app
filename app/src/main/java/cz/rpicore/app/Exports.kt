package cz.rpicore.app

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.ExifInterface
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.media.ClipFile
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.model.PiTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Záznamy a snímky kamery pro galerii a pro jiné aplikace. Hotový soubor (video převedené na MP4) zůstane v dočasných
 * souborech aplikace, takže uložení po sdílení nic nepřevádí znovu; po hodině ho smaže [prune].
 */
class Exports(private val g: AppGraph) {
    /** Co se právě připravuje; vždy jen jedno. */
    class Now(val item: CamItem, private val job: Job) {
        /** 0..1 převodu na MP4, null = záznam se ještě stahuje. */
        var progress by mutableStateOf<Float?>(null)
        fun cancel() = job.cancel()
    }

    /** Hotový soubor; [silent] = zvuk se převést nepodařilo. */
    class Ready(val file: File, val item: CamItem, val silent: Boolean = false) {
        val mime get() = if (item.isVideo) "video/mp4" else "image/jpeg"
    }

    var now by mutableStateOf<Now?>(null); private set
    private val dir = File(g.context.cacheDir, "share")

    /** Připraví soubor a předá ho [use]; [low] = šetří se data, původní záznam se stáhne jen pro původní kvalitu. Po zrušení nic nezůstane. */
    suspend fun with(item: CamItem, quality: Quality, low: Boolean, use: suspend (Ready) -> Unit) {
        check(now == null) { "Už se připravuje jiný záznam" }
        val n = Now(item, currentCoroutineContext().job)
        now = n
        try {
            val r = withContext(Dispatchers.IO) { done(item, quality) ?: make(item, quality, low) { ensureActive(); n.progress = it } }
            n.progress = 1f
            use(r)
        } finally { now = null }
    }

    /** Jméno souboru je jen čas, dva záznamy ze stejné sekundy proto odděluje složka. */
    private fun file(item: CamItem, quality: Quality) =
        File(File(dir, item.name.replace(Regex("[^A-Za-z0-9_-]"), "_") + "_" + quality.name), fileName(item, quality))

    /** Už připravený soubor. */
    private fun done(item: CamItem, quality: Quality): Ready? =
        file(item, quality).takeIf { it.setLastModified(System.currentTimeMillis()) }?.let { Ready(it, item) }

    private suspend fun make(item: CamItem, quality: Quality, low: Boolean, onProgress: (Float) -> Unit): Ready {
        val src = if (item.isVideo) g.loadClip(item, low && quality != Quality.ORIGINAL, orFull = true) else null
        val out = file(item, quality)
        val folder = out.parentFile!!.also { it.mkdirs() }
        val tmp = File(folder, "part")
        try {
            val sound = if (src != null) ClipFile(src).use { ClipToMp4(it, quality).write(tmp, onProgress) }.also { setMp4Time(tmp, item.startMs) }
                else { g.client.download(g.api.downloadPath(item.path, true), tmp); setJpegTime(tmp, item.startMs); true }
            if (!tmp.renameTo(out)) throw IOException("Soubor nejde uložit")
            return Ready(out, item, !sound)
        } finally { tmp.delete(); folder.delete() }                 // složku s hotovým souborem smazat nejde
    }

    /** Uloží do galerie (Filmy/RPIcore, Obrázky/RPIcore). Co už tam je, podruhé nepřidá. */
    suspend fun toGallery(r: Ready) = withContext(Dispatchers.IO) {
        val cr = g.context.contentResolver
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val all = if (r.item.isVideo) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        val folder = (if (r.item.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/RPIcore/"
        val there = cr.query(all, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.SIZE}=?",
            arrayOf(folder, r.file.name, "${r.file.length()}"), null)?.use { it.count > 0 }
        if (there == true) return@withContext
        val uri = cr.insert(all, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, r.file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, r.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.DATE_TAKEN, r.item.startMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("Soubor nejde uložit")
        try {
            (cr.openOutputStream(uri) ?: throw IOException("Soubor nejde uložit")).use { out -> r.file.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) { cr.delete(uri, null, null); throw e }
    }

    /** Systémové okno „Sdílet“; vybraná aplikace dostane právo číst jen tenhle soubor. */
    fun share(ctx: Context, r: Ready) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", r.file)
        val send = Intent(Intent.ACTION_SEND).setType(r.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        ctx.startActivity(Intent.createChooser(send, null))
    }

    /** Smaže soubory starší než [KEEP_MIN]; čerstvý si možná ještě čte aplikace, které ho člověk poslal. Vrací, jestli nějaký zbyl. */
    fun prune(): Boolean {
        val old = System.currentTimeMillis() - KEEP_MIN * 60_000
        dir.listFiles()?.forEach { folder ->
            if (folder.listFiles().orEmpty().none { it.lastModified() > old }) folder.deleteRecursively()
        }
        return !isEmpty()
    }

    fun isEmpty() = dir.list().isNullOrEmpty()

    companion object {
        const val KEEP_MIN = 60L
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss")
        private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

        /** Čas pořízení do snímku, galerie podle něj obrázky řadí. */
        private fun setJpegTime(f: File, ms: Long) {
            val at = Instant.ofEpochMilli(ms).atZone(PiTime.zone)
            val exif = ExifInterface(f)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, at.format(EXIF_TIME))
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, at.offset.id.replace("Z", "+00:00"))
            exif.saveAttributes()
        }

        /** „Kamera 2026-12-29 14-32-10.mp4“ podle hodin Pi; jiná než původní kvalita je v závorce. */
        internal fun fileName(item: CamItem, quality: Quality = Quality.ORIGINAL) =
            "${I18n.tr("Kamera")} ${Instant.ofEpochMilli(item.atMs).atZone(PiTime.zone).format(TIME)}" +
                (if (quality == Quality.ORIGINAL) "" else " (${I18n.tr(quality.label).lowercase()})") + if (item.isVideo) ".mp4" else ".jpg"
    }
}
