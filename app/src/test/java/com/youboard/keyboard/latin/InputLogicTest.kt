// SPDX-License-Identifier: GPL-3.0-only
package com.youboard.keyboard.latin

import android.os.Handler
import android.os.Message
import android.text.InputType
import android.view.inputmethod.*
import androidx.core.content.edit
import com.youboard.keyboard.ShadowInputMethodManager2
import com.youboard.keyboard.ShadowInputMethodService
import com.youboard.keyboard.ShadowInputMethodService.Companion.composingEnd
import com.youboard.keyboard.ShadowInputMethodService.Companion.composingStart
import com.youboard.keyboard.ShadowInputMethodService.Companion.selectedText
import com.youboard.keyboard.ShadowInputMethodService.Companion.selectionEnd
import com.youboard.keyboard.ShadowInputMethodService.Companion.selectionStart
import com.youboard.keyboard.ShadowLocaleManagerCompat
import com.youboard.keyboard.event.Event
import com.youboard.keyboard.keyboard.KeyboardSwitcher
import com.youboard.keyboard.keyboard.MainKeyboardView
import com.youboard.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import com.youboard.keyboard.latin.ShadowFacilitator2.Companion.lastAddedWord
import com.youboard.keyboard.latin.SuggestedWords.SuggestedWordInfo
import com.youboard.keyboard.latin.common.Constants
import com.youboard.keyboard.latin.common.LocaleUtils.constructLocale
import com.youboard.keyboard.latin.common.StringUtils
import com.youboard.keyboard.latin.inputlogic.InputLogic
import com.youboard.keyboard.latin.inputlogic.SpaceState
import com.youboard.keyboard.latin.settings.Settings
import com.youboard.keyboard.latin.utils.ScriptUtils
import com.youboard.keyboard.latin.utils.SubtypeSettings
import com.youboard.keyboard.latin.utils.getTimestampFormatter
import com.youboard.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog
import java.util.*
import kotlin.math.min
import kotlin.streams.asSequence
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class,
    ShadowHandler::class,
    ShadowFacilitator2::class,
])
class InputLogicTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val settingsValues get() = Settings.getValues()
    private val inputLogic get() = latinIME.mInputLogic
    private val connection: RichInputConnection get() = inputLogic.mConnection
    private val composerReader = InputLogic::class.java.getDeclaredField("mWordComposer").apply { isAccessible = true }
    private val composer get() = composerReader.get(inputLogic) as WordComposer
    private val spaceStateReader = InputLogic::class.java.getDeclaredField("mSpaceState").apply { isAccessible = true }
    private val spaceState get() = spaceStateReader.get(inputLogic) as Int
    private val beforeComposingReader = RichInputConnection::class.java.getDeclaredField("mCommittedTextBeforeComposingText").apply { isAccessible = true }
    private val connectionTextBeforeComposingText get() = (beforeComposingReader.get(connection) as CharSequence).toString()
    private val composingReader = RichInputConnection::class.java.getDeclaredField("mComposingText").apply { isAccessible = true }
    private val connectionComposingText get() = (composingReader.get(connection) as CharSequence).toString()

    private val textBeforeCursor get() = ShadowInputMethodService.textBeforeCursor
    private val textAfterCursor get() = ShadowInputMethodService.textAfterCursor
    private val composingText get() = ShadowInputMethodService.composingText
    private val text get() = ShadowInputMethodService.text
    private val cursor get() = ShadowInputMethodService.cursor
    private var currentInputType get() = ShadowInputMethodService.currentInputType
        set(value) { ShadowInputMethodService.currentInputType = value }
    private var currentImeOptions get() = ShadowInputMethodService.currentImeOptions
        set(value) { ShadowInputMethodService.currentImeOptions = value }

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
    }

    @Test fun `quick insert preserves spelling and replaces the selection only`() {
        val value = "Me+shopping@Example.org"
        setText("Use old here")
        setCursorPosition(4, 7)
        latinIME.insertQuickText(value)
        handleMessages()
        assertEquals("Use $value here", text)
        assertEquals("Use $value", textBeforeCursor)
        checkConnectionConsistency()
    }

    @Test fun `quick insert does not autocorrect composing text or append spaces`() {
        chainInput("ypu")
        latinIME.insertQuickText("Me+tag@example.org")
        handleMessages()
        assertEquals("ypuMe+tag@example.org", text)
        checkConnectionConsistency()
    }

    @Test fun `email strip is opt in and inserts the address behind the label`() {
        val context = android.view.ContextThemeWrapper(latinIME,
            com.youboard.keyboard.keyboard.KeyboardTheme.getKeyboardTheme(latinIME).mStyleId)
        val strip = com.youboard.keyboard.latin.suggestions.SuggestionStripView(context, null)
        strip.id = R.id.suggestion_strip_view
        latinIME.setInputView(android.widget.FrameLayout(context).apply {
            addView(strip)
            addView(MainKeyboardView(context, null).apply { id = R.id.keyboard_view })
        })
        val value = "Me+tag@example.org"
        val store = EmailInserts.store(latinIME)
        store.save(listOf(QuickInsert(value, "Work")))
        fun choice() = arrayListOf<android.view.View>().also {
            strip.findViewsWithText(it, "Work", android.view.View.FIND_VIEWS_WITH_TEXT)
        }.singleOrNull()

        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        assertEquals(null, choice())
        store.suggest = true
        setText("")
        assertTrue(choice()!!.performClick())
        handleMessages()
        assertEquals(value, text)
        assertEquals(null, choice())
        setText("already here")
        assertEquals(null, choice())
        setText("")
        val staleChoice = checkNotNull(choice())
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertEquals(null, choice())
        staleChoice.performClick()
        assertEquals("", text)
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        assertTrue(choice() != null)
        currentImeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setText("")
        assertEquals(null, choice())
        currentImeOptions = 0
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText("")
        assertEquals(null, choice())
    }

    @Test fun inputCode() {
        input('c')
        assertEquals("c", textBeforeCursor)
        assertEquals("c", getTextFromConnection())
        assertEquals("", textAfterCursor)
        assertEquals("c", composingText)
        latinIME.mHandler.onFinishInput()
        assertEquals("", composingText)
    }

    @Test fun delete() {
        setText("hello there ")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello there", text)
        assertEquals("there", composingText)
    }

    @Test fun deleteWordUsesWholeWordAndKeepsWhitespaceSeparate() {
        setText("hello there ")
        functionalKeyPress(KeyCode.DELETE_WORD)
        assertEquals("hello there", text)
        functionalKeyPress(KeyCode.DELETE_WORD)
        assertEquals("hello ", text)
    }

    @Test fun deleteWordInvalidatesAlwaysReplaceWithoutApplyingIt() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu")
        functionalKeyPress(KeyCode.DELETE_WORD)
        assertEquals("", text)
        typeAlwaysReplace(" ")
        assertEquals(" ", text)
    }

    @Test fun deleteMultiCodepointText() {
        setText("hello there \uD83E\uDF00")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello there ", text)
    }

    @Test fun deleteCombinedText() {
        setText("hello there э́")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello there ", text)

        setText("hello there H̵̛͕̞̦̰̜͍̰̥̟͆̏͂̌͑́ͅ")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello there ", text)
    }

    @Test fun deleteInsideWord() {
        setText("hello you there")
        setCursorPosition(8) // after o in you
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello yu there", text)
        assertEquals("yu", composingText)
    }

    @Test fun insertLetterIntoWord() {
        setText("hello")
        setCursorPosition(3) // after first l
        input('i')
        assertEquals("helilo", getWordAtCursor())
        assertEquals("helilo", getTextFromConnection())
        assertEquals(4, getCursorPosition())
        assertEquals(4, cursor)
        assertEquals("", composingText)
    }

    @Test fun insertLetterIntoWordWithWeirdEditor() {
        currentInputType = 180225 // should not change much, but just to be sure
        setText("hello")
        setCursorPosition(3, weirdTextField = true) // after first l
        input('i')
        assertEquals("helilo", getWordAtCursor())
        assertEquals("helilo", getTextFromConnection())
        assertEquals(4, getCursorPosition())
        assertEquals(4, cursor)
    }

    @Test fun insertLetterIntoOneOfSeveralWords() {
        setText("hello my friend")
        setCursorPosition(7) // between m and y
        input('a')
        assertEquals("may", getWordAtCursor())
        assertEquals("hello may friend", getTextFromConnection())
        assertEquals(8, getCursorPosition())
        assertEquals(8, cursor)
    }

    @Test fun combineHangul() {
        val ko = SubtypeSettings.getResourceSubtypesForLocale("ko".constructLocale()).first()
        latinIME.switchToSubtype(ko)
        chainInput("ㅂㄱㅑ")
        assertEquals("ㅂ갸", text)
    }

    @Test fun emojiHangul() {
        val ko = SubtypeSettings.getResourceSubtypesForLocale("ko".constructLocale()).first()
        latinIME.switchToSubtype(ko)
        input(0x1F970)
        assertEquals("\uD83E\uDD70", text)
    }

    // todo: make it work, but it might not be that simple because adding is done in combiner
    //  https://github.com/HeliBorg/HeliBoard/issues/214
    @Test fun insertLetterIntoWordHangulFails() {
        if (BuildConfig.BUILD_TYPE == "runTests") return
        latinIME.switchToSubtype(SubtypeSettings.getResourceSubtypesForLocale("ko".constructLocale()).first())
        chainInput("ㅛㅎㄹㅎㅕㅛ")
        setCursorPosition(3)
        input('ㄲ') // fails, as expected from the hangul issue when processing the event in onCodeInput
        assertEquals("ㅛㅎㄹㄲ혀ㅛ", getWordAtCursor())
        assertEquals("ㅛㅎㄹㄲ혀ㅛ", getTextFromConnection())
        assertEquals("ㅛㅎㄹㄲ혀ㅛ", textBeforeCursor + textAfterCursor)
        assertEquals(4, getCursorPosition())
        assertEquals(4, cursor)
    }

    // see issue 1447
    @Test fun separatorAfterHangul() {
        latinIME.switchToSubtype(SubtypeSettings.getResourceSubtypesForLocale("ko".constructLocale()).first())
        chainInput("ㅛ.")
        assertEquals("ㅛ.", text)
    }

    @Test fun deleteHangulInDebugMode() { // issue 1551, later only happened on phone
        latinIME.switchToSubtype(SubtypeSettings.getResourceSubtypesForLocale("ko".constructLocale()).first())
        setText("ㅛㅛ ")
        functionalKeyPress(KeyCode.DELETE)
        functionalKeyPress(KeyCode.DELETE)
        functionalKeyPress(KeyCode.DELETE)
    }

    @Test fun separatorUnselectsWord() {
        setText("hello")
        assertEquals("hello", composingText)
        input('.')
        assertEquals("", composingText)
    }

    @Test fun autospace() {
        setText("hello")
        input('.')
        input('a')
        assertEquals("hello.a", textBeforeCursor)
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        setText("hello")
        input('.')
        input('a')
        assertEquals("hello. a", textBeforeCursor)
    }

    @Test fun autospaceButWithTextAfter() {
        setText("hello there")
        setCursorPosition(5) // after hello
        input('.')
        input('a')
        assertEquals("hello.a", textBeforeCursor)
        assertEquals("hello.a there", text)
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        setText("hello there")
        setCursorPosition(5) // after hello
        input('.')
        input('a')
        assertEquals("hello. a", textBeforeCursor)
        assertEquals("hello. a there", text)
    }

    @Test fun noAutospaceInUrlField() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("example.net")
        assertEquals("example. net", text)
        lastAddedWord = ""
        setText("")
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        chainInput("example.net")
        assertEquals("", lastAddedWord)
        assertEquals("example.net", text)
        assertEquals("example.net", composingText)
    }

    @Test fun noAutospaceInUrlFieldWhenPickingSuggestion() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        chainInput("exam")
        pickSuggestion("example")
        assertEquals("example", text)
        input('.')
        assertEquals("example.", text)
    }

    @Test fun noAutospaceForDetectedUrl() { // "light" version, should work without url detection
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("http://example.net")
        assertEquals("http://example.net", text)
        assertEquals("http", lastAddedWord)
        assertEquals("example.net", composingText)
    }

    @Test fun noAutospaceForDetectedEmail() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("mail@example.com")
        assertEquals("mail@example.com", text)
        assertEquals("mail@example", lastAddedWord) // todo: do we want this? not really nice, but don't want to be too aggressive with URL detection disabled
        assertEquals("com", composingText) // todo: maybe this should still see the whole address as a single word? or don't be too aggressive?
        setText("")
        lastAddedWord = ""
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("mail@example.com")
        assertEquals("", lastAddedWord)
        assertEquals("mail@example.com", composingText)
    }

    @Test fun urlDetectionThings() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("...h")
        assertEquals("...h", text)
        assertEquals("h", composingText)
        reset()
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("bla..")
        assertEquals("bla..", text)
        assertEquals("", composingText)
        reset()
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("bla.c")
        assertEquals("bla.c", text)
        assertEquals("bla.c", composingText)
        reset()
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHIFT_REMOVES_AUTOSPACE, true) }
        input("bla")
        input('.')
        functionalKeyPress(KeyCode.SHIFT) // should remove the phantom space (in addition to normal effect)
        input('c')
        assertEquals("bla.c", text)
        assertEquals("bla.c", composingText)
    }

    @Test fun stripSeparatorsBeforeAddingToHistoryWithURLDetection() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("example.com.")
        assertEquals("example.com.", composingText)
        input(' ')
        assertEquals("example.com", lastAddedWord)
    }

    @Test fun dontSelectConsecutiveSeparatorsWithURLDetection() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("bla..")
        assertEquals("", composingText)
        assertEquals("bla..", text)
    }

    @Test fun selectDoesSelect() {
        setText("this is some text")
        setCursorPosition(3, 8)
        assertEquals("s is ", text.substring(3, 8))
    }

    @Test fun noComposingForPasswordFields() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        input('a')
        input('b')
        assertEquals("", composingText)
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        input('.')
        input('c')
        assertEquals("", composingText)
    }

    @Test fun `don't select whole thing as composing word if URL detection disabled`() {
        setText("http://example.com")
        setCursorPosition(13) // between l and e
        assertEquals("example", composingText)
    }

    @Test fun `select whole thing except http(s) as composing word if URL detection enabled and selecting`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setText("http://example.com")
        setCursorPosition(13) // between l and e
        assertEquals("example.com", composingText)
        setText("http://bla.com http://example.com ")
        setCursorPosition(29) // between l and e
        assertEquals("example.com", composingText)
    }

    @Test fun `select whole thing except http(s) as composing word if URL detection enabled and typing`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("http://example.com")
        assertEquals("example.com", composingText)
    }

    @Test fun `don't add partial URL to history`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setText("http:/") // just so lastAddedWord isn't set to http
        chainInput("/bla.com")
        assertEquals("", lastAddedWord)
    }

    @Test fun urlProperlySelected() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        setText("http://example.com/here")
        setCursorPosition(18) // after .com
        functionalKeyPress(KeyCode.DELETE)
        functionalKeyPress(KeyCode.DELETE)
        functionalKeyPress(KeyCode.DELETE) // delete com
        // todo: do we really want no composing text?
        //  probably not... try not to break composing
        assertEquals("", composingText)
        chainInput("net")
        assertEquals("example.net", composingText)
    }

    @Test fun urlProperlySelectedWhenNotDeletingFullTld() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setText("http://example.com/here")
        setCursorPosition(18) // after .com
        functionalKeyPress(KeyCode.DELETE)
        functionalKeyPress(KeyCode.DELETE) // delete om
        // todo: this is a weird difference to deleting the full TLD (see urlProperlySelected)
        //  what do we want here? (probably consistency)
        assertEquals("example.c/here", composingText)
        chainInput("z")
        assertEquals("", composingText) // todo: this is a weird difference to deleting the full TLD
