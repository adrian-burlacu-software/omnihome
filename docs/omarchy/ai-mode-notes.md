# Headless TensorFold guest mode — image notes

Guest-side entry point and assets for launching TensorFold without the Linux desktop stack
(`bash /etc/phoshdroid/ai/omdroid-ai.sh`). Design context: `docs/omarchy/ai-mode-design.md`.

## What ships in the image now

`rootfs/package-omarchy-rootfs.sh` installs `/etc/phoshdroid/ai/` with three files:

- `/etc/phoshdroid/ai/omdroid-ai.sh` (`0755`): headless session entry point run as `omarchy`.
  It starts no compositor, shell, resize poller, or watcher. It reads the chosen model directory
  name from `/home/omarchy/.config/omdroid/ai-model` (defaulting to `Qwen3.5-9B-MLX-4bit`, falling
  back to `Qwen3.5-2B-MLX-4bit` only when the config file is absent and 9B is missing), exports the
  Adreno Turnip ICD and `VULKAN_TF_*` settings, starts the chat proxy on `127.0.0.1:8081` (logging
  to `~/.local/state/omdroid/ai-ui.log`), and runs `vulkan_tf serve` on `127.0.0.1:8080` (teeing to
  `~/.local/state/omdroid/ai.log`). Exiting stops the proxy cleanly. Missing engine or model exits
  non-zero with a single readable line naming the missing path.
- `/etc/phoshdroid/ai/qwen-demo-server.py` (`0755`): image copy of
  `docs/omarchy/tech-demos/qwen/qwen-demo-server.py` serving the chat UI and `/api/status` +
  `/api/chat` proxy over stdlib `http.server`.
- `/etc/phoshdroid/ai/models.json` (`0644`): model catalogue (`version: 1`) listing
  `Qwen3.5-2B-MLX-4bit` (`expected`, 1.4 GiB) and `Qwen3.5-9B-MLX-4bit` (`verified-adreno840`,
  5.57 GiB), matching the app-side selector.

Host-runnable verification lives in `docs/omarchy/tools/ai-mode-test.sh` (registered in
`docs/omarchy/tools/run-guest-tests.sh`).

## What it needs on a device to work

1. **Engine binary**: an executable `aarch64` `vulkan_tf` binary at
   `/home/omarchy/.local/bin/vulkan_tf` (or `/usr/local/bin/vulkan_tf`), built from TensorFold
   `engines/vulkan_tf` with `docs/omarchy/patches/tensorfold-vulkan-tf-adreno.patch`
   (see `docs/omarchy/tech-demo-qwen35.md`).
2. **Model weights**: at least one MLX 4-bit checkpoint directory under `/home/omarchy/models/`
   (for example `~/models/Qwen3.5-9B-MLX-4bit` or `~/models/Qwen3.5-2B-MLX-4bit`), optionally
   selected by writing its directory name on one line in `/home/omarchy/.config/omdroid/ai-model`.
3. **Adreno Turnip ICD**: writable `/dev/kgsl-3d0` and
   `/opt/omarchy-android/mesa/freedreno_icd.json` (already present in the guest image).

## Deliberately not included yet

- **The `vulkan_tf` binary**: ~62 MiB ELF; kept out of the shared desktop image until the
  standalone TensorFold image milestone (M3).
- **Model weights and download manager**: checkpoints (1.4–5.57 GiB) and on-device download with
  size/checksum/licence flow belong to M2.
- **APK overlay sync and Android UI**: `app/build.gradle.kts` (`syncGuestOverlay`) and the
  native picker/WebView live on the app-side branch and are reconciled on integration.
