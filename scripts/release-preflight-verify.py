#!/usr/bin/env python3
"""发布前置静态校验（PR 阶段运行，不构建、不推镜像）。

目标：把 v2.1.6 发布过程中暴露过的问题前移到普通 PR：
- 版本元数据与 tag 约定不一致；
- digest-only 构建缺少镜像名导致 "tag is needed when pushing to registry"；
- workflow_dispatch 从 main 分发时误把 main 当作发布 tag；
- 多架构 manifest / OCI 标签校验缺失；
- CHANGELOG 缺版本条目导致 Release job 失败。

用法：python3 scripts/release-preflight-verify.py
退出码：0 = 全部通过；1 = 存在阻断项。
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FAILURES: list[str] = []
PASSES: list[str] = []


def check(name: str, ok: bool, detail: str = "") -> None:
    if ok:
        PASSES.append(name)
        print(f"  ✅ {name}")
    else:
        FAILURES.append(f"{name}{': ' + detail if detail else ''}")
        print(f"  ❌ {name}{': ' + detail if detail else ''}")


def read(rel: str) -> str:
    return (ROOT / rel).read_text(encoding="utf-8")


def load_yaml(rel: str) -> dict:
    try:
        import yaml
    except ImportError:  # pragma: no cover - CI 会显式安装 PyYAML
        raise SystemExit("缺少 PyYAML：请先执行 python -m pip install PyYAML")
    return yaml.safe_load(read(rel))


def main() -> int:
    version = read("VERSION").strip()
    print(f"发布预检：VERSION={version}")

    # 1) 版本号格式
    check(
        "VERSION 为 X.Y.Z",
        bool(re.fullmatch(r"\d+\.\d+\.\d+", version)),
        f"实际 {version!r}",
    )

    # 2) release.yml 结构
    workflow = load_yaml(".github/workflows/release.yml")
    triggers = workflow.get("on") or workflow.get(True) or {}
    tag_push = ((triggers.get("push") or {}).get("tags") or [])
    check("release 由 v*.*.* tag 触发", "v*.*.*" in tag_push, str(tag_push))

    dispatch = (triggers.get("workflow_dispatch") or {}).get("inputs") or {}
    tag_input = dispatch.get("tag") or {}
    check(
        "workflow_dispatch 提供必填 tag 输入",
        tag_input.get("required") is True,
        str(tag_input),
    )

    jobs = workflow.get("jobs") or {}
    build = jobs.get("build") or {}
    platforms = {
        entry.get("platform")
        for entry in ((build.get("strategy") or {}).get("matrix") or {}).get("include") or []
    }
    check(
        "build 覆盖 amd64 与 arm64",
        {"linux/amd64", "linux/arm64"} <= platforms,
        str(sorted(platforms)),
    )

    build_env_text = str(build)
    check("build 使用 digest-only 推送", 'PUSH_BY_DIGEST' in build_env_text and "'1'" in build_env_text)

    # 3) 发布 tag 解析必须统一，不能把 dispatch 的 ref（main）当版本
    workflow_text = read(".github/workflows/release.yml")
    check(
        "release.yml 不再直接使用 GITHUB_REF_NAME 作为版本",
        "GITHUB_REF_NAME" not in workflow_text,
        "dispatch 从 main 触发时会把 main 当版本",
    )
    for job_name in ("build", "manifest", "release"):
        job = jobs.get(job_name) or {}
        job_env = (job.get("env") or {})
        release_tag = str(job_env.get("RELEASE_TAG") or "")
        check(
            f"{job_name} 通过 RELEASE_TAG 解析发布版本",
            "github.event.inputs.tag" in release_tag and "github.ref_name" in release_tag,
            f"实际 {release_tag!r}",
        )

    manifest_text = str(jobs.get("manifest") or {})
    check(
        "manifest 校验双架构",
        "linux/amd64" in manifest_text and "linux/arm64" in manifest_text,
    )
    check(
        "manifest 校验 OCI revision/version 标签",
        "org.opencontainers.image.revision" in manifest_text
        and "org.opencontainers.image.version" in manifest_text,
    )

    release_text = str(jobs.get("release") or {})
    check(
        "Release 使用统一 tag 提取 CHANGELOG",
        "RELEASE_TAG" in release_text,
    )

    # 4) digest 构建参数形状（v2.1.6 的 "tag is needed" 回归）
    build_images = read("scripts/build-images.sh")
    digest_output = (
        "--output=type=image,name=${image%:*},push=true,"
        "push-by-digest=true,name-canonical=true"
    )
    check(
        "digest 输出显式携带镜像名与 push=true",
        digest_output in build_images,
        "缺少 name=${image%:*} 或 push=true",
    )
    digest_lines = [line for line in build_images.splitlines() if "push-by-digest=true" in line]
    check(
        "digest 输出行不混用裸 --push",
        bool(digest_lines)
        and all(re.search(r"--push(?![-=])", line) is None for line in digest_lines),
        "同一 buildx 调用同时给 --push 与 push-by-digest 会报 tag is needed",
    )

    # 5) CHANGELOG 可被 Release job 提取
    notes = subprocess.run(
        [sys.executable, "scripts/extract-changelog.py", "--version", f"v{version}"],
        cwd=ROOT,
        capture_output=True,
        text=True,
    )
    check(
        f"CHANGELOG 含 v{version} 条目",
        notes.returncode == 0 and bool(notes.stdout.strip()),
        (notes.stderr or notes.stdout).strip()[:200],
    )

    # 6) 应用 revision 固定文件格式
    revision_file = ROOT / ".release-app-revision"
    if revision_file.exists():
        revision = revision_file.read_text(encoding="utf-8").strip()
        check(
            ".release-app-revision 为 40 位 commit",
            bool(re.fullmatch(r"[0-9a-f]{40}", revision)),
            revision,
        )

    print(f"\n结果：{len(PASSES)} 通过，{len(FAILURES)} 失败")
    if FAILURES:
        print("阻断项：")
        for item in FAILURES:
            print(f"  - {item}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
