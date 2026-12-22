import importlib.util
from pathlib import Path
import plistlib
import struct
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("packaging", Path(__file__).with_name("prepare-ios-embedded-frameworks.py"))
packaging = importlib.util.module_from_spec(spec)
spec.loader.exec_module(packaging)


class FrameworkPackagingTest(unittest.TestCase):
    def test_static_archive_and_universal_static_slice(self):
        archive = b"!<arch>\n" + b"fixture"
        fat = struct.pack(">II", 0xCAFEBABE, 1) + struct.pack(">IIIII", 0x100000C, 0, 28, len(archive), 0) + archive
        self.assertTrue(packaging.static_archive(archive))
        self.assertTrue(packaging.static_archive(fat))
        self.assertFalse(packaging.static_archive(b"\xcf\xfa\xed\xfe" + bytes(28)))

    def test_malformed_universal_binary_is_rejected(self):
        with self.assertRaises(ValueError):
            packaging.static_archive(struct.pack(">II", 0xCAFEBABE, 100))

    def bundle(self, path, name, binary):
        path.mkdir(parents=True)
        (path / "Info.plist").write_bytes(plistlib.dumps({"CFBundleExecutable": name}))
        (path / name).write_bytes(binary)
        return path

    def setup_bundles(self, root):
        app = self.bundle(root / "RoosterTV.app", "RoosterTV", b"executable")
        artifacts = root / "artifacts"
        artifacts.mkdir()
        wrapper = self.bundle(app / "Frameworks/Static.framework", "Static", b"Xcode injected stub")
        dynamic = self.bundle(app / "Frameworks/Runtime.framework", "Runtime", b"runtime dylib")
        xcframework = artifacts / "Static.xcframework"
        self.bundle(xcframework / "ios-arm64/Static.framework", "Static", b"!<arch>\nlinked code")
        (xcframework / "Info.plist").write_bytes(plistlib.dumps({"AvailableLibraries": [
            {"LibraryIdentifier": "ios-arm64", "LibraryPath": "Static.framework", "SupportedPlatform": "ios"}
        ]}))
        return app, artifacts, wrapper, dynamic

    def test_removes_static_source_wrapper_and_keeps_runtime_framework(self):
        with tempfile.TemporaryDirectory() as directory:
            app, artifacts, wrapper, dynamic = self.setup_bundles(Path(directory))
            packaging.prepare(app, artifacts, inspect=lambda _: {"Runtime.framework"})
            self.assertFalse(wrapper.exists())
            self.assertTrue(dynamic.exists())

    def test_finds_static_source_in_local_package_directory(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            app, local, wrapper, dynamic = self.setup_bundles(root)
            resolved = root / "SourcePackages/artifacts"
            resolved.mkdir(parents=True)
            packaging.prepare(app, resolved, local, inspect=lambda _: {"Runtime.framework"})
            self.assertFalse(wrapper.exists())
            self.assertTrue(dynamic.exists())

    def test_runtime_dependency_prevents_removal(self):
        with tempfile.TemporaryDirectory() as directory:
            app, artifacts, wrapper, _ = self.setup_bundles(Path(directory))
            with self.assertRaisesRegex(ValueError, "Runtime linkage"):
                packaging.prepare(app, artifacts, inspect=lambda _: {"Static.framework"})
            self.assertTrue(wrapper.exists())

    def test_resources_prevent_silent_removal(self):
        with tempfile.TemporaryDirectory() as directory:
            app, artifacts, wrapper, _ = self.setup_bundles(Path(directory))
            (wrapper / "PrivacyInfo.xcprivacy").write_text("required resource")
            with self.assertRaisesRegex(ValueError, "contains resources"):
                packaging.prepare(app, artifacts, inspect=lambda _: set())
            self.assertTrue(wrapper.exists())


if __name__ == "__main__":
    unittest.main()
