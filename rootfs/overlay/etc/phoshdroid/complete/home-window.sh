#!/usr/bin/bash
# The Android task supplies one desktop ID. Only the exact entries in the
# bundled image can skip the GIO registry lookup. Never parse Exec in a shell.
set -eu
[[ $# == 1 ]] || exit 2
id=$1
[[ $id =~ ^[A-Za-z0-9_+.-]{1,180}\.desktop$ ]] || exit 2
case "$id" in
    omacalc.desktop)
        sha=f959aebee67061e699c6d28f18fb2ea5040e63fe647bb9edd08b83cf8f0eabbe
        argv=(omacalc) ;;
    omawrite.desktop)
        sha=52e987d344646bb22a199d49538f391022f93c7c0731a9f775facd0f4e0b93e8
        argv=(omawrite) ;;
    folio.desktop)
        sha=9a38fb4c6a7ba550417cab284f03817430bf364eef7ffe848d5f8e7daf91cb45
        argv=(folio) ;;
    plain.desktop)
        sha=a3df057efeb4fd0813a7e41b58970d9dd1122977748c1795247007498b9dc451
        argv=(plain --) ;;
    foot.desktop)
        # Omarchy installs its own Foot desktop entry in the user directory.
        sha=87eff5a90b051db922203e36e684d8110595eba0fbaedd3cdb789919f85074cf
        argv=(foot) ;;
    hype.desktop)
        sha=ab8f7e020885a4fbfe25cb3b0fc8f556704292c43d162660d350d59ebfefd45a
        argv=(hype open) ;;
    signed.desktop)
        sha=d2fd31caf37d1e1ef692b84d2e6db4de5b48ac71fbb9c745827395ad7454fdb8
        argv=(signed open) ;;
    org.gnome.Papers.desktop)
        sha=3f4f8bf1021782a09f6bfff969f409dd188c5f404a0c46b427349095da3b31e1
        argv=(papers) ;;
    org.gnome.Evince.desktop)
        sha=1a675ee4b68da188bf1a4371dab70e8fe77e3a6236f03a6ffa2056be9cb9079c
        argv=(evince) ;;
    nvim.desktop)
        sha=0b297403965b71a5264ed6c1fc8016483c1009e3341b5d4df7ba42dcc404b764
        argv=(foot /usr/bin/nvim) ;;
    *) sha= ;;
esac

unset DISPLAY
export XDG_SESSION_TYPE=wayland XDG_CURRENT_DESKTOP=Hyprland
export GDK_BACKEND=wayland GSK_RENDERER=cairo NO_AT_BRIDGE=1 GIO_USE_VFS=local
export QT_QPA_PLATFORM=wayland QT_QUICK_BACKEND=software QSG_RENDER_LOOP=basic
export QT_PLUGIN_PATH=/usr/lib/qt6/plugins QML_IMPORT_PATH=/usr/lib/qt6/qml
export QT_WAYLAND_DISABLE_WINDOWDECORATION=1 LIBGL_ALWAYS_SOFTWARE=1
export PULSE_SERVER=tcp:127.0.0.1:4715 OMARCHY_PATH=/usr/share/omarchy OMARCHY_PROOT=1
export PATH="/usr/share/omarchy/bin:$PATH"
source /etc/phoshdroid/complete/web-links.sh

resolve() {
    exec /usr/bin/python3 /etc/phoshdroid/complete/home-app.py --window="$id"
}

# All other IDs, including hashed desktop filenames, must be resolved by GIO.
[[ -n $sha ]] || resolve

# A changed, hidden, removed, or overridden entry must obey the same current
# registry and visibility rules as the live Home catalogue.
[[ -z ${XDG_DATA_HOME:-} && -z ${XDG_DATA_DIRS:-} ]] || resolve
entry="$HOME/.local/share/applications/$id"
if [[ "$id" != foot.desktop ]]; then
    for higher in "$entry" "/usr/local/share/applications/$id"; do
        [[ ! -e "$higher" && ! -L "$higher" ]] || resolve
    done
    entry="/usr/share/applications/$id"
fi
[[ -f "$entry" && ! -L "$entry" && -r "$entry" ]] || resolve
actual=$(/usr/bin/sha256sum -- "$entry") || resolve
[[ ${actual%% *} == "$sha" ]] || resolve
[[ $(type -P "${argv[0]}") -ef "/usr/bin/${argv[0]}" ]] || resolve
if [[ "$id" == nvim.desktop ]]; then
    [[ $(type -P nvim) -ef /usr/bin/nvim ]] || resolve
fi
exec "/usr/bin/${argv[0]}" "${argv[@]:1}"
