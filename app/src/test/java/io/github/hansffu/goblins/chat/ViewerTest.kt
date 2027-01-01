package io.github.hansffu.goblins.chat

import java.io.EOFException
import kotlin.test.*
import kotlinx.serialization.json.*

class ViewerTest {
    private val draft = ChatDraft()
    private val sent = mutableListOf<JsonObject>()
    private val client = Viewer(draft, { sent += it.inputStream().viewerFrame()!! }) {}
    private val state = Agent("working", emptyList(), emptyList(), emptyList(), null)
    private val hello = Block("b", "assistant", 1, "Hé", false)
    private val turn = Turn("t", "human", true, listOf(hello))
    private val ready = """{"jsonrpc":"2.0","method":"ready","params":{"version":1}}"""
    private fun incoming(line: String) = client.receive((line + "\n").byteInputStream().viewerFrame()!!)
    private fun request(method: String) = sent.removeAt(0).also { assertEquals(method, it.string("method")) }
    private fun JsonObject.args() = getValue("params").jsonObject
    private inline fun <reified T> reply(request: JsonObject, result: T) {
        client.receive(params {
            put("jsonrpc", "2.0")
            put("id", request.number("id"))
            put("result", wire.encodeToJsonElement(result))
        })
    }
    private fun refuse(request: JsonObject, code: Int) =
        incoming("""{"jsonrpc":"2.0","id":${request.number("id")},"error":{"code":$code,"message":"refused"}}""")
    private fun open(turns: List<Turn> = listOf(turn), agent: Agent = state) {
        incoming(ready)
        val attach = request("attach")
        assertEquals(1, attach.args().number("version"))
        reply(attach, Snapshot(7, agent, turns, "cursor"))
    }
    private fun event(seq: Int, changes: String) =
        incoming("""{"jsonrpc":"2.0","method":"events","params":{"seq":$seq,"changes":[$changes]}}""")
    private fun append(offset: Int = 3) =
        """{"type":"append","turnId":"t","id":"b","revision":2,"offset":$offset,"field":"text","text":"llo!"}"""
    private fun update(turn: Turn) = """{"type":"turn","turn":${wire.encodeToJsonElement(turn)}}"""
    private fun chunk(request: JsonObject, block: Block) = reply(request, Chunk(block.id, block.revision, 0,
        wire.encodeToString(Block.serializer(), block), null))

