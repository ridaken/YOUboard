// SPDX-License-Identifier: GPL-3.0-only
package com.youboard.keyboard.latin

import android.content.Context
import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import com.youboard.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import com.youboard.keyboard.latin.utils.ToolbarKey
import com.youboard.keyboard.latin.utils.addPinnedKey
import com.youboard.keyboard.latin.utils.getEnabledToolbarKeys
import com.youboard.keyboard.latin.utils.getPinnedToolbarKeys
import com.youboard.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class QuickInsertTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun orderedLocalEntries() {
        val store = EmailInserts.store(context)
        assertFalse(store.suggest)
        assertEquals(emptyList(), store.load())
        val entries = listOf(QuickInsert("a@b.com"), QuickInsert("x+y@z.com", "My \"alias\""))
        store.save(entries)
        store.suggest = true
        assertTrue(EmailInserts.store(context).suggest)
        assertEquals(entries, EmailInserts.store(context).load())
        store.save(entries.reversed())
        assertEquals(entries.reversed(), store.load())
        assertEquals(emptyList(), QuickInsertStore(context, "other").load())
        assertFalse(context.prefs().all.values.any { it.toString().contains("a@b.com") })
        store.save(emptyList())
        assertEquals(emptyList(), store.load())
    }

    @Test fun acceptsAliasesAndRejectsMalformedValues() {
        assertTrue(EmailInserts.valid("First.Last+test@example.org"))
        assertTrue(EmailInserts.valid("名字@例子.中国"))
        listOf("", "user", "a@", "@b", "a@@b", "a..b@c", "a@.b", "a@b\n", "a b@c", "a@b,c@d")
            .forEach { assertFalse(EmailInserts.valid(it), it) }
    }

    @Test fun onlyEligibleEmailFields() {
        val email = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val web = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        assertTrue(EmailInserts.canSuggest(email, false, false))
        assertTrue(EmailInserts.canSuggest(web or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, false, false))
        assertFalse(EmailInserts.canSuggest(email, true, false))
        assertFalse(EmailInserts.canSuggest(email, false, true))
        assertFalse(EmailInserts.canSuggest(InputType.TYPE_CLASS_TEXT, false, false))
        assertFalse(EmailInserts.canSuggest(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, false, false))
    }

    @Test fun toolbarKeyCanBePinnedAndIsBlockedWhenLocked() {
        val key = ToolbarKey.EMAIL_ADDRESSES
        assertTrue(key in getEnabledToolbarKeys(context.prefs()))
        addPinnedKey(context.prefs(), key)
        assertTrue(key in getPinnedToolbarKeys(context.prefs()))
        assertTrue(KeyCode.isIsBlockedWhenLocked(KeyCode.EMAIL_ADDRESSES))
    }
}
