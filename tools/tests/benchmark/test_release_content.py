# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""读取材质包和展示世界发行包随附的说明文字。"""

import unittest
from pathlib import Path

from rtx_tools.benchmark import util

CONTENT = util.PROJECT_DIR / "packaging" / "content"
MATERIALS_README = CONTENT / "materials" / "README.txt"
WORLD_README = CONTENT / "world" / "README.txt"
LICENSE = CONTENT / "LICENSE-CC-BY-4.0.txt"

NOT_OFFICIAL_NOTICE = "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."
LICENSE_SCOPE_NOTICE = (
    "The CC BY 4.0 license applies to the original world/resource-pack content NVIDIA is authorized to license. "
    "NVIDIA grants no rights to Minecraft software, assets, or trademarks owned by Mojang or Microsoft. "
    "Use of Minecraft remains subject to its applicable terms."
)


def _flattened(path: Path) -> str:
    """将连续空白和换行统一为单个空格，以便核对不依赖排版的正文。"""
    return " ".join(path.read_text(encoding="utf-8").split())


class ReleaseContentTests(unittest.TestCase):
    def test_each_readme_carries_both_notices_verbatim(self):
        for readme in (MATERIALS_README, WORLD_README):
            with self.subTest(readme=readme.parent.name):
                text = _flattened(readme)
                self.assertIn(NOT_OFFICIAL_NOTICE, text)
                self.assertIn(LICENSE_SCOPE_NOTICE, text)

    def test_the_materials_readme_does_not_promise_the_pdf_guides(self):
        # 发行包只包含资源包本体，美术团队的 PDF 指南另行分发。
        self.assertNotIn("PDF", MATERIALS_README.read_text(encoding="utf-8"))

    def test_the_readmes_carry_the_version_token(self):
        # Gradle 用配置中固定的版本替换占位符，生成文件中不得残留占位符。
        for readme in (MATERIALS_README, WORLD_README):
            with self.subTest(readme=readme.parent.name):
                first_line = readme.read_text(encoding="utf-8").splitlines()[0]
                self.assertIn("@VERSION@", first_line)

    def test_the_license_is_cc_by_4_0(self):
        self.assertTrue(LICENSE.read_text(encoding="utf-8").startswith("Attribution 4.0 International"))


if __name__ == "__main__":
    unittest.main()
