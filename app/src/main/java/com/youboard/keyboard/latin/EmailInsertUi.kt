// SPDX-License-Identifier: GPL-3.0-only
package com.youboard.keyboard.latin

import android.app.AlertDialog
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.youboard.keyboard.compat.isDeviceLocked
import com.youboard.keyboard.compat.isUserLocked
import com.youboard.keyboard.latin.common.ColorType
import com.youboard.keyboard.latin.settings.Settings
import com.youboard.keyboard.latin.suggestions.SuggestionStripView
import com.youboard.keyboard.latin.utils.dpToPx
import com.youboard.keyboard.latin.utils.getPlatformDialogThemeContext

/** The popup and strip belong to a single editor. Never carry a choice over to another field. */
class EmailInsertUi(private val ime: LatinIME) {
    private var picker: AlertDialog? = null
    private var suggestions: View? = null
    private var offerSuggestions = false

    fun reset() {
        picker?.dismiss()
        picker = null
        clearSuggestions()
    }

    fun clearSuggestions() {
        offerSuggestions = false
        suggestions?.let { (it.parent as? ViewGroup)?.removeView(it) }
        suggestions = null
    }

    private fun unlocked() = !Settings.getValues().mIsLocked && !isUserLocked(ime) && !isDeviceLocked(ime)

    private fun eligible(): Boolean {
        val editor = ime.currentInputEditorInfo ?: return false
        val settings = Settings.getValues()
        // A restart can change the editor flags without reloading the keyboard settings.
        val privateField = editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        return EmailInserts.canSuggest(editor.inputType, privateField || settings.mIncognitoModeEnabled,
            settings.mSuggestionStripHiddenPerUserSettings) && !ime.isEmojiSearch && unlocked()
    }

    fun start() {
        reset()
        offerSuggestions = eligible() && EmailInserts.store(ime).suggest
    }

    private fun emptyField(): Boolean {
        val connection = ime.mInputLogic.mConnection
        return connection.expectedSelectionStart == 0 && !connection.hasSelection() &&
            connection.getTextAfterCursor(1, 0)?.isEmpty() == true
    }

    fun tryShow(strip: SuggestionStripView): Boolean {
        if (!offerSuggestions || !eligible() || !emptyField()) return false
        suggestions?.let {
            if (it.parent === strip.findViewById<ViewGroup>(R.id.suggestions_strip)) return true
        }
        val entries = EmailInserts.store(ime).load().orEmpty()
        if (entries.isEmpty()) return false
        val row = LinearLayout(strip.context)
        val scroll = HorizontalScrollView(strip.context).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            isFillViewport = true
            addView(row, WRAP_CONTENT, MATCH_PARENT)
        }
        val titles = entries.groupingBy { it.title }.eachCount()
        for (entry in entries) {
            val button = TextView(strip.context, null, R.attr.suggestionWordStyle).apply {
                text = if (titles[entry.title] == 1) entry.title else entry.value
                contentDescription = if (text == entry.value) entry.value else "$text, ${entry.value}"
                gravity = Gravity.CENTER
                setSingleLine()
                setTextColor(Settings.getValues().mColors.get(ColorType.SUGGESTED_WORD))
                val space = 12.dpToPx(resources)
                setPadding(space, 0, space, 0)
                setOnClickListener {
                    if (suggestions === scroll && scroll.parent != null && eligible() && emptyField())
                        ime.insertQuickText(entry.value)
                }
            }
            row.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, 1f))
        }
        suggestions = scroll
        strip.setExternalSuggestionView(scroll, false)
        strip.setToolbarVisibility(false)
        return true
    }

    fun showPicker(token: IBinder?) {
        if (token == null || !unlocked() || picker != null) return
        val entries = EmailInserts.store(ime).load().orEmpty()
        if (entries.isEmpty()) {
            ime.manageEmails()
            return
        }
        val context = getPlatformDialogThemeContext(ime)
        val items = object : ArrayAdapter<QuickInsert>(context, android.R.layout.simple_list_item_2,
            android.R.id.text1, entries) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val entry = entries[position]
                view.findViewById<TextView>(android.R.id.text1).text = entry.title
                view.findViewById<TextView>(android.R.id.text2).apply {
                    visibility = if (entry.label.isEmpty()) View.GONE else View.VISIBLE
                    text = entry.value
                }
                return view
            }
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.email_addresses)
            .setAdapter(items) { dialog, index ->
                if (picker === dialog && unlocked()) ime.insertQuickText(entries[index].value)
            }
            .setNeutralButton(R.string.email_manage) { _, _ -> if (unlocked()) ime.manageEmails() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.apply {
            attributes = attributes.apply {
                this.token = token
                type = LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
                gravity = Gravity.BOTTOM
            }
            addFlags(LayoutParams.FLAG_ALT_FOCUSABLE_IM or LayoutParams.FLAG_SECURE)
        }
        dialog.setOnDismissListener { if (picker === dialog) picker = null }
        picker = dialog
        dialog.show()
    }
}
