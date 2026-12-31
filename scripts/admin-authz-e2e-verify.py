#!/usr/bin/env python3
"""
PHASE95 R3: Admin Authorization E2E Validation

Validates that @PreAuthorize annotations are actually being enforced.
For each protected endpoint:
  - Admin token → expect 200/201 (success or expected server-side error)
  - No token    → expect 401
  - User token  → expect 403 (MUST differ from admin → proves interception)

Must fail fast (exit 1) if user account cannot be created or logged in —
no None fallback that silently counts as PASS.

Usage: python3 scripts/admin-authz-e2e-verify.py
"""
import json
import os
import sys
import urllib.request
import urllib.error
import time

BASE = os.environ.get("BASE_URL", "http://localhost:8080").rstrip("/")
TIMEOUT = 10


def login(username, password):
    data = json.dumps({"username": username, "password": password}).encode()
    req = urllib.request.Request(
        f"{BASE}/api/auth/login", data=data,
        headers={"Content-Type": "application/json"}, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
            body = json.loads(resp.read())
            return body.get("data", {}).get("access_token"), \
                   body.get("data", {}).get("user", {}).get("roles", [])
    except urllib.error.HTTPError as e:
        return None, []


def http(method, path, token=None, data=None):
    url = f"{BASE}{path}"
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers, method=method)
    if data is not None:
        req.data = json.dumps(data).encode()
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
            resp.read()
            return resp.status
    except urllib.error.HTTPError as e:
        e.read()
        return e.code
    except Exception:
        return -1


def fetch_json(path, token=None):
    """Return parsed JSON body; raises on error."""
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(f"{BASE}{path}", headers=headers)
    with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
        return json.loads(resp.read())


def get_user_id(admin_token, username):
    """Look up the UUID for a given username from the user list."""
    data = fetch_json("/api/admin/users", admin_token)
    for u in data.get("data", []):
        if u.get("username") == username:
            return u.get("id")
    return None


