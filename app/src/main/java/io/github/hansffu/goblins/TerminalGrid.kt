package io.github.hansffu.goblins

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import android.widget.OverScroller
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class TerminalFont(px: Float) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        fontFeatureSettings = "'liga' off, 'calt' off"
        textSize = px
    }
    val width = paint.measureText("M")
    val height = ceil(paint.fontSpacing)
    val baseline = -paint.ascent()
}

internal class TerminalGrid(context: Context, private val session: TerminalSession) : View(context) {
    lateinit var font: TerminalFont
    var frame: TerminalFrame? = null
    var confirmPaste: (String) -> Unit = {}
    var control = false
    var consumeControl: () -> Unit = {}
    var zoom: (Float) -> Unit = {}
    var onScrolled: (Boolean) -> Unit = {}
    private val ime = context.getSystemService(InputMethodManager::class.java)!!
    private val fling = OverScroller(context)
    private var pan = 0
    private var remainder = 0f
    private var wheelGesture = false
    private var touchX = 0f
    private var touchY = 0f
    private val live get() = session.status.value == TerminalStatus.Live
    private val hidden get() = ((frame?.rows ?: 0) - (height / font.height).toInt()).coerceAtLeast(0)

    init {
        isFocusableInTouchMode = true
        isClickable = true
        contentDescription = "Terminal"
        setBackgroundColor(0xff080b09.toInt())
    }

    fun update(font: TerminalFont, frame: TerminalFrame?, enabled: Boolean) {
        if (!enabled || frame?.acceptsWheel != this.frame?.acceptsWheel) {
            fling.forceFinished(true)
            wheelGesture = false
        }
        this.font = font
        this.frame = frame
        pan = pan.coerceAtMost(hidden)
        if (!enabled && hasFocus()) {
            ime.hideSoftInputFromWindow(windowToken, 0)
            clearFocus()
        }
        invalidate()
    }

    private fun gridTop(rows: Int) =
        (height - (rows - pan.coerceAtMost(hidden)) * font.height).coerceAtMost(0f)

    override fun onDraw(canvas: Canvas) {
        val screen = frame ?: return
        val w = font.width
        val h = font.height
        val top = gridTop(screen.rows)
        val paint = font.paint
        // Paint backgrounds first so a wide glyph can span two cells.
        for (cell in screen.cells) {
            val x = cell.x * w
            val y = top + cell.y * h
            paint.color = cell.bg
            canvas.drawRect(x, y, x + w, y + h, paint)
        }
        for (cell in screen.cells) {
            if (cell.text.isEmpty()) continue
            paint.color = cell.fg
            paint.isFakeBoldText = cell.bold
            paint.isUnderlineText = cell.underline
            canvas.drawText(cell.text, cell.x * w, top + cell.y * h + font.baseline, paint)
        }
        if (screen.cursorX >= 0 && screen.cursorY >= 0 && screen.atBottom) {
            val x = screen.cursorX * w
            val y = top + screen.cursorY * h
            paint.color = 0x88ffffff.toInt()
            canvas.drawRect(x, y, x + w, y + h, paint)
        }
    }

    fun bottom(scroll: Boolean = false) {
        fling.forceFinished(true)
        pan = 0
        remainder = 0f
        onScrolled(false)
        invalidate()
        if (scroll && frame?.atBottom == false) session.scroll(Int.MIN_VALUE)
    }

