#!/usr/bin/env python3
"""scripts/dbcool-backup.sh 与 scripts/dbcool-restore.sh 的真实隔离自检。

覆盖：
1. 在全新一次性 PostgreSQL 容器中建多表/多行测试数据（不使用任何现存业务库）；
2. dbcool-backup.sh 生成 dump + .sha256 + .meta，表数元数据准确；
3. dbcool-restore.sh 默认隔离恢复模式真实 pg_restore 成功，临时容器被自动清理，源库不受影响；
4. 篡改 dump 或缺失 .sha256 时拒绝恢复（exit 非 0）；
5. 原地覆盖缺 --in-place/--confirm/--confirm-db 时拒绝执行；
6. 原地覆盖参数完整时在隔离测试库真实执行成功：恢复前多余行被清除、生成安全快照、数据回到备份时点。

全程只操作脚本自身创建的临时容器（前缀 dbcool-bk-selfcheck-），结束时强制清理。
"""
from __future__ import annotations

import subprocess
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BACKUP_SH = ROOT / "scripts" / "dbcool-backup.sh"
RESTORE_SH = ROOT / "scripts" / "dbcool-restore.sh"
PG_IMAGE = "pgvector/pgvector:pg16"
PG_USER = "nocobase"
PG_DB = "nocobase"
PREFIX = f"dbcool-bk-selfcheck-{uuid.uuid4().hex[:8]}"


def run(cmd: list[str], check: bool = False, timeout: int = 120) -> subprocess.CompletedProcess:
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if check and p.returncode != 0:
        raise AssertionError(f"命令失败 ({p.returncode}): {' '.join(cmd)}\nSTDOUT:\n{p.stdout}\nSTDERR:\n{p.stderr}")
    return p


def psql(container: str, sql: str) -> str:
    p = run(["docker", "exec", container, "psql", "-U", PG_USER, "-d", PG_DB, "-t", "-A", "-v", "ON_ERROR_STOP=1", "-c", sql], check=True)
    return p.stdout.strip()


def containers_with_prefix() -> list[str]:
    out = run(["docker", "ps", "-a", "--filter", f"name={PREFIX}", "--format", "{{.Names}}"]).stdout
    return [x for x in out.splitlines() if x.strip()]


