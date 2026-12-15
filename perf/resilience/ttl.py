"""전용 빈 Redis에서만 세션 목록의 보존 비용을 비교한다."""
from pathlib import Path
import time
import redis

db = redis.Redis(host='127.0.0.1', port=16380)
if db.dbsize():
    raise RuntimeError('별도 빈 Redis 필요')
register = db.register_script(Path('src/main/resources/redis/register-session.lua').read_text())
# given / when / then: 짧은 세션은 기존 세션의 만료 시각을 앞당기지 않는다.
assert register(keys=['ttl:multi'], args=['a',5000,5000]) > 4900
assert register(keys=['ttl:multi'], args=['b',100,5000]) > 4500
assert register(keys=['ttl:multi'], args=['c',8000,8000]) > 7500
db.sadd('ttl:old','old')
assert register(keys=['ttl:old'], args=['new',100,5000]) > 4500
db.delete('ttl:old','ttl:multi')

def sample(n,mode,stage):
    mem=db.info('memory')
    print(n,mode,stage,db.dbsize(),mem['used_memory'],mem['used_memory_rss'],sep=',',flush=True)

print('n,mode,stage,keys,used_bytes,rss_bytes')
for n in (10000,100000):
    for mode in ('sadd','lua'):
        sample(n,mode,'empty')
        for start in range(0,n,1000):
            with db.pipeline(transaction=False) as batch:
                for i in range(start,start+1000):
                    key=f'ttl:sessions:{i}'
                    if mode=='sadd':
                        batch.sadd(key,'a'*64)
                    else:
                        register(keys=[key],args=['a'*64,10000,10000],client=batch)
                batch.execute()
        sample(n,mode,'loaded')
        assert db.dbsize()==n
        time.sleep(12)
        remaining=list(db.scan_iter('ttl:sessions:*',count=1000))
        sample(n,mode,'after12s')
        assert len(remaining)==(n if mode=='sadd' else 0)
        for start in range(0,len(remaining),1000):
            db.unlink(*remaining[start:start+1000])
