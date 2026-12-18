# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""检查 Apache 2.0 发行合规要求，包括版权主体、源文件声明及随包分发的许可证。"""

import re
import subprocess
import unittest
from pathlib import Path

from rtx_tools.benchmark import util

REPO_ROOT = util.PROJECT_DIR
WRAPPER_ROOT = REPO_ROOT / "rtxremix-java"

SPDX_LICENSE_LINE = "SPDX-License-Identifier: Apache-2.0"

# 发行合规要求版权主体和末尾标点完全一致。
NVIDIA_ENTITY = "NVIDIA CORPORATION & AFFILIATES. All rights reserved."

# 根许可证中 Apache 正文上方必须保留此版权行。
LICENSE_FIRST_LINE = f"Copyright (c) 2024-2026 {NVIDIA_ENTITY}"

# 这些后缀的源文件需要声明许可信息，包括访问扩展文件。
HEADERED_SUFFIXES = frozenset(
    {
        ".java",
        ".cpp",
        ".h",
        ".gradle",
        ".py",
        ".ps1",
        ".psd1",
        ".bat",
        ".cmd",
        ".accesswidener",
        ".comp",
        ".fsh",
        ".vsh",
        ".glsl",
    }
)

# Gradle 包装器和 Packman 目录使用各自的上游许可声明。
EXCLUDED_PREFIXES = ("gradle/", "packman/")
EXCLUDED_PATHS = frozenset({"gradlew.bat", "rtxremix-java/native/include/remix_c.h"})

# 检测要求签署贡献者许可协议的语句，排除普通讨论。
CLA_REQUIREMENT_PHRASES = (
    "sign the contributor license agreement",
    "sign the contribution license agreement",
    "sign the nvidia contributor license agreement",
    "prompt you to sign",
    "cla bot",
    "cla-bot",
)

# 下文逐字引自 https://developercertificate.org/，请保留原文。
CANONICAL_DCO = """Developer Certificate of Origin
Version 1.1

Copyright (C) 2004, 2006 The Linux Foundation and its contributors.

Everyone is permitted to copy and distribute verbatim copies of this
license document, but changing it is not allowed.


Developer's Certificate of Origin 1.1

By making a contribution to this project, I certify that:

(a) The contribution was created in whole or in part by me and I
    have the right to submit it under the open source license
    indicated in the file; or

(b) The contribution is based upon previous work that, to the best
    of my knowledge, is covered under an appropriate open source
    license and I have the right under that license to submit that
    work with modifications, whether created in whole or in part
    by me, under the same open source license (unless I am
    permitted to submit under a different license), as indicated
    in the file; or

(c) The contribution was provided directly to me by some other
    person who certified (a), (b) or (c) and I have not modified
    it.

(d) I understand and agree that this project and the contribution
    are public and that a record of the contribution (including all
    personal information I submit with it, including my sign-off) is
    maintained indefinitely and may be redistributed consistent with
    this project or the open source license(s) involved."""


def tracked_files() -> list[str]:
    """从受版本控制的文件清单中提取相对于仓库根目录的路径。"""
    stdout = subprocess.run(
        ["git", "ls-files", "-z"],
        cwd=REPO_ROOT,
        capture_output=True,
        check=True,
    ).stdout.decode("utf-8", errors="replace")
    return [name for name in stdout.split("\0") if name]


def headered_sources() -> list[str]:
    """列出应包含 NVIDIA SPDX 声明的项目源文件。"""
    selected = []
    for name in tracked_files():
        if name.startswith(EXCLUDED_PREFIXES) or name in EXCLUDED_PATHS:
            continue
        if Path(name).suffix not in HEADERED_SUFFIXES:
            continue
        if not (REPO_ROOT / name).is_file():
            continue  # 跳过工作区中已删除的文件。
        selected.append(name)
    return selected


def read_text(path: Path) -> str:
    """统一文件换行符，使不同检出设置下的文本可直接比较。"""
    return path.read_text(encoding="utf-8", errors="replace").replace("\r\n", "\n")


class SourceHeaderTests(unittest.TestCase):
    def test_public_sources_carry_the_spdx_header(self):
        sources = headered_sources()

        missing = [name for name in sources if SPDX_LICENSE_LINE not in read_text(REPO_ROOT / name)]
        self.assertEqual([], missing, "sources without an SPDX header (new files usually arrive via rebase or merge)")

    def test_headers_use_the_required_nvidia_entity(self):
        # 发行合规工具要求精确匹配版权主体，包括标点。
        offenders = []
        for name in headered_sources():
            text = read_text(REPO_ROOT / name)
            if "SPDX-FileCopyrightText" in text and NVIDIA_ENTITY not in text:
                offenders.append(name)
        self.assertEqual([], offenders, f"SPDX headers must name '{NVIDIA_ENTITY}'")


class ScriptEncodingTests(unittest.TestCase):
    """添加许可头时保留 PowerShell 脚本的 UTF-8 字节顺序标记，确保旧版解析器能正确读取中文。"""

    def test_powershell_scripts_with_non_ascii_keep_a_utf8_bom(self):
        offenders = []
        for name in tracked_files():
            if not name.endswith(".ps1"):
                continue
            path = REPO_ROOT / name
            if not path.is_file():
                continue
            raw = path.read_bytes()
            has_bom = raw.startswith(b"\xef\xbb\xbf")
            try:
                non_ascii = not raw.decode("utf-8").isascii()
            except UnicodeDecodeError:
                non_ascii = True
            if non_ascii and not has_bom:
                offenders.append(name)
        self.assertEqual(
            [],
            offenders,
            "PowerShell 5.1 reads a BOM-less .ps1 as ANSI, so non-ASCII content fails to parse. "
            "Either restore the UTF-8 BOM or make the file pure ASCII.",
        )