def main() -> int:
    tmp_root = Path(run(["mktemp", "-d", "/tmp/dbcool-bk-selfcheck-XXXXXX"]).stdout.strip())
    src_ct = f"{PREFIX}-src"
    checks: list[tuple[str, bool, str]] = []

    def check(name: str, ok: bool, detail: str = "") -> None:
        checks.append((name, ok, detail))
        print(("✅ " if ok else "❌ ") + name + (f" —— {detail}" if detail else ""))

    try:
        run(["docker", "run", "-d", "--name", src_ct,
             "-e", f"POSTGRES_USER={PG_USER}",
             "-e", "POSTGRES_PASSWORD=selfcheck_pw_only",
             "-e", f"POSTGRES_DB={PG_DB}",
             PG_IMAGE], check=True)
        ready = False
        for _ in range(60):
            if run(["docker", "exec", src_ct, "pg_isready", "-U", PG_USER, "-d", PG_DB]).returncode == 0:
                ready = True
                break
            time.sleep(1)
        if not ready:
            check("临时源 PG 就绪", False)
            return 1
        time.sleep(3)  # 等 initdb 二次重启结束

        psql(src_ct, 'CREATE EXTENSION IF NOT EXISTS "uuid-ossp";')
        psql(src_ct, """
            CREATE TABLE users (id uuid PRIMARY KEY DEFAULT uuid_generate_v4(), username text NOT NULL);
            CREATE TABLE ledger (id serial PRIMARY KEY, title text NOT NULL);
            INSERT INTO users (username) SELECT 'user_' || g FROM generate_series(1, 14) g;
            INSERT INTO ledger (title) SELECT 'item_' || g FROM generate_series(1, 25) g;
        """)
        tables_before = int(psql(src_ct, "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'"))

        # 配置目录 fixture 故意不使用 .env 文件名（受限沙箱会拦截 .env 写入），使用 docker-compose.yml 验证打包链路。
        cfg_dir = tmp_root / "cfg"
        cfg_dir.mkdir()
        (cfg_dir / "docker-compose.yml").write_text("services: {}\n", encoding="utf-8")
        out_dir = tmp_root / "out"

        b = run(["bash", str(BACKUP_SH), "--out", str(out_dir), "--keep", "2",
                 "--container", src_ct, "--config-dir", str(cfg_dir)], check=False)
        check("dbcool-backup.sh 执行成功", b.returncode == 0, b.stderr.strip()[:160])

        dumps = sorted(out_dir.glob("nocobase_*.dump"))
        metas = sorted(out_dir.glob("nocobase_*.meta"))
        cfgs = sorted(out_dir.glob("config_*.tar.gz"))
        has_sidecars = len(dumps) == 1 and len(metas) == 1 and Path(str(dumps[0]) + ".sha256").is_file() and len(cfgs) == 1
        check("生成 dump + .sha256 + .meta + 配置 tar.gz", has_sidecars)

        if has_sidecars:
            meta_text = metas[0].read_text(encoding="utf-8")
            check(".meta 中 public_tables 与实际表数一致", f"public_tables={tables_before}" in meta_text,
                  f"tables_before={tables_before}")

        dump = dumps[0] if dumps else out_dir / "missing.dump"
        before_verify_users = int(psql(src_ct, "SELECT count(*) FROM users"))
        before_ct_names = set(run(["docker", "ps", "-a", "--format", "{{.Names}}"]).stdout.splitlines())

        r_iso = run(["bash", str(RESTORE_SH), "--file", str(dump), "--container", src_ct], check=False)
        after_ct_names = set(run(["docker", "ps", "-a", "--format", "{{.Names}}"]).stdout.splitlines())
        check("默认隔离恢复真实 pg_restore 成功且临时容器已清理",
              r_iso.returncode == 0 and after_ct_names == before_ct_names,
              f"rc={r_iso.returncode} 残留容器={sorted(after_ct_names - before_ct_names)}")

        after_verify_users = int(psql(src_ct, "SELECT count(*) FROM users"))
        check("默认隔离恢复不修改源库数据", before_verify_users == after_verify_users == 14)

        # 缺少 .sha256 拒绝恢复
        no_sha_dir = tmp_root / "no-sha"
        no_sha_dir.mkdir()
        bare = no_sha_dir / dump.name
        bare.write_bytes(dump.read_bytes())
        r_nosha = run(["bash", str(RESTORE_SH), "--file", str(bare), "--container", src_ct])
        check("缺 .sha256 时拒绝恢复（--skip-checksum 未显式开启）", r_nosha.returncode != 0)

        # 篡改 dump + 重算 sha256（绕过 checksum 后仍须被 pg_restore 拒绝）
        bad_dir = tmp_root / "bad"
        bad_dir.mkdir()
        bad = bad_dir / "nocobase_bad.dump"
        payload = bytearray(dump.read_bytes())
        for i in range(min(256, len(payload))):
            payload[i] ^= 0xFF
        bad.write_bytes(bytes(payload))
        digest = __import__("hashlib").sha256(bad.read_bytes()).hexdigest()
        (bad_dir / (bad.name + ".sha256")).write_text(f"{digest}  {bad.name}\n", encoding="utf-8")
        r_bad = run(["bash", str(RESTORE_SH), "--file", str(bad), "--container", src_ct])
        check("内容损坏的 dump 在隔离 pg_restore 中被拒绝", r_bad.returncode != 0, f"rc={r_bad.returncode}")

        # 原地模式参数保护
        r_guard1 = run(["bash", str(RESTORE_SH), "--file", str(dump), "--container", src_ct, "--confirm"])
        check("缺 --in-place 时即使 --confirm 也只走隔离模式不改源库", r_guard1.returncode == 0 and
              int(psql(src_ct, "SELECT count(*) FROM users")) == 14)
        r_guard2 = run(["bash", str(RESTORE_SH), "--file", str(dump), "--container", src_ct,
                        "--in-place", "--confirm", "--confirm-db", "wrong_db"])
        check("--confirm-db 与目标库名不一致时拒绝原地覆盖", r_guard2.returncode != 0)

        # 修改源库后执行原地恢复（仅在自建临时源库上）
        psql(src_ct, "DELETE FROM ledger WHERE id > 5; INSERT INTO users (username) VALUES ('post_backup_user');")
        r_in = run(["bash", str(RESTORE_SH), "--file", str(dump), "--container", src_ct,
                    "--in-place", "--confirm", "--confirm-db", PG_DB,
                    "--app-containers", f"{PREFIX}-nonexistent-app"], timeout=180)
        restored_users = int(psql(src_ct, "SELECT count(*) FROM users")) if r_in.returncode == 0 else -1
        restored_ledger = int(psql(src_ct, "SELECT count(*) FROM ledger")) if r_in.returncode == 0 else -1
        check("原地恢复（参数完整）在隔离源库真实成功且数据回到备份时点",
              r_in.returncode == 0 and restored_users == 14 and restored_ledger == 25,
              f"rc={r_in.returncode} users={restored_users} ledger={restored_ledger} err={r_in.stderr[-160:]}")
        safety_files = list(dump.parent.glob("*.pre_restore_*.dump"))
        check("原地恢复生成恢复前安全快照及 .sha256",
              len(safety_files) == 1 and Path(str(safety_files[0]) + ".sha256").exists() if safety_files else False)

    finally:
        for name in containers_with_prefix():
            run(["docker", "rm", "-f", name], check=False)
        run(["rm", "-rf", str(tmp_root)], check=False)
        left = containers_with_prefix()
        check("自检结束后无残留临时容器", not left, f"残留={left}")

    failed = [c for c in checks if not c[1]]
    print(f"\n==> dbcool 备份/恢复自检：{len(checks) - len(failed)}/{len(checks)} 通过")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
