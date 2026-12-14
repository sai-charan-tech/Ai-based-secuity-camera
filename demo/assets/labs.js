"use strict";

function showResult(form, kind, title, message, source = "", language = "en") {
  const result = form.querySelector(".demo-result");
  const heading = document.createElement("strong");
  const explanation = document.createElement("p");
  heading.textContent = title;
  explanation.textContent = message;
  explanation.lang = language;
  result.dataset.kind = kind;
  result.replaceChildren(heading, explanation);
  if (source) {
    const reference = document.createElement("span");
    reference.className = "source-note";
    reference.textContent = source;
    result.append(reference);
  }
  result.dispatchEvent(new Event("portfolio-result", {bubbles:true}));
}

function connectRange(inputId, outputId, suffix) {
  const input = document.getElementById(inputId);
  const output = document.getElementById(outputId);
  const update = () => {
    output.value = Number(input.value).toLocaleString("en-IN") + " " + suffix;
  };
  input.addEventListener("input", update);
  update();
}

const camera = document.getElementById("camera-lab");
if (camera) {
  connectRange("gap", "gap-label", "seconds");
  camera.addEventListener("submit", event => {
    event.preventDefault();
    const values = new FormData(camera);
    const gap = Number(values.get("gap"));
    if (values.get("event") === "known") {
      showResult(camera, "info", "No alert for this event", "The sample contains a known face with no flagged object.");
    } else if (gap < 15) {
      const remaining = 15 - gap;
      showResult(camera, "hold", "Alert held during cooldown", "The first alert was " + gap + " seconds ago. The next alert is eligible at 15 seconds, in " + remaining + (remaining === 1 ? " second." : " seconds."));
    } else {
      showResult(camera, "ok", "Second alert eligible", "At " + gap + " seconds the cooldown has expired. This example would create another local alert.");
    }
  });
}

