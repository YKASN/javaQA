-- One attempt record, one execution counter, then 4 keys per quota dimension:
-- rpm ZSet, token expiry ZSet, weights Hash, total String.
-- Final key is the immutable namespace epoch; ARGV[12] is the expected epoch.
-- Pending entries use an infinite score and NEVER expire/refund because a caller timed out.
local op=ARGV[1];local id=ARGV[2];local fingerprint=ARGV[3];local amount=tonumber(ARGV[4]);local maxAttempts=tonumber(ARGV[5])
local reconciliation=op=='reconcile';if reconciliation then op='settle' end
local t=redis.call('TIME');local now=t[1]*1000+math.floor(t[2]/1000);local forever=9007199254740000
local n=(#KEYS-3)/4
if redis.call('GET',KEYS[#KEYS])~=ARGV[12] then return {-7,0} end
if n<1 or n>4 or n~=math.floor(n) or not amount or amount<0 or amount>100000000 then return {-3,0} end
for i,k in ipairs(KEYS) do
  local ty=redis.call('TYPE',k).ok;local expected='string'
  if i>2 and i<#KEYS then local j=(i-3)%4;expected=(j==0 or j==1) and 'zset' or j==2 and 'hash' or 'string' end
  if ty~='none' and ty~=expected then return {-3,0} end
end
local raw=redis.call('GET',KEYS[1]);local rec=raw and cjson.decode(raw) or nil
if rec and rec.fp~=fingerprint then return {-4,0} end
local function save(ttl)
  redis.call('SET',KEYS[1],cjson.encode(rec))
  if ttl then redis.call('PEXPIRE',KEYS[1],ttl) end
end
if op=='reserve' then
  if amount<1 then return {-3,0} end
  if rec then return {2,0} end
  if tonumber(redis.call('GET',KEYS[2]) or '0')>=maxAttempts then return {-5,0} end
  for d=1,n do
    local b=3+(d-1)*4
    local rpm=tonumber(ARGV[5+d*2-1]);local tokens=tonumber(ARGV[5+d*2])
    if not rpm or rpm<1 or not tokens or tokens<1 then return {-3,0} end
    local old=redis.call('ZRANGEBYSCORE',KEYS[b],'-inf',now-60000,'LIMIT',0,129)
    local expired=redis.call('ZRANGEBYSCORE',KEYS[b+1],'-inf',now,'LIMIT',0,129)
    local more=#old>128 or #expired>128
    if #old>128 then table.remove(old) end
    if #expired>128 then table.remove(expired) end
    if #old>0 then redis.call('ZREM',KEYS[b],unpack(old)) end
    for _,a in ipairs(expired) do
      local w=tonumber(redis.call('HGET',KEYS[b+2],a) or '-1')
      local total=tonumber(redis.call('GET',KEYS[b+3]) or '0')
      if w<0 or total<w then return {-3,0} end
      redis.call('DECRBY',KEYS[b+3],w);redis.call('HDEL',KEYS[b+2],a);redis.call('ZREM',KEYS[b+1],a)
    end
    if more then return {-2,100} end
    if redis.call('ZCARD',KEYS[b])>=rpm then return {0,60000} end
    if tonumber(redis.call('GET',KEYS[b+3]) or '0')+amount>tokens then return {-1,60000} end
  end
  rec={fp=fingerprint,state='RESERVED',amount=amount,at=now,keys=KEYS}
  for d=1,n do local b=3+(d-1)*4
    redis.call('ZADD',KEYS[b],forever,id);redis.call('ZADD',KEYS[b+1],forever,id)
    redis.call('HSET',KEYS[b+2],id,amount);redis.call('INCRBY',KEYS[b+3],amount)
    for k=b,b+3 do redis.call('PERSIST',KEYS[k]) end
  end
  redis.call('INCR',KEYS[2]);redis.call('PEXPIRE',KEYS[2],3600000);save(nil);return {1,0}
end
if not rec then return {-3,0} end
if op=='dispatch' then
  if rec.state~='RESERVED' or now-rec.at>2000 then return {-6,0} end
  for d=1,n do local b=3+(d-1)*4;redis.call('ZADD',KEYS[b],now,id) end
  rec.state='DISPATCHED';rec.dispatched=now;save(nil);return {1,0}
end
if op=='unknown' then
  if rec.state=='DISPATCHED' then rec.state='UNKNOWN';save(nil);return {1,0} end
  return {2,0}
end
if op~='settle' and op~='cancel' then return {-3,0} end
if rec.state=='SETTLED' or rec.state=='CANCELLED' then return {2,0} end
if op=='cancel' and rec.state~='RESERVED' then return {-6,0} end
if op=='settle' and rec.state~='DISPATCHED' and rec.state~='UNKNOWN' then return {-6,0} end
for d=1,n do local b=3+(d-1)*4
  local held=tonumber(redis.call('HGET',KEYS[b+2],id) or '-1');local total=tonumber(redis.call('GET',KEYS[b+3]) or '0')
  if held~=rec.amount or total<held then return {-3,0} end
end
for d=1,n do local b=3+(d-1)*4
  redis.call('INCRBY',KEYS[b+3],amount-rec.amount)
  if op=='cancel' then
    redis.call('ZREM',KEYS[b],id);redis.call('ZREM',KEYS[b+1],id);redis.call('HDEL',KEYS[b+2],id)
  else
    redis.call('HSET',KEYS[b+2],id,amount);redis.call('ZADD',KEYS[b+1],now+60000,id)
  end
  if redis.call('ZCOUNT',KEYS[b+1],forever,forever)==0 then
    for k=b,b+3 do redis.call('PEXPIRE',KEYS[k],61000) end
  end
end
rec.state=op=='cancel' and 'CANCELLED' or 'SETTLED';rec.actual=amount;rec.finished=now
if reconciliation then rec.reconciliation='verified_provider_usage' end
save(3600000)
return {1,0}
