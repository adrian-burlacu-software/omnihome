package com.phoshdroid.app.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Verifies the durability invariants in `rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py`:
 * 1. Atomic writes (`ChatStore._atomic_write` and `UiPrefsStore.update`) fsync the parent directory
 *    immediately after `os.replace`.
 * 2. Startup maintenance prunes stale `.tmp-*` regular files without touching real chats or `.corrupt/`.
 * 3. Unreadable / corrupt chat and prefs JSON files are quarantined to `.corrupt/` instead of
 *    causing HTTP 500 responses on `GET /api/chats` or `GET /api/chats/<id>`.
 */
class ProxyPersistenceTest {
    @TempDir
    lateinit var tempDir: File

    private val proxyScript: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py") }
            .first { it.isFile }

    private fun runPython(script: String): String {
        val pb = ProcessBuilder("python3", "-B", "-c", script, proxyScript.absolutePath, tempDir.absolutePath)
            .redirectErrorStream(true)
        pb.environment()["PYTHONDONTWRITEBYTECODE"] = "1"
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals(0, code, "python3 verification failed (exit $code):\n$output")
        return output
    }

    @Test
    fun `atomic writes fsync parent directory after replace, prune_startup_temps cleans orphans, and corrupt JSON is quarantined`() {
        runPython(
            """
            import importlib.util
            import json
            import os
            import socket
            import sys
            import threading
            import urllib.error
            import urllib.request
            from http.server import ThreadingHTTPServer

            proxy_path, tmp_root = sys.argv[1], sys.argv[2]
            home = os.path.join(tmp_root, "home")
            os.makedirs(home, exist_ok=True)
            os.environ["HOME"] = home

            spec = importlib.util.spec_from_file_location("qds_storage_test", proxy_path)
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)

            # 1. Verify parent-directory fsync runs AFTER os.replace in both ChatStore and UiPrefsStore.
            events = []
            real_replace = os.replace
            real_fsync = os.fsync
            real_fsync_dir = mod._fsync_dir

            def traced_replace(src, dst):
                events.append(("replace", os.path.dirname(dst)))
                return real_replace(src, dst)

            def traced_fsync(fd):
                events.append(("fsync_fd", fd))
                return real_fsync(fd)

            def traced_fsync_dir(directory):
                events.append(("fsync_dir", os.path.abspath(directory)))
                return real_fsync_dir(directory)

            os.replace = traced_replace
            os.fsync = traced_fsync
            mod._fsync_dir = traced_fsync_dir
            try:
                store = mod.ChatStore()
                created = store.create(title="Durable chat")
                chats_dir = os.path.abspath(store.root)
                replace_idx = max(i for i, e in enumerate(events) if e == ("replace", chats_dir))
                dir_fsync_indices = [i for i, e in enumerate(events) if e == ("fsync_dir", chats_dir)]
                assert any(i > replace_idx for i in dir_fsync_indices), f"expected parent dir fsync after replace: {events}"
                # Also ensure real_fsync_dir invoked os.fsync on the directory fd after replace.
                assert any(e[0] == "fsync_fd" for e in events[replace_idx + 1:]), f"expected os.fsync(dir_fd) after replace: {events}"

                events.clear()
                prefs = mod.UiPrefsStore()
                prefs.update({"agent_intro_seen": True})
                prefs_dir = os.path.abspath(os.path.dirname(prefs.path))
                replace_idx = max(i for i, e in enumerate(events) if e == ("replace", prefs_dir))
                assert any(
                    i > replace_idx for i, e in enumerate(events) if e == ("fsync_dir", prefs_dir)
                ), f"expected prefs parent dir fsync after replace: {events}"
            finally:
                os.replace = real_replace
                os.fsync = real_fsync
                mod._fsync_dir = real_fsync_dir

            # 2. Verify startup pruning removes .tmp-* regular files in both chats/ and prefs dir
            #    while preserving real chats, ui-prefs.json, and .corrupt/.
            stale_chat_tmp = os.path.join(store.root, ".tmp-leftover-1.json")
            stale_prefs_tmp = os.path.join(os.path.dirname(prefs.path), ".tmp-prefs-old.json")
            with open(stale_chat_tmp, "w", encoding="utf-8") as fh:
                fh.write("{partial")
            with open(stale_prefs_tmp, "w", encoding="utf-8") as fh:
                fh.write("{partial")

            pruned = mod.prune_startup_temps(store, prefs)
            assert pruned["chats"] == [".tmp-leftover-1.json"], f"unexpected pruned chats: {pruned}"
            assert pruned["prefs"] == [".tmp-prefs-old.json"], f"unexpected pruned prefs: {pruned}"
            assert not os.path.exists(stale_chat_tmp)
            assert not os.path.exists(stale_prefs_tmp)
            assert os.path.isfile(os.path.join(store.root, created["id"] + ".json"))
            assert os.path.isfile(prefs.path)

            # 3. Corrupt chat JSON quarantined on list_chats() and on get() + HTTP GET (404, never 500).
            corrupt_list_path = os.path.join(store.root, "badlist01.json")
            with open(corrupt_list_path, "w", encoding="utf-8") as fh:
                fh.write("{truncated")
            corrupt_non_dict = os.path.join(store.root, "badlist02.json")
            with open(corrupt_non_dict, "w", encoding="utf-8") as fh:
                fh.write("[1, 2, 3]")

            listed = store.list_chats()
            assert [c["id"] for c in listed] == [created["id"]], f"unexpected listed chats: {listed}"
            corrupt_dir = os.path.join(store.root, ".corrupt")
            assert not os.path.exists(corrupt_list_path)
            assert not os.path.exists(corrupt_non_dict)
            assert os.path.isfile(os.path.join(corrupt_dir, "badlist01.json"))
            assert os.path.isfile(os.path.join(corrupt_dir, "badlist02.json"))

            # Direct get() and HTTP GET on a corrupt chat (including invalid UTF-8 bytes) quarantine and return 404.
            corrupt_get_path = os.path.join(store.root, "badget01.json")
            with open(corrupt_get_path, "wb") as fh:
                fh.write(b"\xff\xfe\x00broken")

            s = socket.socket()
            s.bind(("127.0.0.1", 0))
            closed_port = s.getsockname()[1]
            s.close()

            class TestHandler(mod.Handler):
                engine = f"http://127.0.0.1:{closed_port}"
                store = mod.ChatStore()
                prefs = mod.UiPrefsStore()

                def log_message(self, fmt, *args):
                    pass

            srv = ThreadingHTTPServer(("127.0.0.1", 0), TestHandler)
            port = srv.server_address[1]
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()

            def req(method, path):
                r = urllib.request.Request(f"http://127.0.0.1:{port}{path}", method=method)
                try:
                    with urllib.request.urlopen(r, timeout=5) as resp:
                        return resp.status, json.loads(resp.read().decode("utf-8"))
                except urllib.error.HTTPError as err:
                    return err.code, json.loads(err.read().decode("utf-8"))

            try:
                code, body = req("GET", "/api/chats/badget01")
                assert code == 404, f"expected 404 for corrupt chat, got {code}: {body}"
                assert not os.path.exists(corrupt_get_path)
                assert os.path.isfile(os.path.join(corrupt_dir, "badget01.json"))

                # A second corrupt file with the same ID must not overwrite the first quarantine copy.
                with open(corrupt_get_path, "w", encoding="utf-8") as fh:
                    fh.write("{second-bad")
                code2, _ = req("GET", "/api/chats/badget01")
                assert code2 == 404
                quarantined_matches = [n for n in os.listdir(corrupt_dir) if n.startswith("badget01")]
                assert len(quarantined_matches) == 2, f"expected 2 distinct quarantine files, got {quarantined_matches}"

                # Healthy chat still loads with HTTP 200.
                ok_code, ok_body = req("GET", f"/api/chats/{created['id']}")
                assert ok_code == 200 and ok_body["title"] == "Durable chat"

                # Corrupt ui-prefs.json is quarantined and returns defaults (200), never 500.
                with open(prefs.path, "w", encoding="utf-8") as fh:
                    fh.write("{corrupt-prefs")
                p_code, p_body = req("GET", "/api/prefs")
                assert p_code == 200 and p_body == {"agent_intro_seen": False}, f"unexpected prefs: {p_code} {p_body}"
                prefs_corrupt_dir = os.path.join(os.path.dirname(prefs.path), ".corrupt")
                assert os.path.isfile(os.path.join(prefs_corrupt_dir, "ui-prefs.json"))
            finally:
                srv.shutdown()
                srv.server_close()

            print("OK")
            """.trimIndent(),
        )
    }
}
