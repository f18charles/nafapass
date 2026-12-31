-- Atomically purge expired holds, enforce one active hold per phone and ID per event,
-- check remaining capacity for all requested ticket types, and reserve all or none.
-- KEYS[1] = booking:hold:<token>
-- ARGV[1] = now (unix seconds)
-- ARGV[2] = token
-- ARGV[3] = event_id
-- ARGV[4] = phone
-- ARGV[5] = id_number
-- ARGV[6] = expires_at (unix seconds)
-- ARGV[7] = items JSON array

local HOLD_PREFIX = 'booking:hold:'
local EXPIRES_ZSET = 'booking:holds:expires'
local TT_PREFIX = 'booking:tt:'
local PHONE_PREFIX = 'booking:phone:'
local ID_PREFIX = 'booking:id:'
local EVENT_PREFIX = 'booking:event:'

local now = tonumber(ARGV[1])

local function clamp_zero(key)
    local current = tonumber(redis.call('GET', key) or '0')
    if current < 0 then
        redis.call('SET', key, '0')
    end
end

local function release_hold_data(token, fields)
    local event_id = fields[1]
    local phone = fields[2]
    local id_number = fields[3]
    local items_json = fields[4]
    local hkey = HOLD_PREFIX .. token

    if items_json and items_json ~= '' then
        local ok, items = pcall(cjson.decode, items_json)
        if ok and items then
            for _, item in ipairs(items) do
                local key = TT_PREFIX .. item.ticket_type_id .. ':held'
                redis.call('DECRBY', key, tonumber(item.quantity))
                clamp_zero(key)
            end
        end
    end

    if event_id and event_id ~= '' then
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
    end

    redis.call('DEL', hkey)
    redis.call('ZREM', EXPIRES_ZSET, token)
end

-- Purge expired holds first so their seats and per-person slots are free.
local expired = redis.call('ZRANGEBYSCORE', EXPIRES_ZSET, '-inf', now)
for _, token in ipairs(expired) do
    local hkey = HOLD_PREFIX .. token
    local fields = redis.call('HMGET', hkey, 'event_id', 'phone', 'id_number', 'items')
    if fields[1] then
        release_hold_data(token, fields)
    else
        redis.call('ZREM', EXPIRES_ZSET, token)
    end
end

local token = ARGV[2]
local event_id = ARGV[3]
local phone = ARGV[4]
local id_number = ARGV[5]
local expires_at = ARGV[6]
local items_json = ARGV[7]
local items = cjson.decode(items_json)

if phone ~= '' then
    local pk = PHONE_PREFIX .. phone .. ':event:' .. event_id
    if redis.call('EXISTS', pk) == 1 then
        return {'limit_phone'}
    end
end
if id_number ~= '' then
    local ik = ID_PREFIX .. id_number .. ':event:' .. event_id
    if redis.call('EXISTS', ik) == 1 then
        return {'limit_id'}
    end
end

for _, item in ipairs(items) do
    local held = tonumber(redis.call('GET', TT_PREFIX .. item.ticket_type_id .. ':held') or '0')
    if held + tonumber(item.quantity) > tonumber(item.available) then
        return {'sold_out', item.ticket_type_id}
    end
end

for _, item in ipairs(items) do
    redis.call('INCRBY', TT_PREFIX .. item.ticket_type_id .. ':held', tonumber(item.quantity))
end

local hkey = KEYS[1]
redis.call('HSET', hkey,
    'event_id', event_id,
    'phone', phone,
    'id_number', id_number,
    'expires_at', expires_at,
    'items', items_json)
redis.call('ZADD', EXPIRES_ZSET, expires_at, token)
redis.call('SADD', EVENT_PREFIX .. event_id .. ':holds', token)

if phone ~= '' then
    redis.call('SET', PHONE_PREFIX .. phone .. ':event:' .. event_id, token)
end
if id_number ~= '' then
    redis.call('SET', ID_PREFIX .. id_number .. ':event:' .. event_id, token)
end

return {'ok'}
