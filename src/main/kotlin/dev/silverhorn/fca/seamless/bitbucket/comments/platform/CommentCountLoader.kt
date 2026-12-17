package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.containers.ContainerUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.domain.CommitCommentSummary
import git4idea.repo.GitRepositoryManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent

/**
 * Loads comment counts for the Git log badge column in the background.
 *
 * - Called from the table's paint path → [summary] never blocks and never does I/O.
 * - At most [PARALLELISM] commits are loaded at the same time; each commit is queued once.
 * - Failed commits are retried after [RETRY_AFTER_MS] (no request storms on every repaint).
 * - Cached counts are refreshed in the background after [TTL_MS] while the old value stays visible.
 * - After loads, all registered log tables are repainted (batched).
 */
@Service(Service.Level.PROJECT)
class CommentCountLoader(private val project: Project) {

    private val executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("Bitbucket comment counts", PARALLELISM)
    private val queued = ConcurrentHashMap.newKeySet<String>()
    private val loadedAt = ConcurrentHashMap<String, Long>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val repaintScheduled = AtomicBoolean(false)

    /** Returns the cached summary (possibly stale) or null, and schedules a load when needed. */
    fun summary(hash: String, root: VirtualFile?): CommitCommentSummary? {
        val now = System.currentTimeMillis()
        val cached = CommentCache.instance.get(hash)
        if (cached != null) {
            if (now - (loadedAt[hash] ?: 0L) > TTL_MS) request(hash, root)
            return cached
        }
        val failed = failedAt[hash]
        if (failed == null || now - failed > RETRY_AFTER_MS) request(hash, root)
        return null
    }

    /** Called after a comment was posted/edited/deleted: reload this commit's badge on next paint. */
    fun commitChanged(hash: String) {
        loadedAt.remove(hash)
        failedAt.remove(hash)
        scheduleRepaint()
    }

    /** Forgets everything, e.g. after the token or server changed. */
    fun reset() {
        loadedAt.clear()
        failedAt.clear()
        scheduleRepaint()
    }

    private fun request(hash: String, root: VirtualFile?) {
        if (!queued.add(hash)) return
        executor.execute {
            try {
                if (project.isDisposed) return@execute
                val repo = root?.let { GitRepositoryManager.getInstance(project).getRepositoryForRootQuick(it) }
                val result = CommitCommentService.getInstance(project).loadCommitSummary(hash, repo)
                val now = System.currentTimeMillis()
                if (result == null) {
                    failedAt[hash] = now
                } else {
                    loadedAt[hash] = now
                    failedAt.remove(hash)
                    scheduleRepaint()
                }
            } finally {
                queued.remove(hash)
            }
        }
    }

    private fun scheduleRepaint() {
        if (!repaintScheduled.compareAndSet(false, true)) return
        ApplicationManager.getApplication().invokeLater({
            repaintScheduled.set(false)
            synchronized(tables) { tables.toList() }.forEach { it.repaint() }
        }, ModalityState.any())
    }

    companion object {
        private const val PARALLELISM = 2
        private const val TTL_MS = 5 * 60_000L
        private const val RETRY_AFTER_MS = 2 * 60_000L

        /** Log tables showing the badge column (weak: closed log tabs disappear automatically). */
        private val tables: MutableSet<JComponent> = ContainerUtil.createWeakSet()

        fun registerTable(table: JComponent) {
            synchronized(tables) { tables.add(table) }
        }

        fun getInstance(project: Project): CommentCountLoader = project.getService(CommentCountLoader::class.java)
    }
}
