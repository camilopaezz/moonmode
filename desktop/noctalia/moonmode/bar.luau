--!nonstrict
-- The [[widget]] entry: a glyph for the current mode, optionally with the
-- lower battery level. Left click cycles Off → ANC → Transparency; right
-- click opens the panel. When no mode command can work, left click opens the
-- panel too, which explains why.

local common = require("./common.luau")

local status = common.status()

local function look(state, mode)
  if state == "connected" and mode then
    return common.GLYPHS[mode] or "headphones", mode == "off" and "on_surface" or "primary"
  elseif state == "connected" or state == "connecting" then
    return "headphones", "on_surface_variant"
  elseif state == "unavailable" or state == "no_daemon" or state == "not_installed" then
    return "headphones-off", "error"
  end
  return "headphones-off", "on_surface_variant"
end

local function render()
  local state = common.stateOf(status)
  local hidden = noctalia.getConfig("hide_when_disconnected") == true and state ~= "connected"
    and state ~= "connecting"
  barWidget.setVisible(not hidden)
  if hidden then
    return
  end

  local glyph, color = look(state, status and status.mode)
  barWidget.setGlyph(glyph)
  barWidget.setGlyphColor(color)

  local level = common.lowestBattery(status)
  if noctalia.getConfig("show_battery") == true and level and not barWidget.isVertical() then
    barWidget.setText(noctalia.tr("battery.percent", { value = level }))
    barWidget.setColor(level <= 15 and "error" or "on_surface")
  else
    barWidget.setText("")
  end

  local rows = {
    { key = common.deviceName(status), value = noctalia.tr(`state.{state}`) },
  }
  if status and status.mode then
    table.insert(rows, { key = noctalia.tr("tooltip.mode"), value = common.modeLabel(status.mode) })
  end
  local battery = common.batteryText(status)
  if battery then
    table.insert(rows, { key = noctalia.tr("tooltip.battery"), value = battery })
  end
  if common.canCommand(status) then
    table.insert(rows, { key = noctalia.tr("tooltip.hint"), value = "" })
  end
  barWidget.setTooltip(rows)
end

common.watch(function(s)
  status = s
  render()
end)

function onClick()
  if common.canCommand(status) then
    common.send("cycle")
  else
    noctalia.togglePanel(common.PANEL_ID)
  end
end

function onRightClick()
  noctalia.togglePanel(common.PANEL_ID)
end

render()
