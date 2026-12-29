#!/bin/bash
# Omarchy guest session. Runs as uid 1000 inside proot: no root prep here.
# Order: cage (nested Wayland parent over Xlorie) -> Hyprland -> Omarchy shell
# (started by the Hyprland lua config when OMARCHY_PROOT is set).
#
# cage/wlroots is the parent because its X11 backend presents through the X
# Present extension (fd-passing SHM); the weston pixman x11 backend hard-requires
# SysV SHM, which the Android app sandbox blocks (shmget -> ENOSYS), so it dies
# with "x11shm: failed to allocate SHM segment".
exec > /tmp/omarchy-session.log 2>&1
# Bash supplies this timestamp without starting a process for every trace line.
PS4='+ ${EPOCHREALTIME} '
set -x

export HOME=/home/omarchy
export USER=omarchy
export LOGNAME=omarchy
export XDG_RUNTIME_DIR=/run/user/1000
export XDG_SESSION_TYPE=wayland
export XDG_CURRENT_DESKTOP=Hyprland
export XDG_SESSION_DESKTOP=Hyprland
export WAYLAND_DISPLAY=wayland-omarchy
export OMARCHY_PATH=/usr/share/omarchy
export OMARCHY_PROOT=1
export PULSE_SERVER=tcp:127.0.0.1:4715
export LANG=C.UTF-8 LC_ALL=C.UTF-8
# uv hardlinks its cache into a tool environment and proot refuses link(), so it must copy. Same for any
# pip-style installer that tries to save space with hard links.
export UV_LINK_MODE=copy
bash /etc/phoshdroid/complete/omdroid-bwrap.sh

# Geometry arrives from the host as OMARCHY_OUTPUT_*; the Xlorie variables are
# the fallback for a manual launch from a shell.
: "${OMARCHY_OUTPUT_WIDTH:=${XLORIE_WIDTH:-1080}}"
: "${OMARCHY_OUTPUT_HEIGHT:=${XLORIE_HEIGHT:-2004}}"
: "${OMARCHY_REFRESH_MHZ:=120000}"
: "${OMARCHY_SCALE:=2}"
export OMARCHY_OUTPUT_WIDTH OMARCHY_OUTPUT_HEIGHT OMARCHY_REFRESH_MHZ OMARCHY_SCALE
# Omnihome: 1 while Android's status and navigation bars are on screen (the host's setting);
# the mobile top bar (omamobile.bar) then stands down.
: "${OMNIHOME_ANDROID_BARS:=1}"
export OMNIHOME_ANDROID_BARS

# The /opt builds are the Android-patched ones (KGSL buffer path); the /usr
# copies are stock Arch builds and must never come first.
# Omnihome: ~/.local/bin (Claude Code, user-installed tools such as gh) for every program
# the desktop starts, not only interactive shells that read ~/.bashrc. After /usr/local/bin,
# so the guest's sudo, pacman and yay shims stay the ones found.
export PATH=/opt/omarchy-android/hyprland/bin:/usr/local/sbin:/usr/local/bin:$HOME/.local/bin:$OMARCHY_PATH/bin:/usr/sbin:/usr/bin:/sbin:/bin
export XDG_DATA_DIRS=/opt/omarchy-android/hyprland/share:/usr/local/share:/usr/share
# Run DNS/mirrorlist repair, legacy XWayland DISPLAY migration, and session-bus
# portal registration in one Python process to avoid three PRoot cold starts.
python3 /etc/phoshdroid/bin/omdroid-preflight.py "$HOME/.config/hypr/looknfeel.lua" \
    || echo "preflight: startup prep incomplete; continuing"
# The newer official package avoids Python imports during login initialization.
# Apply the bundled upgrade once, skipping the bash fork once already installed.
if [ ! -f /var/lib/pacman/local/vapoursynth-81-1/desc ]; then
    bash /etc/phoshdroid/bin/omdroid-upgrade-vapoursynth.sh || echo "vapoursynth: package upgrade failed; will retry next session"
