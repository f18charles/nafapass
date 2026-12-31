-- Clear a checkout claim if it still belongs to the given order.
-- KEYS[1] = booking:hold:<token>
-- ARGV[1] = order_id

local claimed = redis.call('HGET', KEYS[1], 'claimed')
if claimed and claimed == ARGV[1] then
    redis.call('HDEL', KEYS[1], 'claimed')
    return {'1'}
end
return {'0'}