def main():
    print("=" * 70)
    print("PHASE95 R3: Admin Authorization E2E Validation")
    print(f"Base: {BASE}")
    print("=" * 70)

    # 清理登录限流 key，避免与其他脚本互扰（PHASE109）。
    # CI 可能通过 IPv6 localhost（0:0:0:0:0:0:0:1）访问，不能只删两个 IPv4 key，
    # 否则前序脚本耗尽 5 次额度后，本脚本创建的新用户会登录 429。
    import subprocess as _sp
    try:
        scan = _sp.run(["docker", "compose", "exec", "-T", "redis", "redis-cli",
                        "--scan", "--pattern", "ratelimit:ip:*:/api/auth/login"],
                       check=False, capture_output=True, text=True)
        for key in scan.stdout.splitlines():
            key = key.strip()
            if key:
                _sp.run(["docker", "compose", "exec", "-T", "redis", "redis-cli", "DEL", key],
                        check=False, capture_output=True)
    except Exception:
        pass

    # Login as admin
    admin_token, admin_roles = login("admin", os.environ.get("CI_ADMIN_PASSWORD") or "admin123")
    if not admin_token:
        print("FATAL: admin login failed")
        sys.exit(1)
    print(f"Admin roles: {admin_roles}")

    # Create a non-admin user for testing
    ts = int(time.time()) % 10000
    test_username = f"test_authz_{ts}"
    test_password = "testpass123"
    create_data = {
        "username": test_username,
        "password": test_password,
        "displayName": "Test Authz User"
    }
    create_status = http("POST", "/api/admin/users", admin_token, create_data)
    if create_status not in (200, 201):
        print(f"FATAL: Could not create test user (status={create_status})")
        print("Cannot verify 403 responses without a regular user")
        sys.exit(1)

    # Fetch the real user ID so we can use it in subsequent calls
    user_uuid = get_user_id(admin_token, test_username)
    if not user_uuid:
        print("FATAL: Could not find test user after creation")
        sys.exit(1)
    print(f"Test user UUID: {user_uuid}")

    user_token, user_roles = login(test_username, test_password)
    if not user_token:
        print(f"\nFATAL: Failed to login as new user '{test_username}'")
        sys.exit(1)
    # 新建用户默认 must_change_password=true：完成一次真实首登改密，确保后续验证的是 @PreAuthorize 403，
    # 而不是 JwtAuthFilter 的 4031（且改密后旧 token 立即失效，必须重新登录获取新 token）。
    after_pw = test_password + "Aa9"
    cp_status = http("POST", "/api/auth/password", user_token,
                     {"oldPassword": test_password, "newPassword": after_pw})
    if cp_status != 200:
        print(f"\nFATAL: New user first-login password change failed (status={cp_status})")
        sys.exit(1)
    test_password = after_pw
    user_token, user_roles = login(test_username, test_password)
    if not user_token:
        print(f"\nFATAL: Failed to re-login as '{test_username}' after password change")
        sys.exit(1)
    print(f"Test user roles: {user_roles}")

    # Cleanup function (called at exit)
    import atexit
    def cleanup():
        try:
            http("DELETE", f"/api/admin/users/{user_uuid}", admin_token)
        except Exception:
            pass
    atexit.register(cleanup)

    # (method, path_template, label, valid_admin_status, valid_user_status, request_body_or_None)
    #   - path_template may contain {userId} placeholder — will be filled below.
    #   - valid_admin_status: acceptable admin response (200/201/400/404 — 400/404 means
    #     the endpoint itself is valid but input is bad/missing)
    #   - valid_user_status: MUST be [403] — no exceptions; proves @PreAuthorize blocked it
    #   - request_body_or_None: POST/PATCH/PUT body to send (or None for no-body GET/DELETE)
    #
    # The requirement: admin and user status codes MUST differ. Same code = unproven.

    TESTS = [
        # UserAdminController — uses real test user UUID
        ("GET",    "/api/admin/users",                              "list users",
         [200, 404, 405], [403], None),
        ("GET",    "/api/admin/users/00000000-0000-0000-0000-000000000001",  "get user by id (nonexistent)",
         [200, 404],      [403], None),
        ("PATCH",  "/api/admin/users/{userId}",                    "update user",
         [200],           [403], {"displayName": "authz-test"}),
        ("DELETE", "/api/admin/users/deadbeef-dead-beef-dead-deadbeef0000", "delete user (nonexistent)",
         [200, 404, 400], [403], None),
        # assign role — valid role ID (we find an existing role from the DB)
        ("POST",   "/api/admin/users/{userId}/roles/{roleId}",     "assign role (valid role)",
         [200, 404],      [403], None),  # roleId injected below; admin succeeds, user blocked
        # assign role — invalid/fake role ID → admin should get 400 (or 404), NOT 500
        ("POST",   "/api/admin/users/{userId}/roles/00000000-0000-0000-0000-000000000099",
         "assign role (invalid role)",
         [400, 404],      [403], None),
        # JwtKeyRotationController
        ("GET",    "/api/admin/jwt-keys",                           "jwt keys snapshot",
         [200],           [403], None),
        # 2.1.5 默认禁用进程内轮换：admin=409；本地显式开启时仍可为 200/429。
        ("POST",   "/api/admin/jwt-keys/rotate",                    "rotate jwt key",
         [200, 409, 429], [403], None),
        # TenantQuotaController — self-service quota is authenticated but not admin-only
        # Design: any authenticated user can check their own quota (user=200 is correct)
        # This endpoint uses @PreAuthorize("isAuthenticated()") — not ADMIN-specific.
        # The admin-level quota endpoint is /api/admin/tenants/{id}/quota (hasRole('ADMIN')).
        ("GET",    "/api/tenant/quota",                             "get my quota (self-service)",
         [200],           [200], None),  # Authenticated self-service — same status for admin/user is by design
        # AuditController
        ("GET",    "/api/audit/logs?limit=5",                       "audit logs",
         [200],           [403], None),
        # UserDataComplianceController
        ("GET",    "/api/admin/users/00000000-0000-0000-0000-000000000001/data-export",
         "compliance check",
         [200, 404],      [403], None),
        # UserTenantController
        ("GET",    "/api/admin/users/00000000-0000-0000-0000-000000000001/tenants",
         "user tenants",
         [200, 404],      [403], None),
        # TenantController
        ("GET",    "/api/admin/tenants",                            "list tenants",
         [200],           [403], None),
        ("GET",    "/api/admin/tenants/00000000-0000-0000-0000-000000000001",
         "get tenant by id",
         [200, 404],      [403], None),
        # AutomationRuleController — valid body required
        ("GET",    "/api/automation",                               "list automation rules",
         [200],           [403], None),
        ("POST",   "/api/automation",                               "create automation rule",
         [201],           [403], {
             "name": "authz-test-rule",
             "description": "test",
             "collectionName": "users",
             "triggerType": "manual",
             "triggerConfig": {},
             "conditions": [],
             "actions": []
         }),
        # NotificationChannelController
        ("GET",    "/api/admin/notification-channels",              "list notification channels",
         [200],           [403], None),
    ]
    # 管理员重置密码会更新 password_changed_at 并使该用户所有旧 token 立即失效
    # （PasswordSecurityService.checkSession 校验 iat >= password_changed_at）。
    # 因此必须在所有使用 user_token 的测试之后单独执行，且先测 user（期望 403）再测 admin（期望 200），
    # 否则 admin 先执行会使随后的 user 请求返回 401（token 已吊销）而非 403（无权限）。
    RESET_SPEC = (
        "POST", f"/api/admin/users/{user_uuid}/password", "reset user password",
        [200], [403], {"password": "NewPass2026xyz"},
    )

    # Inject the real test user UUID into templates that need it
    enriched_tests = []
    for item in TESTS:
        if len(item) == 6:
            method, path_tpl, label, valid_admin, valid_user, body = item
            # find a valid role ID from the DB for assign-role test
            if "assign role" in label and "{roleId}" in path_tpl:
                # list roles first to find an existing one
                try:
                    role_data = fetch_json("/api/admin/roles", admin_token)
                    roles = role_data.get("data", [])
                    if roles:
                        test_role_id = roles[0]["id"]
                    else:
                        test_role_id = "00000000-0000-0000-0000-000000000002"
                except Exception:
                    test_role_id = "00000000-0000-0000-0000-000000000002"
                path = path_tpl.format(userId=user_uuid, roleId=test_role_id)
            else:
                path = path_tpl.format(userId=user_uuid)
            enriched_tests.append((method, path, label, valid_admin, valid_user, body))
        else:
            enriched_tests.append(item)
    TESTS = enriched_tests

    results = []
    for method, path, label, valid_admin, valid_user, body in TESTS:
        print(f"\n  {label} [{method} {path}]")

        # No token → expect 401
        no_auth_status = http(method, path, None)
        no_auth_ok = no_auth_status == 401
        print(f"    {'✅' if no_auth_ok else '❌'} no-auth → {no_auth_status} (want 401)")

        # Admin token
        admin_status = http(method, path, admin_token, body)
        admin_ok = admin_status in valid_admin
        print(f"    {'✅' if admin_ok else '❌'} admin   → {admin_status} (want one of {valid_admin})")

        # User token
        # For self-service endpoints (e.g. /api/tenant/quota) where valid_user == [200],
        # admin and user are BOTH expected to get 200 — that is correct by design
        # (any authenticated user can check their own quota).  In that case we simply
        # require user_status to be in valid_user and do NOT flag "same as admin".
        user_status = http(method, path, user_token, body)
        user_ok = user_status in valid_user
        same_as_admin = (user_status == admin_status)
        # Only flag as "same as admin" when valid_user does NOT include the observed status
        # (i.e. the user should have been rejected but wasn't)
        flagged = same_as_admin and (user_status not in valid_user)
        diff_mark = " ⚠️  SAME as admin (unproven)" if flagged else ""
        expected_desc = "403" if 403 in valid_user else f"one of {valid_user}"
        print(f"    {'✅' if user_ok else '❌'} user    → {user_status} (want {expected_desc}){diff_mark}")

        passed = no_auth_ok and admin_ok and user_ok
        results.append((label, passed,
            f"no-auth={no_auth_status} admin={admin_status} user={user_status}"
            + ("  ← SAME (unproven)" if flagged else "")))

    # 末尾单独执行密码重置：no-auth → user（未改密，期望 403）→ admin（重置成功 200）→ 旧 token 401 失效
    method, path, label, valid_admin, valid_user, body = RESET_SPEC
    print(f"\n  {label} [{method} {path}]")
    no_auth_status = http(method, path, None)
    no_auth_ok = no_auth_status == 401
    print(f"    {'✅' if no_auth_ok else '❌'} no-auth → {no_auth_status} (want 401)")
    user_status = http(method, path, user_token, body)
    user_ok = user_status in valid_user
    print(f"    {'✅' if user_ok else '❌'} user    → {user_status} (want one of {valid_user})")
    admin_status = http(method, path, admin_token, body)
    admin_ok = admin_status in valid_admin
    print(f"    {'✅' if admin_ok else '❌'} admin   → {admin_status} (want one of {valid_admin})")
    results.append((label, no_auth_ok and user_ok and admin_ok,
                    f"no-auth={no_auth_status} user={user_status} admin={admin_status}"))

    # 验证管理员重置密码后的真实会话撤销效果：该普通用户旧 token 调自助接口应变为 401，
    # 然后本人用新密码重新完成首登改密并恢复原密码。
    revoked_status = http("GET", "/api/tenant/quota", user_token)
    revoked_ok = revoked_status == 401
    print(f"    {'✅' if revoked_ok else '❌'} old user token after reset → {revoked_status} (want 401 revoked)")
    results.append(("old token revoked after password reset", revoked_ok,
                    f"after-reset old token status={revoked_status} (want 401)"))
    relogin_token, _ = login(test_username, "NewPass2026xyz")
    cp_ok = bool(relogin_token) and http("POST", "/api/auth/password", relogin_token,
                                        {"oldPassword": "NewPass2026xyz", "newPassword": test_password}) == 200
    results.append(("re-login and restore password after reset", bool(cp_ok),
                    f"relogin={'ok' if relogin_token else 'fail'} restore_cp_ok={cp_ok}"))
    if relogin_token:
        restored_token, _ = login(test_username, test_password)
        if restored_token:
            user_token = restored_token

    print("\n" + "=" * 70)
    total = len(results)
    passed = sum(1 for _, p, _ in results if p)
    print(f"Results: {passed}/{total} PASS")
    for label, p, detail in results:
        mark = "✅" if p else "❌"
        print(f"  {mark} {label} — {detail}")

    if passed < total:
        print("\n⚠️  Some tests failed — authorization evidence is incomplete.")
    sys.exit(0 if passed == total else 1)


if __name__ == "__main__":
    main()