//        assertEquals("example.cz", composingText) // fails, but probably would be better than above
    }

    @Test fun dontCommitPartialUrlBeforeFirstPeriod() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        // type http://bla. -> bla not selected, but clearly url, also means http://bla is committed which we probably don't want
        chainInput("http://bla.")
        assertEquals("bla.", composingText)
    }

    @Test fun `intermediate commits in text field without protocol`() {
        chainInput("bla.")
        assertEquals("bla", lastAddedWord)
        chainInput("com/")
        assertEquals("com", lastAddedWord)
        chainInput("img.jpg")
        assertEquals("img", lastAddedWord)
        assertEquals("jpg", composingText)
    }

    @Test fun `intermediate commit in text field without protocol and with URL detection`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("bla.com/img.jpg")
        assertEquals("bla", lastAddedWord)
        assertEquals("bla.com/img.jpg", composingText)
    }

    @Test fun `only protocol commit in text field with protocol and URL detection`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("http://bla.com/img.jpg")
        assertEquals("http", lastAddedWord)
        assertEquals("bla.com/img.jpg", composingText)
    }

    @Test fun `no intermediate commit in URL field with protocol`() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        chainInput("http://bla.com/img.jpg")
        assertEquals("http", lastAddedWord) // todo: somehow avoid?
        assertEquals("http://bla.com/img.jpg", text)
        assertEquals("bla.com/img.jpg", composingText)
    }

    @Test fun `no intermediate commit in URL field with protocol and URL detection`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        chainInput("http://bla.com/img.jpg")
        assertEquals("http", lastAddedWord) // todo: somehow avoid?
        assertEquals("http://bla.com/img.jpg", text)
        assertEquals("bla.com/img.jpg", composingText)
    }

    @Test fun `no intermediate commit in URL field without protocol`() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        chainInput("bla.com/img.jpg")
        assertEquals("", lastAddedWord)
        assertEquals("bla.com/img.jpg", text)
        assertEquals("bla.com/img.jpg", composingText)
    }

    @Test fun `no intermediate commit in URL field without protocol and with URL detection`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        chainInput("bla.com/img.jpg")
        assertEquals("", lastAddedWord)
        assertEquals("bla.com/img.jpg", text)
        assertEquals("bla.com/img.jpg", composingText)
    }

    @Test fun `don't accidentally detect some other text fields as URI`() {
        // see comment in InputLogic.textBeforeCursorMayBeUrlOrSimilar
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE)
        chainInput("Hey,why")
        assertEquals("Hey, why", text)
    }

    @Test fun `URL detection does not trigger on non-words`() {
        // first make sure it works without URL detection
        chainInput("15:50-17")
        assertEquals("15:50-17", text)
        assertEquals("", composingText)
        // then with URL detection
        reset()
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        chainInput("15:50-17")
        assertEquals("15:50-17", text)
        assertEquals("", composingText)
    }

    @Test fun `autospace after selecting a suggestion`() {
        pickSuggestion("this")
        input('b')
        assertEquals("this b", text)
        assertEquals("b", composingText)
    }

    @Test fun `autospace works in URL field when input isn't URL`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        pickSuggestion("this")
        input('b')
        assertEquals("this b", text)
        assertEquals("b", composingText)
    }

    // https://github.com/HeliBorg/HeliBoard/issues/215
    // https://github.com/HeliBorg/HeliBoard/issues/229
    @Test fun `autospace works in URL field when input isn't URL, also for multiple suggestions`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        pickSuggestion("this")
        pickSuggestion("is")
        assertEquals("this is", text)
        pickSuggestion("not")
        assertEquals("this is not", text)
        input('c')
        assertEquals("this is not c", text)
        assertEquals("c", composingText)
    }

    @Test fun `emoji is added to dictionary`() {
        // check both text and codepoint input
        chainInput("hello ")
        input(0x1F36D)
        assertEquals(StringUtils.newSingleCodePointString(0x1F36D), lastAddedWord)
        reset()
        chainInput("hello ")
        input("🤗")
        assertEquals("\uD83E\uDD17", lastAddedWord)

        reset()
        chainInput("hello ")
        input("why 🤗 ") // not added because it's not only emoji (input can come from pasting)
        assertEquals("hello", lastAddedWord)
    }

    @Test fun `emoji uses phantom space`() {
        // check both text and codepoint input
        pickSuggestion("hi")
        input("🤗")
        assertEquals("\uD83E\uDD17", lastAddedWord)
        assertEquals("hi \uD83E\uDD17", text)
        reset()
        pickSuggestion("hi")
        input(0x1F36D)
        assertEquals(StringUtils.newSingleCodePointString(0x1F36D), lastAddedWord)
        assertEquals("hi ${StringUtils.newSingleCodePointString(0x1F36D)}", text)
    }

    // https://github.com/HeliBorg/HeliBoard/issues/230
    @Test fun `no autospace after opening quotes`() {
        chainInput("\"Hi\" \"h")
        assertEquals("\"Hi\" \"h", text)
        assertEquals("h", composingText)
        reset()
        chainInput("\"Hi\", \"h")
        assertEquals("\"Hi\", \"h", text)
        assertEquals("h", composingText)
    }

    @Test fun `autospace works in URL field when starting with quotes`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        input("\"")
        pickSuggestion("this")
        input("i")
        assertEquals("\"this i", text)
    }

    // The standard input helper assumes each key appends text without moving the space.
    private fun typePunctuation(mark: Char, expected: String) {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(mark.code, 0, 0, 0, false))
        handleMessages()
        assertEquals(expected, text)
        assertEquals(expected.length, cursor)
        checkConnectionConsistency()
    }

    @Test fun `smart punctuation moves the typed space with or without autocorrect`() {
        for (autocorrect in listOf(false, true)) {
            latinIME.prefs().edit {
                putBoolean(Settings.PREF_AUTO_CORRECTION, autocorrect)
                putBoolean(Settings.PREF_INLINE_EMOJI_SEARCH, false)
            }
            currentInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            for (mark in ".,!?;:") {
                setText("")
                if (autocorrect) {
                    chainInput("hullo")
                    getAutocorrectedWithSpaceAfter("hello", "hullo")
                } else {
                    chainInput("hello ")
                }
                typePunctuation(mark, "hello$mark ")
                functionalKeyPress(KeyCode.DELETE)
                assertEquals("hello ", text)
                typePunctuation('!', "hello! ")
            }
        }
    }

    @Test fun `smart punctuation clusters marks and updates sentence capitalization`() {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
        }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        chainInput("Really ")
        typePunctuation('?', "Really? ")
        typePunctuation('!', "Really?! ")
        assertTrue(inputLogic.getCurrentAutoCapsState(settingsValues) and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("Really? ", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("Really ", text)
        typePunctuation(',', "Really, ")
        assertEquals(0, inputLogic.getCurrentAutoCapsState(settingsValues) and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        chainInput("yes")
        assertEquals("Really, yes", text)
    }

    @Test fun `smart punctuation leaves literal spaces and cursor edits alone`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, false) }
        setText("")
        chainInput("hello  !")
        assertEquals("hello  !", text)
        setText("hello ")
        input('!')
        assertEquals("hello !", text)
        setText("")
        chainInput("hello ")
        setCursorPosition(0)
        setCursorPosition(6)
        input('!')
        assertEquals("hello !", text)
        setText(" world")
        setCursorPosition(0)
        chainInput("hello !")
        assertEquals("hello ! world", text)
    }

    @Test fun `smart punctuation can be disabled independently of autocorrect`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SMART_PUNCTUATION, false) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        chainInput("hullo")
        getAutocorrectedWithSpaceAfter("hello", "hullo")
        input('.')
        assertEquals("hello .", text)
    }

    @Test fun `smart punctuation checks the editor before moving or undoing a mark`() {
        chainInput("hello ")
        ShadowInputMethodService.unavailableTextBeforeCursor = true
        typePunctuation('!', "hello !")
        ShadowInputMethodService.unavailableTextBeforeCursor = false

        setText("")
        chainInput("hello ")
        typePunctuation('!', "hello! ")
        // A host edit before the selection callback must fall back to a single ordinary deletion.
        ShadowInputMethodService.text = "hello? "
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE,
            0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        handleMessages()
        assertEquals("hello?", text)
    }

    @Test fun `smart punctuation works with punctuation suggestions already visible`() {
        chainInput("hello")
        inputLogic.setSuggestedWords(settingsValues.mPunctuationSuggestions)
        input(' ')
        typePunctuation('!', "hello! ")
    }

    @Test fun `smart punctuation preserves the suggestion strip swap and its undo`() {
        chainInput("hello ")
        inputLogic.setSuggestedWords(settingsValues.mPunctuationSuggestions)
        pickSuggestion("!")
        assertEquals("hello! ", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello !", text)
    }

    @Test fun `smart punctuation respects French spacing rules`() {
        Settings.getInstance().loadSettings(latinIME, Locale.FRENCH, settingsValues.mInputAttributes)
        chainInput("Bonjour !")
        assertEquals("Bonjour !", text)
        chainInput(" Oui ")
        typePunctuation(',', "Bonjour ! Oui, ")
    }

    @Test fun `smart punctuation keeps the inline emoji search marker separate`() {
        chainInput("hello ")
        val dictionary = InputLogic::class.java.getDeclaredField("mEmojiDictionaryFacilitator")
        dictionary.isAccessible = true
        dictionary.set(inputLogic, SingleDictionaryFacilitator(Mockito.mock(
            com.youboard.keyboard.latin.dictionary.Dictionary::class.java)))
        input(':')
        assertEquals("hello :", text)
        assertTrue(InputLogic.isStartOfInlineEmojiSearch('s'.code, ':'.code, ' '.code, settingsValues))
    }

    @Test fun `smart punctuation skips specialized fields`() {
        for (type in listOf(InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)) {
            currentInputType = type
            setText("")
            chainInput("hello !")
            assertEquals("hello !", text)
        }
    }

    @Test fun `smart punctuation preserves Always replace after backspace`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu ")
        typePunctuation('!', "you! ")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("you ", text)
        typePunctuation('.', "you. ")
    }

    @Test fun `double space results in period and space, and delete removes the period`() {
        chainInput("hello")
        input(' ')
        input(' ')
        assertEquals("hello. ", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello ", text)
    }

    @Test fun `no weird space inside multi-"`() {
        chainInput("\"\"\"")
        assertEquals("\"\"\"", text)

        reset()
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("\"\"\"")
        assertEquals("\"\"\"", text)
    }

    @Test fun `autospace still happens after "`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("\"hello\"you")
        assertEquals("\"hello\" you", text)
    }

    @Test fun `autospace still happens after " if next word is in quotes`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("\"hello\"\"you\"")
        assertEquals("\"hello\" \"you\"", text)
    }

    @Test fun `autospace propagates over "`() {
        input('"')
        pickSuggestion("hello")
        assertEquals(spaceState, SpaceState.PHANTOM) // picking a suggestion sets phantom space state
        chainInput("\"you")
        assertEquals("\"hello\" you", text)
    }

    @Test fun `autospace still happens after " if nex word is in " and after comma`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("\"hello\",\"you\"")
        assertEquals("\"hello\", \"you\"", text)
    }

    @Test fun `autospace in json editor`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, true) }
        chainInput("{\"label\":\"")
        assertEquals("{\"label\": \"", text)
        input('c')
        assertEquals("{\"label\": \"c", text)
    }

    @Test fun `text input and delete`() {
        input("hello")
        assertEquals("hello", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hell", text)

        reset()
        input("hello ")
        assertEquals("hello ", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello", text)
    }

    @Test fun `emoji text input and delete`() {
        input("🕵🏼")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("", text)

        reset()
        input("\uD83D\uDD75\uD83C\uDFFC")
        input(' ')
        assertEquals("🕵🏼 ", text)
        functionalKeyPress(KeyCode.DELETE)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("", text)
    }

    // emoRegex update to unicode 16.0 was required, https://github.com/HeliBorg/HeliBoard/issues/1760
    @Test fun `emojis deleted one by one`() {
        chainInput("\uD83E\uDEC6\uD83E\uDEC6\uD83E\uDEC6")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("\uD83E\uDEC6\uD83E\uDEC6", text)
    }

    @Test fun `revert autocorrect on delete`() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        chainInput("hullo")
        getAutocorrectedWithSpaceAfter("hello", "hullo")
        assertEquals("hello ", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hullo", text)

        reset()
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        chainInput("hullo")
        getAutocorrectedWithSpaceAfter("hello", "hullo")
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("hello", text)
    }

    @Test fun `undo suggestion restores the original autocorrected word`() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        chainInput("hullo")
        getAutocorrectedWithSpaceAfter("hello", "hullo")
        assertEquals("hello ", text)

        val suggestions = inputLogic.mSuggestedWords
        val undoIndex = (0 until suggestions.size()).first {
            suggestions.getInfo(it).isKindOf(SuggestedWordInfo.KIND_UNDO)
        }
        assertEquals("Undo: hullo", suggestions.getLabel(undoIndex))
        latinIME.pickSuggestionManually(suggestions.getInfo(undoIndex))
        handleMessages()

        assertEquals("hullo", text)
    }

    @Test fun `accuracy learning is disabled for password sensitive and incognito fields`() {
        val policy = InputLogic::class.java.getDeclaredMethod(
            "canLearnCorrectionFeedback",
            com.youboard.keyboard.latin.settings.SettingsValues::class.java,
        ).apply { isAccessible = true }

        setInputType(InputType.TYPE_CLASS_TEXT)
        assertTrue(policy.invoke(inputLogic, settingsValues) as Boolean)

        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertFalse(policy.invoke(inputLogic, settingsValues) as Boolean)

        currentInputType = InputType.TYPE_CLASS_TEXT
        currentImeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setText(text)
        assertFalse(policy.invoke(inputLogic, settingsValues) as Boolean)

        currentImeOptions = 0
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText(text)
        assertFalse(policy.invoke(inputLogic, settingsValues) as Boolean)
    }

    @Test fun `remove glide typing word on delete`() {
        glideTypingInput("hello")
        assertEquals("hello", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("", text)

        // todo: now we want some way to disable delete-all on backspace, either per setting or something else
        //  need to avoid getting into the mWordComposer.isBatchMode() part of handleBackspaceEvent
    }

    @Test fun timestamp() {
        chainInput("hello")
        functionalKeyPress(KeyCode.TIMESTAMP)
        assertEquals(Calendar.getInstance().time.time.toDouble(),
            getTimestampFormatter(latinIME).parse(text.substring(5))!!.time.toDouble(), 1000.0)
    }

    @Test fun inlineEmojiSearchStart() {
        assertEquals(true, InputLogic.isStartOfInlineEmojiSearch('t'.code, ':'.code, ' '.code, settingsValues))
        assertEquals(false, InputLogic.isStartOfInlineEmojiSearch(' '.code, ':'.code, ' '.code, settingsValues))
        assertEquals(true, InputLogic.isStartOfInlineEmojiSearch('t'.code, ':'.code, '.'.code, settingsValues))
        assertEquals(true, InputLogic.isStartOfInlineEmojiSearch('t'.code, ':'.code, "🌍".codePoints().asSequence().last(), settingsValues))
        assertEquals(false, InputLogic.isStartOfInlineEmojiSearch('t'.code, ':'.code, 't'.code, settingsValues))
        assertEquals(false, InputLogic.isStartOfInlineEmojiSearch('t'.code, ':'.code, '3'.code, settingsValues))
    }

    @Test fun inlineEmojiSearchString() {
        assertEquals("test", InputLogic.getInlineEmojiSearchString(":test"))
        assertEquals(null, InputLogic.getInlineEmojiSearchString("test"))
        assertEquals("test", InputLogic.getInlineEmojiSearchString(" :test"))
        assertEquals(null, InputLogic.getInlineEmojiSearchString("t:test"))
        assertEquals(null, InputLogic.getInlineEmojiSearchString("6:test"))
        assertEquals("test", InputLogic.getInlineEmojiSearchString("🌍:test"))
        assertEquals("test", InputLogic.getInlineEmojiSearchString(",:test"))
        assertEquals(null, InputLogic.getInlineEmojiSearchString(":test\nt"))
        assertEquals("/48", InputLogic.getInlineEmojiSearchString("2606:127.0.0.1::/48")) // do we want this?
    }

    @Test fun moveCursorHorizontally() {
        chainInput("hello")
        assertEquals(5, cursor)
        latinIME.mKeyboardActionListener.onHorizontalSpaceSwipe(-2)
        assertEquals(3, cursor)
        latinIME.mKeyboardActionListener.onHorizontalSpaceSwipe(-5)
        assertEquals(0, cursor)
        latinIME.mKeyboardActionListener.onHorizontalSpaceSwipe(-1)
        assertEquals(0, cursor)
        latinIME.mKeyboardActionListener.onHorizontalSpaceSwipe(3)
        assertEquals(3, cursor)
        latinIME.mKeyboardActionListener.onHorizontalSpaceSwipe(3)
        assertEquals(5, cursor)
        latinIME.mKeyboardActionListener.onHorizontalSpaceSwipe(1)
        assertEquals(5, cursor)
    }

    // ------- helper functions ---------

    // should be called before every test, so the same state is guaranteed
    private fun alwaysReplace(vararg triggers: String, replacement: String = "you", respectCase: Boolean = false) {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTO_CORRECTION, false)
            putBoolean(Settings.PREF_SHOW_SUGGESTIONS, false)
        }
        AlwaysReplaceStore.save(latinIME.prefs(), listOf(
            AlwaysReplaceRule("test", replacement, triggers.toList(), respectCase)))
        setText("")
    }

    private fun typeAlwaysReplace(value: String) {
        value.codePoints().forEach { latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(it)); handleMessages() }
        checkConnectionConsistency()
    }

    private fun chooseAlwaysReplace(kind: Int) {
        val suggestions = inputLogic.getAlwaysReplaceSuggestions()!!
        val info = (0 until suggestions.size()).map { suggestions.getInfo(it) }.first { it.isKindOf(kind) }
        latinIME.pickSuggestionManually(info)
        handleMessages()
        checkConnectionConsistency()
    }

    @Test fun `Always replace works independently of autocorrect suggestions and a main dictionary`() {
        alwaysReplace("ypu", "yuo", "yoi")
        typeAlwaysReplace("Ypu yuo yoi ")
        assertEquals("you you you ", text)
    }

    @Test fun `Always replace respects exact casing and preserves saved replacement casing`() {
        alwaysReplace("ypu", replacement = "You", respectCase = true)
        typeAlwaysReplace("Ypu ypu ")
        assertEquals("Ypu You ", text)
    }

    @Test fun `Always replace literal override preserves only one occurrence`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("Ypu")
        chooseAlwaysReplace(SuggestedWordInfo.KIND_KEEP_LITERAL)
        typeAlwaysReplace("ypu ")
        assertEquals("Ypu you ", text)
    }

    @Test fun `Always replace phrase choices replace the entire matched range`() {
        alwaysReplace("teh cat", replacement = "the kitten")
        typeAlwaysReplace("hi teh cat")
        assertEquals("teh cat", inputLogic.getAlwaysReplaceSuggestions()!!.getWord(2))
        chooseAlwaysReplace(SuggestedWordInfo.KIND_ALWAYS_REPLACE)
        assertEquals("hi the kitten", text)
    }

    @Test fun `Always replace phrase literal remains unchanged and later phrases still replace`() {
        alwaysReplace("teh cat", replacement = "kitten")
        typeAlwaysReplace("teh cat")
        chooseAlwaysReplace(SuggestedWordInfo.KIND_KEEP_LITERAL)
        typeAlwaysReplace("teh cat ")
        assertEquals("teh cat kitten ", text)
    }

    @Test fun `Always replace punctuation and newline keep their entered boundaries`() {
        alwaysReplace("ypu")
        currentImeOptions = EditorInfo.IME_ACTION_NONE
        setText("")
        typeAlwaysReplace("ypu, ypu\n")
        assertEquals("you, you\n", text)
    }

    @Test fun `Always replace keyboard Send commits before the editor action`() {
        alwaysReplace("ypu")
        currentImeOptions = EditorInfo.IME_ACTION_SEND
        setText("")
        typeAlwaysReplace("ypu\n")
        assertEquals("you", text)
        assertEquals(EditorInfo.IME_ACTION_SEND, ShadowInputMethodService.lastEditorAction)
    }

    @Test fun `Always replace swipe preview stays literal until a boundary`() {
        alwaysReplace("hello", replacement = "hi")
        glideTypingInput("hello")
        handleMessages()
        assertEquals("hello", text)
        typeAlwaysReplace(" ")
        assertEquals("hi ", text)
    }

    @Test fun `Always replace phrase supports mixed tap and swipe input`() {
        alwaysReplace("teh cat", replacement = "kitten")
        typeAlwaysReplace("teh ")
        glideTypingInput("cat")
        handleMessages()
        typeAlwaysReplace(" ")
        assertEquals("kitten ", text)
    }

    @Test fun `Always replace backspace undoes the whole phrase without weakening the rule`() {
        alwaysReplace("teh cat", replacement = "kitten")
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) }
        setText("")
        typeAlwaysReplace("teh cat ")
        assertEquals("kitten ", text)
        functionalKeyPress(KeyCode.DELETE)
        assertEquals("teh cat", text)
        typeAlwaysReplace("teh cat ")
        assertEquals("teh cat kitten ", text)
    }

    @Test fun `Always replace undo suggestion restores the entire phrase`() {
        alwaysReplace("teh cat", replacement = "kitten")
        typeAlwaysReplace("teh cat ")
        val suggestions = inputLogic.decorateWithUndoSuggestion(SuggestedWords.getEmptyInstance())
        val undo = suggestions.getInfo(0)
        assertEquals("teh cat", undo.mWord)
        assertTrue(undo.isKindOf(SuggestedWordInfo.KIND_UNDO))
        latinIME.pickSuggestionManually(undo)
        handleMessages()
        assertEquals("teh cat", text)
        checkConnectionConsistency()
    }

    @Test fun `Always replace does not recurse through replacement output`() {
        alwaysReplace("ypu")
        AlwaysReplaceStore.save(latinIME.prefs(), listOf(
            AlwaysReplaceRule("first", "you", listOf("ypu")),
            AlwaysReplaceRule("second", "them", listOf("you"))))
        setText("")
        typeAlwaysReplace("ypu you ")
        assertEquals("you them ", text)
    }

    @Test fun `Always replace ignores clipboard existing text and excluded fields`() {
        alwaysReplace("ypu")
        latinIME.onTextInput("ypu")
        handleMessages()
        typeAlwaysReplace(" ")
        assertEquals("ypu ", text)
        setText("ypu")
        typeAlwaysReplace(" ")
        assertEquals("ypu ", text)
        for (inputType in listOf(InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)) {
            currentInputType = inputType
            setText("")
            typeAlwaysReplace("ypu ")
            assertEquals("ypu ", text)
        }
    }

    @Test fun `Always replace invalidates pending choices on cursor movement and rule changes`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu")
        val stale = inputLogic.getAlwaysReplaceSuggestions()!!.getInfo(1)
        setCursorPosition(0)
        latinIME.pickSuggestionManually(stale)
        handleMessages()
        assertEquals("ypu", text)
        setText("")
        typeAlwaysReplace("ypu")
        latinIME.prefs().edit { putBoolean(AlwaysReplaceStore.ENABLED_KEY, false) }
        typeAlwaysReplace(" ")
        assertEquals("ypu ", text)
    }

    @Test fun `Always replace original stays available despite late dictionary suggestions`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu")
        latinIME.setSuggestions(SuggestedWords.getEmptyInstance())
        handleMessages()
        assertEquals("you", inputLogic.mSuggestedWords.getWord(1))
        assertEquals("ypu", inputLogic.mSuggestedWords.getWord(2))
    }

    @Test fun `Always replace bypasses valid-word protection and learned rejection`() {
        alwaysReplace("on", replacement = "in")
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTO_CORRECTION, true)
            putBoolean(Settings.PREF_SHOW_SUGGESTIONS, true)
        }
        setText("")
        val field = InputLogic::class.java.getDeclaredField("mCorrectionFeedbackStore").apply { isAccessible = true }
        (field.get(inputLogic) as CorrectionFeedbackStore).recordRejection(Locale.ENGLISH, null, "on", "in")
        typeAlwaysReplace("on ")
        assertEquals("in ", text)
    }

    @Test fun `Always replace phrase prefix survives a confident ordinary autocorrection`() {
        alwaysReplace("teh cat", replacement = "kitten")
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTO_CORRECTION, true)
            putBoolean(Settings.PREF_SHOW_SUGGESTIONS, true)
        }
        setText("")
        typeAlwaysReplace("teh")
        val typed = SuggestedWordInfo("teh", "", 0, SuggestedWordInfo.KIND_TYPED,
            com.youboard.keyboard.latin.dictionary.Dictionary.DICTIONARY_USER_TYPED, -1, -1)
        val correction = SuggestedWordInfo("the", "", 100, SuggestedWordInfo.KIND_CORRECTION,
            com.youboard.keyboard.latin.dictionary.Dictionary.DICTIONARY_USER_TYPED, -1, -1)
        inputLogic.setSuggestedWords(SuggestedWords(arrayListOf(typed, correction), null, typed,
            false, true, false, SuggestedWords.INPUT_STYLE_TYPING, 0))
        typeAlwaysReplace(" cat ")
        assertEquals("kitten ", text)
    }

    @Test fun `Always replace treats internal punctuation and digits as literal trigger characters`() {
        alwaysReplace("a.b", "a1", "YpU", "a  b", "hello . world")
        typeAlwaysReplace("a.b a1 YpU a  b hello . world ")
        assertEquals("you you you you you ", text)
    }

    @Test fun `Always replace remains active in incognito and updates rules immediately`() {
        alwaysReplace("ypu")
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText("")
        typeAlwaysReplace("ypu ")
        assertEquals("you ", text)
        AlwaysReplaceStore.save(latinIME.prefs(), listOf(AlwaysReplaceRule("updated", "them", listOf("ypu"))))
        typeAlwaysReplace("ypu ")
        assertEquals("you them ", text)
    }

    @Test fun `Always replace never matches part of an existing word after the cursor`() {
        alwaysReplace("ypu")
        setText("suffix")
        setCursorPosition(0)
        typeAlwaysReplace("ypu")
        assertEquals("ypusuffix", text)
        assertEquals(null, inputLogic.getAlwaysReplaceSuggestions())
    }

    @Test fun `Always replace discards stale explicit previews after a literal pick`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu")
        val stale = inputLogic.getAlwaysReplaceSuggestions()!!
        chooseAlwaysReplace(SuggestedWordInfo.KIND_KEEP_LITERAL)
        latinIME.setSuggestions(stale)
        handleMessages()
        assertFalse(InputLogic.hasAlwaysReplaceChoices(inputLogic.mSuggestedWords))
        assertEquals("ypu", text)
    }

    @Test fun `Always replace verifies the actual editor selection before a manual commit`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu")
        val stale = inputLogic.getAlwaysReplaceSuggestions()!!.getInfo(1)
        // Move the host selection without an IME callback, as can happen with delayed updates.
        ShadowInputMethodService.text = "ypu ypu"
        selectionStart = 7
        selectionEnd = 7
        latinIME.pickSuggestionManually(stale)
        handleMessages()
        assertEquals("ypu ypu", text)
    }

    @Test fun `Always replace temporarily reveals a completely hidden strip and restores it`() {
        alwaysReplace("ypu")
        latinIME.prefs().edit { putString(Settings.PREF_TOOLBAR_MODE, "HIDDEN") }
        setText("")
        val context = android.view.ContextThemeWrapper(latinIME,
            com.youboard.keyboard.keyboard.KeyboardTheme.getKeyboardTheme(latinIME).mStyleId)
        val strip = com.youboard.keyboard.latin.suggestions.SuggestionStripView(context, null)
        strip.id = R.id.suggestion_strip_view
        strip.visibility = android.view.View.GONE
        val container = android.widget.FrameLayout(context).apply {
            id = R.id.strip_container
            visibility = android.view.View.GONE
            addView(strip)
        }
        val root = android.widget.FrameLayout(context).apply {
            addView(container)
            addView(MainKeyboardView(context, null).apply { id = R.id.keyboard_view })
        }
        latinIME.setInputView(root)
        assertFalse(latinIME.hasSuggestionStripView())
        typeAlwaysReplace("ypu")
        assertTrue(latinIME.hasSuggestionStripView())
        assertEquals(android.view.View.VISIBLE, strip.visibility)
        assertEquals(android.view.View.VISIBLE, container.visibility)
        chooseAlwaysReplace(SuggestedWordInfo.KIND_KEEP_LITERAL)
        assertFalse(latinIME.hasSuggestionStripView())
        assertEquals(android.view.View.GONE, strip.visibility)
        assertEquals(android.view.View.GONE, container.visibility)
    }

    @Test fun `Always replace phrase supports consecutive swipe words`() {
        alwaysReplace("new york", replacement = "NYC")
        glideTypingInput("new")
        handleMessages()
        inputLogic.onStartBatchInput(settingsValues, KeyboardSwitcher.getInstance(), latinIME.mHandler)
        glideTypingInput("york")
        handleMessages()
        typeAlwaysReplace(" ")
        assertEquals("NYC ", text)
    }

    @Test fun `Always replace safely abandons a commit when the editor cannot verify selection`() {
        alwaysReplace("ypu")
        typeAlwaysReplace("ypu")
        ShadowInputMethodService.unavailableEditorText = true
        chooseAlwaysReplace(SuggestedWordInfo.KIND_ALWAYS_REPLACE)
        assertEquals("ypu", text)
    }

    @BeforeTest
    fun reset() {
        // reset input connection & facilitator
        currentScript = ScriptUtils.SCRIPT_LATIN
        ShadowInputMethodService.reset()
        lastAddedWord = ""

        // reset settings
        latinIME.prefs().edit { clear() }

        setText("") // (re)sets selection and composing word
    }

    private fun chainInput(text: String) = text.forEach { input(it.code) }

    private fun input(char: Char) = input(char.code)

    private fun input(codePoint: Int) {
        require(codePoint > 0) { "not a codePoint: $codePoint" }
        val oldBefore = textBeforeCursor
        val oldAfter = textAfterCursor
        val insert = StringUtils.newSingleCodePointString(codePoint)
        val phantomSpaceToInsert = if (spaceState == SpaceState.PHANTOM) " " else ""
        val oldIsAtEnd = !composer.isCursorFrontOrMiddleOfComposingWord
        val willAutoCorrect = latinIME.mInputLogic.mSuggestedWords.mWillAutoCorrect

        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(codePoint))
        handleMessages()

        if (!latinIME.prefs().getString(Settings.PREF_SELECTED_SUBTYPE, "")!!.contains("CombiningRules") // check fails if combiner merges symbols
            && !(codePoint == Constants.CODE_SPACE && oldBefore.lastOrNull() == ' ') // check fails when 2 spaces are converted into a period
            && !willAutoCorrect // autocorrect obviously creates inconsistencies
            ) {
            if (phantomSpaceToInsert.isEmpty())
                assertEquals(oldBefore + insert, textBeforeCursor)
            else // in some cases autospace might be suppressed
                assert(oldBefore + phantomSpaceToInsert + insert == textBeforeCursor || oldBefore + insert == textBeforeCursor)
        }
        assertEquals(oldAfter, textAfterCursor)
        assertEquals(textBeforeCursor + textAfterCursor, getTextFromConnection())
        if (composer.isComposingWord) // if we're not composing any more cursor is always at the end
            assertEquals(oldIsAtEnd, !composer.isCursorFrontOrMiddleOfComposingWord)
        checkConnectionConsistency()
    }

    private fun functionalKeyPress(keyCode: Int) {
        require(keyCode < 0) { "not a functional key code: $keyCode" }
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, keyCode, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        handleMessages()
        checkConnectionConsistency()
    }

    // almost the same as codePoint input, but calls different latinIME function
    private fun input(insert: String) {
        val oldBefore = textBeforeCursor
        val oldAfter = textAfterCursor
        val phantomSpaceToInsert = if (spaceState == SpaceState.PHANTOM) " " else ""

        latinIME.onTextInput(insert)
        handleMessages()

        if (phantomSpaceToInsert.isEmpty())
            assertEquals(oldBefore + insert, textBeforeCursor)
        else // in some cases autospace might be suppressed
            assert(oldBefore + phantomSpaceToInsert + insert == textBeforeCursor || oldBefore + insert == textBeforeCursor)
        assert(oldBefore + insert == textBeforeCursor || "$oldBefore $insert" == textBeforeCursor)
        assertEquals(oldAfter, textAfterCursor)
        assertEquals(textBeforeCursor + textAfterCursor, getTextFromConnection())
        checkConnectionConsistency()
    }

    private fun getWordAtCursor() = connection.getWordRangeAtCursor(settingsValues.mSpacingAndPunctuations, currentScript)?.mWord

    private fun setCursorPosition(start: Int, end: Int = start, weirdTextField: Boolean = false) {
        val ei = EditorInfo()
        ei.inputType = currentInputType
        ei.imeOptions = currentImeOptions
        ei.initialSelStart = start
        ei.initialSelEnd = end
        // imeOptions should not matter

        // adjust text in inputConnection first, otherwise fixLyingCursorPosition will move cursor
        // to the end of the text
        val fullText = textBeforeCursor + selectedText + textAfterCursor
        assertEquals(fullText, getTextFromConnection())

        // need to update ic before, otherwise when reloading text cache from ic, ric will load wrong text before cursor
        val oldStart = selectionStart
        val oldEnd = selectionEnd
        selectionStart = start
        selectionEnd = end
        assertEquals(fullText, textBeforeCursor + selectedText + textAfterCursor)

        latinIME.onUpdateSelection(oldStart, oldEnd, start, end, composingStart, composingEnd)
        handleMessages()

        if (weirdTextField) {
            latinIME.mHandler.onStartInput(ei, true) // essentially does nothing
            latinIME.mHandler.onStartInputView(ei, true) // does the thing
            handleMessages()
        }

        assertEquals(fullText, getTextFromConnection())
        assertEquals(start, selectionStart)
        assertEquals(end, selectionEnd)
        checkConnectionConsistency()
    }

    // assumes we have nothing selected
    private fun getCursorPosition(): Int {
        assertEquals(cursor, connection.expectedSelectionStart)
        assertEquals(cursor, connection.expectedSelectionEnd)
        return cursor
    }

    // just sets the text and starts input so connection it set up correctly
    private fun setText(newText: String) {
        ShadowInputMethodService.text = newText
        selectionStart = newText.length
        selectionEnd = selectionStart
        composingStart = -1
        composingStart = -1

        // we need to start input to notify that something changed
        // restarting is false, so this is seen as a new text field
        val ei = EditorInfo()
        ei.inputType = currentInputType
        ei.imeOptions = currentImeOptions
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
        handleMessages() // this is important so the composing span is set correctly
        checkConnectionConsistency()
    }

    // like selecting a suggestion from strip
    private fun pickSuggestion(suggestion: String) {
        val info = SuggestedWordInfo(suggestion, "", 0, 0, null, 0, 0)
        latinIME.pickSuggestionManually(info)
        checkConnectionConsistency()
    }

    // only works when autocorrect is on, separator after word is required
    private fun getAutocorrectedWithSpaceAfter(suggestion: String, typedWord: String?) {
        val info = SuggestedWordInfo(suggestion, "", 0, 0, null, 0, 0)
        val typedInfo = SuggestedWordInfo(typedWord, "", 0, 0, null, 0, 0)
        val sw = SuggestedWords(ArrayList(listOf(typedInfo, info)), null, typedInfo, false, true, false, 0, 0)
        latinIME.mInputLogic.setSuggestedWords(sw) // this prepares for autocorrect
        input(' ')
        checkConnectionConsistency()
    }

    private fun glideTypingInput(word: String) {
        val info = SuggestedWordInfo(word, "", 0, 0, null, 0, 0)
        val sw = SuggestedWords(ArrayList(listOf(info)), null, info, true, false, false, 0, 0)
        latinIME.mInputLogic.onUpdateTailBatchInputCompleted(settingsValues, sw, KeyboardSwitcher.getInstance())
    }

    private fun checkConnectionConsistency() {
        // RichInputConnection only has composing text up to cursor, but InputConnection has full composing text
        val expectedConnectionComposingText = if (composingStart == -1 || composingEnd == -1) ""
        else text.substring(composingStart, min(composingEnd, selectionEnd))
        assert(composingText.startsWith(expectedConnectionComposingText))
        // RichInputConnection only returns text up to cursor
        val textBeforeComposingText = if (composingStart == -1) textBeforeCursor else text.substring(0, composingStart)

        println("consistency: $selectionStart, ${connection.expectedSelectionStart}, $selectionEnd, ${connection.expectedSelectionEnd}, $textBeforeComposingText, " +
                "$connectionTextBeforeComposingText, $composingText, $connectionComposingText, $textBeforeCursor, ${connection.getTextBeforeCursor(textBeforeCursor.length, 0)}" +
                ", $textAfterCursor, ${connection.getTextAfterCursor(textAfterCursor.length, 0)}")
        assertEquals(selectionStart, connection.expectedSelectionStart)
        assertEquals(selectionEnd, connection.expectedSelectionEnd)
        assertEquals(textBeforeComposingText, connectionTextBeforeComposingText)
        assertEquals(expectedConnectionComposingText, connectionComposingText)
        assertEquals(textBeforeCursor, connection.getTextBeforeCursor(textBeforeCursor.length, 0).toString())
        assertEquals(textAfterCursor, connection.getTextAfterCursor(textAfterCursor.length, 0).toString())
    }

    private fun getTextFromConnection() =
        connection.getTextBeforeCursor(100, 0).toString() + (connection.getSelectedText(0) ?: "") + connection.getTextAfterCursor(100, 0)

    private fun setInputType(inputType: Int) {
        // set text to actually apply input type
        currentInputType = inputType
        setText(text)
    }

    // always need to handle messages for proper simulation
    private fun handleMessages() {
        while (messages.isNotEmpty()) {
            latinIME.mHandler.handleMessage(messages.first())
            messages.removeAt(0)
        }
        while (delayedMessages.isNotEmpty()) {
            val msg = delayedMessages.first()
            if (msg.what != 2) // MSG_UPDATE_SUGGESTION_STRIP, we want to ignore it because it's irrelevant and has a 500 ms timeout
                latinIME.mHandler.handleMessage(delayedMessages.first())
            delayedMessages.removeAt(0)
            // delayed messages may post further messages, handle before next delayed message
            while (messages.isNotEmpty()) {
                latinIME.mHandler.handleMessage(messages.first())
                messages.removeAt(0)
            }
        }
        assertEquals(0, messages.size)
        assertEquals(0, delayedMessages.size)
    }

}

