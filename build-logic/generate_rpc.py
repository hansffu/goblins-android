"""Generate the named Host contract. Only the two local schema files are inputs."""
import hashlib
import json
import re
import sys
from pathlib import Path


def check(ok, path, message):
    if not ok:
        raise ValueError(f"{path}: {message}")


def upper(name):
    return "".join(part[:1].upper() + part[1:] for part in name.split("_"))


def field(name):
    name = upper(name)
    return "`" + name[0].lower() + name[1:] + "`"


def quote(value):
    return json.dumps(value).replace("$", r"\$")


def string_predicate(node, path):
    tests = []
    for key, value in node.items():
        if key in ("type", "description", "default"):
            continue
        if key == "pattern":
            tests.append(f"Regex({quote(value)}).containsMatchIn(it)")
        elif key == "not":
            tests.append(f"!({string_predicate(value, path + '/not')})")
        elif key == "anyOf":
            tests.append("(" + " || ".join(string_predicate(v, path + "/anyOf") for v in value) + ")")
        elif key in ("minLength", "maxLength"):
            op = ">=" if key == "minLength" else "<="
            tests.append(f"it.codePointCount(0, it.length) {op} {value}")
        elif key == "x-max-bytes":
            tests.append(f"it.encodeToByteArray().size <= {value}")
        else:
            raise ValueError(f"{path}: unsupported string constraint {key}")
    return " && ".join(tests)


# The alternative selector is a wire policy, not a synthetic Kotlin type tag.
SELECTORS = {
    "HistoryStatus": [("OwnedHistory", 'flagValue.read(o.getValue("owner"))'),
                      ("UnavailableHistory", "else")],
    "HostJob": [("HostJobCompleted", 'listOf("exit_code", "signal", "code").any(o::containsKey)'),
                ("HostJobActive", "else")],
    "ExecResult": [("ExecExitResult", '"signal" in o'), ("ExecStartupFailureResult", "else")],
    "TerminalWaitResult": [(f"TerminalWait{tag.title()}Result",
                            f'o["status"] == JsonPrimitive("{tag}")')
                           for tag in ("matched", "timeout", "exited")],
}


METHOD_FIELDS = {"name", "description", "paramStructure", "params", "result", "errors"}
NOTIFICATION_FIELDS = {"name", "description", "paramStructure", "params", "direction",
                       "connection-state", "receiver", "sender"}
METHOD_EXTENSIONS = {"x-params-schema", "x-rust-name", "x-request-constraints"}
SKIPPED_EXTENSIONS = {
    "x-positional-schema", "x-positional-required", "x-positional-count",
    "x-client-result-schema", "x-client-omit-empty-objects", "x-client-param-presence",
    "x-client-omit-default-false", "x-client-param-profiles", "x-direct-serde-params",
}

# Reviewed semantic rules. Mailbox.kt checks mailbox mutations, the daemon
# checks the others. Pin the rules separately from their method bindings.
REQUEST_RULES = {
    "terminals.send": "HostTerminalSendParams",
    "terminals.wait": "HostTerminalWaitParams",
    "raids.invite": "RaidInviteParams",
    "raids.set_role": "RaidSetRoleParams",
    "messages.send": "HostSend",
    "messages.reply": "MailboxReplyParams",
    "inbox.next": "MailboxNextParams",
    "inbox.complete": "MailboxClaimParams",
    "inbox.requeue": "MailboxRequeueParams",
    "communications.list": "CommunicationsListParams",
    "history.prune": "HistoryPruneParams",
}
RULE_DIGESTS = {
    "HostTerminalSendParams": "13792414d4e1e2f69d5a4c93abd0dca7658268605d5d31b1c12151f161635d2b",
    "HostTerminalWaitParams": "31909d9ef5d109a7f3b72a044cc6beaa930e325cca375472d7d8410f108d52fd",
    "RaidInviteParams": "2e577068b28c45f03b6ec6c6fcd316ac4c00fc84127597277f0f4c3228513439",
    "RaidSetRoleParams": "83499f4776a2f8f097f6cf66dbe314f267dcd94a169e0abeab9098c087f77aae",
    "MailboxNextParams": "01622c1c28d6badbdb4146d9853df33fc293de6a145e1444b4199f0b883d3675",
    "MailboxClaimParams": "c3e8d742db166943cf15d54da4c41db07d90f879c91d95e9689e4dd215cde8f6",
    "MailboxReplyParams": "a73192c6041cf45150723a39a5c5d828d3973c875beff252ad5483c2a88fb42a",
    "MailboxRequeueParams": "45698a4c210b6dfa219dec4648a980119653537bda87e1beebcb56867e00b76b",
    "CommunicationsListParams": "bdc7e4c5a975c63fab9c5c7a47bbf581aaac834f2770799bd1b6d71562ec8047",
    "HistoryPruneParams": "b92e5eec1ed98aaefbcf550659b216472c3c3f8bbf0fabe486ae101b535f108d",
    "HostSend": "33f8760f92b42b922977a3c639b2b5749450abe3d436b954b37af6c7bff70c12",
}


