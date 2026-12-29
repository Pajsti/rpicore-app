package cz.rpicore.app.core.media

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A file that is being downloaded and can already be read from its start. A reader waits for the part it needs. */
class GrowingFile() {
    private val lock = ReentrantLock()
    private val more = lock.newCondition()
    @Volatile private var part: File? = null
    @Volatile private var target: File? = null
    private var out: FileOutputStream? = null
    private var at = 0L
    private var total: Long? = null
    private var since = 0L

    /** How much of it is here. */
    @Volatile var length = 0L; private set
    @Volatile var complete = false; private set
    /** Why the rest won't come. */
    @Volatile var error: Throwable? = null; private set
    /** How long it has been coming. */
    val ms: Long get() = if (since == 0L) 0 else (System.nanoTime() - since) / 1_000_000

    /** A file that is whole already. */
    constructor(file: File) : this() { finish(file) }

    // ---- writing

    /** It's written to [part], which is renamed to [target] in the end. */
    fun start(part: File, target: File) {
        if (length > 0) throw IOException("Záznam nejde načíst")         // somebody reads something else already
        this.part = part; this.target = target; total = null
        out = FileOutputStream(part)
    }

    /** One attempt at the download, from the start. What a previous one brought is the same and stays. */
    fun attempt(size: Long) {
        if (total.let { it != null && it != size }) throw IOException("Záznam se mezitím změnil")
        total = size; at = 0
    }

    fun write(data: ByteArray, n: Int) {
        val old = (length - at).coerceIn(0, n.toLong()).toInt()
        at += n
        if (old == n) return
        out!!.write(data, old, n - old)
        lock.withLock { if (since == 0L) since = System.nanoTime(); length += n - old; more.signalAll() }
    }

    fun stop() { out?.close(); out = null }

    fun finish(file: File) = lock.withLock { part = file; target = file; length = file.length(); complete = true; more.signalAll() }

    fun fail(e: Throwable) = lock.withLock { error = e; more.signalAll() }

    // ---- reading

    /** Waits for the first [size] bytes. False = there won't be so many, or [go] says that nobody needs them any more. */
    fun await(size: Long, go: () -> Boolean): Boolean = lock.withLock {
        while (length < size && !complete && error == null && go()) more.await(200, TimeUnit.MILLISECONDS)
        length >= size && go()
    }

    /** The open file stays readable when it's renamed or deleted. */
    fun open(): FileChannel = try { FileChannel.open(part!!.toPath(), StandardOpenOption.READ) } catch (e: NoSuchFileException) {
        FileChannel.open(target!!.toPath(), StandardOpenOption.READ)     // it has just been renamed
    }

    /** Where the whole file is. */
    val file: File? get() = target
}

/** Sound of a clip in memory. A reader waits for the part that hasn't come yet. */
class GrowingBytes {
    private val lock = ReentrantLock()
    private val more = lock.newCondition()
    private var data = ByteArray(32 * 1024)
    @Volatile var size = 0; private set
    @Volatile var complete = false; private set

    fun append(b: ByteArray) = lock.withLock {
        if (size + b.size > data.size) data = data.copyOf(maxOf(data.size * 2, size + b.size))
        b.copyInto(data, size); size += b.size
        more.signalAll()
    }

    fun finish() = lock.withLock { complete = true; more.signalAll() }

    /** Reads at most [n] bytes from [pos] on and says how many, -1 = there are no more. */
    fun read(pos: Int, to: ByteArray, offset: Int, n: Int): Int = lock.withLock {
        while (pos >= size && !complete) more.await()
        if (pos >= size) -1 else minOf(n, size - pos).also { data.copyInto(to, offset, pos, pos + it) }
    }

    fun toByteArray(): ByteArray = lock.withLock { data.copyOf(size) }
}