class AccessWidenerHeaderTests(unittest.TestCase):
    """访问扩展文件的首行受格式约束，许可声明不能挤占格式标头的位置。"""

    PATH = Path("versions/1.21.1/fabric/src/main/resources/rtx-remix-renderer.accesswidener")

    def test_format_header_is_still_the_first_line(self):
        lines = read_text(REPO_ROOT / self.PATH).splitlines()
        self.assertRegex(
            lines[0],
            r"^accessWidener\s",
            "the accessWidener format header must remain line 1; Loom rejects anything above it",
        )

    def test_spdx_header_is_present_below_the_format_header(self):
        text = read_text(REPO_ROOT / self.PATH)
        self.assertIn(SPDX_LICENSE_LINE, text)
        self.assertLess(text.index("accessWidener"), text.index("SPDX-License-Identifier"))


class ContributionDocumentTests(unittest.TestCase):
    def contributing_files(self) -> list[Path]:
        return [REPO_ROOT / "CONTRIBUTING.md"]

    def test_dco_is_reproduced_verbatim(self):
        for path in self.contributing_files():
            with self.subTest(path=str(path)):
                self.assertTrue(path.is_file(), f"{path} is missing")
                self.assertIn(
                    CANONICAL_DCO,
                    read_text(path),
                    "the DCO block does not match developercertificate.org verbatim; "
                    "copy it from that URL, not from another repository",
                )

    def test_contribution_docs_do_not_require_a_cla(self):
        # Apache-2.0 项目沿用开发者原创声明，不应额外要求贡献者许可协议。
        for path in self.contributing_files() + [REPO_ROOT / "README.md", WRAPPER_ROOT / "README.md"]:
            with self.subTest(path=str(path)):
                text = read_text(path).lower()
                for phrase in CLA_REQUIREMENT_PHRASES:
                    self.assertNotIn(phrase, text, f"{path.name} appears to require a CLA; Apache-2.0 uses the DCO")

    def test_contribution_docs_require_dco_signoff(self):
        for path in self.contributing_files() + [REPO_ROOT / "README.md"]:
            with self.subTest(path=str(path)):
                text = read_text(path)
                self.assertIn("developercertificate.org", text)
                self.assertIn("git commit -s", text)


class LicenseFileTests(unittest.TestCase):
    def test_license_opens_with_the_nvidia_copyright_line(self):
        lines = read_text(REPO_ROOT / "LICENSE").splitlines()
        self.assertEqual(LICENSE_FIRST_LINE, lines[0])
        self.assertEqual("", lines[1], "a blank line must separate the copyright from the Apache banner")
        self.assertIn("Apache License", lines[2])

    @staticmethod
    def referenced_license_targets() -> set[str]:
        """从第三方声明中提取各许可证正文链接在仓库内的目标路径。"""
        text = read_text(REPO_ROOT / "THIRD_PARTY_NOTICES.md")
        return {
            line.split("(")[-1].rstrip(")")
            for line in text.splitlines()
            if "packaging/licenses/" in line and line.lstrip().startswith("- [")
        }

    def test_notices_reference_license_texts_that_exist(self):
        # 第三方声明中的许可证路径应指向实际打包的文件。
        referenced = self.referenced_license_targets()
        self.assertNotEqual(set(), referenced, "expected packaging/licenses references in the notices")

        missing = sorted(target for target in referenced if not (REPO_ROOT / target).exists())
        self.assertEqual([], missing, "THIRD_PARTY_NOTICES.md references license files that do not exist")

    def test_every_license_file_is_referenced_by_the_notices(self):
        # 反向检查每份许可证是否都在说明中列出，防止遗漏或遗留。
        referenced = self.referenced_license_targets()
        licenses_root = REPO_ROOT / "packaging" / "licenses"
        unreferenced: list[str] = []
        for path in sorted(licenses_root.rglob("*")):
            if not path.is_file():
                continue
            covering_directories = set()
            directory = path.parent
            while directory != licenses_root.parent:
                covering_directories.add(f"{directory.relative_to(REPO_ROOT).as_posix()}/")
                directory = directory.parent
            relative = path.relative_to(REPO_ROOT).as_posix()
            if relative not in referenced and not (covering_directories & referenced):
                unreferenced.append(relative)
        self.assertEqual(
            [], unreferenced, "license files under packaging/licenses/ that THIRD_PARTY_NOTICES.md does not reference"
        )

    def test_bundled_mixinextras_is_attributed(self):
        forge_build = read_text(REPO_ROOT / "versions/1.21.1/forge/integration.gradle")
        match = re.search(r"io\.github\.llamalad7:mixinextras-forge:([^'\"]+)", forge_build)
        if match is None:
            self.fail("expected the Forge module's bundled MixinExtras dependency")

        notices = read_text(REPO_ROOT / "THIRD_PARTY_NOTICES.md")
        self.assertIn(f"MixinExtras {match.group(1)}", notices)
        self.assertIn("packaging/licenses/mixinextras/LICENSE.txt", notices)

        license_text = read_text(REPO_ROOT / "packaging/licenses/mixinextras/LICENSE.txt")
        self.assertIn("MIT License", license_text)
        self.assertIn("Copyright (c) 2022-present LlamaLad7", license_text)

    def test_declared_neoforge_runtime_dependency_is_in_notices(self):
        project_state = read_text(REPO_ROOT / "project-state.json")
        self.assertIn('"neoforge"', project_state)

        notices = read_text(REPO_ROOT / "THIRD_PARTY_NOTICES.md")
        self.assertIn("- NeoForge (NeoForged)", notices)
        self.assertIn("GNU Lesser General Public License, version 2.1 only", notices)


if __name__ == "__main__":
    unittest.main()
