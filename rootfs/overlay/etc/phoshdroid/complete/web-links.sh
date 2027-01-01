# Sourced by the desktop, individual Linux windows and Phone Terminal.
# Nothing is installed over a user's handler or written into mimeapps.list.
omdroid_web_setup() {
    local base=${BASH_SOURCE[0]%/*}
    local dir=${XDG_RUNTIME_DIR:-/run/user/1000}
    local apps=${XDG_DATA_HOME:-$HOME/.local/share}/applications
    local config=${XDG_CONFIG_HOME:-$HOME/.config}
    local browser=$apps/omarchy-browser.desktop
    local handlers=$config/hyprland-mimeapps.list
    if [[ ! -f $dir/omdroid-web-out || ! -f $dir/omdroid-web ]]; then
        if [[ -L $handlers && $(readlink "$handlers") == "$base/web-mimeapps.list" ]]; then
            rm -f -- "$handlers" || true
        fi
        if [[ -L $browser && $(readlink "$browser") == "$base/omarchy-browser.desktop" ]]; then
            rm -f -- "$browser" || true
        fi
        return 0
    fi
    # Only this session gets the PATH shims. Preserve file opens, browser
    # launches with no URL and private windows in the original programs.
    local bin="$dir/omdroid-web-bin"
    mkdir -m 700 "$bin" || return 0
    ln -sT "$base/web-links.py" "$bin/xdg-open" || return 0
    ln -sT "$base/web-links.py" "$bin/omarchy-launch-browser" || return 0
    export PATH="$bin:$PATH"
    export BROWSER="$bin/omarchy-launch-browser"

    # GIO consults the desktop-specific defaults first. Omarchy knows that
    # omarchy-browser.desktop is a router and skips it when finding the actual
    # browser. Its native launcher can therefore bypass us in either direction.
    [[ ${XDG_CURRENT_DESKTOP:-} == Hyprland ]] || return 0
    mkdir -p "$apps" "$config" || return 0
    if [[ ! -e $browser && ! -L $browser ]]; then
        ln -sT "$base/omarchy-browser.desktop" "$browser" || return 0
    fi
    if [[ -L $browser && $(readlink "$browser") == "$base/omarchy-browser.desktop" &&
          ! -e $handlers && ! -L $handlers ]]; then
        ln -sT "$base/web-mimeapps.list" "$handlers" || return 0
    fi
    return 0
}
omdroid_web_setup
unset -f omdroid_web_setup
