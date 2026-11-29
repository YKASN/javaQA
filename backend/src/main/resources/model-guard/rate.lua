-- KEYS: independent ZSets, then the namespace epoch. ARGV: request ID,
-- (window ms, limit) pairs, and the expected epoch.
local t=redis.call('TIME'); local now=t[1]*1000+math.floor(t[2]/1000)
if redis.call('GET',KEYS[#KEYS])~=ARGV[#ARGV] then return {-7,0} end
local n=#KEYS-1
for i=1,n do local k=KEYS[i]
  local ty=redis.call('TYPE',k).ok
  if ty~='none' and ty~='zset' then return {-3,0} end
  if not tonumber(ARGV[i*2]) or tonumber(ARGV[i*2])<1 or not tonumber(ARGV[i*2+1]) or tonumber(ARGV[i*2+1])<1 then return {-3,0} end
end
local retry=0
for i=1,n do local k=KEYS[i]
  local window=tonumber(ARGV[i*2]); local limit=tonumber(ARGV[i*2+1])
  local expired=redis.call('ZRANGEBYSCORE',k,'-inf',now-window,'LIMIT',0,129)
  local more=#expired>128
  if more then table.remove(expired) end
  if #expired>0 then redis.call('ZREM',k,unpack(expired)) end
  if more then return {-2,100} end
  if redis.call('ZCARD',k)>=limit then
    local first=redis.call('ZRANGE',k,0,0,'WITHSCORES')
    retry=math.max(retry,tonumber(first[2])+window-now)
  end
end
if retry>0 then return {0,retry} end
for i=1,n do local k=KEYS[i]
  redis.call('ZADD',k,now,ARGV[1]);redis.call('PEXPIRE',k,tonumber(ARGV[i*2])+1000)
end
return {1,0}