fi
# /etc/phoshdroid/lib comes first: it holds the APK-synced aquamarine with touch
# (libaquamarine.so.15, see lib/README.md), which wins over the image copy below.
export LD_LIBRARY_PATH=/etc/phoshdroid/lib:/opt/omarchy-android/mesa/root/usr/lib:/opt/omarchy-android/aquamarine/lib
# Omnihome direct display (Settings > Direct display, experimental): the app lends Hyprland
# Android's own display buffers over this socket, so Hyprland runs without cage and X11, on the
# aquamarine in lib-direct/ (its README). Without the app's request, or without that library, the
# session is exactly as before. The app falls back to X11 itself when no frame arrives.
if [ -n "${OMNIHOME_DIRECT_DISPLAY:-}" ] && [ -f /etc/phoshdroid/lib-direct/libaquamarine.so.15 ]; then
    export OMNIHOME_DISPLAY_PATH=direct
    export AQ_ANDROID_DISPLAY="$OMNIHOME_DIRECT_DISPLAY" AQ_ANDROID_DISPLAY_WAIT=30
    export LD_LIBRARY_PATH="/etc/phoshdroid/lib-direct:$LD_LIBRARY_PATH"
    echo "display: direct, $AQ_ANDROID_DISPLAY"
else
    export OMNIHOME_DISPLAY_PATH=x11
    [ -n "${OMNIHOME_DIRECT_DISPLAY:-}" ] && echo "display: direct asked for, but lib-direct is missing: x11"
fi

# The registered graphics package declares its library dependencies. The root
# broker admits full upgrades only with that package registered; pacman rejects
# incompatible library changes until a matching graphics rebuild is available.

# GPU path (launch-contract section 9). The host resolves the mode and passes
# OMDROID_GPU=kgsl|mali|xclipse|software; a manual launch from a shell has no
# host, so a smaller probe runs here: the first vendor node this user may open
# whose driver is installed wins (/dev/kgsl-3d0 Adreno, /dev/mali0 Mali,
# a /dev/dri/renderD* node Xclipse), anything else means software (llvmpipe, slow
# but it needs no GPU node). OMDROID_GPU_SOURCE says who chose: auto lets
# session-child.sh retry once in software mode when Hyprland dies at once;
# setting never changes the mode.
gpu_from=host
# Samsung's sgpu render node is not always renderD128: any one this user may open counts.
gpu_render_node() {
    local n
    for n in /dev/dri/renderD*; do
        [ -r "$n" ] && [ -w "$n" ] && return 0
    done
    return 1
}
case "${OMDROID_GPU:-}" in
    kgsl|mali|xclipse|software) ;;
    *)
        if [ -r /dev/kgsl-3d0 ] && [ -w /dev/kgsl-3d0 ]; then
            OMDROID_GPU=kgsl
        elif [ -r /dev/mali0 ] && [ -w /dev/mali0 ] && [ -f /etc/phoshdroid/vulkan/panvk/panfrost_icd.json ]; then
            OMDROID_GPU=mali
        elif [ -f /etc/phoshdroid/vulkan/radv-xclipse/radeon_icd.json ] && gpu_render_node; then
            OMDROID_GPU=xclipse
        else
            OMDROID_GPU=software
        fi
        OMDROID_GPU_SOURCE=auto
        gpu_from=probe
        ;;
esac
: "${OMDROID_GPU_SOURCE:=setting}"
# An earlier attempt of this same launch already fell back (the host retries a
# session that dies in its first 30 s): do not pay for the failed GPU start again.
# The marker lives in the runtime dir, which the host wipes before every launch.
if [ "$OMDROID_GPU" != software ] && [ "$OMDROID_GPU_SOURCE" = auto ] \
        && [ -e "$XDG_RUNTIME_DIR/omdroid-gpu-fallback" ]; then
    OMDROID_GPU=software
    gpu_from=marker
