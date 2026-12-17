package io.github.hansffu.goblins.sync

import java.io.DataInputStream
import java.io.InputStream

/** The first live VT byte can immediately follow the snapshot in the same SSH packet. */
fun InputStream.readTerminalSnapshot(): ByteArray {
    val source = DataInputStream(this)
    val length = source.readInt()
    require(length in 0..(32 * 1024 * 1024)) { "Invalid or oversized terminal snapshot" }
    return ByteArray(length).also(source::readFully)
}
