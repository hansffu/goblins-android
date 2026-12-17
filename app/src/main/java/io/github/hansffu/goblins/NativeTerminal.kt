package io.github.hansffu.goblins

internal data class TerminalFrame(
    val cols: Int,
    val rows: Int,
    val cells: List<TerminalCell>,
    val cursorX: Int,
    val cursorY: Int,
    val atBottom: Boolean,
    val acceptsWheel: Boolean,
)

internal data class TerminalCell(
    val x: Int,
    val y: Int,
    val text: String,
    val fg: Int,
    val bg: Int,
    val bold: Boolean,
    val underline: Boolean,
)

/** Confined to the terminal session worker, including close. */
internal class NativeTerminal(snapshot: ByteArray, cols: Int, rows: Int) : AutoCloseable {
    companion object {
        init {
            System.loadLibrary("goblinvt")
        }
    }

    private var handle = create(snapshot, cols, rows)
    private fun pointer() = handle.also { check(it != 0L) { "Terminal closed" } }

    fun feed(bytes: ByteArray): ByteArray = write(pointer(), bytes)
    fun scroll(lines: Int) = scrollViewport(pointer(), lines)
    fun wheel(lines: Int, col: Int, row: Int, width: Int, height: Int) =
        encodeWheel(pointer(), lines, col, row, width, height)
    fun resize(cols: Int, rows: Int) = resizeGrid(pointer(), cols, rows)
    fun key(name: String, ctrl: Boolean): ByteArray = encodeKey(pointer(), name, ctrl)
    fun paste(text: String): ByteArray = encodePaste(pointer(), text.encodeToByteArray())

    fun frame(): TerminalFrame {
        // One JNI transfer per frame. Header followed by variable-length cell records.
        val data = render(pointer())
        val cells = ArrayList<TerminalCell>(data.size / 7)
        var i = 6
        while (i < data.size) {
            val x = data[i++]
            val y = data[i++]
            val fg = data[i++]
            val bg = data[i++]
            val flags = data[i++]
            val length = data[i++]
            val text = if (length == 0) "" else String(data, i, length)
            i += length
            cells.add(TerminalCell(x, y, text, fg, bg, flags and 1 != 0, flags and 2 != 0))
        }
        return TerminalFrame(data[0], data[1], cells, data[2], data[3], data[4] != 0, data[5] != 0)
    }

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private external fun create(snapshot: ByteArray, cols: Int, rows: Int): Long
    private external fun destroy(handle: Long)
    private external fun write(handle: Long, bytes: ByteArray): ByteArray
    private external fun render(handle: Long): IntArray
    private external fun scrollViewport(handle: Long, lines: Int)
    private external fun resizeGrid(handle: Long, cols: Int, rows: Int): ByteArray
    private external fun encodeWheel(handle: Long, lines: Int, col: Int, row: Int, width: Int, height: Int): ByteArray
    private external fun encodeKey(handle: Long, name: String, ctrl: Boolean): ByteArray
    private external fun encodePaste(handle: Long, bytes: ByteArray): ByteArray
}
