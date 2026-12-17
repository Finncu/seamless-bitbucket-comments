package dev.silverhorn.fca.seamless.bitbucket.comments.ui.comments

import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.ui.LanguageTextField
import com.intellij.ui.TextFieldWithAutoCompletion
import dev.silverhorn.fca.seamless.bitbucket.comments.api.dto.UserDto
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.KeyStroke

/**
 * Multi-line comment input with submit / cancel buttons.
 *
 * Uses an [EditorTextField] (not a JTextArea): inside a diff editor, IDE editor actions such as
 * Backspace/Enter would otherwise be routed to the surrounding read-only diff editor.
 *
 * Shortcuts: **Ctrl+Enter** (⌘+Enter on macOS) submits, **Esc** cancels.
 */
class CommentComposer(
    project: Project,
    initialText: String = "",
    submitText: String = "Comment",
    placeholder: String = "Write a comment… (Markdown supported)",
    private val onSubmit: (String) -> Unit,
    private val onCancel: () -> Unit,
    /** Bitbucket user search for `@` completion; null disables completion. Called off the EDT. */
    mentionSearch: ((String) -> List<UserDto>)? = null
) : JPanel(BorderLayout(0, JBUI.scale(4))) {

    /** PSI-backed plain-text document: required for the IDE's completion popup to work in it. */
    private val document: Document =
        LanguageTextField.createDocument(initialText, PlainTextLanguage.INSTANCE, project, LanguageTextField.SimpleDocumentCreator())
            ?: EditorFactory.getInstance().createDocument(initialText)

    init {
        if (mentionSearch != null) {
            TextFieldWithAutoCompletion.installCompletion(document, project, MentionCompletionProvider(mentionSearch), true)
        }
    }

    val textField: EditorTextField = object : EditorTextField(document, project, FileTypes.PLAIN_TEXT, false, false) {
        override fun createEditor(): EditorEx = super.createEditor().apply {
            settings.isUseSoftWraps = true
            settings.additionalLinesCount = 0
            settings.isLineNumbersShown = false
            settings.isCaretRowShown = false
            setVerticalScrollbarVisible(false)
            setHorizontalScrollbarVisible(false)
            contentComponent.border = JBUI.Borders.empty(4, 6)
        }

        override fun getPreferredSize(): Dimension {
            val pref = super.getPreferredSize()
            val minHeight = getFontMetrics(font).height * MIN_ROWS + JBUI.scale(10)
            return Dimension(pref.width, maxOf(pref.height, minHeight))
        }
    }.apply {
        setPlaceholder(placeholder)
        setShowPlaceholderWhenFocused(true)
    }

    private val submitButton = JButton(submitText)
    private val cancelButton = JButton("Cancel")
    private val statusLabel = JBLabel().apply {
        foreground = UIUtil.getContextHelpForeground()
        font = JBUI.Fonts.smallFont()
    }

    init {
        isOpaque = false
        add(textField, BorderLayout.CENTER)

        val hint = (if (SystemInfo.isMac) "⌘⏎ to submit · Esc to cancel" else "Ctrl+Enter to submit · Esc to cancel") +
            if (mentionSearch != null) " · @ to mention" else ""
        statusLabel.text = hint
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(6), 0)).apply {
            isOpaque = false
            add(statusLabel)
            add(cancelButton)
            add(submitButton)
        }
        add(buttons, BorderLayout.SOUTH)

        submitButton.addActionListener { submit() }
        cancelButton.addActionListener { onCancel() }
        updateSubmitEnabled()

        document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                updateSubmitEnabled()
                revalidate() // let the inlay grow/shrink with the text
            }
        })

        val modifier = if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
        DumbAwareAction.create { submit() }.registerCustomShortcutSet(
            CustomShortcutSet(
                KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, modifier), null),
                KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), null)
            ),
            textField
        )
        DumbAwareAction.create {
            // Esc with an open @-completion popup only closes the popup.
            val lookup = textField.editor?.let { LookupManager.getActiveLookup(it) }
            if (lookup != null) lookup.hideLookup(true) else onCancel()
        }.registerCustomShortcutSet(
            CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)), textField
        )
    }

    val text: String get() = document.text

    /** Hides the own Submit/Cancel buttons (e.g. inside a dialog that has OK/Cancel). */
    fun hideButtons() {
        submitButton.isVisible = false
        cancelButton.isVisible = false
    }

    private fun submit() {
        val value = document.text.trim()
        if (value.isEmpty() || !submitButton.isEnabled) return
        onSubmit(value)
    }

    private fun updateSubmitEnabled() {
        submitButton.isEnabled = document.text.isNotBlank() && textField.isEnabled
    }

    /** Disables the input while a request is running and shows [message]. */
    fun setBusy(busy: Boolean, message: String? = null) {
        textField.isEnabled = !busy
        textField.isViewer = busy
        cancelButton.isEnabled = !busy
        submitButton.isEnabled = !busy && document.text.isNotBlank()
        if (message != null) statusLabel.text = message
    }

    fun requestTextFocus() {
        ApplicationManager.getApplication().invokeLater({
            IdeFocusManager.findInstanceByComponent(textField).requestFocus(textField, true)
            textField.editor?.caretModel?.moveToOffset(document.textLength)
        }, ModalityState.any())
    }

    private companion object {
        const val MIN_ROWS = 3
    }
}