    // Pan the part hidden by the keyboard before moving the VT viewport into history.
    private fun move(pixels: Float) {
        remainder += pixels
        val lines = (remainder / font.height).toInt()
        if (lines == 0) return
        remainder -= lines * font.height
        if (lines < 0 && frame?.atBottom == false) {
            session.scroll(lines)
            return
        }
        val previous = pan
        pan = (pan + lines).coerceIn(0, hidden)
        onScrolled(pan != 0)
        invalidate()
        val extra = lines - (pan - previous)
        if (extra == 0 || !live) return
        val screen = frame ?: return
        if (wheelGesture && screen.acceptsWheel) {
            // Keep a fling in the pane where the drag began. Account for any
            // rows hidden above the keyboard when locating the touched cell.
            val col = (touchX / font.width).toInt().coerceIn(0, screen.cols - 1)
            val row = ((touchY - gridTop(screen.rows)) / font.height).toInt().coerceIn(0, screen.rows - 1)
            session.wheel(extra, col, row, font.width.roundToInt(), font.height.toInt())
        } else if (extra > 0) session.scroll(extra)
    }

    private var lastY = 0
    private var pinching = false
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom(detector.scaleFactor)
            return true
        }
    }).apply { isQuickScaleEnabled = false }
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent) = performClick()
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            move(-dy)
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            lastY = 0
            val limit = if (wheelGesture) height else Int.MAX_VALUE
            fling.fling(0, 0, 0, vy.toInt(), 0, 0, -limit, limit)
            postInvalidateOnAnimation()
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            fling.forceFinished(true)
            wheelGesture = live && frame?.acceptsWheel == true
            touchX = event.x
            touchY = event.y
            pinching = false
            remainder = 0f
        }
        if (event.pointerCount > 1) pinching = true
        scale.onTouchEvent(event)
        if (!pinching) gestures.onTouchEvent(event)
        return true
    }

    override fun computeScroll() {
        if (fling.computeScrollOffset()) {
            move((fling.currY - lastY).toFloat())
            lastY = fling.currY
            postInvalidateOnAnimation()
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (live && requestFocus()) ime.showSoftInput(this, 0)
        return true
    }

    fun key(name: String, ctrl: Boolean = false) {
        if (!live) return
        bottom()
        session.key(name, control || ctrl)
        control = false
        consumeControl()
    }

    private fun type(value: String) {
        if (!live || value.isEmpty()) return
        when {
            value == "\n" || value == "\r" -> key("Enter")
            value == "\t" -> key("Tab")
            '\n' in value || '\r' in value -> confirmPaste(value)
            control && value.length == 1 -> key(value)
            else -> {
                bottom()
                consumeControl()
                session.text(value)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val name = when (keyCode) {
            KeyEvent.KEYCODE_PAGE_UP -> "PageUp"
            KeyEvent.KEYCODE_PAGE_DOWN -> "PageDown"
            KeyEvent.KEYCODE_DPAD_UP -> "Up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "Left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "Enter"
            KeyEvent.KEYCODE_DEL -> "Backspace"
            KeyEvent.KEYCODE_ESCAPE -> "Escape"
            KeyEvent.KEYCODE_TAB -> if (event.isShiftPressed) "ShiftTab" else "Tab"
            else -> {
                val code = event.getUnicodeChar(event.metaState and KeyEvent.META_CTRL_MASK.inv())
                if (code <= 0) return super.onKeyDown(keyCode, event)
                val text = String(Character.toChars(code))
                if (event.isCtrlPressed) key(text, true) else type(text)
                return true
            }
        }
        key(name, event.isCtrlPressed)
        return true
    }

    override fun onCheckIsTextEditor() = live

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!live) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return object : BaseInputConnection(this, true) {
            // The editable holds only uncommitted composition. Drain it before sending so
            // finishComposingText after commitText cannot send the same characters again.
            override fun closeConnection() {
                editable?.clear()
                super.closeConnection()
            }
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val committed = text?.toString().orEmpty()
                editable?.clear()
                type(committed)
                return true
            }
            override fun finishComposingText(): Boolean {
                val pending = editable?.toString().orEmpty()
                editable?.clear()
                type(pending)
                return super.finishComposingText()
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (!editable.isNullOrEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
                repeat(beforeLength) { key("Backspace") }
                return true
            }
            override fun performEditorAction(actionCode: Int): Boolean {
                key("Enter")
                return true
            }
        }
    }
}
