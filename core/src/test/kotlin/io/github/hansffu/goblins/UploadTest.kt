package io.github.hansffu.goblins.sync

import java.io.File
import kotlin.test.*

class UploadTest {
    private val bytes = ByteArray(270_003) { it.toByte() }
    private val spec = Upload(bytes.size, "bin")

    @Test fun sandboxProgramRequiresExactBinaryLength() {
        val command = spec.command("host-s4", "host", "docs-writer")
        assertTrue(command.startsWith("goblins exec --instance host --session host-s4 docs-writer -- sh -c "))
        fun run(input: ByteArray): Pair<Int, ByteArray> {
            val process = ProcessBuilder("sh", "-c", command.substringAfter(" -- ")).start()
            process.outputStream.use { it.write(input) }
            val output = process.inputStream.readBytes()
            return process.waitFor() to output
        }
        val paths = mutableSetOf<File>()
        try {
            repeat(2) {
                val (exit, answer) = run(bytes)
                assertEquals(0, exit)
                val file = File(spec.response(answer))
                assertTrue(paths.add(file))
                assertContentEquals(bytes, file.readBytes())
            }
            for (n in listOf(bytes.size - 1, bytes.size + 1)) {
                val (exit, answer) = run(bytes.copyOf(n))
                assertNotEquals(0, exit)
                assertTrue(answer.isEmpty())
            }
        } finally {
            paths.forEach { it.delete() }
        }
    }

    @Test fun acceptsOnlyPinnedIdentitiesAndGeneratedPaths() {
        for (bad in listOf("-option", "x; rm", "../file", "a\nb", "file.jpg")) {
            assertFails { Upload(1, bad) }
            if (bad == "file.jpg") continue
            assertFails { spec.command(bad, "i", "name") }
            assertFails { spec.command("s", bad, "name") }
            assertFails { spec.command("s", "i", bad) }
        }
        assertFails { Upload(UPLOAD_LIMIT + 1, "jpg") }
        val path = "/tmp/goblins-chat-abc123ABC456.bin"
        for (bad in listOf(path, "$path\nextra", "$path\n\n", "$path;\n", "/tmp/other.bin\n",
                path.replace("bin", "jpg") + "\n", "/tmp/goblins-chat-../../etc/sh.bin\n"))
            assertFails { spec.response(bad.encodeToByteArray()) }
    }
}