class Generator:
    def __init__(self, directory):
        self.host, self.common = [
            json.loads((directory / f).read_text(encoding="utf8"))
            for f in ("host.openrpc.json", "common.json")]
        self.definitions = self.common["definitions"]
        self.pending = set()
        self.requests = set()
        self.types = []
        self.codecs = []
        self.parents = {child: parent for parent, cases in SELECTORS.items() for child, _ in cases}

    def resolve(self, node, path):
        if "$ref" not in node:
            return node
        ref = node["$ref"]
        file, sep, pointer = ref.partition("#/")
        check(sep and file in ("", "common.json"), path, f"unsupported reference {ref}")
        target = self.common
        for key in pointer.split("/"):
            check(key in target, path, f"missing reference {ref}")
            target = target[key]
        return target

    def reference(self, node, path):
        check("$ref" in node, path, "expected reference")
        self.resolve(node, path)
        ref = node["$ref"]
        check(re.fullmatch(r"(common.json)?#/definitions/\w+", ref), path, ref)
        name = ref.split("/")[-1]
        self.pending.add(name)
        return name, f"Codecs.{name}Codec"

    def emit(self, name, declaration, expr):
        self.types.append(declaration)
        self.codecs.append(f"    val {name}Codec: WireCodec<{name}> by lazy {{\n        {expr}\n    }}")

    def enum(self, name, values):
        entries = ",\n".join(f"    {re.sub('[^A-Za-z0-9]', '_', v).upper()}({quote(v)})"
                             for v in values)
        self.emit(name, f"enum class {name}(val wire: String) {{\n{entries}\n}}",
                  f'WireCodec("{name}", {{ e -> {name}.entries.single {{ it.wire == textValue.read(e) }} }}, '
                  '{ JsonPrimitive(it.wire) })')
        return name, f"Codecs.{name}Codec"

    def shape(self, node, path, name):
        keys = set(node) - set("""$ref description default type format minimum maximum x-json-integer
            anyOf items additionalProperties propertyNames maxProperties enum const minItems maxItems
            minLength maxLength pattern not x-max-bytes""".split())
        check(not keys, path, f"unsupported {sorted(keys)}")
        t = node.get("type")
        if "$ref" in node:
            return self.reference(node, path)
        if isinstance(t, list) and "null" in t:
            check(len(t) == 2, path, "unsupported nullable type")
            node = {"anyOf": [{"type": a} for a in t]}
            t = None
        if "anyOf" in node and not t:
            options = [v for v in node["anyOf"] if v != {"type": "null"}]
            check(len(options) == 1 and len(node["anyOf"]) == 2, path, "unsupported union")
            typ, codec = self.shape(options[0], path + "/anyOf", name)
            return typ + "?", codec + ".nullableValue()"
        if t == "array":
            items = node["items"]
            if isinstance(items, list):
                check(len(items) == node["minItems"] == node["maxItems"], path, "variable tuple")
                parts = [self.shape(v, f"{path}/items/{i}", name + str(i)) for i, v in enumerate(items)]
                args = ", ".join(f"val item{i}: {a}" for i, (a, _) in enumerate(parts))
                read = ", ".join(f"{b}.read(e.jsonArray[{i}])" for i, (_, b) in enumerate(parts))
                write = ", ".join(f"{b}.write(v.item{i})" for i, (_, b) in enumerate(parts))
                self.emit(name, f"data class {name}({args})",
                          f'WireCodec("{name}", {{ e -> require(e.jsonArray.size == {len(parts)}); '
                          f'{name}({read}) }}, {{ v -> JsonArray(listOf({write})) }})')
                return name, f"Codecs.{name}Codec"
            typ, codec = self.shape(items, path + "/items", name + "Item")
            expr = f"arrayOfValues({codec})"
            if "minItems" in node or "maxItems" in node:
                expr += f'.checked {{ it.size in {node.get("minItems", 0)}..{node.get("maxItems", "Int.MAX_VALUE")} }}'
            return f"List<{typ}>", expr
        if t == "object" and isinstance(node.get("additionalProperties"), dict):
            typ, codec = self.shape(node["additionalProperties"], path + "/additionalProperties", name + "Value")
            expr = f"dictionary({codec})"
            if "maxProperties" in node:
                expr += f'.checked {{ it.size <= {node["maxProperties"]} }}'
            if "propertyNames" in node:
                predicate = string_predicate(node["propertyNames"], path + "/propertyNames")
                expr += f".checked {{ it.keys.all {{ {predicate} }} }}"
            return f"Map<String, {typ}>", expr
        if t == "string" and "enum" in node:
            return self.enum(name, node["enum"])
        if t == "integer":
            fmt = node.get("format", "int32" if node["minimum"] < 0 else "uint64")
            check(fmt in ("uint16", "uint32", "uint64", "int32"), path, fmt)
            typ, codec = {"uint16": ("UShort", "ushortValue"), "uint32": ("UInt", "uintValue"),
                          "uint64": ("ULong", "ulongValue"), "int32": ("Int", "intValue")}[fmt]
            if fmt != "int32" and (node["minimum"] or node["maximum"] != (1 << int(fmt[4:])) - 1):
                codec += f'.checked {{ it.toULong() in {node["minimum"]}uL..{node["maximum"]}uL }}'
        elif t == "string":
            typ, codec = "String", "textValue"
            predicate = string_predicate(node, path)
            if predicate:
                codec += f".checked {{ {predicate} }}"
        elif t == "boolean":
            typ, codec = "Boolean", "flagValue"
        elif not node or t == ["object", "array", "string", "boolean", "number"]:
            return "JsonElement", "rawValue" if not node else "rawValue.checked { it != JsonNull }"
        else:
            raise ValueError(f"{path}: unsupported type {t}")
        if "const" in node or "enum" in node:
            values = node.get("enum", [node.get("const")])
            suffix = {"UInt": "u", "ULong": "uL"}.get(typ, "")
            codec += ".checked { " + " || ".join(f"it == {quote(v)}{suffix}" for v in values) + " }"
        return typ, codec

    def record(self, name, node, path):
        args, read, write = [], [], []
        props = node["properties"]
        check(set(node["required"]) <= props.keys(), path, "unknown required property")
        check(set(node) <= set("type description required properties additionalProperties allOf x-generator-omit".split()),
              path, "unsupported object keyword")
        for key, value in props.items():
            typ, codec = self.shape(value, f"{path}/properties/{key}", name + upper(key))
            prop = field(key)
            if typ == "AgentProtocol":
                # Older hosts omit the attachment protocol on every record (API.org).
                check(self.definitions[typ]["default"] == "terminal", path, "unexpected protocol default")
                args.append(f"    val {prop}: AgentProtocol = AgentProtocol.TERMINAL,")
                read.append(f'                {prop} = o["{key}"]?.let({codec}.read) ?: AgentProtocol.TERMINAL,')
                write.append(f'                put("{key}", {codec}.write(v.{prop}))')
            elif key in node["required"]:
                args.append(f"    val {prop}: {typ},")
                read.append(f'                {prop} = {codec}.read(o.getValue("{key}")),')
                write.append(f'                put("{key}", {codec}.write(v.{prop}))')
            else:
                args.append(f"    val {prop}: Field<{typ}> = Field.Missing,")
                read.append(f'                {prop} = {codec}.optional(o, "{key}"),')
                write.append(f'                optional("{key}", v.{prop}, {codec})')
        decl = f"data class {name}(\n" + "\n".join(args) + "\n)" if props else f"data object {name}"
        if name in self.parents:
            decl += " : " + self.parents[name]
        # API.org permits new result fields even on closed producer records.
        if name in self.requests and not node["additionalProperties"]:
            keys = ", ".join(map(quote, props))
            guard = f"require(setOf<String>({keys}).containsAll(o.keys))"
        else:
            guard = ""
        if "allOf" in node:
            check(node.get("x-generator-omit") == ["allOf"] or name == "PermissionRecord",
                  path + "/allOf", "unsupported refinement")
            if name == "PermissionRecord":
                guard += self.payload_checks(node, path)
        constructor = name + ("(\n" + "\n".join(read) + "\n            )" if props else "")
        self.emit(name, decl, f'''WireCodec("{name}", {{ e ->
            val o = e.jsonObject
            {guard}
            {constructor}
        }}, {{ v ->
            buildJsonObject {{
{chr(10).join(write)}
            }}
        }})''')

    def payload_checks(self, node, path):
        cases = []
        for rule in node["allOf"]:
            kind = rule["if"]["properties"]["kind"]["const"]
            (key, schema), = rule["then"]["properties"].items()
            variants = [self.reference(v, path)[1] for v in schema.get("anyOf", [schema]) if "$ref" in v]
            check(variants, path, "unsupported payload")
            # These display-only previews are decoded per record by sync. A malformed
            # preview must not prevent the rest of the snapshot from being installed.
            if key == "preview" and kind in ("port", "host-command"):
                continue
            expr = variants[0] + ".read(payload)"
            if len(variants) == 2:
                expr = f'if ("error" in payload.jsonObject) {variants[1]}.read(payload) else {expr}'
            if key == "preview":
                expr = f"if (payload != JsonNull) {expr}"
            cases.append(f"                {quote(kind)} -> {expr}")
        return f'val payload = o.getValue("{key}")\n            when (textValue.read(o.getValue("kind"))) {{\n' + "\n".join(cases) + "\n            }"

    def definition(self, name):
        node = self.definitions[name]
        path = "common.json#/definitions/" + name
        if name in SELECTORS:
            cases = SELECTORS[name]
            variants = node.get("oneOf", node.get("anyOf", []))
            names = {self.reference(v.get("allOf", [v])[0], path)[0] for v in variants}
            check(names == {k for k, _ in cases}, path, "unexpected union alternatives")
            read = [f"                {test} -> Codecs.{child}Codec.read(e)" for child, test in cases]
            if cases[-1][1] != "else":
                read.append('                else -> error("unknown status")')
            write = [f"                is {child} -> Codecs.{child}Codec.write(v)" for child, _ in cases]
            self.emit(name, f"sealed interface {name}", f'''WireCodec("{name}", {{ e ->
            val o = e.jsonObject
            when {{
{chr(10).join(read)}
            }}
        }}, {{ v ->
            when (v) {{
{chr(10).join(write)}
            }}
        }})''')
        elif "properties" in node:
            self.record(name, node, path)
        else:
            if "allOf" in node:
                check(len(node["allOf"]) == 1, path, "unsupported allOf")
                node = node["allOf"][0]
            typ, codec = self.shape(node, path, name)
            if typ != name:
                self.emit(name, f"typealias {name} = {typ}", codec)

    def expand_rule(self, node, path, seen=()):
        if isinstance(node, list):
            return [self.expand_rule(item, path, seen) for item in node]
        if not isinstance(node, dict):
            return node
        if "$ref" in node:
            ref = node["$ref"]
            check(ref not in seen and len(node) == 1, path, "unsupported constraint reference")
            return self.expand_rule(self.resolve(node, path), path, (*seen, ref))
        return {k: self.expand_rule(v, path, seen) for k, v in node.items()}

    def check_method(self, method, path, fields):
        for key in method:
            if key not in fields | METHOD_EXTENSIONS | SKIPPED_EXTENSIONS:
                raise ValueError(f"{path}/{key}: unsupported method extension")
        rule = REQUEST_RULES.get(method["name"])
        location = path + "/x-request-constraints"
        if rule is None:
            check("x-request-constraints" not in method, location, "unreviewed constraint")
            return
        ref = f"common.json#/x-request-constraints/{rule}"
        check(method.get("x-request-constraints") == {"$ref": ref}, location, f"expected {ref}")
        schema = self.resolve(method["x-request-constraints"], location)
        digest = hashlib.sha256(json.dumps(self.expand_rule(schema, ref), sort_keys=True).encode()).hexdigest()
        check(digest == RULE_DIGESTS[rule], ref, "request constraint changed, review runtime policy")

    def generate(self):
        methods, notifications, errors = [], [], {}
        for group in ("methods", "x-notifications"):
            for i, item in enumerate(self.host[group]):
                path = f"host.openrpc.json#/{group}/{i}"
                m = self.resolve(item, path)
                if "$ref" in item:
                    check(len(item) == 1, path, "unsupported method reference sibling")
                    path = item["$ref"]
                self.check_method(m, path, METHOD_FIELDS if group == "methods" else NOTIFICATION_FIELDS)
                name, wire = m["x-rust-name"], quote(m["name"])
                param_type, params = self.reference(m.get("x-params-schema", {}), path + "/x-params-schema")
                if group == "methods" or m["direction"] == "client-to-server":
                    self.requests.add(param_type)
                if group == "methods":
                    result = self.resolve(m["result"], path + "/result")
                    _, codec = self.reference(result["schema"], path + "/result/schema")
                    methods.append(f"    val {name} = Method({wire}, {params}, {codec})")
                    for err in m.get("errors", []):
                        errors[err["$ref"].split("/")[-1]] = self.resolve(err, path)["code"]
                else:
                    notifications.append(f"    val {name} = Notification({wire}, {params})")
        common = {-32700: "ParseError", -32600: "InvalidRequest", -32601: "MethodNotFound",
                  -32602: "InvalidParameters", -32001: "NotInitialized", -32010: "ResourceLimit"}
        for code in self.host["x-common-errors"]:
            errors[common[code]] = code
        done = set()
        while self.pending - done:
            for name in sorted(self.pending - done):
                try:
                    self.definition(name)
                except (KeyError, TypeError, IndexError) as e:
                    raise ValueError(f"common.json#/definitions/{name}: {e}") from e
                done.add(name)
        blocks = ["// Generated by build-logic/generate_rpc.py",
                  "package io.github.hansffu.goblins.protocol", "import kotlinx.serialization.json.*",
                  *self.types]
        for name, lines in [("Codecs", self.codecs), ("Host", methods), ("Notifications", notifications),
                            ("Errors", [f"    const val {k} = {v}" for k, v in sorted(errors.items())])]:
            blocks.append("object " + name + " {\n" + "\n".join(lines) + "\n}")
        return "\n\n".join(blocks) + "\n"


if __name__ == "__main__":
    output = Path(sys.argv[2])
    source = Generator(Path(sys.argv[1])).generate()
    output.mkdir(parents=True, exist_ok=True)
    (output / "Host.kt").write_text(source, encoding="utf8")