fi
export OMDROID_GPU OMDROID_GPU_SOURCE
# Every variable below is the same in all modes except the GPU switches at the
# end: GL always comes from the one Android-patched Mesa root (freedreno on
# Adreno, Zink on Mali and Xclipse, llvmpipe in software), which wins over the
# stock one; Mali and Xclipse only add their own Vulkan ICD.
export LIBGL_DRIVERS_PATH=/opt/omarchy-android/mesa/root/usr/lib/dri
# GBM loads its backend separately from the ELF and DRI search paths. Without
# this, the custom loader opens the stock backend and mixes two Mesa builds.
export GBM_BACKENDS_PATH=/opt/omarchy-android/mesa/root/usr/lib/gbm
export AQ_NO_KMS_REQUIREMENT=1 AQ_NO_MODIFIERS=1
export AQ_WAYLAND_REFRESH_MHZ="$OMARCHY_REFRESH_MHZ"
export HYPRLAND_SHM_DAMAGE=1
export HYPRLAND_EGL_NO_MODIFIERS=1 HYPRLAND_EGL_SURFACELESS=1
export HYPRLAND_NO_SD_NOTIFY=1 HYPRLAND_NO_SD_VARS=1 HYPRLAND_NO_RT=1
export QT_QPA_PLATFORM=wayland GDK_BACKEND=wayland SDL_VIDEODRIVER=wayland
export XWAYLAND_NO_GLAMOR=1
# Accessibility is the OS-wide text-focus source (docs/omarchy/ime-text-focus-host.md).
# GTK3, GTK4, Qt and Chromium publish "this object took focus" on the AT-SPI bus,
# which the compositor never sees, so XWayland applications are covered too. The
# image links the bridge into gtk3 itself (there is no gtk-3.0/modules/libatk-bridge.so,
# so GTK_MODULES is not set: gail:atk-bridge would name modules the image does not
# have). When keyboard_follows_focus is turned off in Settings (OMDROID_TEXT_FOCUS=0),
# skip accessibility activation and the focus sensors to save memory and D-Bus traffic.
if [ "${OMDROID_TEXT_FOCUS:-1}" = "0" ]; then
    unset QT_LINUX_ACCESSIBILITY_ALWAYS_ON ACCESSIBILITY_ENABLED
else
    export QT_LINUX_ACCESSIBILITY_ALWAYS_ON=1 ACCESSIBILITY_ENABLED=1
fi
# The accessibility bus must activate services without a systemd user manager.
export ATSPI_DBUS_IMPLEMENTATION=dbus-daemon
unset VK_ICD_FILENAMES FD_KGSL_ENABLE_DMABUF HYPRLAND_ANDROID_DMABUF \
    LIBGL_ALWAYS_SOFTWARE GALLIUM_DRIVER PAN_I_WANT_A_BROKEN_VULKAN_DRIVER
export OMARCHY_GPU_MODE=$OMDROID_GPU
case "$OMDROID_GPU" in
    kgsl)
        export MESA_LOADER_DRIVER_OVERRIDE=kgsl
        export VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json
        export FD_KGSL_ENABLE_DMABUF=1
        export HYPRLAND_ANDROID_DMABUF=1
        ;;
    mali)
        export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
        export VK_ICD_FILENAMES=/etc/phoshdroid/vulkan/panvk/panfrost_icd.json
        export PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1
        ;;
    xclipse)
        export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
        export VK_ICD_FILENAMES=/etc/phoshdroid/vulkan/radv-xclipse/radeon_icd.json
        # Omnihome: radv-xclipse's Wayland presentation refuses what GTK4's Vulkan
        # renderer and mpv's Vulkan output ask for (VK_ERROR_FEATURE_NOT_PRESENT:
        # Files shows no window, mpv hangs). mpv draws through GL (Zink) instead.
        # GTK4's GL renderers on Zink map a window but leave it black, so GTK
        # draws with its CPU renderer, cairo, which is ample for app windows.
        export GSK_RENDERER=cairo
        # Qt Quick apps (Omarchy 4.6's Files, Hype, Write, Calculator...) hit the
        # same: their GL (Zink) window maps black, and Qt's Vulkan path fails to
        # present. They draw with Qt Quick's software renderer, as the shell does.
        export QT_QUICK_BACKEND=software
        omnihome_gpu_api=opengl
        ;;
    *)
        export MESA_LOADER_DRIVER_OVERRIDE=swrast LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe
        ;;
