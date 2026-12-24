"""空白测试库的单商户基准，合成两侧各 N 行。复用 cluster.py 的真实 HTTP 客户端。"""
import argparse
import json
import statistics
import time
from cluster import PORTS, request

def payload(start, end, local):
    header = ('merchant_id,order_id' if local else 'row_id,merchant_id') + ',txn_id,type,amount_fen,status\n'
    def row(i):
        ref = f'M01,O{i:08}' if local else f'R{i:08},M01'
        amount = 500 + i % 10000 + int(not local and i % 100 == 0)
        return f'{ref},T{i:08},PAY,{amount},SUCCESS\n'
    return (header + ''.join(row(i) for i in range(start,end))).encode()

def measure(n, batch):
    a,b=PORTS
    if request(a,'M01/board')['rev']!=0:
        raise ValueError('请使用全新的测试库')
    started=time.perf_counter()
    for index,start in enumerate(range(1,n+1,batch)):
        end=min(n+1,start+batch)
        for local in (True,False):
            inserted=request(PORTS[index%2],'import',payload(start,end,local),'LOCAL' if local else 'CHANNEL')
            if inserted['inserted']!=end-start:
                raise ValueError('新增行数不符')
        print('已导入交易',end-1,flush=True)
    imported=time.perf_counter()
    request(a,'M01/runs',b'')
    while time.perf_counter()-imported<900:
        board=request(b,'M01/board')
        if board['failed']:
            raise RuntimeError('分片失败')
        if board['completed']==board['rev']:
            break
        time.sleep(0.5)
    else:
        raise TimeoutError('运行超时')
    finished=time.perf_counter()
    if (board['total'],board['diffs'],board['duplicates'])!=(n,n//100,0):
        raise ValueError('统计结果不符')
    timings=tuple(measure_one(a) for _ in range(20))
    print(json.dumps(dict(transactions=n,source_rows=n*2,batch=batch,
        import_seconds=round(imported-started,3),run_wall_seconds=round(finished-imported,3),
        run=board['history'][0],progress=board['progress'],
        board_p95_ms=round(statistics.quantiles(timings,n=100,method='inclusive')[94],2))))
def measure_one(port):
    start=time.perf_counter()
    request(port,'M01/board')
    return (time.perf_counter()-start)*1000

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--size',type=int,default=1000000)
    parser.add_argument('--batch',type=int,default=25000)
    options=parser.parse_args()
    if not 1<=options.size<=5000000 or not 1<=options.batch<=50000:
        parser.error('交易量范围 1 到 5000000，批大小范围 1 到 50000')
    measure(options.size,options.batch)
