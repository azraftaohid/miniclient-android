package me.azraftaohid.miniclient.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import me.azraftaohid.miniclient.R

/**
 * Edits a long text in Android's own text field, which lays out only the lines that change and draws only those that
 * are visible. Compose's field draws all lines, and on API 29, Android copies the whole text for each of them. With
 * 20,000 lines, that takes minutes (`VIEW-03`).
 *
 * [text] stays the only source of the text, its selection and the undo history.
 */
@Composable
internal fun LongTextField(text: TextFieldState, viewport: EditorViewport, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val view = remember(text) { LongTextView(context, text) }
    // Android would save it only together with the whole text.
    var position by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(view) {
        viewport.lines = { view.layout?.let(::AndroidLines) }
        viewport.scroll = { position }
        snapshotFlow { text.text }.collect { view.showState() }
    }
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val cursorColor = MaterialTheme.colorScheme.primary.toArgb()
    val selectionColor = LocalTextSelectionColors.current.backgroundColor.toArgb()
    AndroidView(
        factory = { viewContext ->
            ScrollView(viewContext).apply {
                isFillViewport = true
                isSaveEnabled = false
                addView(view, MATCH_PARENT, WRAP_CONTENT)
                val start = position
                post {
                    scrollTo(0, start)
                    setOnScrollChangeListener { _, _, y, _, _ -> position = y }
                }
            }
        },
        modifier = modifier,
        update = { view.setColors(textColor, cursorColor, selectionColor) },
    )
}

private class AndroidLines(private val layout: Layout) : VisualLines {
    override val count get() = layout.lineCount
    override fun lineAt(y: Float) = layout.getLineForVertical(y.toInt())
    override fun top(line: Int) = layout.getLineTop(line).toFloat()
    override fun baseline(line: Int) = layout.getLineBaseline(line).toFloat()
    override fun start(line: Int) = layout.getLineStart(line)
}

/** Shows [state], and passes on every change that the user makes. */
@SuppressLint("ViewConstructor")
private class LongTextView(context: Context, private val state: TextFieldState) : EditText(context) {
    /** Whether a change of the text comes from [state]. */
    private var isShowing = false

    /** The value of [state] that this shows. */
    private var shown: CharSequence? = null

    init {
        background = null
        setPadding(0, 0, 0, 0)
        gravity = Gravity.TOP or Gravity.START
        typeface = ResourcesCompat.getFont(context, R.font.jetbrains_mono)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, editorStyle.fontSize.value)
        includeFontPadding = false
        lineHeight = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, editorStyle.lineHeight.value, resources.displayMetrics,
        ).toInt()
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        // Suggestions would check the spelling of the whole text.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        // The text would not fit into what Android saves for a screen. The draft has it.
        isSaveEnabled = false
        showState()
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isShowing) return
                state.edit {
                    replace(start, start + before, s.substring(start, start + count))
                    selection = TextRange(start + count)
                }
                shown = state.text
            }
        })
    }

    fun setColors(text: Int, cursor: Int, selection: Int) {
        setTextColor(text)
        highlightColor = selection
        textCursorDrawable = GradientDrawable().apply {
            setColor(cursor)
            setSize((2 * resources.displayMetrics.density).toInt(), 0)
        }
    }

    /** Shows changes that did not come from here, such as an undo. */
    fun showState() {
        if (state.text === shown) return
        val new = state.text.toString()
        val old = text.toString()
        isShowing = true
        if (old.isEmpty()) {
            setText(new)
        } else if (old != new) {
            // Everything that stays the same does not have to be laid out again.
            val start = old.commonPrefixWith(new).length
            val end = old.substring(start).commonSuffixWith(new.substring(start)).length
            text.replace(start, old.length - end, new, start, new.length - end)
        }
        setSelection(state.selection.start, state.selection.end)
        shown = state.text
        isShowing = false
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // This is called in the middle of an edit too, and by the constructor of the base class.
        post(::passOnSelection)
    }

    private fun passOnSelection() {
        val selected = TextRange(selectionStart, selectionEnd)
        // Otherwise a change of the state is about to arrive here.
        if (state.text !== shown || selectionStart < 0 || selected == state.selection) return
        state.edit { selection = selected }
        shown = state.text
    }

    /** The shortcuts on a keyboard. This view has its own history, which does not know changes from elsewhere. */
    override fun onTextContextMenuItem(id: Int): Boolean {
        when (id) {
            android.R.id.undo -> state.undoState.undo()
            android.R.id.redo -> state.undoState.redo()
            else -> return super.onTextContextMenuItem(id)
        }
        return true
    }
}
