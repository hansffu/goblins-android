package io.github.hansffu.goblins

import io.github.hansffu.goblins.chat.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.TerminalChannel
import java.io.*
import kotlinx.serialization.json.*

/** In-memory sandbox behind the same newline-framed viewer as SSH. */
internal class MockChat {
    val uploads = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private var seq = 0L
    private var serial = 0
    private fun id() = "mock-${++serial}"
    private fun text(value: String, kind: String = "assistant") = Block(id(), kind, 1, value, false)
    private val question = Decision("question", "Which database should the integration tests use? SQLite is quicker, " +
        "but it will not catch problems with Postgres types or locking, which is where the last two bugs were.",
        emptyList(), form = Form(wire.parseToJsonElement("""{"type":"object","properties":{
          "database":{"type":"string","title":"Database","oneOf":[
          {"const":"sqlite","title":"SQLite in memory","description":"Fast, no setup"},
          {"const":"postgres","title":"Postgres in Docker","description":"Matches production"}]},
          "note":{"type":"string","title":"Notes"}},"required":["database"]}""").jsonObject, true))
    private val permission = Decision("permission", "Run the integration tests?",
        listOf(Choice("once", "Allow once"), Choice("deny", "Reject")), block = "tests")
    private val tool = Block("tests", "tool", 1, "48 passed", false, "Run tests", "completed", "execute",
        wire.parseToJsonElement("""{"rawInput":{"command":"cargo test --test pool -- --nocapture"},
          "content":[{"type":"diff","path":"src/db.rs","oldText":"let size = 8;","newText":"let size = 16;"}]}"""))
    private val work = listOf(
        Block("thought", "thought", 1, "Check connection pooling under load.", false),
        tool.copy(id = "status", title = "git status -sb", detail = null, text = "M src/db.rs"),
        tool.copy(id = "failed", title = "cargo test", status = "failed", text = "Pool timed out.", detail = null),
        tool.copy(id = "edit", title = "Edited src/db.rs", category = "edit"),
        tool,
    )
    private val older = Turn("old", "human", false, listOf(text("Earlier history loaded.")))
    private val turns = mutableListOf(
        Turn("first", "human", false, listOf(text("Which pool should we use?", "user")) +
            work.map { it.copy(truncated = true, detail = null) } + listOf(
            text("""
                ## Use deadpool
                - Fastest under load
                  - Smallest change in `src/db/pool.rs`
                | Pool | p50 ms | p99 ms | Req/s | Memory MB | Errors | Files changed |
                | --- | --- | --- | --- | --- | --- | --- |
                | deadpool | 4.1 | 11.8 | 18 200 | 64 | 0 | 3 |
                | bb8 | 4.6 | 14.9 | 16 900 | 71 | 0 | 5 |
                ```rust
                let pool = cfg
                    .create_pool(Some(Runtime::Tokio1), NoTls)?;
                ```
                ![Sandbox image](/tmp/goblin.png)
                ![External image](https://example.org/pool.png)
            """.trimIndent()))),
        Turn("work", "activity", false, emptyList()))
    private val earlier = Turn("bg1", "background", false, listOf(text("The reviewer is checking the pool."),
        tool.copy(id = "bg-tool", title = "git diff", detail = null, text = "No changes.")), "work")
    private val latest = Turn("bg2", "background", false, listOf(text("The reviewer approved the change."),
        text("I renamed two tests and ran the suite again. All 48 pass.")), "work")
    private var state = Agent("working", listOf(Queued(id(), "Also update the changelog.")), listOf(question),
        listOf(Control("model", "Model", "fast", listOf(Choice("fast", "Fast"), Choice("pro", "Pro")), "model")), null,
        commands = listOf(
            SlashCommand("review", "Review the current changes"),
            SlashCommand("refactor", "Restructure the selected code"),
            SlashCommand("release-notes", "Summarise changes since the last tag"),
            SlashCommand("resume", "Pick up earlier work"),
            SlashCommand("research", "Look into a topic"),
            SlashCommand("rename", "Rename a symbol everywhere"),
            SlashCommand("report", "Write a status report"),
            SlashCommand("help", "Show available commands"),
        ))

