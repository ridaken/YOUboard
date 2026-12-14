// SPDX-License-Identifier: GPL-3.0-only
package com.youboard.keyboard.latin

import android.content.Context
import android.text.InputType
import androidx.core.content.edit
import com.youboard.keyboard.latin.utils.InputTypeUtils
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
data class QuickInsert(val value: String, val label: String = "") {
    val title get() = label.ifEmpty { value }
}

// One ordered list per kind, separate from the clipboard and exported keyboard preferences.
class QuickInsertStore(context: Context, private val kind: String) {
    private val prefs = context.getSharedPreferences("quick_inserts", Context.MODE_PRIVATE)

    var suggest: Boolean
        get() = prefs.getBoolean("${kind}_suggest", false)
        set(value) = prefs.edit { putBoolean("${kind}_suggest", value) }

    fun load(): List<QuickInsert>? = try {
        Json.decodeFromString<List<QuickInsert>>(prefs.getString(kind, "[]")!!)
    } catch (_: SerializationException) {
        null
    }

    fun save(entries: List<QuickInsert>) {
        prefs.edit { putString(kind, Json.encodeToString(entries)) }
    }
}

object EmailInserts {
    fun store(context: Context) = QuickInsertStore(context, "emails")

    fun canSuggest(inputType: Int, incognito: Boolean, stripHidden: Boolean) =
        !incognito && !stripHidden && inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            InputTypeUtils.isEmailVariation(inputType and InputType.TYPE_MASK_VARIATION)

    // Allow plus aliases, non-ASCII names and private domains. Catch common mistakes without
    // trying to impose any particular provider's account naming rules.
    fun valid(value: String): Boolean {
        val parts = value.split('@')
        return parts.size == 2 && parts.all { it.isNotEmpty() && !it.startsWith('.') &&
            !it.endsWith('.') && ".." !in it } &&
            value.none { it.isWhitespace() || it.isISOControl() || it in ",;<>" }
    }
}