esac
echo "gpu: mode=$OMDROID_GPU source=$OMDROID_GPU_SOURCE from=$gpu_from"
# Omnihome direct display: the shell draws on the GPU, through Qt Quick's Vulkan renderer
# (lib-direct/shell/quickshell). Only Xclipse is tested: its RADV draws the shell where Qt's GL
# and Vulkan windows stayed black on the X11 path. Other GPUs keep the software renderer.
if [ "$OMNIHOME_DISPLAY_PATH" = direct ] && [ "$OMDROID_GPU" = xclipse ] && [ -f /etc/phoshdroid/lib-direct/shell/quickshell ]; then
    chmod 755 /etc/phoshdroid/lib-direct/shell/quickshell 2>/dev/null
    export OMNIHOME_SHELL_RHI=vulkan
    export PATH="/etc/phoshdroid/lib-direct/shell:$PATH"
    echo "shell: GPU (Vulkan)"
fi
# mpv has no environment switch for its GPU API, so the choice above goes in
# the system config: only a file Omnihome wrote is rewritten or removed.
omnihome_mpv_conf=/etc/mpv/mpv.conf
omnihome_mpv_mark="# Omnihome: written by /etc/phoshdroid/start.sh"
if [ -n "${omnihome_gpu_api:-}" ]; then
    if [ ! -e "$omnihome_mpv_conf" ] || head -1 "$omnihome_mpv_conf" | grep -qxF "$omnihome_mpv_mark"; then
        mkdir -p /etc/mpv 2>/dev/null \
            && printf '%s\ngpu-api=%s\n' "$omnihome_mpv_mark" "$omnihome_gpu_api" > "$omnihome_mpv_conf" 2>/dev/null
    fi
elif [ -f "$omnihome_mpv_conf" ] && head -1 "$omnihome_mpv_conf" | grep -qxF "$omnihome_mpv_mark"; then
    rm -f "$omnihome_mpv_conf"
fi

# Fake root: chmod once because APK overlay sync only marks .sh and .py files
# executable, and sudo/fakeroot/yay have no suffix.
chmod 755 /etc/phoshdroid/sudo /etc/phoshdroid/fakeroot /etc/phoshdroid/yay
ln -sfn /etc/phoshdroid/sudo /usr/local/bin/sudo
ln -sfn /etc/phoshdroid/fakeroot /usr/local/bin/fakeroot
ln -sfn /etc/phoshdroid/yay /usr/local/bin/yay

# Omnihome: pacman installs new packages but never moves installed ones (the desktop's
# /opt builds are pinned against the image's libraries; complete/omnihome-pacman.py says
# how), and uses mirrors that still exist. The image's own mirrorlist is kept once, as
# mirrorlist.omnihome-orig.
ln -sfn /etc/phoshdroid/complete/omnihome-pacman.py /usr/local/bin/pacman
if [ "$(cat /etc/phoshdroid/complete/pacman-mirrorlist 2>/dev/null)" != "$(cat /etc/pacman.d/mirrorlist 2>/dev/null)" ]; then
  [ -e /etc/pacman.d/mirrorlist.omnihome-orig ] || cp -p /etc/pacman.d/mirrorlist /etc/pacman.d/mirrorlist.omnihome-orig 2>/dev/null
  cp /etc/phoshdroid/complete/pacman-mirrorlist /etc/pacman.d/mirrorlist || echo "pacman: mirrorlist not replaced"
fi

mkdir -p /run/user/1000
rm -f /run/user/1000/wayland-omarchy /run/user/1000/wayland-omarchy.lock

