package dev.silverhorn.fca.seamless.bitbucket.comments.platform.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.JBIntSpinner
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.ConnectionTester
import java.awt.FlowLayout
import javax.swing.JButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import dev.silverhorn.fca.seamless.bitbucket.comments.PluginMetadata
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.BitbucketRepoContext
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.BitbucketRepoContextResolver
import dev.silverhorn.fca.seamless.bitbucket.comments.platform.CommitCommentService
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Settings panel registered under **Settings → Tools → Seamless Bitbucket Comments**.
 *
 * Server URL, project key and repo slug are normally derived from the Git remotes
 * (`.git/config`); the fields here are only an override (server URL) or a fallback
 * (project key / repo slug) for workspaces without a parsable Bitbucket remote.
 *
 * The Personal Access Token is stored exclusively in the OS credential store via
 * [PasswordSafe], keyed by **host** so that SSH remotes (`ssh://git@host:7999/...`)
 * and the HTTP API (`https://host/...`) share the same token.
 */
class BitbucketConfigurable : SearchableConfigurable {

    private val serverUrlField = JBTextField().apply {
        emptyText.text = "Derived from git remote (e.g. https://bitbucket.company.com)"
    }
    private val projectKeyField = JBTextField().apply { emptyText.text = "Derived from git remote" }
    private val repoSlugField = JBTextField().apply { emptyText.text = "Derived from git remote" }
    private val tokenField = JBPasswordField()
    private val checkOnStartupBox = JBCheckBox("On project open, check my last pushed commits for new comments")
    private val commitsToCheckSpinner = JBIntSpinner(20, 1, 200)
    private val testButton = JButton("Test Connection")
    private val testResultLabel = JBLabel().apply { setCopyable(true) }
    private val detectedLabel = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }

    private var panel: JPanel? = null

    override fun getId(): String = PluginMetadata.SETTINGS_CONFIGURABLE_ID

    override fun getDisplayName(): String = "Seamless Bitbucket Comments"

    override fun createComponent(): JComponent {
        testButton.addActionListener { testConnection() }
        panel = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("Detected from git:"), detectedLabel, true)
            .addSeparator()
            .addLabeledComponent(JBLabel("Server URL (override):"), serverUrlField, true)
            .addComponentToRightColumn(hint("Only needed if the HTTP URL differs from https://<ssh-host> (other port, context path, host)."))
            .addLabeledComponent(JBLabel("Project key (fallback):"), projectKeyField, true)
            .addLabeledComponent(JBLabel("Repository slug (fallback):"), repoSlugField, true)
            .addComponentToRightColumn(hint("Used only when no Bitbucket remote is found in the git config."))
            .addSeparator()
            .addLabeledComponent(JBLabel("Personal Access Token:"), tokenField, true)
            .addComponentToRightColumn(hint("Stored in the OS credential store per host. Leave empty to keep the current token."))
            .addComponentToRightColumn(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { add(testButton) })
            .addComponentToRightColumn(testResultLabel)
            .addSeparator()
            .addComponent(checkOnStartupBox)
            .addLabeledComponent(JBLabel("Commits to check:"), commitsToCheckSpinner, true)
            .addComponentToRightColumn(hint("Bitbucket has no API for new comments, so each commit is queried (1 request + 1 per changed file)."))
            .addComponentFillVertically(JPanel(), 0)
            .panel
        reset()
        return panel!!
    }

    private fun hint(text: String) = JBLabel(text).apply {
        foreground = UIUtil.getContextHelpForeground()
        font = UIUtil.getLabelFont(UIUtil.FontSize.SMALL)
    }

    private fun testConnection() {
        val project = ProjectManager.getInstance().openProjects.firstOrNull {
            !it.isDisposed && !it.isDefault && CommitCommentService.getInstance(it).resolveContext() != null
        }
        if (project == null) {
            testResultLabel.text = "<html><font color='#E55B5B'>✘</font> Open a project with a Bitbucket remote to test the connection.</html>"
            return
        }
        val typedToken = String(tokenField.password).takeIf { it.isNotBlank() }
        testButton.isEnabled = false
        testResultLabel.text = "Testing…"
        object : Task.Modal(project, "Testing Bitbucket connection", true) {
            private var report: ConnectionTester.Report? = null
            override fun run(indicator: ProgressIndicator) {
                report = ConnectionTester(project).run(indicator, typedToken)
            }
            override fun onSuccess() {
                testResultLabel.text = report?.toHtml() ?: ""
            }
            override fun onCancel() {
                testResultLabel.text = "Cancelled."
            }
            override fun onThrowable(error: Throwable) {
                testResultLabel.text = "<html><font color='#E55B5B'>✘</font> ${StringUtil.escapeXmlEntities(error.message ?: error.javaClass.simpleName)}</html>"
            }
            override fun onFinished() {
                testButton.isEnabled = true
            }
        }.queue()
    }

    override fun isModified(): Boolean {
        val state = BitbucketSettingsState.instance
        return serverUrlField.text.trim().trimEnd('/') != state.serverUrl
            || projectKeyField.text.trim() != state.projectKey
            || repoSlugField.text.trim() != state.repoSlug
            || tokenField.password.isNotEmpty()
            || checkOnStartupBox.isSelected != state.checkNewCommentsOnStartup
            || commitsToCheckSpinner.number != state.recentCommitsToCheck
    }

    override fun apply() {
        val state = BitbucketSettingsState.instance
        state.serverUrl = serverUrlField.text.trim().trimEnd('/')
        state.projectKey = projectKeyField.text.trim()
        state.repoSlug = repoSlugField.text.trim()
        state.checkNewCommentsOnStartup = checkOnStartupBox.isSelected
        state.recentCommitsToCheck = commitsToCheckSpinner.number

        val tokenChars = tokenField.password
        if (tokenChars.isNotEmpty()) {
            val token = String(tokenChars)
            // Store under every host we know about: the override URL and all detected remotes.
            val hosts = buildSet {
                if (state.serverUrl.isNotBlank()) add(BitbucketRepoContextResolver.hostOf(state.serverUrl))
                detectContexts().forEach { add(it.host) }
                if (isEmpty()) add(DEFAULT_HOST_KEY)
            }
            ApplicationManager.getApplication().executeOnPooledThread {
                hosts.forEach { host -> PasswordSafe.instance.set(credentialAttributes(host), Credentials(state.userSlug, token)) }
                // New token may belong to another user -> re-resolve who we are.
                ProjectManager.getInstance().openProjects.filterNot { it.isDisposed || it.isDefault }.forEach {
                    CommitCommentService.getInstance(it).ensureCurrentUser(force = true)
                }
            }
            tokenChars.fill('\u0000')
            tokenField.text = ""
        }
        updateDetectedLabel()
    }

    override fun reset() {
        val state = BitbucketSettingsState.instance
        serverUrlField.text = state.serverUrl
        projectKeyField.text = state.projectKey
        repoSlugField.text = state.repoSlug
        checkOnStartupBox.isSelected = state.checkNewCommentsOnStartup
        commitsToCheckSpinner.number = state.recentCommitsToCheck
        tokenField.text = ""
        updateDetectedLabel()
    }

    override fun disposeUIResources() {
        panel = null
    }

    private fun updateDetectedLabel() {
        val contexts = detectContexts()
        detectedLabel.text = if (contexts.isEmpty()) {
            "No Bitbucket remote found in the open projects"
        } else {
            contexts.joinToString(prefix = "<html>", postfix = "</html>", separator = "<br>") {
                "${it.serverUrl} &nbsp;·&nbsp; <b>${it.projectKey}</b> / <b>${it.repoSlug}</b>"
            }
        }
    }

    /** Contexts resolved from the Git remotes of all open projects (respecting the override URL). */
    private fun detectContexts(): List<BitbucketRepoContext> {
        val state = BitbucketSettingsState.instance
        return ProjectManager.getInstance().openProjects
            .filterNot { it.isDisposed || it.isDefault }
            .mapNotNull { runCatching { BitbucketRepoContextResolver.resolve(it, state) }.getOrNull() }
            .distinct()
    }

    companion object {
        /** Key used when a token is saved before any host is known. */
        private const val DEFAULT_HOST_KEY = "default"

        /** Credential key per plugin and host (not full URL), so SSH- and HTTP-derived contexts match. */
        fun credentialAttributes(host: String): CredentialAttributes =
            CredentialAttributes(generateServiceName(PluginMetadata.PLUGIN_ID, host.lowercase()))

        /**
         * Retrieves the stored token for the host of [serverUrl].
         * Falls back to the legacy full-URL key and the [DEFAULT_HOST_KEY].
         *
         * **Must be called from a background thread.**
         */
        fun loadToken(serverUrl: String): String? {
            val safe = PasswordSafe.instance
            val host = BitbucketRepoContextResolver.hostOf(serverUrl)
            return sequenceOf(
                credentialAttributes(host),
                CredentialAttributes(generateServiceName(PluginMetadata.PLUGIN_ID, serverUrl)), // legacy (<= 0.1)
                credentialAttributes(DEFAULT_HOST_KEY)
            ).firstNotNullOfOrNull { safe.get(it)?.getPasswordAsString()?.takeIf(String::isNotBlank) }
        }
    }
}
