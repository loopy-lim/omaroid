hl.monitor({output = 'ANDROID-1', mode = 'preferred', scale = 1.6, position = '0x0'})
hl.monitor({output = 'ANDROID-2', mode = 'preferred', scale = 1, position = 'auto-right'})
hl.config({
    debug = {vfr = true, damage_tracking = 2, disable_logs = false},
    decoration = {blur = {enabled = false}, shadow = {enabled = false}},
    cursor = {no_hardware_cursors = true},
    xwayland = {enabled = false},
    render = {direct_scanout = false},
    misc = {disable_watchdog_warning = true, disable_hyprland_logo = true, disable_splash_rendering = true},
    animations = {enabled = false},
})
hl.bind('SUPER + Return', hl.dsp.exec_cmd('foot /bin/bash'))
hl.bind('SUPER + G', hl.dsp.exec_cmd('/run/ao/game'))
hl.bind('SUPER + C', hl.dsp.exec_cmd('foot /usr/bin/nano'))
hl.bind('SUPER + E', hl.dsp.exec_cmd('/run/ao/code'))
hl.bind('SUPER + F', hl.dsp.exec_cmd('/run/ao/omaroid-open'))
hl.bind('SUPER + Q', hl.dsp.window.close())
hl.bind('SUPER + M', hl.dsp.exec_cmd("hyprctl dispatch 'hl.dsp.exit()'"))
for i = 1, 9 do
    hl.bind('SUPER + ' .. i, hl.dsp.focus({workspace = tostring(i)}))
    hl.bind('SUPER + SHIFT + ' .. i, hl.dsp.window.move({workspace = tostring(i)}))
end
local started = false
hl.on('hyprland.start', function()
    if started then return end
    started = true
    hl.exec_cmd('omarchy-launch-shell > "$XDG_RUNTIME_DIR/shell.log" 2>&1')
    hl.exec_cmd('/run/ao/ime')
    hl.exec_cmd('bash /run/ao/desktop.sh')
end)