# Omnihome: the base image's extraction keeps only the owner's execute bit on
# the two Xwayland executables (0700). Hyprland looks for an Xwayland that is
# executable by everyone, finds none, and never starts its own XWayland; X11
# apps (Chromium and every web app) then fall through to cage's XWayland on
# :1, which crashes on the Xclipse GPU. Give them their declared mode back.
for xw in /usr/bin/Xwayland /usr/local/bin/Xwayland; do
  [ -f "$xw" ] && chmod go+rx "$xw" 2>/dev/null
done

# UI mode for this session: mobile (the Omamobile phone shell pieces vendored in
# /etc/phoshdroid/omamobile) or the stock desktop. Reads $HOME/.config/omdroid/ui
# and installs or removes the theme sizes, the Hyprland rules and the plugin
# links, so the index built below sees the right plugin set. One line on
# purpose: all of it lives in omdroid-ui.sh.
bash /etc/phoshdroid/omdroid-ui.sh

# Hard-link members an older extractor dropped (gcc needs /usr/bin/ld). Copies
# them from their targets once, then a marker skips the scan on later starts.
bash /etc/phoshdroid/omdroid-repair-links.sh

# Seed fallback wallpapers when the active theme state has none and fix a
# dangling current/background symlink before the shell reads it on boot.
bash /etc/phoshdroid/omdroid-backgrounds.sh

# Build the shell plugin index for this session. In proot mode Quickshell reads
# this file instead of scanning, and upstream writes it only when uname -r
# reports PRoot, which proot-distro does not. Without it the shell loads with
# zero plugins: an empty bar and no wallpaper.
bash /etc/phoshdroid/omarchy-plugin-index.sh

# cage: one fullscreen kiosk surface on the Xlorie root; pixman renderer because
# an Android app has no DRM/GBM node, x11 backend because that is what the host
# display server speaks.
export DISPLAY=:0
export WLR_BACKENDS=x11
export WLR_RENDERER=pixman

# Debug switch: /etc/phoshdroid/trace turns on Hyprland/aquamarine tracing.
if [ -e /etc/phoshdroid/trace ]; then
    export HYPRLAND_TRACE=1 AQ_TRACE=1
fi

# Xlorie has no window manager, so the cage x11 window would stay at the wlroots
# default of 1024x768 in the corner of the screen. This helper resizes it to
# the X root (each side rounded down to even), publishes /tmp/omarchy-fit for
# session-child.sh, and follows later root size changes via X11 events. Omnihome: X events
# wake it at once on any root or window change, so its heartbeat is 30 s, not 0.25 s (issue #10).
rm -f /tmp/omarchy-fit
python3 /etc/phoshdroid/fit-x11.py "$DISPLAY" 30 > /tmp/fit-x11.log 2>&1 &
export PHOSHDROID_FIT_DAEMON=1

# A marker left behind by the previous session would hand the host over early.
rm -f "$XDG_RUNTIME_DIR/omarchy-ready"

