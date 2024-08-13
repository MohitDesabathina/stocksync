'use strict';
const $=id=>document.getElementById(id);
const text=(id,msg)=>{$(id).textContent=msg};
const show=(id,v)=>{$(id).hidden=!v};
const el=(tag,msg,cls)=>{
  const item=document.createElement(tag);
  if(msg!=null)item.textContent=msg;
  if(cls)item.className=cls;
  return item;
};

const value=id=>$(id).value;
const displayTime=ms=>new Date(ms).toISOString().slice(0,19).replace('T',' ');

const storageKey='stock.pending.v1';
let dark=false,pending=null;
try{
  dark=localStorage.dark==='true';
  pending=JSON.parse(sessionStorage.getItem(storageKey));
}catch{}
function theme(d){
  document.body.classList.toggle('dark',d);
  text('theme',d?'Light mode':'Dark mode');
}
theme(location.hash==='#dark'||(!location.hash&&dark));
$('theme').onclick=()=>{
  const d=!document.body.classList.contains('dark');
  theme(d);
  try{localStorage.dark=String(d)}catch{}
};


let busy=false,stock=null,proposed=null,matches=[],page=null,offset=0;
const count=n=>n.toLocaleString('en-US');
const signed=n=>n>0?'+'+count(n):count(n);
const short=s=>s?.slice(0,8)??'—';
function row(id,values){
  const row=$(id).insertRow();
  for(const v of values){
    const cell=row.insertCell();
    if(v instanceof Node)cell.append(v);
    else cell.textContent=v;
  }
}
function detail(name,meta){
  const item=el('div',name);
  item.append(el('small',meta));
  return item;
}
function action(name,path){
  const button=el('button',name);
  button.onclick=()=>send(path,{});
  return button;
}
function message(msg=''){
  text('error',msg);
  show('error',!!msg);
}
async function api(path,body){
  const options=body?{method:'POST',headers:{'X-Lab':'local','Content-Type':'application/json'},body:JSON.stringify(body)}:{};
  const response=await fetch('/api/'+path,{...options,signal:AbortSignal.timeout(15000),cache:'no-store'});
  if(!response.ok)throw Object.assign(Error('Not processed'),{status:response.status});
  return response.json();
}
function remember(command){
  pending=command;
  try{
    if(command)sessionStorage.setItem(storageKey,JSON.stringify(command));
    else sessionStorage.removeItem(storageKey);
  }catch{}
}
function controls(){
  const locked=busy||!stock||!!pending||!stock.reconciled;
  for(const id of ['submit','repair','adjust'])$(id).disabled=locked;
  for(const id of ['catchup','drain'])$(id).disabled=locked||!stock.pending;
  for(const b of document.querySelectorAll('#sales button,#queue button'))b.disabled=locked;
  for(const id of ['retry','refresh','product','clear'])$(id).disabled=busy;
  $('previous').disabled=busy||offset===0;
  $('next').disabled=busy||!page||offset+60>=page.matching;
  $('export').disabled=busy||!matches.length;
  show('retry',!!pending);
  show('uncertain',!!pending);
  if(pending)text('uncertain','Unknown result for '+pending.path+' · '+pending.body.sku+'. Retry the original request ID to recover the outcome.');
}
function preview(){
  if(!stock)return;
  const sku=stock.products.find(p=>p.sku===value('sku'));
  const left=sku.available-Number(value('qty'));
  text('remaining',!$('qty').validity.valid?'Use 1–10,000 units.':left<0?'Only '+count(sku.available)+' available.':count(left)+' available after this reservation.');
  const p=stock.products.find(p=>p.sku===value('adjust-sku')),delta=Number(value('delta'));
  $('delta').setCustomValidity('');
  let reason='';
  if(delta===0)reason='Enter a nonzero change.';
  else if(p.available+delta<0)reason='This would consume reserved or unavailable units.';
  else if(!$('delta').validity.valid)reason='Use a whole number within the signed limit.';
  $('delta').setCustomValidity(reason);
  text('preview',reason||'On hand '+count(p.units)+' → '+count(p.units+delta)+' · Available '+count(p.available+delta));
}
function configure(){
  const kind=value('reason');
  $('delta').min=kind==='RECEIPT'?1:-10000;
  $('delta').max=kind==='DAMAGE'?-1:10000;
  if(kind!=='COUNT')$('delta').value=kind==='DAMAGE'?-1:1;
  preview();
}
function render(){
  const d=stock,stale=d.replicas.filter(r=>!r.synced).length;
  text('health',d.pending+' pending');
  text('count','Delivery queue · '+count(d.pending));
  text('held',count(d.sales.length)+' open');
  text('verdict',d.reconciled?'Reconciled':'Review differences');
  $('verdict').classList.toggle('flag',!d.reconciled);
  for(const id of ['stats','catalog','queue','sales','checks'])$(id).replaceChildren();
  const total=k=>d.products.reduce((n,p)=>n+p[k],0);
  for(const [label,n] of [['On hand',total('units')],['Held',total('held')],['Available',total('available')],['Stale views',stale]]){
    const item=el('div');
    item.append(el('dt',label),el('dd',count(n)));
    $('stats').append(item);
  }
  for(const p of d.products){
    const cells=['Market','Store','Web'].map(channel=>{
      const r=d.replicas.find(t=>t.sku===p.sku&&t.channel===channel);
      if(!r)return el('span','Missing','late');
      const badge=el('span',r.available+(r.synced?'':' · lag'),r.synced?'':'late');
      badge.title='Revision '+r.rev+' / '+p.rev;
      return badge;
    });
    row('catalog',[detail(p.label,p.sku+' · R'+p.rev),p.held,p.available,...cells]);
    row('checks',[p.sku,p.opening_units,signed(p.adjustments),p.shipped,
      detail(p.units,'Ledger '+p.ledger_units),detail(p.held,'Orders '+p.order_held+' · Ledger '+p.ledger_held),p.reconciled?'Balanced':'Check']);
  }
  for(const e of d.queue)row('queue',[e.rev,e.sku,e.channel,e.available,action('Send #'+e.id,'deliver/'+e.id)]);
  for(const s of d.sales)row('sales',[detail(s.sku,short(s.id)),s.channel,s.qty,
    action('Ship','finish/'+s.id+'/SHIPPED'),action('Cancel','finish/'+s.id+'/CANCELLED')]);
  text('queue-count',d.pending?'Showing '+d.queue.length+' newest pending snapshots of '+count(d.pending)+'.':'No pending snapshots.');
  preview();
}
function ledger(){
  $('movements').replaceChildren();
  const q=value('search').trim().toLowerCase();
  matches=(page?.entries||[]).filter(e=>[e.kind,e.reason,e.sku,e.request_id].join(' ').toLowerCase().includes(q));
  for(const e of matches){
    row('movements',[displayTime(e.at_ms),e.sku,e.rev,detail(e.kind,short(e.request_id)),e.reason||'—',signed(e.units_delta),signed(e.held_delta),e.units,e.held]);
  }
  text('results',matches.length?matches.length+' matches on this page':'No matching movements on this page.');
  text('page',page?.matching?(offset+1)+'–'+(offset+page.entries.length)+' of '+page.matching:'0 results');
  controls();
}
async function fetchPage(){
  const params=new URLSearchParams({offset,limit:60});
  if(value('product'))params.set('sku',value('product'));
  page=await api('movements?'+params);
  ledger();
}
async function refresh(){
  try{
    stock=await api('state');
    render();
    show('offline',false);
  }catch{
    show('offline',true);
    stock=null;
    text('health','Unavailable');
  }
  try{await fetchPage()}
  catch{page=null;ledger();text('results','Could not load the ledger. Refresh to reconnect.')}
}
async function send(path,body){
  if(busy)return;
  busy=true;controls();message();text('notice','');text('batch','');
  const retryable=path==='adjust'||path==='reserve';
  if(retryable)remember({path,body});
  if(path){
    try{
      const result=await api(path,body);
      if(retryable)remember(null);
      if(path.startsWith('catch-up')){
        text('batch',result.processed+' acknowledged · '+result.applied+' forward revisions · '+result.advanced+' replicas updated');
        text('notice','Batch processed.');
      }else if(path==='adjust')text('notice',result.applied?'Adjustment recorded.':'Already applied. No duplicate.');
      else if(result.state)text('notice',result.state==='HELD'?'Reservation saved.':result.state);
      else text('notice','Applied updates: '+result);
      offset=0;
    }catch(e){
      if([400,409,422].includes(e.status)){
        if(retryable)remember(null);
        message(e.status===409?'Conflict. Review the latest inventory, reservation and revision.':'Check SKU, quantities, reason and channel.');
      }else if(!retryable)message('Outcome uncertain. Review the latest state before submitting again.');
    }
  }
  try{await refresh()}finally{busy=false;controls()}
}
$('reserve').oninput=preview;
$('reserve').onsubmit=e=>{
  e.preventDefault();
  if(!stock||pending)return;
  if(Number(value('qty'))>stock.products.find(p=>p.sku===value('sku')).available)return message('Not enough available stock.');
  send('reserve',{id:crypto.randomUUID(),sku:value('sku'),channel:value('channel'),qty:Number(value('qty'))});
};
$('reason').onchange=configure;
$('adjustment').oninput=preview;
$('adjustment').onsubmit=e=>{
  e.preventDefault();
  if(!stock||pending)return;
  const p=stock.products.find(p=>p.sku===value('adjust-sku'));
  proposed={id:crypto.randomUUID(),sku:p.sku,reason:value('reason'),delta:Number(value('delta')),expectedVersion:p.rev};
  text('details',p.sku+' · Revision '+p.rev+' · '+proposed.reason+' '+signed(proposed.delta)+' units. On hand changes from '+p.units+' to '+(p.units+proposed.delta)+'. Held units remain '+p.held+'.');
  $('review').showModal();
};
$('confirm').onclick=()=>{$('review').close();send('adjust',proposed)};
$('cancel').onclick=()=>$('review').close();
$('repair').onclick=()=>send('repair',{});
$('drain').onclick=()=>send('drain',{});
$('dispatch').onsubmit=e=>{e.preventDefault();send('catch-up?limit='+Number(value('limit')),{})};
$('retry').onclick=()=>send(pending.path,pending.body);
$('refresh').onclick=()=>send();
$('search').oninput=ledger;
$('product').onchange=()=>{offset=0;send()};
$('clear').onclick=()=>{$('product').value=$('search').value='';offset=0;send()};
$('next').onclick=()=>{offset+=60;send()};
$('previous').onclick=()=>{offset=Math.max(0,offset-60);send()};
$('export').onclick=()=>{
  const keys=['seq','sku','rev','kind','reason','request_id','units_delta','held_delta','units','held','at_ms'];
  const csv=[keys.join(','),...matches.map(e=>keys.map(k=>e[k]).join(','))].join('\r\n')+'\r\n';
  const a=el('a');
  a.href=URL.createObjectURL(new Blob([csv],{type:'text/csv;charset=utf-8'}));
  a.download='movements-'+(offset+1)+'.csv';
  a.click();
  setTimeout(()=>URL.revokeObjectURL(a.href),30000);
};
configure();send();

