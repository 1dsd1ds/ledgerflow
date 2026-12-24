'use strict'
const el = id => document.getElementById(id)
const text = (id, value) => { el(id).textContent = value }
const html = (id, value) => { el(id).innerHTML = value }
const escapeText = s => String(s ?? '').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;')
const labels = {
  MATCH:'已匹配',AMOUNT_DIFF:'金额不符',STATUS_DIFF:'状态不符',TYPE_DIFF:'类型不符',CHANNEL_ONLY:'本地缺单',
  LOCAL_ONLY:'渠道缺单',CHANNEL_CONFLICT:'渠道冲突',OPEN:'待复核',REVIEWED:'已复核',RESOLVED:'已解决',
  NONE:'—',PAY:'支付',REFUND:'退款',LOCAL:'本地流水',CHANNEL:'渠道记录',SUCCESS:'成功',FAILED:'失败'
}
const paths = [
  'M5 4h14v16H5z M9 9h6 M9 14h5',
  'M21 12a9 9 0 1 1-9-9 9 9 0 0 1 9 9 M8 12l3 3 5-6',
  'M12 3L2 21h20z M12 9v5 M12 17v.1',
  'M9 9h11v11H9z M5 15H4V4h11v1'
]
let session
let credentials
let page = 1
let renderId = 0
let timer
let toastTimer
let details
let dashboard

