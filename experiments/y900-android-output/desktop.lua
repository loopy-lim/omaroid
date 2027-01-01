local motion = os.getenv('OMAROID_MOTION') == '1'
local mode = os.getenv('OMAROID_MODE')
local scale = (mode == 'uhd' or mode == 'native') and 2 or (mode == 'quality' and 1.6 or (motion and 5/3 or 1.6))
hl.monitor({ output = 'ANDROID-1', mode = 'preferred', position = '0x0', scale = scale })
local external = { output = 'ANDROID-2', mode = 'preferred', position = 'auto-right', scale = 1 }
if os.getenv('OMAROID_LAYOUT') == 'mirror' then external.mirror = 'ANDROID-1' end
hl.monitor(external)
if motion then hl.config({ general = { gaps_out = 11 } }) end
hl.config({
    debug = { vfr = true, damage_tracking = 2, disable_logs = false },
    decoration = { blur = { enabled = false }, shadow = { enabled = false } },
    cursor = { no_hardware_cursors = true },
    xwayland = { enabled = false },
    render = { direct_scanout = false },
    misc = { disable_watchdog_warning = true, disable_hyprland_logo = true, disable_splash_rendering = true },
    animations = { enabled = false },
})
hl.bind('SUPER + Return', hl.dsp.exec_cmd('foot'))
hl.bind('SUPER + G', hl.dsp.exec_cmd('/run/ao/game'))
for n = 1, 9 do
    hl.bind('SUPER + ' .. n, hl.dsp.focus({ workspace = tostring(n) }))
    hl.bind('SUPER + SHIFT + ' .. n, hl.dsp.window.move({ workspace = tostring(n) }))
end
hl.bind('SUPER + C', hl.dsp.exec_cmd('bash /run/ao/apps.sh code'))
hl.bind('SUPER + B', hl.dsp.exec_cmd('bash /run/ao/apps.sh web'))
hl.bind('SUPER + Q', hl.dsp.window.close())
hl.bind('SUPER + M', hl.dsp.exec_cmd("hyprctl dispatch 'hl.dsp.exit()'"))
local testing = os.getenv('OMAROID_SURFACE_TEST') == '1'
if testing then hl.bind('F8', hl.dsp.exec_cmd('touch /run/user/1000/test-key')) end
local started = false
hl.on('hyprland.start', function()
    if started then return end
    started = true
    hl.exec_cmd('omarchy-launch-shell')
    if testing then
        hl.exec_cmd('bash /run/ao/check-display.sh')
    else
        hl.exec_cmd('/run/ao/ime')
        hl.exec_cmd('foot')
        if os.getenv('OMAROID_PLAYER') == '1' then hl.exec_cmd('bash /run/ao/apps.sh player') end
    end
end)
