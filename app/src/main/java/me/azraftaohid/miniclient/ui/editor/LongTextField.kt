package me.azraftaohid.miniclient.ui.editor

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.draw.clipToBounds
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
 *
 * @param jumps marks the selection whenever this changes, because the view shows it only while it has the focus
 */
@Composable
internal fun LongTextField(
    text: TextFieldState,
    viewport: EditorViewport,
    wordWrap: Boolean,
    jumps: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = remember(text) { LongTextView(context).also { it.edit(text) } }
    // Android would save it only together with the whole text.
    var position by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(view) {
        viewport.lines = { view.layout?.let(::AndroidLines) }
        viewport.scroll = { position }
        viewport.showAt = { x, y -> view.showAt(x, y) }
        snapshotFlow { text.text to text.selection }.collect { view.showState() }
    }
    // After a rotation, this is still the same.
    val firstJumps = remember { jumps }
    LaunchedEffect(jumps) { if (jumps != firstJumps) view.markSelection() }
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val cursorColor = MaterialTheme.colorScheme.primary.toArgb()
    val selectionColor = LocalTextSelectionColors.current.backgroundColor.toArgb()
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        AndroidView(
            factory = { viewContext ->
                // Known before the view is measured, because laying out the whole text twice takes seconds.
                view.setWidths(width, wordWrap)
                ScrollView(viewContext).apply {
                    isFillViewport = true
                    isSaveEnabled = false
                    val sideways = HorizontalScrollView(viewContext).apply {
                        isSaveEnabled = false
                        addView(view, WRAP_CONTENT, WRAP_CONTENT)
                    }
                    addView(sideways, MATCH_PARENT, WRAP_CONTENT)
                    val start = position
                    post {
                        scrollTo(0, start)
                        setOnScrollChangeListener { _, _, y, _, _ -> position = y }
                    }
                }
            },
            // Android views draw beyond their bounds, over the find bar.
            modifier = Modifier.fillMaxSize().clipToBounds(),
            update = {
                view.setColors(textColor, cursorColor, selectionColor)
                view.setWidths(width, wordWrap)
            },
        )
    }
}

private class AndroidLines(private val layout: Layout) : VisualLines {
    override val count get() = layout.lineCount
    override fun lineAt(y: Float) = layout.getLineForVertical(y.toInt())
    override fun top(line: Int) = layout.getLineTop(line).toFloat()
    override fun baseline(line: Int) = layout.getLineBaseline(line).toFloat()
    override fun start(line: Int) = layout.getLineStart(line)
    override fun lineOf(offset: Int) = layout.getLineForOffset(offset)
    override fun x(offset: Int) = layout.getPrimaryHorizontal(offset)
}

/** Shows one text, and passes on every change that the user makes. Call [edit] first, and only once. */
private class LongTextView(context: Context) : EditText(context) {
    private lateinit var state: TextFieldState

    /** Whether a change of the text comes from [state]. */
    private var isShowing = false

    private var viewportWidth = 0
    private var isWrapping = false
    private var fixedWidth = 0

    /** More characters than the longest line has. It never shrinks, because each change costs a new layout. */
    private var columns = 0
    private var mark: BackgroundColorSpan? = null

    /** The text and the selection of [state] that this shows. */
    private var shown: Pair<CharSequence, TextRange>? = null

    private val isUpToDate: Boolean get() = shown?.let { it.first === state.text && it.second == state.selection } == true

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
    }

    fun edit(newState: TextFieldState) {
        state = newState
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                makeRoomFor(start, start + count)
                if (isShowing) return
                state.edit {
                    replace(start, start + before, s.substring(start, start + count))
                    selection = TextRange(start + count)
                }
                shown = state.text to state.selection
            }
        })
        showState()
    }

    fun setColors(text: Int, cursor: Int, selection: Int) {
        setTextColor(text)
        highlightColor = selection
        textCursorDrawable = GradientDrawable().apply {
            setColor(cursor)
            setSize((2 * resources.displayMetrics.density).toInt(), 0)
        }
    }

    /**
     * Wraps the lines at [viewport], or makes the view as wide as its longest line. `setHorizontallyScrolling` would
     * lay out the whole text again whenever the view is measured, such as after each new line.
     */
    fun setWidths(viewport: Int, wordWrap: Boolean) {
        viewportWidth = viewport
        isWrapping = wordWrap
        applyWidth()
    }

    private fun applyWidth() {
        val charWidth = paint.measureText("0".repeat(100)) / 100
        val width = if (isWrapping) viewportWidth else maxOf(viewportWidth, ((columns + 2) * charWidth).toInt())
        if (width == fixedWidth) return
        fixedWidth = width
        requestLayout()
    }

    /** The scroll view would let the view choose its width, and that takes as long as a new layout. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        super.onMeasure(MeasureSpec.makeMeasureSpec(fixedWidth, MeasureSpec.EXACTLY), heightMeasureSpec)

    /** Looks only at the lines between [start] and [end]. */
    private fun makeRoomFor(start: Int, end: Int) {
        val from = text.lastIndexOf('\n', start - 1) + 1
        var longest = 0
        var length = 0
        for (index in from until text.length) {
            val char = text[index]
            if (char == '\n') {
                length = 0
                if (index >= end) break
            } else {
                // Letters from East Asia are wider than the others.
                length += if (char == '\t') TAB_COLUMNS else if (char >= '\u1100') 2 else 1
                longest = maxOf(longest, length)
            }
        }
        if (longest <= columns) return
        // With room for more typing, because the next change of the width would block the app for a moment.
        columns = longest + longest / 4 + ROOM_COLUMNS
        if (!isWrapping) applyWidth()
    }

    /** Shows the place about in the middle of the visible part. */
    fun showAt(x: Float, y: Float) {
        val sideways = parent as? HorizontalScrollView ?: return
        val down = sideways.parent as? ScrollView ?: return
        down.scrollTo(0, (y - down.height / 3).toInt())
        sideways.scrollTo((x - sideways.width / 2).toInt(), 0)
    }

    /** Colors the selection until the next change, even if the find bar has the focus. */
    fun markSelection() {
        showState()
        clearMark()
        if (selectionStart >= selectionEnd) return
        mark = BackgroundColorSpan(highlightColor).also {
            text.setSpan(it, selectionStart, selectionEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun clearMark() {
        mark?.let(text::removeSpan)
        mark = null
    }

    /** Shows changes that did not come from here, such as an undo. */
    fun showState() {
        if (isUpToDate) return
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
        shown = state.text to state.selection
        isShowing = false
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // This is called in the middle of an edit too, and by the constructor of the base class.
        post(::passOnSelection)
    }

    private fun passOnSelection() {
        // There is none while the text is being set, and otherwise a change of the state may be about to arrive.
        if (selectionStart < 0 || selectionEnd < 0 || !isUpToDate) return
        if (mark != null && text.getSpanStart(mark) != selectionStart) clearMark()
        val selected = TextRange(selectionStart, selectionEnd)
        if (selected == state.selection) return
        state.edit { selection = selected }
        shown = state.text to state.selection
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

    private companion object {
        /** Android puts a tab stop after every 20 pixels at a density of 1, which is at most this many letters. */
        const val TAB_COLUMNS = 4
        const val ROOM_COLUMNS = 80
    }
}