    // Typed commands switch scenarios: /subagents, /subagent-permission and /subagents-done.
    private val childBlocks = listOf(
        Block("c-check", "subagent", 1, "All 48 tests pass.", false, "Check tests", "idle"),
        Block("c-review", "subagent", 1, "I am reading the pool setup first.\n\nThe pool 🏊 holds 8 connections, but the load test opens 16.",
            false, "Review pool code", "running"),
        Block("c-bb8", "subagent", 1, "", false, "Research bb8", "running"),
        Block("c-read", "tool", 1, "let size = 8;", true, "Review pool code: Read src/db.rs", "completed", "read"),
        Block("c-tests", "tool", 1, "", true, "Review pool code: Run load test", "pending", "execute",
            wire.parseToJsonElement("""{"rawInput":{"command":"cargo test --test load"}}""")),
        Block("c-ask", "message", 1, "Check the pool size under load. Report problems, but do not change files.", false),
        Block("c-ask-bb8", "message", 1, "Compare bb8 with the current pool.", false),
        Block("c-ask-tests", "message", 1, "Run the test suite and report failures.", false))
    private val childTurn = Turn("children", "human", true, listOf(text("Check the pool, and compare it with bb8.", "user"),
        tool.copy(id = "c-status", title = "git status -sb", detail = null, text = "M src/db.rs")) +
        childBlocks.filter { it.kind != "message" } + text("Two subagents are still working."))
    private fun children(): List<Subagent> {
        fun ask(id: String, child: String) = Part(id, "message", senderSessionId = "root", recipientSessionId = child)
        val now = System.currentTimeMillis() / 1000
        return listOf(
            Subagent("check", "root", "c-check", "Check tests", "idle", started = now - 192, elapsed = 192,
                parts = listOf(ask("c-ask-tests", "check"), Part("c-check", "answer"))),
            Subagent("review", "root", "c-review", "Review pool code", "running", "/home/me/shop-api", started = now - 64,
                cancel = true, parts = listOf(ask("c-ask", "review"), Part("c-review", "answer", end = 36), Part("c-read", "tool"),
                    Part("c-review", "answer", start = 36), Part("c-tests", "tool"))),
            Subagent("bb8", "root", "c-bb8", "Research bb8", "running", parts = listOf(ask("c-ask-bb8", "bb8"))))
    }

