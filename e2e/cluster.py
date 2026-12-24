"""针对两个连接同一空白测试库的本机节点执行。仅导入模拟数据。"""
import base64
import json
import os
import time
import urllib.request
import urllib.error
import secrets
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(__file__).resolve().parents[1] / 'src/test/resources/cases/full'
PORTS = tuple(int(os.environ.get(key, default)) for key,default in [('PORT_A','18098'),('PORT_B','18099')])

def request(port, path, data=None, kind=None, who='admin', expect=200):
    base=f'http://127.0.0.1:{port}/api/'
    with urllib.request.urlopen(base+'access',timeout=30) as response:
        access=json.load(response)['data']
        assert not access.get('demoKey')
        cookie=response.headers['Set-Cookie'].split(';')[0]
    password=os.environ['LEDGER_'+who.upper()+'_PASSWORD']
    basic=base64.b64encode(f'{who}:{password}'.encode()).decode()
    headers={'Cookie':cookie,'X-XSRF-TOKEN':access['csrf'],'Authorization':'Basic '+basic}
    if kind:
        boundary=secrets.token_hex(16)
        headers={**headers,'Content-Type':'multipart/form-data; boundary='+boundary}
        data=(f'--{boundary}\r\nContent-Disposition: form-data; name="kind"\r\n\r\n{kind}\r\n'
              f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="data.csv"\r\n'
              'Content-Type: text/csv\r\n\r\n').encode()+data+f'\r\n--{boundary}--\r\n'.encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(base+path,data=data,headers=headers),timeout=90) as res:
            assert res.status==expect
            return json.load(res)['data']
    except urllib.error.HTTPError as exc:
        if exc.code!=expect:
            raise RuntimeError((path,exc.code,exc.read()[:200])) from exc
        return None

def run(merchant):
    return request(PORTS[int(merchant[-1])-1],merchant+'/runs',b'')['queued']

def completed(merchant,rev):
    for _ in range(150):
        b=request(PORTS[0],merchant+'/board')
        if b['failed']:
            raise RuntimeError('节点处理失败')
        if b['completed']==rev:
            return b['history'][0]
        time.sleep(0.3)
    raise TimeoutError(merchant)

def check_delivery(port,merchant):
    deadline=time.monotonic()+120
    while time.monotonic()<deadline:
        board=request(port,merchant+'/board')
        p=board['progress']
        assert p['parts']==p['done']>0 and not p['failures'] and p['workers'],p
        stats=board['events']
        assert stats['dead']==0,stats
        if stats['pending']==0 and stats['sent']==stats['received']>0:
            return stats
        time.sleep(0.5)
    raise TimeoutError('工单事件尚未全部送达')

def main():
    a,b=PORTS
    assert all(request(a,m+'/board')['rev']==0 for m in ('M01','M02')), '仅可在空白测试库运行'
    request(b,'M02/board',who='M01',expect=403)
    with ThreadPoolExecutor(max_workers=4) as pool:
        for filename,kind,expected in [('local','LOCAL',16500),('channel_1','CHANNEL',16500),('channel_2','CHANNEL',1000)]:
            raw=(ROOT/(filename+'.csv')).read_bytes()
            imports=tuple(pool.map(lambda port: request(port,'import',raw,kind)['inserted'],PORTS))
            assert sorted(imports)==[0,expected], imports
            if kind=='LOCAL':
                continue
            rev=2 if filename=='channel_1' else 3
            tasks=tuple(pool.map(run,('M01','M02','M01','M02')))
            assert tasks.count(True)==2,tasks
            results=tuple(pool.map(lambda m:completed(m,rev),('M01','M02')))
            assert sum(x['total'] for x in results)==17500
            assert sum(x['diffs'] for x in results)==(5500 if rev==2 else 4500)
            print(results,flush=True)
        assert request(a,'M02/items/T000003-0')['item']['state']=='RESOLVED'
        assert request(b,'M01/items/T000003-0')['item']['category']=='AMOUNT_DIFF'
        receipts=tuple(pool.map(check_delivery,PORTS,('M01','M02')))
        assert sum(s['received'] for s in receipts)==6500,receipts
        print(receipts)
        print('双节点并发导入、对账、补单与商户隔离通过')

if __name__=='__main__':
    main()
