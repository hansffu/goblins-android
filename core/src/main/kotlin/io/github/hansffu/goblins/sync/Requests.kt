package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import kotlinx.serialization.json.*

internal fun PermissionRecord.domain(entry: String): HostRequest {
    val type = when (kind) {
        PermissionRecordKind.PACKAGE -> RequestKind.PACKAGE
        PermissionRecordKind.DOCKER -> RequestKind.DOCKER
        PermissionRecordKind.DEVSHELL -> RequestKind.DEV_SHELL
        PermissionRecordKind.HOST_COMMAND -> RequestKind.HOST_COMMAND
        PermissionRecordKind.PORT -> RequestKind.PORT
        PermissionRecordKind.RAID_OWNER -> RequestKind.RAID_OWNER
    }
    val base = HostRequest(ItemId(entry, id), ItemId(entry, session), state, type,
        createdAt = createdAt.toLong() * 1000, approval = approval, approved = approved,
        reason = reason, previewIdentity = preview?.toString())
    return try {
        when (type) {
            RequestKind.PORT -> {
                val port = Codecs.PortApprovalPreviewCodec.read(requireNotNull(preview))
                require(port.hostAddress.matches(Regex("[0-9A-Za-z.:%_-]+")) && port.goblinPort > 0u)
                val hostPort = if (port.hostPort == 0.toUShort()) "automatic" else port.hostPort.toString()
                val source = "${port.hostAddress}:$hostPort"
                base.copy(detail = "$source → :${port.goblinPort}", port = PortPreview(source, port.goblinPort.toInt()))
            }
            RequestKind.HOST_COMMAND -> {
                val cmd = Codecs.HostCommandApprovalPreviewCodec.read(requireNotNull(preview))
                require(cmd.directory.isNotBlank() && cmd.timeLimit.isNotBlank())
                base.copy(detail = cmd.command, command = CommandPreview(cmd.directory, cmd.timeLimit, cmd.environment))
            }
            RequestKind.PACKAGE -> {
                val info = preview?.let { Codecs.PackageApprovalPreviewCodec.read(it) }
                base.copy(detail = `package`, extra = when {
                    info == null -> ""
                    info.inStore -> "In the store"
                    info.buildRequired -> "Build required"
                    else -> info.download?.let { "Download $it" }.orEmpty()
                })
            }
            RequestKind.DOCKER -> base.copy(detail =
                Codecs.DockerApprovalPreviewCodec.read(requireNotNull(preview)).description)
            RequestKind.DEV_SHELL -> {
                // Private refresh Events forward opaque JSON. Only accept the known prepared shape.
                val p = requireNotNull(preview).jsonObject
                fun string(key: String) = p.getValue(key).jsonPrimitive.also { require(it.isString) }.content
                fun generation(key: String) = p.getValue(key).jsonPrimitive.also { require(!it.isString) }.content.toUInt()
                require(string("kind") == "devshell")
                val ref = string("reference").also { require(it.isNotBlank()) }
                val fetch = p.getValue("fetch").jsonPrimitive.also { require(!it.isString) }.content.toULong()
                val build = p.getValue("build").jsonPrimitive.also { require(!it.isString) }.content.toULong()
                val details = buildList {
                    add("$fetch to fetch · $build to build")
                    if (p.getValue("download") != JsonNull) add("Download  " + string("download"))
                    for (key in listOf("attention", "files", "inputs", "packages", "env", "incoming")) {
                        for (row in p.getValue(key).jsonArray) {
                            val fields = row.jsonObject.entries.joinToString(" · ") { (name, value) ->
                                "$name ${if (value is JsonPrimitive) value.content else value}"
                            }
                            add("${key.replaceFirstChar(Char::uppercase)}  $fields")
                        }
                    }
                    string("diff").takeIf { it.isNotBlank() }?.let { add(it) }
                }
                base.copy(detail = "$ref · generation ${generation("from")} → ${generation("to")}",
                    extra = details.joinToString("\n"))
            }
            RequestKind.RAID_OWNER -> base
        }
    } catch (_: RuntimeException) {
        base // Missing or unreadable preview. Keep this item visible and read-only.
    }
}