function notify(message) {
  const toast = el('toast')
  const target = document.querySelector('dialog[open]') || document.body
  target.append(toast)
  text('toast',message)
  toast.hidden=false
  clearTimeout(toastTimer)
  toastTimer=setTimeout(()=>{toast.hidden=true},3700)
}
const safely = fn => async e => {
  e?.preventDefault()
  try {await fn(e)} catch(error) {notify(error.message)}
}
async function request(path,body) {
  const headers = credentials ? {Authorization:credentials.auth} : {}
  // HTTP Basic 认证可以使此前签发的 CSRF Cookie 失效，写操作前重新获取。
  const token=body ? (await (await fetch('/api/access',{cache:'no-store'})).json()).data.csrf : null
  const config = body ? {method:'POST',body,headers:{...headers,'X-XSRF-TOKEN':token}} : {headers}
  const response=await fetch('/api/'+path,config)
  if(response.status===401) {
    credentials=null
    el('main').hidden=true
    el('login').showModal()
    throw new Error('登录失败，请检查账号密码')
  }
  if(response.status===403) throw new Error('权限或令牌无效，请刷新页面')
  if(response.status===413) throw new Error('文件超过 8 MB')
  const answer=await response.json()
  if(!answer.success) throw new Error(answer.error || '请求失败，请检查输入')
  return answer.data
}
const endpoint=path=>el('merchant').value+'/'+path
const money=amount=>amount==null?'—':(amount/100).toLocaleString('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:2})
const stamp=value=>escapeText(value.slice(0,19))
const badge=key=>'<span class="tag '+(['MATCH','RESOLVED'].includes(key)?'good':key==='REVIEWED'?'primary':'warn')+'">'+labels[key]+'</span>'
const stat=(name,value,foot,tone,i)=>'<div class="stat"><p>'+name+'</p><strong class="'+(i===1||i===2?tone:'')+'">'+value+
  '</strong><span>'+foot+'</span><svg viewBox="0 0 24 24" class="'+tone+'" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round"><path d="'+paths[i]+'"/></svg></div>'

function summary(b){
  const rev=Number(el('revision').value)
  const snap=b.history.find(x=>x.rev===rev) || b
  const {total,diffs,duplicates}=snap
  const matched=total-diffs
  const rate=total?(matched*100/total).toFixed(1)+'%':'—'
  html('summary',stat('交易总数',total.toLocaleString(),'按商户和交易号去重','primary',0)+
    stat('匹配成功',matched.toLocaleString(),'匹配率 '+rate,'good',1)+
    stat('差异交易',diffs.toLocaleString(),'含已复核的差异','warn',2)+
    stat('渠道多余行',duplicates.toLocaleString(),'同一交易的额外记录','neutral',3))
}
function logPanel(title,headers,rows){
  return '<div class="panel"><div class="toolbar"><h2>'+title+'</h2></div><div class="scroll"><table><thead><tr>'+
    headers.map(v=>'<th>'+v+'</th>').join('')+'</tr></thead><tbody>'+rows.map(row=>'<tr>'+row.map(v=>'<td>'+escapeText(v)+'</td>').join('')+'</tr>').join('')+
    '</tbody></table></div></div>'
}
function activity({progress:p,events:e,counts,rev,completed},admin){
  const categories=counts.filter(c=>c.category!=='MATCH')
  const chips=categories.map(c=>'<button data-filter="'+escapeText(c.category)+'">'+
    escapeText(labels[c.category])+' <b>'+c.count.toLocaleString()+'</b></button>').join('')
  const retry=admin && e.dead?'<button id="retryEvents">重试失败事件</button>':''
  return '<div class="activity"><section class="panel"><h2>分片进度 · #'+rev+'</h2>'+
    (p.parts?'<strong>'+p.done+' / '+p.parts+'</strong>　失败 '+p.failures+
      '<progress aria-label="已完成分片" value="'+p.done+'" max="'+p.parts+'"></progress>'+
      '<p>已完成分片的节点　'+escapeText(p.workers.join('、')||'暂无')+'</p>':'<p>当前版本暂无分片记录</p>')+
    '</section><section class="panel"><h2>工单事件 · '+escapeText(e.transport)+'投递</h2>'+
    '<strong>'+e.received.toLocaleString()+'</strong> 条已接收　'+retry+
    '<p>待发送 '+e.pending+'　已发送 '+e.sent+'　重试耗尽 '+e.dead+'</p></section></div>'+
    '<section class="panel toolbar"><h2>差异分布'+(completed?' · #'+completed:'')+'</h2><div class="chips">'+
      (chips||(completed?'本批次全部匹配':'暂无已发布批次'))+'</div></section>'
}
function renderBoard(b){
  const admin=credentials.name==='admin'
  const run=b.history[0]
  const msg=b.failed?'分片执行失败，可重新发起':b.queued?'已完成分片 '+b.progress.done+' / '+b.progress.parts:b.rev>b.completed?'有新账单待对账':
    run?'上次完成于 '+stamp(run.time)+'　执行节点 '+run.worker:'请先导入账单'
  text('sub','商户 '+el('merchant').value+'　 /　'+msg)
  text('run',b.queued?'对账中…':b.failed?'重新对账':b.completed===b.rev && b.rev?'已完成对账':'发起对账')
  el('run').disabled=b.queued||b.completed===b.rev
  el('run').hidden=!admin
  el('openImport').hidden=!admin
  const prev=el('revision').value
  html('revision','<option value="0">最新批次</option>'+b.history.slice(1).map(r=>'<option value="'+r.rev+'">历史批次 #'+r.rev+'</option>').join(''))
  if(b.history.slice(1).some(x=>String(x.rev)===prev)) el('revision').value=prev
  summary(b)
  html('logs',activity(b,admin)+logPanel('对账记录',['版本','完成时间','发布节点','交易数','差异笔数','多余行','耗时（毫秒）'],
      b.history.map(r=>['#'+r.rev,stamp(r.time),r.worker,r.total,r.diffs,r.duplicates,r.elapsed]))+
    logPanel('导入记录',['版本','导入时间','来源','新增行数'],b.batches.map(r=>['#'+r.rev,stamp(r.time),labels[r.kind],r.rows])))
}
function renderTable(result){
  html('rows',result.rows.map(item=>'<tr data-txn="'+escapeText(item.txn)+'"><td>'+escapeText(item.txn)+'</td><td>'+
    labels[item.type]+'</td><td class="money">'+money(item.local)+'</td><td class="money">'+(item.category==='CHANNEL_CONFLICT'?'多条冲突':money(item.channel))+
    '</td><td>'+badge(item.category)+'</td><td>'+labels[item.state]+'</td><td><button>查看详情</button></td></tr>').join('')||
    '<tr><td colspan="7" class="empty">没有符合条件的交易</td></tr>')
  const pages=Math.max(1,Math.ceil(result.total/10))
  text('count','共 '+result.total.toLocaleString()+' 条记录')
  text('page',page+' / '+pages)
  el('prev').disabled=page<=1
  el('next').disabled=page>=pages
}
async function refresh(){
  clearTimeout(timer)
  const id=++renderId
  const b=await request(endpoint('board'))
  if(id!==renderId) return
  dashboard=b
  renderBoard(b)
  if(b.queued || (!el('logs').hidden && (b.events.pending || b.events.received<b.events.sent)))
    timer=setTimeout(safely(refresh),b.queued?800:2500)
  if(!el('logs').hidden) {
    el('main').hidden=false
    return
  }
  const args=new URLSearchParams({q:el('search').value.trim().toUpperCase(),filter:el('filter').value,page,rev:el('revision').value})
  const result=await request(endpoint('items?'+args))
  if(id!==renderId) return
  renderTable(result)
  el('main').hidden=false
}
function reset(){
  page=1
  el('search').value=''
  el('filter').value='DIFF'
  el('revision').value='0'
  html('rows','')
  html('logs','')
  html('summary','')
  return refresh()
}
async function openDetail(txn){
  const rev=el('revision').value
  const id=renderId
  const {item,evidence,events}=await request(endpoint('items/'+encodeURIComponent(txn)+'?rev='+rev))
  if(id!==renderId) return
  details=item
  html('facts','<h2>'+escapeText(txn)+'　'+badge(item.category)+'</h2><h3>原始流水</h3>'+
    evidence.map(r=>'<div class="entry">'+labels[r.kind]+'　'+escapeText(r.reference)+'<p>批次 #'+r.rev+'　'+labels[r.type]+'　¥'+money(r.amount)+'　'+labels[r.outcome]+'</p></div>').join('')+
    '<h3>处理历史</h3>'+(events.map(e=>'<div class="entry">'+labels[e.state]+'　'+escapeText(e.note)+'<p>'+stamp(e.time)+'　'+escapeText(e.actor)+'　批次 #'+e.rev+'</p></div>').join('')||'<p>该交易未产生工单</p>'))
  el('reviewForm').hidden=rev!=='0'||item.state!=='OPEN'||dashboard.rev!==dashboard.completed
  el('note').value=''
  el('detail').showModal()
}
async function upload(kind,file){
  const data=new FormData()
  data.append('kind',kind)
  data.append('file',file,'data.csv')
  const result=await request('import',data)
  el('upload').close()
  el('importForm').reset()
  notify(result.inserted?'共新增 '+result.inserted+' 行，请为相应商户发起对账':'没有新增流水，已忽略重复导入')
  await refresh()
}
function toggle(logs){
  el('logs').hidden=!logs
  el('workspace').hidden=logs
  el('home').classList.toggle('active',!logs)
  el('history').classList.toggle('active',logs)
  text('title',logs?'批次记录':'对账工作台')
}
async function login(){
  const name=el('user').value
  const secret=session.demoKey||el('password').value
  credentials={name,auth:'Basic '+btoa(name+':'+secret)}
  el('password').value=''
  el('merchant').disabled=name!=='admin'
  el('merchant').value=name==='admin'?'M01':name
  text('identity',name==='admin'?'管理员 / 切换':'商户 / 切换')
  await reset()
  el('login').close()
}

el('identity').onclick=()=>{++renderId;clearTimeout(timer);credentials=null;el('main').hidden=true;el('login').showModal()}
el('login').oncancel=e=>e.preventDefault()
el('auth').onsubmit=safely(login)
el('home').onclick=safely(()=>{toggle(false);return refresh()})
el('history').onclick=safely(()=>{toggle(true);return refresh()})
el('logs').onclick=safely(async e=>{
  if(e.target.closest('#retryEvents')){
    const merchant=el('merchant').value
    const result=await request(endpoint('events/retry'),new URLSearchParams())
    notify(merchant+' 已重新排队 '+result.queued+' 条事件')
    return refresh()
  }
  const chip=e.target.closest('[data-filter]')
  if(chip){
    page=1
    el('search').value=''
    el('revision').value='0'
    el('filter').value=chip.dataset.filter
    toggle(false)
    return refresh()
  }
})
el('refresh').onclick=safely(refresh)
el('merchant').onchange=safely(reset)
el('rows').onclick=safely(e=>{
  const row=e.target.closest('[data-txn]')
  if(row) return openDetail(row.dataset.txn)
})
el('openImport').onclick=()=>el('upload').showModal()
el('importForm').onsubmit=safely(()=>upload(el('kind').value,el('file').files[0]))
el('addDemo').onclick=safely(async()=>{
  const response=await fetch('/demo/channel_2.csv')
  if(!response.ok) throw new Error('未找到补单样例')
  await upload('CHANNEL',await response.blob())
})
el('reviewForm').onsubmit=safely(async()=>{
  await request(endpoint('items/'+details.txn+'/review'),new URLSearchParams({version:details.version,note:el('note').value}))
  el('detail').close()
  page=1
  await refresh()
  notify('已记录复核意见')
})
el('run').onclick=safely(async()=>{
  await request(endpoint('runs'),new URLSearchParams())
  page=1
  el('revision').value='0'
  await refresh()
})
el('prev').onclick=safely(()=>{page--;return refresh()})
el('next').onclick=safely(()=>{page++;return refresh()})
el('search').oninput=()=>{clearTimeout(timer);page=1;timer=setTimeout(safely(refresh),230)}
for(const key of ['filter','revision']) el(key).onchange=safely(()=>{page=1;return refresh()})
for(const btn of document.querySelectorAll('[data-close]')) btn.onclick=()=>btn.closest('dialog').close()
safely(async()=>{
  session=await request('access')
  text('env',session.demoKey?'本地演示':'业务环境')
  el('pwd').hidden=!!session.demoKey
  el('extra').hidden=!session.demoKey
  if(session.demoKey) await login()
  else el('login').showModal()
})()
