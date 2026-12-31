-- Atomically verify a live, unclaimed hold, check owner, and claim it for checkout.
-- KEYS[1] = booking:hold:<token>
-- ARGV[1] = now (unix seconds)
-- ARGV[2] = token
-- ARGV[3] = caller phone
-- ARGV[4] = caller id number
-- ARGV[5] = order_id

local HOLD_PREFIX = 'booking:hold:'
local EXPIRES_ZSET = 'booking:holds:expires'
local TT_PREFIX = 'booking:tt:'
local PHONE_PREFIX = 'booking:phone:'
local ID_PREFIX = 'booking:id:'
local EVENT_PREFIX = 'booking:event:'

local token = ARGV[2]
local hkey = KEYS[1]
local fields = redis.call('HMGET', hkey, 'event_id', 'phone', 'id_number', 'expires_at', 'items', 'claimed')
if not fields[1] or fields[1] == false then
    return {'not_found'}
end

local event_id = fields[1]
local phone = fields[2] or ''
local id_number = fields[3] or ''
local expires_at = tonumber(fields[4])
local items_json = fields[5] or ''
local claimed = fields[6] or ''

local function release_expired()
    if items_json ~= '' then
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
    if phone ~= '' then
        local pk = PHONE_PREFIX .. phone .. ':event:' .. event_id
        if redis.call('GET', pk) == token then
            redis.call('DEL', pk)
        end
    end
    if id_number ~= '' then
        local ik = ID_PREFIX .. id_number .. ':event:' .. event_id
        if redis.call('GET', ik) == token then
            redis.call('DEL', ik)
        end
    end
    redis.call('SREM', EVENT_PREFIX .. event_id .. ':holds', token)
    redis.call('DEL', hkey)
    redis.call('ZREM', EXPIRES_ZSET, token)
end

if tonumber(ARGV[1]) >= expires_at then
    release_expired()
    return {'expired'}
end

if claimed ~= '' then
    return {'already_claimed', claimed}
end

if phone ~= '' and ARGV[3] ~= '' and phone ~= ARGV[3] then
    return {'owner_mismatch'}
end
if id_number ~= '' and ARGV[4] ~= '' and id_number ~= ARGV[4] then
    return {'owner_mismatch'}
end

redis.call('HSET', hkey, 'claimed', ARGV[5])
return {'ok', event_id, phone, id_number, tostring(expires_at), items_json}
