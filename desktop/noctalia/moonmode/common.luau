--!nonstrict
-- Shared by every entry: status decoding, glyphs and the command channel.
--
-- The service publishes the daemon's status JSON under "mm.status" and runs
-- the commands other entries post under "mm.cmd".

local M = {}

M.PANEL_ID = "camilopaezz/moonmode:panel"

M.MODES = { "off", "anc", "transparency" }

M.GLYPHS = {
  off = "headphones",
  anc = "ear-off",
  transparency = "ear",
}

-- States in which a mode command can work: the daemon opens the control
-- channel on demand when the earbuds are connected for audio.
local COMMANDABLE = { connected = true, idle = true, unavailable = true }

function M.status()
  local raw = noctalia.state.get("mm.status")
  return raw and noctalia.json.decode(raw) or nil
end

function M.watch(callback)
  noctalia.state.watch("mm.status", function(raw)
    callback(raw and noctalia.json.decode(raw) or nil)
  end)
end

function M.stateOf(status)
  return status and status.state or "starting"
end

function M.canCommand(status)
  return COMMANDABLE[M.stateOf(status)] == true
end

function M.isBusy()
  return noctalia.state.get("mm.busy") == true
end

-- Posts a command for the service. The timestamp doubles as a nonce, and lets
-- a reloaded service ignore a command left over from before it started.
function M.send(action, mode)
  noctalia.state.set("mm.cmd", noctalia.json.encode({ n = noctalia.nowMs(), action = action, mode = mode }))
end

function M.modeLabel(mode)
  return mode and noctalia.tr(`mode.{mode}`) or ""
end

function M.deviceName(status)
  return status and status.device and status.device.name or "Space Travel 2"
end

-- "L 80% · R 70%", or nil when neither bud has a reading.
function M.batteryText(status)
  local b = status and status.battery
  if not b then
    return nil
  end
  local parts = {}
  if b.left then
    table.insert(parts, noctalia.tr("battery.left-short", { value = b.left }))
  end
  if b.right then
    table.insert(parts, noctalia.tr("battery.right-short", { value = b.right }))
  end
  return #parts > 0 and table.concat(parts, " · ") or nil
end

function M.lowestBattery(status)
  local b = status and status.battery
  if not b then
    return nil
  end
  if b.left and b.right then
    return math.min(b.left, b.right)
  end
  return b.left or b.right
end

return M