const attendance = document.querySelector('#attendance-lab, #companion-lab');
if(attendance) {
  const older = attendance.id === 'companion-lab';
  connectRange('distance','distance-label','m');
  const evaluate = () => {
    const data = new FormData(attendance);
    const [h,m] = data.get('time').split(':').map(Number);
    const t = h*60 + m, stage = data.get('entries'), radius = older ? 2000 : 1200;
    const reject = (title,note) => showResult(attendance,'hold',title,note);
    if(!Number.isFinite(t)) return reject('Select a time','Provide the server time of the sample visit.');
    if(t<420 || (older ? t>1080 : t>=1080)) return reject('Outside attendance hours',older?'This edition includes the 18:00 boundary. Choose a time from 07:00 to 18:00.':'The v5 window starts at 07:00 and closes at 18:00. The closing time is excluded.');
    if(+data.get('distance')>radius) return reject('Outside the example campus','This example requires a distance of '+radius.toLocaleString('en-IN')+' m or less.');
    if(stage==='2') return reject('Visit already closed','An arrival and a departure already exist for this day.');
    if(stage==='0') return showResult(attendance,'ok','Arrival accepted',older?'The CSV gains a PRESENT IN row.':'The first scan records a visit with 0.25 attendance credit.');
    if(t<480) return reject('Before the arrival','This example has an 08:00 arrival. Select a later check-out time.');
    if(t<660) return reject('Too early to check out','The student needs a three-hour gap. The first eligible check-out is 11:00.');
    const half=t<840;
    showResult(attendance,'ok',half?'Half day':'Full day', (t-480)+' minutes since arrival. '+(older?(half?'The CSV gains a HALF DAY row.':'The CSV gains a PRESENT OUT row.'):(half?'The visit now carries 0.50 credit.':'The visit now carries 1.00 credit.')));
  };
  attendance.addEventListener('submit', e=>{e.preventDefault();evaluate()});
  attendance.addEventListener('input',evaluate);
  attendance.querySelectorAll('[data-time]').forEach(b=>b.addEventListener('click',()=>{attendance.elements.time.value=b.dataset.time;evaluate()}));
  evaluate();
}
const support = document.querySelector('#support-lab');
if(support){
  const log=support.querySelector('.conversation'), greeting=log.firstElementChild.cloneNode(true);
  const samples={
    track:['Your sample order Q-1042 left the warehouse. It is due tomorrow.','Order lookup','The service needs an authenticated customer and an order belonging to that account.'],
    returns:['In this example, you can request a return within seven days of delivery. Keep the original packaging.','Policy retrieval','A sample returns guide supplies the seven-day rule. The application searches indexed text and checks the order separately.'],
    telugu:['మీ నమూనా ఆర్డర్ Q-1042 గిడ్డంగి నుంచి బయలుదేరింది. రేపు చేరే అవకాశం ఉంది.','Order lookup in Telugu','This is a prewritten translation of the example order status. The customer and order stay the same.'],
    agent:['I’ve prepared a sample handoff with your order number and conversation. No real ticket was sent.','Escalation','The service can attach the conversation to a ticket. This illustration stays on the page.']
  };
  support.querySelectorAll('[data-query]').forEach(b=>b.addEventListener('click',()=>{
    const [reply,heading,source]=samples[b.dataset.query];
    for(const [style,line] of [['question',b.textContent],['answer',reply]]){
      const message=document.createElement('p');message.className=style;message.textContent=line;
      if(b.lang)message.lang=b.lang;
      log.append(message);
    }
    while(log.children.length>13)log.children[1].remove();
    log.scrollTop=log.scrollHeight;
    showResult(support,'info',heading,source);
  }));
  document.getElementById('clear-chat').addEventListener('click',()=>{log.replaceChildren(greeting.cloneNode(true));showResult(support,'info','How the answer is grounded','Pick a question to see the kind of evidence the service needs.')});
}
const plot=document.getElementById('plot-lab');
if(plot){
  const update=()=>{
    const w=+plot.elements.water.value,d=+plot.elements.drain.value;
    const water=w<30?30:w<60?12:0, drain=d<15?25:d<30?10:0, zone=plot.elements.zone.checked?35:0;
    const score=Math.max(0,100-water-drain-zone);
    document.getElementById('water-value').value=w+' m';
    document.getElementById('drain-value').value=d+' m';
    document.getElementById('plot-value').textContent=score+' / 100';
    document.getElementById('plot-meter').style.width=score+'%';
    showResult(plot,water||drain||zone?'hold':'info',score+' points in this example',
      'Deductions for water, drainage and the boundary are '+water+', '+drain+' and '+zone+' points respectively. The sample buffers are 30 m and 15 m.','Illustrative values only. Additional checks in the backend are omitted.');
  };
  plot.addEventListener('input',update);
  plot.addEventListener('reset',()=>setTimeout(update,0));
  plot.addEventListener('submit',e=>{e.preventDefault();update()});update();
}
const register=document.getElementById('register-lab');
if(register){
  const rows=register.querySelector('tbody');let total=0;
  register.addEventListener('submit',e=>{
    e.preventDefault();const id=register.elements.identity.value;
    if(!id)return showResult(register,'hold','No match','The numeric label has no associated PIN. No entry was added.');
    const row = rows.insertRow(0);
    const at=new Date(Date.UTC(2026,0,8,9,0,total++*5));
    [id,at.toISOString().slice(0,10),at.toISOString().slice(11,19)].forEach(v=>row.insertCell().textContent=v);
    if(rows.children.length>5)rows.lastElementChild.remove();
    showResult(register,'ok',total===1?'1 row recorded':total+' rows recorded','The register shows up to five recent rows. Repeated matches create repeated entries in this version.');
  });
  register.addEventListener('reset',()=>{total=0;rows.replaceChildren();showResult(register,'info','Register cleared','These sample records stay in the current page.')});
}
const promptLab=document.getElementById('prompt-lab');
if(promptLab){
  const copy=document.getElementById('copy-prompt');
  const motion={
    'Slow push in':'Dolly slowly toward the subject as the focus shifts from the foreground to the smallest visible detail.',
    'Wide tracking shot':'Track alongside the action in a wide shot. Let distant lights move more slowly than nearby objects.',
    'Overhead glide':'Glide overhead in one continuous shot, gradually revealing the shape of the surrounding city.'
  };
  promptLab.addEventListener('submit',e=>{
    e.preventDefault();
    const scene=promptLab.elements.topic.value.trim();
    copy.hidden=!scene;copy.textContent='Copy text';
    if(!scene)return showResult(promptLab,'hold','Add a scene','Start with a short description.');
    showResult(promptLab,'ok','Local prompt',scene.replace(/[.\s]+$/,'')+'. '+motion[promptLab.elements.motion.value]+' Use teal neon reflections, soft amber light and subtle holographic signs to create a futuristic atmosphere. Keep the motion natural and the subject in sharp focus.');
  });
  copy.addEventListener('click',async()=>{
    const p=promptLab.querySelector('.demo-result p');
    try{await navigator.clipboard.writeText(p.textContent);copy.textContent='Copied'}
    catch{const r=document.createRange();r.selectNodeContents(p);window.getSelection().removeAllRanges();window.getSelection().addRange(r);copy.textContent='Text selected'}
  });
}
const prototypeLab=document.getElementById('prototype-lab');
if(prototypeLab){
  const tiles=Array.from(prototypeLab.querySelectorAll('button'));
  tiles.forEach((b,i)=>b.addEventListener('click',()=>{
    tiles.forEach(el=>el.setAttribute('aria-pressed',String(el===b)));
    showResult(prototypeLab,'info',b.textContent,i===0?'The dashboard requests the chat fragment. Its destination class is still empty.':'The '+b.textContent+' tile provides tap feedback. There is no destination wired to this shortcut yet.');
  }));
}

