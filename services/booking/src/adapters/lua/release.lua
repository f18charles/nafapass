-- Release a hold once. Safe to call repeatedly and after expiry.
-- KEYS[1] = booking:hold:<token>
-- ARGV[1] = token

local HOLD_PREFIX = 'booking:hold:'
local EXPIRES_ZSET = 'booking:holds:expires'
local TT_PREFIX = 'booking:tt:'
local PHONE_PREFIX = 'booking:phone:'
local ID_PREFIX = 'booking:id:'
local EVENT_PREFIX = 'booking:event:'

local token = ARGV[1]
local hkey = KEYS[1]
local fields = redis.call('HMGET', hkey, 'event_id', 'phone', 'id_number', 'items')
if not fields[1] then
    redis.call('ZREM', EXPIRES_ZSET, token)
    return {'0'}
end

local event_id = fields[1]
local phone = fields[2]
local id_number = fields[3]
local items_json = fields[4]

if items_json and items_json ~= '' then
    local ok, items = pcall(cjson.decode, items_json)
    if ok and items then
        for _, item in ipairs(items) do
            local key = TT_PREFIX .. item.ticket_type_id .. ':held'
            redis.call('DECRBY', key, tonumber(item.quantity))
            if tonumber(redis.call('GET', key) or '0') < 0 then
                redis.call('SET', key, '0')
            end
        end
    end
end

if phone and phone ~= '' then
    local pk = PHONE_PREFIX .. phone .. ':event:' .. event_id
    if redis.call('GET', pk) == token then
        redis.call('DEL', pk)
    end
end
if id_number and id_number ~= '' then
    local ik = ID_PREFIX .. id_number .. ':event:' .. event_id
    if redis.call('GET', ik) == token then
        redis.call('DEL', ik)
    end
end

redis.call('SREM', EVENT_PREFIX .. event_id .. ':holds', token)
redis.call('DEL', hkey)
redis.call('ZREM', EXPIRES_ZSET, token)
return {'1'}
