hl.monitor({output = 'ANDROID-1', mode = 'preferred', scale = tonumber(os.getenv('OMAROID_SCALE')) or 1.6, position = '0x0'})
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
local terminal = '/run/ao/omaroid-terminal '
for _, mod in ipairs({'SUPER', 'CTRL + ALT'}) do
    hl.bind(mod .. ' + Return', hl.dsp.exec_cmd(terminal .. '/bin/bash'))
    hl.bind(mod .. ' + D', hl.dsp.exec_cmd(terminal .. '--hold /run/ao/omaroid-desk'))
    hl.bind(mod .. ' + N', hl.dsp.exec_cmd(terminal .. '/usr/bin/nano'))
    hl.bind(mod .. ' + Tab', hl.dsp.window.cycle_next())
    hl.bind(mod .. ' + SHIFT + Tab', hl.dsp.window.cycle_next({next = false}))
    hl.bind(mod .. ' + W', hl.dsp.window.close())
    for _, direction in ipairs({'left', 'right', 'up', 'down'}) do
        hl.bind(mod .. ' + ' .. direction, hl.dsp.window.move({direction = direction}))
        hl.bind(mod .. ' + SHIFT + ' .. direction, hl.dsp.focus({direction = direction}))
    end
end
hl.bind('SUPER + G', hl.dsp.exec_cmd('/run/ao/game'))
hl.bind('SUPER + E', hl.dsp.exec_cmd('/run/ao/code'))
hl.bind('SUPER + F', hl.dsp.exec_cmd('/run/ao/omaroid-open'))
hl.bind('SUPER + CTRL + Page_Up', hl.dsp.focus({workspace = '-1'}))
hl.bind('SUPER + CTRL + Page_Down', hl.dsp.focus({workspace = '+1'}))
hl.bind('SUPER + Q', hl.dsp.window.close())
hl.bind('SUPER + SHIFT + M', hl.dsp.exec_cmd("hyprctl dispatch 'hl.dsp.exit()'"))
for i = 1, 9 do
    hl.bind('SUPER + ' .. i, hl.dsp.focus({workspace = tostring(i)}))
    hl.bind('CTRL + ALT + ' .. i, hl.dsp.focus({workspace = tostring(i)}))
    hl.bind('CTRL + ALT + SHIFT + ' .. i, hl.dsp.window.move({workspace = tostring(i)}))
    hl.bind('SUPER + SHIFT + ' .. i, hl.dsp.window.move({workspace = tostring(i)}))
end
local function outputSize()
    for _, monitor in ipairs(hl.get_monitors()) do
        if monitor.name == 'ANDROID-1' then return monitor.width .. 'x' .. monitor.height end
    end
end
local size = outputSize()
hl.timer(function()
    local current = outputSize()
    if not current then return end
    local changed = size and current ~= size
    size = current
    if changed then hl.exec_cmd('hyprctl reload') end
end, {timeout = 1000, type = 'repeat'})
local started = false
hl.on('hyprland.start', function()
    if started then return end
    started = true
    size = outputSize()
    hl.exec_cmd('omarchy-launch-shell > "$XDG_RUNTIME_DIR/shell.log" 2>&1')
    hl.exec_cmd('/run/ao/ime')
    hl.exec_cmd('bash /run/ao/desktop.sh')
end)