    fun attach(server: FakeServer, session: String): TerminalChannel {
        server.setTerminalAttached(session, true)
        return object : TerminalChannel {
            override val input = PipedInputStream(65536)
            val pipe = PipedOutputStream(input)
            override val exitStatus = -1
            fun emit(value: JsonObject) {
                pipe.write((value.toString() + "\n").encodeToByteArray())
                pipe.flush()
            }
            fun notify(method: String, data: JsonObject) = emit(params {
                put("jsonrpc", "2.0"); put("method", method); put("params", data)
            })
            init { notify("ready", params { put("version", 1) }) }

            override val output = object : OutputStream() {
                override fun write(b: Int) = error("Expected a complete frame")
                override fun write(bytes: ByteArray, off: Int, len: Int) {
                    val frame = wire.parseToJsonElement(String(bytes, off, len, Charsets.UTF_8)).jsonObject
                    val args = frame.getValue("params").jsonObject
                    val entry = args.string("id")
                    val request = frame.string("method")
                    fun reply(value: JsonElement) = emit(params {
                        put("jsonrpc", "2.0"); put("id", frame.number("id")); put("result", value)
                    })
                    val returned = mutableListOf<String>()
                    val added = mutableListOf<Turn>()
                    fun prompt(body: String) {
                        added.add(Turn(id(), "human", false, listOf(text(body, "user"), text("Received. Ready for review."))))
                    }
                    when (request) {
                        "attach" -> return reply(wire.encodeToJsonElement(Snapshot(seq, state, turns, "first")))
                        "history" -> return reply(wire.encodeToJsonElement(Page(listOf(older), null)))
                        "activity" -> return reply(wire.encodeToJsonElement(if ("cursor" in args) Page(listOf(earlier), null)
                            else Page(listOf(latest), latest.id)))
                        "block" -> {
                            val block = (work + earlier.blocks + childBlocks + childTurn.blocks).first { it.id == entry }
                            return reply(wire.encodeToJsonElement(Chunk(block.id, block.revision, 0,
                                wire.encodeToString(Block.serializer(), block), null)))
                        }
                        "collapse" -> return reply(wire.encodeToJsonElement(Accepted(emptyList())))
                        "submit" -> when (val body = args.string("text")!!) {
                            "/disconnect" -> return notify("disconnected", params { put("reason", "connection_lost") })
                            "/pause" -> state = state.copy(status = "paused", error = "The test database stopped.")
                            "/subagents" -> {
                                if (turns.none { it.id == childTurn.id }) added.add(childTurn)
                                state = state.copy(status = "working", pending = emptyList(), subagents = children())
                            }
                            "/subagent-permission" -> state = state.copy(pending = listOf(permission.copy(id = id(),
                                title = "Review pool code: Run load test", block = "c-tests")))
                            "/subagents-done" -> state = state.copy(pending = emptyList(), subagents = state.subagents.map {
                                if (!it.running) it else it.copy(status = "idle", stopping = false, elapsed = 151,
                                    stopReason = if (it.stopping == true) "cancelled" else "end_turn")
                            })
                            "/question" -> state = state.copy(status = "working", pending = listOf(question.copy(id = id())))
                            "/permission" -> state = state.copy(status = "working", pending = listOf(permission.copy(id = id())))
                            else -> if (state.status != "idle") state = state.copy(queue = state.queue + Queued(id(), body))
                                else prompt(body)
                        }
                        "remove" -> {
                            returned.add(state.queue.single { it.id == entry }.text)
                            state = state.copy(queue = state.queue.filterNot { it.id == entry })
                        }
                        "steer" -> {
                            prompt(state.queue.joinToString("\n\n") { it.text })
                            state = state.copy(queue = emptyList())
                        }
                        "interrupt" -> {
                            returned.addAll(state.queue.map { it.text })
                            state = state.copy(queue = emptyList(), pending = emptyList(), status = "idle", error = null)
                        }
                        "stop" -> state = state.copy(subagents = state.subagents.map {
                            if (it.sessionId == entry) it.copy(stopping = true) else it
                        })
                        "respond" -> state = state.copy(pending = listOf(permission.copy(id = id())))
                        "answer", "continue" -> if (request == "answer" && state.subagents.any { it.running })
                            state = state.copy(pending = emptyList())
                        else {
                            if (state.queue.isNotEmpty()) prompt(state.queue.joinToString("\n\n") { it.text })
                            state = state.copy(pending = emptyList(), status = "idle", error = null, queue = emptyList())
                        }
                        "configure" -> state = state.copy(controls = state.controls.map { it.copy(value = args.string("value")!!) })
                    }
                    turns.addAll(added)
                    reply(wire.encodeToJsonElement(Accepted(returned)))
                    notify("events", params {
                        put("seq", ++seq)
                        putJsonArray("changes") {
                            added.forEach { addJsonObject { put("type", "turn"); put("turn", wire.encodeToJsonElement(it)) } }
                            addJsonObject { put("type", "state"); put("state", wire.encodeToJsonElement(state)) }
                        }
                    })
                }
            }
            private var closed = false
            @Synchronized override fun close() {
                if (closed) return
                closed = true
                pipe.close()
                input.close()
                server.setTerminalAttached(session, false)
            }
        }
    }
}