# Session environment for everything started below. Two defaults that bound
# memory and disk on small devices: MALLOC_ARENA_MAX caps the glibc per-thread
# arena count (the guest is multi-threaded: Hyprland, Quickshell, Xwayland), and
# MESA_SHADER_CACHE_MAX_SIZE caps the shader cache, which the default lets grow
# to 1 GB inside the guest home. Do not add the malloc trim or mmap thresholds:
# each changes the glibc syscall pattern and every syscall is costlier under
# proot. The optional user file holds plain key=value lines, is sourced with
# set -a so every assignment is exported, and overrides either default above
# (for example MALLOC_ARENA_MAX= to drop the cap, OMDROID_ANIMATIONS=1,
# OMDROID_WATCH_LEGACY=1, OMDROID_WATCH_HEARTBEAT=1.0).
session_env="$HOME/.config/omdroid/session.env"
export MALLOC_ARENA_MAX=2
export MESA_SHADER_CACHE_MAX_SIZE=128M
# On 4-6 GB devices (OMDROID_LOW_MEM=1 from the host), tighten the shader cache
# and halve steady-state watcher socket polls; session.env below can override both.
[ "${OMDROID_LOW_MEM:-0}" = 1 ] && export MESA_SHADER_CACHE_MAX_SIZE=32M
[ "${OMDROID_LOW_MEM:-0}" = 1 ] && [ -z "${OMDROID_WATCH_HEARTBEAT:-}" ] && export OMDROID_WATCH_HEARTBEAT=4.0
# Ring of the nested output: two buffers, one 25 MB frame less in the session.
# AQ_WAYLAND_SWAPCHAIN=3 in session.env restores Hyprland three-buffer ring.
export AQ_WAYLAND_SWAPCHAIN=2
# Under QT_QUICK_BACKEND=software (Quickshell), Qt Wayland default 100 ms
# frameCallbackTimeout synthesizes idle redraw loops when frames lag or idle.
# Raise to 5 s (upstream Omamobile 0045); session.env below can override.
export QT_WAYLAND_FRAME_CALLBACK_TIMEOUT="${QT_WAYLAND_FRAME_CALLBACK_TIMEOUT:-5000}"
if [ -f "$session_env" ]; then
    set -a
    . "$session_env"
    set +a
    echo "session.env: read $session_env"
fi

# Read the persistent UWSM opt-out before adopting or restoring the image launcher.
bash /etc/phoshdroid/complete/omdroid-uwsm.sh

# Per-feature hooks, run after session.env so its switches apply: mem (memory and
# software GPU), share (Android storage), complete (Omarchy features under
# Android). Each is a plain bash script that returns within a few seconds and
# starts any long-running helper in the background itself. A failing hook is
# logged and never stops the session.
# The host owns this session endpoint. Start the IME transport without delaying rendering.
python3 /etc/phoshdroid/complete/omdroid-ime.py --launch &
# Omnihome: `omarchy update` updates the app, desktop included (omnihome-update-route.sh), and
# Omarchy's post-update hook does the same where omarchy-update runs in full.
bash /etc/phoshdroid/complete/omnihome-update-route.sh || echo "omnihome-update-route rc=$?"
mkdir -p "$HOME/.config/omarchy/hooks/post-update.d"
ln -sfn /etc/phoshdroid/complete/omnihome-post-update.sh "$HOME/.config/omarchy/hooks/post-update.d/90-omnihome-app"

# Omnihome: links open in Android's browser, agent icons, Claude Code's link onto the PATH and the
# phone's facts for every agent (omnihome-agents.sh says what each part does).
bash /etc/phoshdroid/complete/omnihome-agents.sh || echo "omnihome-agents rc=$?"

# Fast-path audio symlink to avoid spawning bash when already linked.
if [ "$(readlink /usr/local/bin/omarchy-proot-audio 2>/dev/null || true)" != "/etc/phoshdroid/audio/omarchy-proot-audio.py" ]; then
    ln -sfn /etc/phoshdroid/audio/omarchy-proot-audio.py /usr/local/bin/omarchy-proot-audio
fi
for hook in /etc/phoshdroid/mem/session-start.sh /etc/phoshdroid/share/session-start.sh /etc/phoshdroid/complete/session-start.sh; do
    if [ -f "$hook" ]; then
        bash "$hook" || echo "hook $hook rc=$?"
    fi
done

# Ready marker + layer-fit watcher: writes the marker once the desktop is really
# drawn, then keeps the shell layers in step with the monitor after a live root
# size change. Logs to /tmp/omarchy-watch.log.
python3 /etc/phoshdroid/omarchy-watch.py > /tmp/omarchy-watch.log 2>&1 &

# Passive text-focus sensor (docs/omarchy/ime-text-focus.md): binds the input
# method protocol on the session compositor and writes the text field state the
# host reads to raise the Android keyboard. The sensor finds the compositor
# itself (it probes the wayland sockets, since WAYLAND_DISPLAY here names none)
# and runs under a restart loop, so nothing here blocks the session, and it
# never grabs the keyboard: typing is untouched.
if [ "${OMDROID_TEXT_FOCUS:-1}" != "0" ]; then
    bash /etc/phoshdroid/omdroid-text-focus-run.sh &
