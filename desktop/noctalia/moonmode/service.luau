--!nonstrict
-- The [[service]] entry: the only part that talks to the daemon.
--
-- `moonmode watch` prints the daemon's status as one JSON line per change, plus
-- a heartbeat every 30 seconds, and keeps running while the daemon restarts.
-- Each line is published to "mm.status". Commands posted to "mm.cmd" run as
-- `moonmode <action> --json`.

local common = require("./common.luau")

-- Three missed heartbeats: the stream is presumed dead and restarted.
local STALE_MS = 95000

local startedAt = noctalia.nowMs()
local lastCommand = 0
local streaming = false
local lastLineAt = 0
local streamBin = nil
-- Streams cannot be stopped from Luau; lines from a replaced one are ignored.
local streamGeneration = 0
local lastState = nil
local lastMode = nil
local running = 0

local function trim(s)
  return noctalia.string.trim(s or "")
end

local function shq(value)
  local quoted = tostring(value):gsub("'", "'\\''")
  return `'{quoted}'`
end

-- noctalia's PATH usually lacks ~/.local/bin, where the README installs it.
local function binary()
  local configured = trim(noctalia.getConfig("moonmode_bin"))
  if configured ~= "" then
    local path = noctalia.expandPath(configured)
    return noctalia.fileExists(path) and path or nil
  end
  if noctalia.commandExists("moonmode") then
    return "moonmode"
  end
  for _, candidate in { "~/.local/bin/moonmode", "~/.cargo/bin/moonmode" } do
    local path = noctalia.expandPath(candidate)
    if noctalia.fileExists(path) then
      return path
    end
  end
  return nil
end

local function publish(status)
  noctalia.state.set("mm.status", noctalia.json.encode(status))
end

local function announce(status)
  if noctalia.getConfig("show_osd") == false then
    return
  end
  -- Only a change between two known modes: not the first reading after connecting.
  if status.state == "connected" and lastState == "connected" and status.mode and lastMode
    and status.mode ~= lastMode then
    noctalia.osd.show(common.GLYPHS[status.mode] or "headphones", common.modeLabel(status.mode))
  end
end

local function accept(status)
  if type(status) ~= "table" or type(status.state) ~= "string" then
    return
  end
  announce(status)
  lastState, lastMode = status.state, status.mode
  publish(status)
end


local function startStream()
  local bin = binary()
  if not bin then
    streaming = false
    streamGeneration += 1
    publish({ state = "not_installed", message = noctalia.tr("error.not-installed") })
    return
  end
  lastLineAt = noctalia.nowMs()
  streamBin = bin
  streamGeneration += 1
  local generation = streamGeneration
  streaming = noctalia.runStream(`exec {shq(bin)} watch`, function(line)
    if generation ~= streamGeneration then
      return
    end
    lastLineAt = noctalia.nowMs()
    accept(noctalia.json.decode(line))
  end)
  if not streaming then
    publish({ state = "not_installed", message = noctalia.tr("error.not-installed") })
  end
end

local function setBusy(delta)
  running += delta
  noctalia.state.set("mm.busy", running > 0)
end

local ACTIONS = { set = true, cycle = true, refresh = true, reconnect = true, disconnect = true }

local function run(cmd)
  local bin = binary()
  if not bin then
    noctalia.notifyError(noctalia.tr("title"), noctalia.tr("error.not-installed"))
    return
  end
  local argv = { bin, cmd.action }
  if cmd.action == "set" then
    table.insert(argv, cmd.mode)
  end
  table.insert(argv, "--json")
  setBusy(1)
  noctalia.runAsync(argv, function(result)
    setBusy(-1)
    local reply = noctalia.json.decode(trim(result.stdout))
    if type(reply) ~= "table" then
      noctalia.notifyError(noctalia.tr("title"), trim(result.stderr) ~= "" and trim(result.stderr)
        or noctalia.tr("error.failed"))
      return
    end
    -- The stream reports the same change; publishing now just skips the wait.
    accept(reply.status)
    if not reply.ok and cmd.action ~= "refresh" then
      noctalia.notifyError(noctalia.tr("title"), reply.error or noctalia.tr("error.failed"))
    end
  end, 25000)
end

noctalia.state.watch("mm.cmd", function(raw)
  local cmd = raw and noctalia.json.decode(raw) or nil
  if type(cmd) ~= "table" or type(cmd.n) ~= "number" or not ACTIONS[cmd.action] then
    return
  end
  if cmd.n < startedAt or cmd.n <= lastCommand then
    return
  end
  if cmd.action == "set" and not table.find(common.MODES, cmd.mode) then
    return
  end
  lastCommand = cmd.n
  run(cmd)
end)

noctalia.setUpdateInterval(15000)

function update()
  if not streaming or noctalia.nowMs() - lastLineAt > STALE_MS then
    startStream()
  end
end

-- A stream cannot be stopped from Luau, so only a changed binary starts another.
function onConfigChanged()
  if binary() ~= streamBin then
    startStream()
  end
end

-- noctalia msg plugin camilopaezz/moonmode:link all cycle
function onIpc(event, payload)
  if event == "set" then
    common.send("set", payload)
  elseif ACTIONS[event] then
    common.send(event)
  end
end

startStream()
