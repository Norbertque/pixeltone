package io.github.norbertque.pixeltone.library

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Puts [text] in [file] whole or not at all: written beside the old one, onto the disk, and swapped
 * in, so neither a crash nor a flat battery leaves half a file. False when it can't be written (a
 * full disk): the old file stays.
 */
fun replaceFile(file: File, text: String): Boolean {
    val partial = File(file.parentFile, file.name + ".part")
    return try {
        file.parentFile?.mkdirs()
        FileOutputStream(partial).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        partial.renameTo(file)
    } catch (_: IOException) {
        partial.delete()
        false
    }
}

/**
 * A folder as MediaStore names it since Android 10: without the volume it's on and with a slash at
 * its end ("Music/Album/"; "/" for the volume's own). [folder] may be a path from before, like
 * "/storage/emulated/0/Music/Album".
 */
fun folderOnVolume(folder: String): String = VOLUME.replace(folder.trimEnd('/') + "/", "").ifEmpty { "/" }

/** A [Track.fileKey] the way it's written since Android 10 ([folderOnVolume]). */
internal fun fileKeyOnVolume(key: String): String =
    if (VOLUME.find(key) == null) key else folderOnVolume(key.substringBeforeLast('/')).trimEnd('/') + "/" + key.substringAfterLast('/')

private val VOLUME = Regex("^/storage/(emulated/\\d+|[^/]+)/")
