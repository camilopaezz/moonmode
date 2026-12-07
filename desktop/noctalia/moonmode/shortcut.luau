--!nonstrict
-- The [[shortcut]] control-center tile: shows the mode, click cycles it,
-- right click opens the panel. Active while noise control is on (ANC or
-- Transparency).

local common = require("./common.luau")

local status = common.status()

local function render()
  local mode = status and status.state == "connected" and status.mode or nil
  shortcut.setLabel(mode and common.modeLabel(mode) or noctalia.tr("title"))
  shortcut.setIcon(mode and common.GLYPHS[mode] or "headphones", "headphones-off")
  shortcut.setActive(mode ~= nil and mode ~= "off")
  shortcut.setEnabled(common.canCommand(status))
end

common.watch(function(s)
  status = s
  render()
end)

function onClick()
  if common.canCommand(status) then
    common.send("cycle")
  end
end

function onRightClick()
  noctalia.togglePanel(common.PANEL_ID)
end

render()
