package com.RichardLiu.notionaccounting

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.widget.doAfterTextChanged

/** Only the focused glyph run is replaced by Android's IME/caret. UiUi keeps the field chrome. */
internal class GlassInput(private val root: FrameLayout, private val bridge: GlassBridge) {
    var key: String? = null
        private set

    private var field: EditText? = null
    private val ime
        get() = root.context.getSystemService(InputMethodManager::class.java)

    fun show(row: Array<String>, current: String, dark: Boolean, initial: Rect) {
        val id = row[1]
        if (id == key) {
            field?.let { ime.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT) }
            return
        }
        end(false)
        val type = row[7].split(',')
        val secure = "secure" in type
        val amount = "amount" in type
        val input =
            object : EditText(root.context) {
                override fun onKeyPreIme(code: Int, event: KeyEvent): Boolean {
                    if (
                        code == KeyEvent.KEYCODE_BACK &&
                            event.action == KeyEvent.ACTION_UP &&
                            !event.isCanceled
                    ) {
                        end()
                        return true
                    }
                    return super.onKeyPreIme(code, event)
                }
            }
        input.apply {
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSingleLine = true
            background = null
            gravity =
                when {
                    amount -> Gravity.CENTER
                    "trailing" in type -> Gravity.CENTER_VERTICAL or Gravity.END
                    else -> Gravity.CENTER_VERTICAL or Gravity.START
                }
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
            setTextColor(if (dark) Color.rgb(247, 247, 255) else Color.rgb(18, 19, 29))
            textSize = 17f
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                textCursorDrawable?.setTint(
                    if (dark) Color.rgb(93, 173, 255) else Color.rgb(0, 90, 209)
                )
            }
            contentDescription = row[2]
            inputType =
                when {
                    secure -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    "decimal" in type ->
                        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    "number" in type -> InputType.TYPE_CLASS_NUMBER
                    "note" in type ->
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
            if (amount) {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                val density = resources.displayMetrics.density
                val scale = resources.configuration.fontScale
                val normal = minOf(46f * scale, 56f) * density
                fun fit() {
                    val available = width.takeIf { it > 0 } ?: initial.width()
                    val measured = paint.measureText(text.toString())
                    val size =
                        if (measured > 0) textSize * (available - 4 * density) / measured
                        else normal
                    val points = size.coerceIn(16f * density, normal)
                    if (kotlin.math.abs(points - textSize) > .25f)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, points)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_PX, normal)
                doAfterTextChanged { fit() }
                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
            }
            if (secure) transformationMethod = PasswordTransformationMethod.getInstance()
            imeOptions =
                EditorInfo.IME_ACTION_DONE or
                    EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                    EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setText(current)
            setSelection(length())
            doAfterTextChanged { text ->
                if (id == key) bridge.change(id, text?.toString().orEmpty())
            }
            setOnEditorActionListener { _, action, event ->
                if (
                    action == EditorInfo.IME_ACTION_DONE ||
                        (event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                            event.action == KeyEvent.ACTION_DOWN)
                ) {
                    end()
                    true
                } else false
            }
        }
        key = id
        field = input
        val bounds = bridge.inputBounds(id) ?: initial
        root.addView(
            input,
            FrameLayout.LayoutParams(
                bounds.width().coerceAtLeast(1),
                bounds.height().coerceAtLeast(1),
            ),
        )
        input.translationX = bounds.left.toFloat()
        input.translationY = bounds.top.toFloat()
        bridge.editFocus(id)
        input.requestFocus()
        input.post {
            if (field === input) ime.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun reposition() {
        val id = key ?: return
        val input = field ?: return
        val rect = bridge.inputBounds(id)
        input.alpha = if (rect == null) 0f else 1f
        if (rect == null) return
        input.translationX = rect.left.toFloat()
        input.translationY = rect.top.toFloat()
        val layout = input.layoutParams
        if (layout.width != rect.width() || layout.height != rect.height()) {
            layout.width = rect.width()
            layout.height = rect.height()
            input.layoutParams = layout
        }
    }

    fun end(hide: Boolean = true) {
        val input = field ?: return
        field = null
        key = null
        if (hide) ime.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        root.removeView(input)
        bridge.editFocus("")
    }
}