private var currentScript = ScriptUtils.SCRIPT_LATIN
private val messages = mutableListOf<Message>() // for latinIME / ShadowInputMethodService
private val delayedMessages = mutableListOf<Message>() // for latinIME / ShadowInputMethodService

// Shadows are handled by Robolectric. @Implementation overrides built-in functionality.
// This is used for avoiding crashes (LocaleManagerCompat, InputMethodManager, KeyboardSwitcher)
// and for simulating system stuff (InputMethodService for controlling the InputConnection, which
// more or less is the contents of the text field), and for setting the current script in
// KeyboardSwitcher without having to care about InputMethodSubtypes

@Implements(Handler::class)
class ShadowHandler {
    @Implementation
    fun sendMessage(message: Message) {
        messages.add(message)
    }
    @Implementation
    fun sendMessageDelayed(message: Message, delay: Long) {
        delayedMessages.add(message)
    }
}

@Implements(KeyboardSwitcher::class)
class ShadowKeyboardSwitcher {
    @Implementation
    // basically only needed for null check
    fun getMainKeyboardView(): MainKeyboardView = Mockito.mock(MainKeyboardView::class.java)
    @Implementation
    // only affects view
    fun setKeyboard(keyboardId: Int, toggleState: KeyboardSwitcher.KeyboardSwitchState) = Unit
    @Implementation
    // only affects view
    fun setOneHandedModeEnabled(enabled: Boolean) = Unit
    @Implementation
    fun getCurrentKeyboardScript() = currentScript
}

@Implements(DictionaryFacilitatorImpl::class)
class ShadowFacilitator2 {
    @Implementation
    fun addToUserHistory(suggestion: String, wasAutoCapitalized: Boolean,
                         ngramContext: NgramContext, timeStampInSeconds: Long,
                         blockPotentiallyOffensive: Boolean) {
        lastAddedWord = suggestion
    }
    companion object {
        var lastAddedWord = ""
    }
}
