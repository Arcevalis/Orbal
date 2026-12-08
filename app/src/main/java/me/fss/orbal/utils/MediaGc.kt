package me.fss.orbal.utils

import android.content.Context
import me.fss.orbal.data.repository.ChatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Removes media files that no attachment row owns any more.
 *
 * Deletion now unlinks the files it knows about, but installs from before that fix
 * (and any failed cleanup) left images, clips, posters and frames behind with no row
 * pointing at them. Files younger than [GRACE_MS] are skipped so a clip or photo that
 * is still sitting in the composer cannot be collected.
 */
object MediaGc {

    private const val GRACE_MS = 24L * 60 * 60 * 1000

    suspend fun sweepOrphans(context: Context, chatRepository: ChatRepository) = withContext(Dispatchers.IO) {
        val referenced = try {
            chatRepository.getReferencedMediaPaths().toHashSet()
        } catch (_: Exception) {
            return@withContext
        }
        val cutoff = System.currentTimeMillis() - GRACE_MS
        for (dirName in listOf("images", "videos")) {
            val dir = File(context.filesDir, dirName)
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff && file.absolutePath !in referenced) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}