// Keep the enlarged view and the inline tour on the same selection.
const box=document.getElementById('lightbox');
if(box){
  const stage=box.querySelector('.lightbox-viewport');
  const zoom=box.querySelector('#zoom');
  const large=box.querySelector('img');
  let active=null;
  function fit(full){
    stage.classList.toggle('natural',full);
    zoom.textContent=full?'Fit image':'Actual size';
    zoom.setAttribute('aria-pressed',String(full));
    stage.scrollTop=0;stage.scrollLeft=0;
  }
  function updateBox(){
    const source=active.querySelector('.open-visual img');
    large.alt=source.alt;
    large.src=source.src;
    document.getElementById('lightbox-title').textContent=source.alt;
    const position=active.querySelector('.viewer-position');
    box.querySelector('.pager').hidden=!position;
    box.querySelector('.viewer-position').textContent=position?position.textContent:'';
    fit(false);
  }
  function render(viewer){
    const sel=viewer.querySelector('select');
    if(!sel)return;
    const choice=sel.selectedOptions[0];
    const img=viewer.querySelector('.open-visual img');
    const note=viewer.querySelector('.viewer-note');
    img.alt=choice.textContent;img.src=choice.value;
    viewer.dataset.wide=choice.dataset.wide;
    if(note)note.textContent=choice.dataset.note;
    viewer.querySelector('.viewer-position').textContent=(sel.selectedIndex+1)+' / '+sel.length;
    if(active===viewer&&box.open)updateBox();
  }
  function move(viewer,delta){
    const sel=viewer.querySelector('select');
    if(!sel)return;
    sel.selectedIndex=(sel.selectedIndex+delta+sel.length)%sel.length;
    render(viewer);
  }
  document.querySelectorAll('[data-viewer]').forEach(viewer=>{
    const select=viewer.querySelector('select');
    if(select){
      select.addEventListener('change',()=>render(viewer));
      viewer.querySelectorAll('[data-step]').forEach(b=>b.addEventListener('click',()=>move(viewer,Number(b.dataset.step))));
      // Reconcile any form selection the browser restored on history navigation.
      window.addEventListener('pageshow',()=>render(viewer));
    }
    viewer.querySelectorAll('.open-visual,.enlarge').forEach(btn=>btn.addEventListener('click',()=>{
      active=viewer;updateBox();box.showModal();document.documentElement.classList.add('visual-open');
      box.querySelector('.close-visual').focus({preventScroll:true});
    }));
  });
  box.querySelectorAll('[data-step]').forEach(btn=>btn.addEventListener('click',()=>move(active,Number(btn.dataset.step))));
  zoom.addEventListener('click',()=>fit(!stage.classList.contains('natural')));
  box.addEventListener('keydown',e=>{
    if(stage.classList.contains('natural'))return;
    if(e.key==='ArrowRight'||e.key==='ArrowLeft'){e.preventDefault();move(active,e.key==='ArrowRight'?1:-1)}
  });
  box.querySelector('.close-visual').addEventListener('click',()=>box.close());
  box.addEventListener('close',()=>{active=null;document.documentElement.classList.remove('visual-open');large.removeAttribute('src')});
  box.addEventListener('click',e=>{if(e.target===box)box.close()});
}
