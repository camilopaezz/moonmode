--!nonstrict
-- The [[widget]] entry: a glyph for the current mode and the battery level.
-- One click cycles Off → ANC → Transparency and the other opens the panel;
-- the `left_click` setting picks which is which. When no mode command can
-- work, cycling opens the panel instead, which explains why.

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

local function cycle()
  if common.canCommand(status) then
    common.send("cycle")
  else
    noctalia.togglePanel(common.PANEL_ID)
  end
end

local function togglePanel()
  noctalia.togglePanel(common.PANEL_ID)
end

local function panelOnLeft()
  return noctalia.getConfig("left_click") == "panel"
end

-- Readings are kept for a day, so only show them while the earbuds are here.
local PRESENT = { connected = true, connecting = true, idle = true, unavailable = true }
local LOW = 15

-- "80%", or "L80 R70" with the `both` setting; "" when hidden or unknown.
local function batteryText(state)
  local style = noctalia.getConfig("battery") or "lowest"
  local b = status and status.battery
  if style == "off" or not b or not PRESENT[state] or barWidget.isVertical() then
    return "", false
  end
  local lowest = common.lowestBattery(status)
  if not lowest then
    return "", false
  end
  if style == "both" and b.left and b.right then
    return noctalia.tr("battery.both-short", { left = b.left, right = b.right }), lowest <= LOW
  end
  return noctalia.tr("battery.percent", { value = lowest }), lowest <= LOW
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

  local text, low = batteryText(state)
  barWidget.setText(text)
  barWidget.setColor(low and "error" or "on_surface")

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
    local hint = panelOnLeft() and "tooltip.hint-panel" or "tooltip.hint"
    table.insert(rows, { key = noctalia.tr(hint), value = "" })
  end
  barWidget.setTooltip(rows)
end

common.watch(function(s)
  status = s
  render()
end)

function onClick()
  if panelOnLeft() then togglePanel() else cycle() end
end

function onRightClick()
  if panelOnLeft() then cycle() else togglePanel() end
end

render()
