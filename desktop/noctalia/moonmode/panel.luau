--!nonstrict
-- The [[panel]] entry: the three modes as buttons, battery per bud, and the
-- connection with a way to reconnect.

local common = require("./common.luau")

local status = common.status()
local busy = common.isBusy()

local function battery(sideKey, level)
  return ui.column({ flexGrow = 1, gap = 6 }, {
    ui.row({ align = "center", justify = "space_between" }, {
      ui.label({ text = noctalia.tr(sideKey), color = "on_surface_variant" }),
      ui.label({
        text = level and noctalia.tr("battery.percent", { value = level }) or noctalia.tr("battery.unknown"),
        fontWeight = "medium",
        color = level and level <= 15 and "error" or "on_surface",
      }),
    }),
    ui.progress({
      progress = level and level / 100 or 0,
      fill = level and level <= 15 and "error" or "primary",
      height = 6,
      radius = 3,
    }),
  })
end

-- Explains a state in which the modes cannot be changed, or relays the daemon's message.
local function hint(state)
  if state == "connected" or state == "connecting" then
    return status and status.message or nil
  end
  if state == "unavailable" and status and status.message then
    return status.message
  end
  return noctalia.tr(`hint.{state}`)
end

local function render()
  local state = common.stateOf(status)
  local mode = state == "connected" and status.mode or nil
  local canCommand = common.canCommand(status) and not busy

  local header = {
    ui.glyph({ name = mode and common.GLYPHS[mode] or "headphones", size = 18, color = mode and "primary" or "on_surface_variant" }),
    ui.column({ flexGrow = 1, gap = 2 }, {
      ui.label({ text = common.deviceName(status), fontSize = 16, fontWeight = "bold" }),
      ui.label({ text = noctalia.tr(`state.{state}`), color = "on_surface_variant", fontSize = 12 }),
    }),
  }
  if noctalia.getSetting("shell.show_close_buttons") ~= false then
    table.insert(header, ui.button({ glyph = "close", variant = "ghost", onClick = function() panel.close() end }))
  end

  local modes = {}
  for _, m in common.MODES do
    table.insert(modes, ui.button({
      key = m,
      text = common.modeLabel(m),
      flexGrow = 1,
      selected = mode == m,
      variant = mode == m and "primary" or "default",
      enabled = canCommand,
      onClick = function()
        common.send("set", m)
      end,
    }))
  end

  local b = status and status.battery
  local footer = {
    ui.label({
      text = status and status.device and status.device.firmware
        and noctalia.tr("panel.firmware", { value = status.device.firmware }) or "",
      color = "on_surface_variant",
      fontSize = 12,
      flexGrow = 1,
    }),
  }
  if state == "connected" then
    table.insert(footer, ui.button({
      glyph = "plug-connected-x",
      variant = "ghost",
      tooltip = noctalia.tr("panel.disconnect"),
      enabled = not busy,
      onClick = function()
        common.send("disconnect")
      end,
    }))
  end
  if common.canCommand(status) then
    table.insert(footer, ui.button({
      glyph = "refresh",
      text = noctalia.tr("panel.reconnect"),
      variant = "ghost",
      enabled = not busy,
      onClick = function()
        common.send("reconnect")
      end,
    }))
  end

  -- Battery while connected; otherwise what is wrong, in the same slot.
  local message = hint(state)
  local body
  if state == "connected" and not message then
    body = ui.row({ gap = 16 }, {
      battery("battery.left", b and b.left),
      battery("battery.right", b and b.right),
    })
  else
    body = ui.label({
      text = message or "",
      color = state == "unavailable" and "error" or "on_surface_variant",
      fontSize = 12,
      maxLines = 3,
    })
  end
  -- The panel's size is declared in plugin.toml; the root fills its padded content area.
  panel.render(ui.column({ flexGrow = 1, gap = 16 }, {
    ui.row({ align = "center", gap = 10 }, header),
    ui.row({ gap = 8 }, modes),
    body,
    ui.spacer({ flexGrow = 1 }),
    ui.row({ align = "center", gap = 4 }, footer),
  }))
end

common.watch(function(s)
  status = s
  render()
end)

noctalia.state.watch("mm.busy", function(value)
  busy = value == true
  render()
end)

function onOpen()
  -- Fresh battery and mode while the panel is open; the poll may be minutes old.
  if common.stateOf(status) == "connected" then
    common.send("refresh")
  end
  render()
end

render()