    @Test fun prependingWorkKeepsOpenRunAndCollapsingReleasesMergedChildren() {
        val tool = hello.copy(kind = "tool", truncated = true)
        open(listOf(turn.copy(before = tool.id, blocks = listOf(tool))))
        val first = client.view.turns.single().rows().single()
        client.toggleWork(first)
        client.toggle(tool.id)
        val fetch = request("block")
        client.blocks("t")
        val earlier = tool.copy(id = "earlier")
        reply(request("blocks"), turn.copy(blocks = listOf(hello.copy(id = "text"), earlier)))
        val merged = client.view.turns.single().rows().last()
        assertEquals(listOf(earlier, tool), merged.work)
        assertEquals(setOf(merged.key), client.view.openWork)
        assertTrue(tool.id in client.view.expanded)
        client.toggle(earlier.id)
        chunk(request("block"), earlier.copy(truncated = false))
        client.toggleWork(merged)
        assertEquals(setOf("earlier", "b"), List(2) { request("collapse").args().string("id") }.toSet())
        chunk(fetch, tool.copy(truncated = false))
        assertTrue(client.view.expanded.isEmpty() && client.view.details.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun returningQueuePreservesCaptionsOrderAndWhitespace() {
        val a = "/tmp/goblins-chat-zZaA12345678.png"
        val b = "/tmp/goblins-chat-123456789012.jpg"
        val keep = "    Keep  \n@$a"
        val delete = "Delete\n@$b"
        val together = "$keep\n\n$delete"
        open()
        client.interrupt()
        reply(request("interrupt"), Accepted(listOf(keep, delete)))
        client.submit()
        assertEquals(together, request("submit").args().string("text"))
        assertEquals(listOf("    Keep  " to listOf(a), "Delete" to listOf(b)), together.messageParts())
        draft.clear()
        draft.append(listOf(keep))
        assertEquals("    Keep  ", draft.text)
        assertEquals(keep, draft.message())
        draft.append(listOf(delete))
        assertEquals(together, draft.message())
        draft.clear()
        draft.append(listOf("@$a\n@$b"))
        assertEquals(listOf(a, b), draft.files.map { it.path })
        assertEquals("@$a\n@$b", draft.message())
        draft.edit("both")
        assertEquals("both\n@$a\n@$b", draft.message())
        draft.clear()
        val pending = Attachment("first")
        draft.edit("Keep")
        draft.files.add(pending)
        draft.append(listOf(delete))
        assertFalse(draft.ready)
        draft.edit("Archive\n\n$delete")
        assertFalse(draft.ready)
        pending.path = a
        assertTrue(draft.ready)
        assertEquals("Archive\n@$a\n\n$delete", draft.message())
        with(draft.trackFiles) {
            draft.composer.edit {
                replace(0, "Archive".length, "Save")
                transformInput()
            }
        }
        assertEquals("Save\n@$a\n\n$delete", draft.message())
    }

    @Test fun caretMovementDoesNotKeepAcknowledgedTextPrimed() {
        open()
        draft.edit("send once")
        client.submit()
        draft.composer.edit { selection = androidx.compose.ui.text.TextRange(2) }
        reply(request("submit"), Accepted(emptyList()))
        assertFalse(draft.ready)
        assertEquals("", draft.text)
        client.submit()
        assertTrue(sent.isEmpty())
    }

    @Test fun workRunsSplitAtRepliesAndStayOpenWhileCallsArrive() {
        fun tool(id: String, category: String = "execute") =
            Block(id, "tool", 1, "", true, id, "completed", category)
        val first = listOf(hello.copy(kind = "thought", id = "thought"), tool("one"), tool("two"))
        val last = listOf(tool("a"), tool("b2"), tool("gradlew test").copy(status = "in_progress"))
        val active = turn.copy(blocks = first + hello + last)
        val rows = transcriptRows(listOf(active))
        assertEquals(listOf("work:thought", "block:b", "work:a"), rows.map { it.key })
        assertEquals("Thought, ran 2 commands", rows.first().workSummary())
        assertEquals("Ran 2 commands · now: gradlew test", rows.last().workSummary())
        val background = turn.copy(kind = "background", parent = "g",
            blocks = listOf(tool("e", "edit"), tool("s", "search"), tool("z", "custom")))
        assertEquals("Edited a file, ran a search, used a tool", background.rows().single().workSummary())

        open(listOf(active))
        client.toggleWork(rows.last())
        assertTrue(sent.isEmpty())
        client.toggle("a")
        val fetch = request("block")
        event(8, update(active.copy(blocks = active.blocks + tool("next"))))
        val updated = transcriptRows(client.view.turns).last()
        assertEquals(rows.last().key, updated.key)
        assertTrue(updated.key in client.view.openWork)
        assertTrue("a" in client.view.expanded)
        client.toggleWork(updated)
        assertEquals("a", request("collapse").args().string("id"))
        chunk(fetch, last.first().copy(truncated = false))
        assertTrue(client.view.details.isEmpty())
        assertTrue(client.view.expanded.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun onlyAcknowledgedFilesLeaveTheDraftAndUncertainSendsAreNeverRepeated() {
        open()
        val photo = Attachment("Photo")
        val path = "/tmp/goblins-chat-zZaA12345678.png"
        draft.files.add(photo)
        draft.edit("look")
        client.submit()
        assertTrue(sent.isEmpty())
        photo.path = path
        client.submit()
        val attempt = request("submit")
        assertEquals("look\n@$path", attempt.args().string("text"))
        refuse(attempt, -32003)
        assertEquals("look", draft.text)
        assertEquals(photo, draft.files.single())
        draft.edit("")
        client.submit()
        val uncertain = request("submit")
        assertEquals("@$path", uncertain.args().string("text"))
        event(9, "")
        reply(uncertain, Accepted(emptyList()))
        reply(request("attach"), Snapshot(9, state, emptyList(), null))
        assertTrue(sent.isEmpty())
        assertEquals(path, draft.files.single().path)
        client.submit()
        val more = Attachment("another")
        draft.files.add(more)
        draft.edit("newer")
        reply(request("submit"), Accepted(emptyList()))
        assertEquals(more, draft.files.single())
        assertEquals("newer", draft.text)
        draft.remove(more)
        draft.append(listOf("first\n@$path", "second @/tmp/user.txt"))
        assertEquals("newer\n\nfirst\n@$path\n\nsecond @/tmp/user.txt", draft.message())
        draft.clear()
        draft.append(listOf("first\n@$path"))
        draft.remove(draft.files.single())
        assertFalse(draft.message().contains(path))
    }

    @Test fun slashSuggestionsFollowTheCurrentServerOrderUntilWhitespace() {
        val review = SlashCommand("review", "Check [changes](https://example.org)")
        val release = SlashCommand("release-notes", "Summarise changes")
        val help = SlashCommand("help", "")
        val commands = listOf(review, help, release)
        open(agent = state.copy(commands = commands))
        assertEquals(commands, client.view.suggestions("/"))
        assertEquals(listOf(review, release), client.view.suggestions("/re"))
        assertEquals(listOf(review), client.view.suggestions("/review"))
        for (input in listOf("", " /", "x/re", "/re ", "/re\n", "/re\t", "/no-match", "/review argument")) {
            assertTrue(client.view.suggestions(input).isEmpty(), input)
        }
        val updated = state.copy(commands = listOf(release))
        event(8, """{"type":"state","state":${wire.encodeToJsonElement(updated)}}""")
        assertEquals(listOf(release), client.view.suggestions("/re"))
        event(9, """{"type":"state","state":${wire.encodeToJsonElement(state)}}""")
        assertTrue(client.view.suggestions("/").isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun configureAndContinueKeepThePartialCommandAndWaitForConfirmedState() {
        val model = Control("model", "Model", "fast", listOf(Choice("pro", "Pro")))
        val review = SlashCommand("review", "Review changes")
        val paused = state.copy(status = "paused", controls = listOf(model), commands = listOf(review))
        open(agent = paused)
        draft.edit("/re")
        client.configure(model, "pro")
        val configure = request("configure")
        assertEquals("pro", configure.args().string("value"))
        reply(configure, Accepted(emptyList()))
        assertEquals("fast", client.view.agent!!.controls.single().value)
        val confirmed = paused.copy(controls = listOf(model.copy(value = "pro")))
        event(8, """{"type":"state","state":${wire.encodeToJsonElement(confirmed)}}""")
        assertEquals("pro", client.view.agent!!.controls.single().value)
        client.resume()
        reply(request("continue"), Accepted(emptyList()))
        assertEquals("/re", draft.text)
        assertEquals(listOf(review), client.view.suggestions(draft.text))
        assertTrue(sent.isEmpty())
    }

    @Test fun slashSuggestionsNeverInsertHiddenCharactersOrArguments() {
        val unsafe = listOf("", "x\nmore", "x y", "a\u202eb", "/extra", "bad\u0000name")
        open(agent = state.copy(commands = unsafe.map { SlashCommand(it, "label") }))
        assertTrue(client.view.suggestions("/").isEmpty())
    }

    @Test fun noWritesBeforeReadyOrWithWrongVersionAndPartialFramesFail() {
        draft.edit("unsent")
        client.submit()
        assertFailsWith<IncompatibleViewer> { incoming(ready.replace(":1", ":2")) }
        assertTrue(sent.isEmpty())
        assertFailsWith<EOFException> { ready.byteInputStream().viewerFrame() }
        assertFails { byteArrayOf(0xc3.toByte(), 10).inputStream().viewerFrame() }
        assertNull("".byteInputStream().viewerFrame())
        open()
        assertFailsWith<ViewerLost> { incoming("""{"jsonrpc":"2.0","method":"disconnected","params":{}}""") }
        assertEquals("unsent", draft.text)
    }

    @Test fun unicodeAndOverlappingHistoryRetainLiveDataAndGapRetiresPendingActions() {
        open()
        client.history()
        val page = request("history")
        event(8, append())
        event(8, append())
        reply(page, Page(listOf(turn.copy(id = "old", blocks = emptyList()), turn), "next"))
        assertEquals(listOf("old", "t"), client.view.turns.map { it.id })
        assertEquals("Héllo!", client.view.turns.last().blocks.single().text)
        draft.edit("sent?")
        client.submit()
        val submit = request("submit")
        event(10, "")
        assertFalse(client.view.enabled)
        reply(submit, Accepted(emptyList()))
        reply(request("attach"), Snapshot(10, state, listOf(turn), null))
        assertEquals("sent?", draft.text)
        assertTrue(sent.isEmpty())
        assertTrue(client.view.enabled)
    }

    @Test fun mismatchedOffsetAndChunkInvalidationFetchOnlyOneRevisionAtATime() {
        open()
        event(8, append(2))
        val fetch = request("block")
        val block = hello.copy(text = "Héllo!", revision = 2)
        val data = wire.encodeToString(Block.serializer(), block)
        val split = data.indexOf("llo")
        val first = data.take(split)
        val offset = first.encodeToByteArray().size.toLong()
        reply(fetch, Chunk("b", 2, 0, first, offset))
        val rest = request("block")
        assertEquals(offset, rest.args().number("offset"))
        event(9, """{"type":"invalidate","id":"b","revision":3}""")
        assertTrue(sent.isEmpty())
        reply(rest, Chunk("b", 2, offset, data.drop(split), null))
        assertEquals("Héllo!", client.view.turns.single().blocks.single().text)
        chunk(request("block"), block.copy(text = "Done", revision = 3))
        assertEquals("Done", client.view.turns.single().blocks.single().text)
        request("collapse")
        assertTrue(sent.isEmpty())
    }

    @Test fun activitySearchesBeforeWindowsAndMovesLatestOnlyWhenTextArrivesThenPromotesOnce() {
        val summary = Turn("group", "activity", true, emptyList())
        open(listOf(summary))
        val newest = Turn("new", "background", true, emptyList(), "group", before = "tool")
        val first = request("activity")
        assertEquals(1, first.args().number("limit"))
        reply(first, Page(listOf(newest), "prev"))
        reply(request("blocks"), newest.copy(before = null))
        val previous = request("activity")
        assertEquals("prev", previous.args().string("cursor"))
        val old = turn.copy(id = "old", parent = "group", kind = "background",
            blocks = listOf(hello, hello.copy(id = "b2", truncated = true)))
        reply(previous, Page(listOf(old), null))
        chunk(request("block"), old.blocks.last().copy(text = "Full reply", truncated = false))
        assertEquals("old", client.view.groups.getValue("group").latest!!.id)
        assertEquals("Full reply", client.view.details["b2"]?.text)
        val writes = newest.copy(blocks = listOf(hello.copy(id = "b3")), before = null)
        event(8, update(writes))
        assertEquals("new", client.view.groups.getValue("group").latest!!.id)
        assertEquals("b2", request("collapse").args().string("id"))
        val human = writes.copy(kind = "human", parent = null)
        event(9, update(human) + "," + update(human))
        assertEquals(listOf("group", "new"), client.view.turns.map { it.id })
        assertEquals(listOf("old"), client.view.groups.getValue("group").turns.map { it.id })
    }

    @Test fun closingBackgroundDropsHiddenSubscriptionsAndLateChunks() {
        open(listOf(Turn("group", "activity", false, emptyList())))
        assertTrue(sent.isEmpty())
        client.visible("group", true)
        val latest = turn.copy(parent = "group", kind = "background")
        reply(request("activity"), Page(listOf(latest), "older"))
        request("collapse")
        client.toggle("group")
        val hidden = latest.copy(id = "earlier", blocks = listOf(hello.copy(id = "other", truncated = true)))
        reply(request("activity"), Page(listOf(hidden), null))
        val fetch = request("block")
        client.toggle("group")
        assertEquals(setOf("group", "other"), List(2) { request("collapse").args().string("id") }.toSet())
        chunk(fetch, hidden.blocks.single().copy(truncated = false))
        assertTrue(client.view.details.isEmpty())
        assertEquals("t", client.view.groups["group"]?.latest?.id)
        assertTrue(sent.isEmpty())
    }

    @Test fun interruptCanCancelPendingSteerAndReturnsQueueExactlyOnce() {
        open(agent = state.copy(queue = listOf(Queued("q", "queued"))))
        draft.edit("draft")
        client.steer()
        val steer = request("steer")
        assertFalse(client.view.enabled)
        assertTrue(client.view.canInterrupt)
        client.interrupt()
        val interrupt = request("interrupt")
        client.interrupt()
        client.submit()
        assertFalse(client.view.canInterrupt)
        assertTrue(sent.isEmpty())
        refuse(steer, -32003)
        assertFalse(client.view.enabled)
        assertFalse(client.view.canInterrupt)
        draft.edit("updated")
        reply(interrupt, Accepted(listOf("queued")))
        reply(interrupt, Accepted(listOf("queued")))
        assertEquals("updated\n\nqueued", draft.text)
        assertTrue(client.view.enabled)
        event(8, """{"type":"state","state":${wire.encodeToJsonElement(state.copy(status = "idle"))}}""")
        client.interrupt()
        assertTrue(sent.isEmpty())
    }

    @Test fun collapsedActivityRefreshesAfterAWholeTurnInOneBatch() {
        val summary = Turn("group", "activity", false, emptyList())
        open(listOf(summary))
        client.visible("group", true)
        val old = turn.copy(parent = "group", kind = "background", active = false)
        reply(request("activity"), Page(listOf(old), null))
        request("collapse")
        client.visible("group", false)
        event(8, update(summary.copy(active = true)) + "," + update(summary))
        assertTrue(sent.isEmpty())
        client.visible("group", true)
        val read = request("activity")
        assertNull(read.args()["cursor"])
        assertEquals(1, read.args().number("limit"))
        client.visible("group", false)
        request("collapse")
        val latest = old.copy(id = "next", blocks = listOf(hello.copy(id = "new", text = "Latest")))
        reply(read, Page(listOf(latest), "next"))
        assertEquals(old, client.view.groups.getValue("group").latest)
        assertTrue(sent.isEmpty())
        client.visible("group", true)
        val retry = request("activity")
        assertNull(retry.args()["cursor"])
        assertEquals(1, retry.args().number("limit"))
        reply(retry, Page(listOf(latest), "next"))
        assertEquals(latest, client.view.groups.getValue("group").latest)
        request("collapse")
        assertTrue(sent.isEmpty())
    }

    @Test fun queueAndDraftChangeOnlyOnAcknowledgementAndNeverEraseLaterEdits() {
        val entry = Queued("q", "queued")
        open(agent = state.copy(queue = listOf(entry)))
        draft.edit("first")
        client.submit()
        draft.edit("later")
        reply(request("submit"), Accepted(emptyList()))
        assertEquals("later", draft.text)
        client.steer()
        val steer = request("steer")
        assertEquals("", steer.args().string("text"))
        refuse(steer, -32003)
        assertEquals("later", draft.text)
        client.remove(entry, true)
        reply(request("remove"), Accepted(listOf("edited")))
        assertEquals("later\n\nedited", draft.text)
        client.interrupt()
        reply(request("interrupt"), Accepted(listOf("one", "two")))
        assertEquals("later\n\nedited\n\none\n\ntwo", draft.text)
        client.submit()
        refuse(request("submit"), -32002)
        reply(request("attach"), Snapshot(12, state, emptyList(), null))
        client.remove(entry, true)
        assertTrue(sent.isEmpty())
        client.submit()
        reply(request("submit"), Accepted(emptyList()))
        assertEquals("", draft.text)
    }

    @Test fun typedAnswersRequireSelectionAndWithdrawnQuestionsCannotBeAnswered() {
        val form = Form(wire.parseToJsonElement("""{"properties":{"x":{"type":"boolean","default":true},
            "n":{"type":"integer"},"a":{"type":"array"}},"required":["x"]}""").jsonObject, false)
        val question = Decision("p", "Choose", emptyList(), form = form)
        open(agent = state.copy(pending = listOf(question)))
        assertNull(form.content(Answer()))
        val answer = Answer(true, mapOf("x" to JsonPrimitive(false), "n" to JsonPrimitive("42"),
            "a" to JsonArray(listOf(JsonPrimitive("yes")))))
        val content = form.content(answer)
        client.decide(question, "accept", content)
        val response = request("respond")
        assertEquals("""{"x":false,"n":42,"a":["yes"]}""", response.args()["content"].toString())
        refuse(response, -32602)
        assertEquals(question, client.view.agent!!.pending.single())
        event(8, """{"type":"state","state":${wire.encodeToJsonElement(state)}}""")
        client.decide(question, "accept", content)
        assertTrue(sent.isEmpty())
    }

    @Test fun permissionRequiresFullBlockAndExactOfferedChoice() {
        val permission = Decision("p", "Apply?", listOf(Choice("opaque", "Yes")), block = "command")
        open(agent = state.copy(pending = listOf(permission)))
        val fetch = request("block")
        client.decide(permission, "opaque")
        assertTrue(sent.isEmpty())
        chunk(fetch, hello.copy(id = "command", kind = "tool"))
        client.decide(permission, "guess")
        assertTrue(sent.isEmpty())
        client.decide(permission, "opaque")
        assertEquals("opaque", request("answer").args().string("option"))
    }

    @Test fun beforePagesSurviveRepeatedSuffixAndIgnoreUnloadedChanges() {
        open(listOf(turn.copy(before = "b")))
        client.blocks("t")
        val blocks = request("blocks")
        event(8, """{"type":"block","turnId":"t","block":{"id":"old","revision":2,"text":"hidden","kind":"tool","truncated":true}}""")
        assertEquals(listOf(hello), client.view.turns.single().blocks)
        val old = hello.copy(id = "old")
        reply(blocks, turn.copy(blocks = listOf(old)))
        val final = hello.copy(text = "complete", revision = 3)
        event(9, update(turn.copy(before = "b", blocks = listOf(final), active = false)))
        assertEquals(listOf(old, final), client.view.turns.single().blocks)
        assertNull(client.view.turns.single().before)
    }

    @Test fun staleChunkRestartsAndFoldCancelsOutstandingFetch() {
        val tool = hello.copy(kind = "tool", truncated = true)
        open(listOf(turn.copy(blocks = listOf(tool))))
        assertTrue(sent.isEmpty())
        client.toggle("b")
        reply(request("block"), Chunk("b", 1, 0, "{", 1))
        refuse(request("block"), -32002)
        val retry = request("block")
        assertNull(retry.args()["offset"])
        event(8, """{"type":"invalidate","id":"b","revision":2}""")
        client.toggle("b")
        request("collapse")
        chunk(retry, tool)
        assertTrue(client.view.details.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun noOversizeFramesAndNoGuessedSettings() {
        val control = Control("other", "Other", "one", listOf(Choice("two", "Two")))
        open(agent = state.copy(controls = listOf(control)))
        client.configure(control, "two")
        draft.edit("✨".repeat(360_000))
        client.submit()
        assertTrue(sent.isEmpty())
        assertNotNull(client.view.error)
        assertTrue(client.view.enabled)
        assertTrue(draft.text.isNotEmpty())
    }

    @Test fun pathsStaySandboxOnlyAndCannotSmuggleAnotherLine() {
        assertEquals("plot one.png", sandboxPath("plot%20one.png"))
        assertEquals("/tmp/chart.png", sandboxPath("file:///tmp/chart.png"))
        listOf("file://host/file", "https://example.org/photo", "data:image/png,x", "a%0Ab", "a%00b", "//server/image")
            .forEach { assertNull(sandboxPath(it)) }
    }

    private val anchor = Block("a", "subagent", 1, "🌲 first second", false, "Review", "running")
    private val childTool = Block("ct", "tool", 1, "out", true, "Review: Read file", "completed", "read")
    private fun review(vararg parts: Part) = Subagent("review", "root", "a", "Review", "running", started = 10,
        cancel = true, parts = parts.toList())
    private val parentTurn = turn.copy(blocks = listOf(Block("pt", "tool", 1, "", false, "ls", "completed", "execute"),
        anchor, childTool, hello))
    private val streamed = review(Part("m", "message", senderSessionId = "root", recipientSessionId = "review"),
        Part("a", "answer", end = 8), Part("ct", "tool"), Part("a", "answer", start = 8))

    @Test fun subagentWorkLeavesTheParentAndReadsInOrder() {
        open(listOf(parentTurn), state.copy(subagents = listOf(streamed)))
        val row = transcriptRows(client.view.turns.map(client.view::shown)).first()
        assertEquals(listOf("pt", "a"), row.work.map { it.id })
        assertEquals("Ran a command · now: Review", row.workSummary(client.view.anchors))
        assertTrue(sent.isEmpty())

        client.toggleChild("review")
        val fetch = request("block")
        assertEquals("m", fetch.args().string("id"))
        assertEquals("true", fetch.args().getValue("follow").toString())
        assertTrue(sent.isEmpty())
        assertNull(client.view.conversation(streamed).first().text)
        chunk(fetch, Block("m", "message", 1, "Look", false))
        val items = client.view.conversation(streamed)
        assertEquals(listOf("Parent → Review", "Review → Parent", null, null), items.map { it.heading })
        assertEquals(listOf("Look", "🌲 first ", null, "second"), items.map { it.text })
        assertEquals("Read file", items[2].work!!.work.single().title)
        assertEquals("Read a file", items[2].work!!.workSummary())

        event(8, """{"type":"invalidate","id":"m","revision":2}""")
        chunk(request("block"), Block("m", "message", 2, "Look again", false))
        assertEquals("Look again", client.view.conversation(streamed).first().text)

        val tools = items[2].work!!
        client.toggleWork(tools)
        client.toggle("ct")
        chunk(request("block"), childTool.copy(truncated = false))
        client.open("review")
        client.toggleChild("review")
        assertTrue(sent.isEmpty() && "ct" in client.view.expanded)
        client.open(null)
        assertEquals(setOf("m", "ct"), List(2) { request("collapse").args().string("id") }.toSet())
        assertTrue(client.view.expanded.isEmpty() && client.view.openWork.isEmpty())
    }

    @Test fun onlyAnActiveCancellableSubagentStopsAndItsOutcomeComesFromState() {
        val fixed = Subagent("fixed", "root", "f", "Fixed", "running")
        open(listOf(parentTurn), state.copy(subagents = listOf(streamed, fixed)))
        client.stop("fixed")
        client.stop("root")
        assertTrue(sent.isEmpty())
        client.stop("review")
        val stop = request("stop")
        assertEquals("review", stop.args().string("id"))
        reply(stop, Accepted(emptyList()))
        assertEquals("running", client.view.agent!!.subagents.first().outcome)
        fun update(child: Subagent) = """{"type":"state","state":${wire.encodeToJsonElement(
            state.copy(subagents = listOf(child, fixed)))}}"""
        event(8, update(streamed.copy(stopping = true)))
        client.stop("review")
        assertTrue(sent.isEmpty())
        assertEquals("stopping…", client.view.agent!!.subagents.first().outcome)
        event(9, update(streamed.copy(status = "idle", stopReason = "cancelled")))
        client.stop("review")
        assertTrue(sent.isEmpty())
        assertEquals("stopped", client.view.agent!!.subagents.first().outcome)
        assertTrue(fixed.running)
    }

    @Test fun reattachKeepsTheOpenSubagentAndMissingBodiesNeverLoop() {
        client.open("review")
        open(emptyList(), state.copy(subagents = listOf(streamed)))
        assertEquals("review", client.view.child)
        val fetches = List(3) { request("block") }
        assertEquals(listOf("m", "a", "ct"), fetches.map { it.args().string("id") })
        refuse(fetches[0], -32002)
        assertTrue(sent.isEmpty())
        assertNull(client.view.error)
        assertTrue(client.view.conversation(streamed).first().missing)
        event(20, "")
        reply(request("attach"), Snapshot(20, state, emptyList(), null))
        assertNull(client.view.child)
    }

    @Test fun manySubagentBodiesLoadAFewAtATime() {
        val parts = List(20) { Part("p$it", "message") }
        open(emptyList(), state.copy(subagents = listOf(review(*parts.toTypedArray()))))
        client.open("review")
        assertEquals(8, sent.size)
        var done = 0
        while (sent.isNotEmpty()) {
            val fetch = request("block")
            chunk(fetch, Block(fetch.args().string("id")!!, "message", 1, "x", false))
            assertTrue(sent.size <= 8)
            done++
        }
        assertEquals(20, done)
    }

    @Test fun partialSubagentsDecodeAndRepeatedReportsShowOnce() {
        val child = wire.decodeFromString<Subagent>(
            """{"sessionId":"x","title":"Bare","status":"odd","elapsed":null,"cancel":null,"future":1}""")
        assertEquals("ended", child.outcome)
        assertFalse(child.stoppable)
        val done = streamed.copy(status = "idle", parts = listOf(Part("a", "answer"),
            Part("r", "message", senderSessionId = "review", recipientSessionId = "root"), Part("th", "thought")))
        val view = ChatView(state.copy(subagents = listOf(done), pending = listOf(
            Decision("d", "Review: Read file", emptyList(), "th"), Decision("q", "Which?", emptyList()))), listOf(parentTurn),
            details = mapOf("r" to hello.copy(id = "r", kind = "message", text = anchor.text)))
        val items = view.conversation(done)
        assertEquals(2, items.size)
        assertEquals("Thought", items.last().work!!.workSummary())
        assertEquals(done, view.requester(view.agent!!.pending[0]))
        assertNull(view.requester(view.agent.pending[1]))
        assertEquals("1:04", clock(64))
        assertEquals("1:01:01", clock(3661))
    }

    @Test fun resumedThoughtStaysAfterTheToolThatInterruptedIt() {
        val child = review(Part("h", "thought", end = 6), Part("ct", "tool"), Part("h", "thought", start = 6))
        val thought = Block("h", "subagent", 1, "BeforeAfter", false, "Review (thought)")
        val view = ChatView(state.copy(subagents = listOf(child)), listOf(turn.copy(blocks = listOf(anchor, thought, childTool))))
        val row = view.conversation(child).single().work!!
        assertEquals(listOf("h", "ct", "h"), row.work.map { it.id })
        assertEquals(listOf("Before", "out", "After"), row.work.zip(row.ranges) { block, range -> block.slice(range).text })
    }

    @Test fun resyncClosesInlineSubagentsWithoutFetchingThem() {
        val agent = state.copy(subagents = listOf(streamed))
        open(listOf(parentTurn), agent)
        client.toggleWork(transcriptRows(client.view.turns.map(client.view::shown)).first())
        client.toggleChild("review")
        chunk(request("block"), Block("m", "message", 1, "Look", false))
        event(20, "")
        reply(request("attach"), Snapshot(20, agent, listOf(parentTurn), null))
        assertTrue(sent.isEmpty())
        assertTrue(client.view.openChildren.isEmpty() && client.view.openWork.isEmpty())
    }

    @Test fun textBeyondAPreviewShowsAsLoadingUntilItArrives() {
        val child = review(Part("a", "answer", end = 4), Part("ct", "tool"), Part("a", "answer", start = 10))
        val cut = anchor.copy(text = "Look here", truncated = true)
        open(listOf(parentTurn.copy(blocks = listOf(cut, childTool))), state.copy(subagents = listOf(child)))
        client.open("review")
        val waiting = client.view.conversation(child)
        assertEquals(listOf("Look", null, null), waiting.map { it.text })
        assertTrue(waiting.last().work == null && !waiting.last().missing)
        chunk(request("block"), cut.copy(text = "Look here. More", truncated = false))
        assertEquals(" More", client.view.conversation(child).last().text)
        // A finished body that is really empty is not loading.
        val empty = child.copy(parts = listOf(Part("e", "message"), Part("n", "answer")))
        val done = ChatView(state.copy(subagents = listOf(empty)), details = mapOf(
            "e" to hello.copy(id = "e", text = ""), "n" to hello.copy(id = "n", text = "")))
        assertEquals(listOf<String?>(""), done.conversation(empty).map { it.text })
    }
}
