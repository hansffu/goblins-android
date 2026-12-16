"""Contract tests run against the checked-in inputs without network access."""
from pathlib import Path
import unittest

from generate_rpc import Generator


class GeneratorTests(unittest.TestCase):
    def setUp(self):
        self.directory = Path(__file__).resolve().parents[1] / "protocol/schema"
        self.generator = Generator(self.directory)

    def test_deterministic_host_surface(self):
        source = self.generator.generate()
        self.assertEqual(source, Generator(self.directory).generate())
        self.assertEqual(source.count(" = Method("), 55)
        self.assertEqual(source.count(" = Notification("), 2)
        self.assertIn('Method("initialize", Codecs.InitializeParamsCodec, Codecs.InitializeResultCodec)', source)
        self.assertIn('Notification("state.changed", Codecs.StateChangedParamsCodec)', source)
        self.assertIn("typealias StateChangedParams = StateSubscribeResult", source)

    def test_unsupported_schema_reports_location(self):
        self.generator.definitions["InitializeParams"]["properties"]["api"] = {"oneOf": []}
        with self.assertRaisesRegex(ValueError, "common.json#/definitions/InitializeParams/properties/api"):
            self.generator.generate()

    def test_unknown_method_extensions_report_source(self):
        for method, location in [
            (self.generator.host["methods"][1], "host.openrpc.json#/methods/1"),
            (self.generator.common["x-methods"]["Initialize"], "common.json#/x-methods/Initialize"),
        ]:
            method["x-new-policy"] = True
            with self.assertRaisesRegex(ValueError, location + "/x-new-policy"):
                self.generator.generate()
            del method["x-new-policy"]

    def test_request_constraints_must_match_reviewed_binding(self):
        for name in ["messages.send", "terminals.wait"]:
            generator = Generator(self.directory)
            methods = generator.host["methods"]
            index = next(i for i, m in enumerate(methods) if m.get("name") == name)
            methods[index]["x-request-constraints"] = {"$ref": "common.json#/x-request-constraints/HostTerminalSendParams"}
            with self.assertRaisesRegex(ValueError, f"host.openrpc.json#/methods/{index}/x-request-constraints"):
                generator.generate()

    def test_changed_constraint_target_requires_review(self):
        for rule in ["HostSend", "CommunicationsListParams", "RaidInviteParams"]:
            generator = Generator(self.directory)
            generator.common["x-request-constraints"][rule]["new"] = True
            with self.assertRaisesRegex(ValueError, f"common.json#/x-request-constraints/{rule}"):
                generator.generate()

    def test_external_ref_reports_location(self):
        self.generator.host["methods"][0]["$ref"] = "https://example.invalid/schema#/Initialize"
        with self.assertRaisesRegex(ValueError, "host.openrpc.json#/methods/0"):
            self.generator.generate()


if __name__ == "__main__":
    unittest.main()
