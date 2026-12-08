local native = ...
local assert, error, pairs, type, rawget = assert, error, pairs, type, rawget
local pack, unpack, sub = string.pack, string.unpack, string.sub
local integer, huge = math.type, math.huge
local concat = table.concat
local arrayShape = setmetatable({}, { __mode = "k" })
local null = {}
local MAX_BYTES, MAX_ITEMS, MAX_DEPTH = 49152, 512, 16

local function encode(value)
    local parts, seen, size = {}, {}, 0
    local function emit(part)
        size = size + #part
        assert(size <= MAX_BYTES, "Millstone value exceeds the byte limit")
        parts[#parts + 1] = part
    end
    local function visit(item, depth)
        assert(depth <= MAX_DEPTH, "Millstone value is nested too deeply")
        if item == nil or item == null then emit("\0")
        elseif item == false then emit("\1")
        elseif item == true then emit("\2")
        elseif type(item) == "number" then
            assert(item == item and item ~= huge and item ~= -huge, "Millstone numbers must be finite")
            if integer(item) == "integer" then emit(pack(">Bi8", 3, item))
            else emit(pack(">Bd", 4, item)) end
        elseif type(item) == "string" then
            emit(pack(">BI4", 5, #item))
            emit(item)
        elseif type(item) == "table" then
            assert(not seen[item], "Millstone tables cannot contain cycles")
            seen[item] = true
            local count, maximum, numeric, textual = 0, 0, false, false
            for key in pairs(item) do
                count = count + 1
                assert(count <= MAX_ITEMS, "Millstone table contains too many values")
                if type(key) == "string" then textual = true
                elseif type(key) == "number" and integer(key) == "integer" and key >= 1 then
                    numeric = true
                    if key > maximum then maximum = key end
                else error("Millstone keys must be strings or positive integers") end
            end
            assert(not numeric or (not textual and maximum == count), "Millstone arrays must be contiguous")
            if numeric or (count == 0 and arrayShape[item]) then
                emit(pack(">BI4", 6, count))
                for i = 1, count do visit(rawget(item, i), depth + 1) end
            else
                emit(pack(">BI4", 7, count))
                for key, entry in pairs(item) do
                    visit(key, depth + 1)
                    visit(entry, depth + 1)
                end
            end
            seen[item] = nil
        else error("Unsupported Millstone value type: " .. type(item)) end
    end
    visit(value, 0)
    return concat(parts)
end

local function decode(bytes)
    local index = 1
    local function take(format)
        local value, nextIndex = unpack(format, bytes, index)
        index = nextIndex
        return value
    end
    local function read(depth)
        assert(depth <= MAX_DEPTH, "Invalid Millstone reply depth")
        local tag = take(">B")
        if tag == 0 then return null
        elseif tag == 1 then return false
        elseif tag == 2 then return true
        elseif tag == 3 then return take(">i8")
        elseif tag == 4 then return take(">d")
        elseif tag == 5 then
            local length = take(">I4")
            assert(length <= #bytes - index + 1, "Invalid Millstone string")
            local value = sub(bytes, index, index + length - 1)
            index = index + length
            return value
        elseif tag == 6 or tag == 7 then
            local count = take(">I4")
            assert(count <= MAX_ITEMS, "Invalid Millstone table size")
            local value = {}
            if tag == 6 then
                arrayShape[value] = true
                for i = 1, count do value[i] = read(depth + 1) end
            else
                for _ = 1, count do
                    local key = read(depth + 1)
                    assert(type(key) == "string", "Invalid Millstone object key")
                    value[key] = read(depth + 1)
                end
            end
            return value
        else error("Invalid Millstone value") end
    end
    local value = read(0)
    assert(index == #bytes + 1, "Unexpected bytes in Millstone reply")
    return value
end

local supported = {
    ["reminder.triggered"] = true, ["reminder.acknowledged"] = true,
    ["reminder.snoozed"] = true, ["reminder.missed"] = true,
    ["task.started"] = true, ["task.completed"] = true,
    ["device.dnd.changed"] = true, ["device.charging.changed"] = true,
    ["device.screen.unlocked"] = true, ["device.network.changed"] = true,
    ["sync.completed"] = true, ["app.started"] = true
}
local phase, module = "load", nil
local callbacks, subscriptions = {}, {}

local function call(operation, options, writes)
    assert(phase == "register" or phase == "run" or phase == "callback", "Millstone APIs require register or invocation")
    assert(not writes or phase ~= "register", "This API writes state and is unavailable during register")
    local result = decode(native(operation, encode(options)))
    if result.invalid then error(result.invalid, 3) end
    if result.error then return nil, result.error end
    return result.value
end

local function logger(level)
    return function(message) return call("log." .. level, { message = message }, false) end
end

millstone = {
    event = {
        on = function(name, callback)
            assert(phase == "register", "Register callbacks inside register")
            assert(type(name) == "string" and supported[name], "Unsupported Millstone event")
            assert(type(callback) == "function", "Expected a callback function")
            assert(callbacks[name] == nil, "Only one callback per event is allowed in a script")
            callbacks[name] = callback
            subscriptions[#subscriptions + 1] = name
            return true
        end
    },
    reminder = {
        create = function(options) return call("reminder.create", options, true) end
    },
    device = {
        set_wallpaper = function(filename) return call("device.set_wallpaper", { filename = filename }, true) end
    },
    audio = {
        play = function(filename) return call("audio.play", { filename = filename }, true) end
    },
    storage = {
        null = null,
        get = function(key, default)
            local result, failure = call("storage.get", { key = key }, false)
            if failure then return nil, failure end
            if result.present then return result.value end
            return default
        end,
        set = function(key, value) return call("storage.set", { key = key, value = value }, true) end
    },
    log = { debug = logger("debug"), info = logger("info"), warn = logger("warn"), error = logger("error") }
}

local find = string.find
string.find = function(text, needle, first) return find(text, needle, first, true) end
string.match, string.gmatch, string.gsub, string.dump = nil, nil, nil, nil

return {
    load = function(chunk)
        phase = "load"
        module = chunk()
        if type(module) ~= "table" or
            (module.register ~= nil and type(module.register) ~= "function") or
            (module.run ~= nil and type(module.run) ~= "function") then
            return encode(false)
        end
        return encode(true)
    end,
    register = function()
        phase = "register"
        if module.register then module.register() end
        return encode(subscriptions)
    end,
    run = function(bytes)
        phase = "run"
        if module.run then module.run(decode(bytes)) end
        return encode(true)
    end,
    callback = function(bytes)
        phase = "callback"
        local event = decode(bytes)
        local callback = callbacks[event.event]
        assert(callback, "No registered callback")
        callback(event)
        return encode(true)
    end
}
