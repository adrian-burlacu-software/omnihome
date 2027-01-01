-- A single game-sized output. No Omarchy autostart or user desktop configuration.
local mode = os.getenv("OMDROID_GAME_MODE") or "1280x720@60.000"
hl.monitor({ output = "", mode = mode, scale = 1, position = "auto", transform = 0 })
hl.config({
    general = { gaps_in = 0, gaps_out = 0, border_size = 0 },
    decoration = { rounding = 0, blur = { enabled = false }, shadow = { enabled = false } },
    animations = { enabled = false },
    cursor = { no_hardware_cursors = true, hide_on_touch = true },
    misc = {
        disable_hyprland_logo = true, disable_splash_rendering = true,
        disable_hyprland_guiutils_check = true, disable_watchdog_warning = true,
        disable_autoreload = true,
    },
})

-- Hyprland chooses its own Xwayland display and Wayland socket. Publish only
-- their names and this instance's IPC signature to the waiting supervisor.
local announced = false
hl.on("hyprland.start", function()
    if not announced then
        announced = true
        hl.exec_cmd("/usr/bin/python3 /etc/phoshdroid/complete/steam_contained.py --display")
    end
end)
