package dev.silverhorn.fca.seamless.bitbucket.comments.platform

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project

/**
 * Per-project memory of which Bitbucket comments were already reported: for every checked commit
 * the highest comment id seen so far. Bitbucket comment ids increase monotonically, so anything
 * above that id is new. Stored in the (non-shared) workspace file.
 */
@Service(Service.Level.PROJECT)
@State(name = "SeamlessBitbucketSeenComments", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class SeenCommentsState : PersistentStateComponent<SeenCommentsState.Data> {

    class Data {
        /** False until the first check stored a baseline (first run never notifies). */
        var initialized: Boolean = false
        /** commit hash → highest comment id seen */
        var maxSeenIdByCommit: MutableMap<String, Long> = HashMap()
    }

    private var data = Data()

    override fun getState(): Data = data

    override fun loadState(state: Data) {
        data = state
    }

    companion object {
        fun getInstance(project: Project): SeenCommentsState = project.getService(SeenCommentsState::class.java)
    }
}