fi
# Omnihome: Android's Back and Home and the key bar's shortcuts reach the desktop through this
# helper (omnihome-typer.py); on-screen text goes through the IME transport above.
bash /etc/phoshdroid/complete/omnihome-typer-run.sh &

# Cursor-shape text-focus sensor (docs/omarchy/ime-text-focus.md): loads the
# Hyprland plugin that watches wp_cursor_shape_v1, cursor surface SHM buffers,
# and XWayland XFixes cursor names for I-beam cursors, covering X11 clients
# that never speak zwp_text_input_v3. Set OMDROID_TEXT_FOCUS_CURSOR=0 in
# session.env to disable it before load.
if [ "${OMDROID_TEXT_FOCUS:-1}" != "0" ] && [ "${OMDROID_TEXT_FOCUS_CURSOR:-1}" != "0" ]; then
    bash /etc/phoshdroid/bin/omdroid-text-focus-cursor-run.sh &
fi

# monitors.lua forces a mode when these hints are set, but they are predictions
# from before the surface existed; the X root is the truth and Hyprland follows
# its parent (cage) on its own. Worse, a forced mode is re-applied by a config
# reload long after the root changed, which leaves the monitor larger than cage.
# So the hints do not reach Hyprland (nothing else in the guest reads them).
unset OMARCHY_OUTPUT_WIDTH OMARCHY_OUTPUT_HEIGHT

# session-child.sh needs the real X display name; pass it in a variable of our
# own so a stray DISPLAY in the child environment cannot point the one-shot
# resize at a display that does not exist (that cost a 60 s boot once).
export PHOSHDROID_XDISPLAY="$DISPLAY"

# No systemd under proot: Hyprland is executed directly, and its own config
# starts the shell once (flock-guarded) when OMARCHY_PROOT is set. The cage client
# is a tiny wrapper that waits for the resize above before starting Hyprland.
#
# The accessibility bus (docs/omarchy/ime-text-focus-host.md) lives inside the
# session bus, so it is set up in the same wrapper: the session bus config curates
# its service directory, which means org.a11y.Bus is only activatable once its
# service file is there, and the launcher then owns the private a11y bus and the
# registry. AT-SPI 2.62 rejects the old a11y/screen-reader flags; registering
# the focus listener enables accessibility, without enabling a screen reader.
# The text-focus watcher resolves and logs the
# accessibility address asynchronously; a diagnostic gdbus query must not hold
# up cage while the accessibility service starts.
# Portal services were already registered by omdroid-preflight.py above.
exec dbus-run-session \
    --config-file=/home/omarchy/.config/omarchy/proot-session-bus.conf \
    bash --noprofile --norc -lc '
        if [ "${OMDROID_TEXT_FOCUS:-1}" != "0" ]; then
            if [ -f /usr/share/dbus-1/services/org.a11y.Bus.service ]; then
                install -Dm644 /usr/share/dbus-1/services/org.a11y.Bus.service \
                    "$HOME/.config/omarchy/dbus-services/org.a11y.Bus.service"
            else
                echo "a11y: org.a11y.Bus.service is missing from the image"
            fi
            if [ -x /usr/lib/at-spi-bus-launcher ]; then
                /usr/lib/at-spi-bus-launcher --launch-immediately &
            else
                echo "a11y: /usr/lib/at-spi-bus-launcher is missing"
            fi
            echo "a11y: session bus $DBUS_SESSION_BUS_ADDRESS"
            bash /etc/phoshdroid/omdroid-text-focus-a11y-run.sh &
        else
            echo "a11y: skipped (OMDROID_TEXT_FOCUS=0)"
        fi
        if [ "$OMNIHOME_DISPLAY_PATH" = direct ]; then
            exec /etc/phoshdroid/session-child.sh
        fi
        exec cage -- /etc/phoshdroid/session-child.sh'
