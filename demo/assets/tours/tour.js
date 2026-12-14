"use strict";
(() => {
  const el = id=>document.getElementById(id);
  const on = ()=>document.documentElement.dataset.motion==='on';
  const video = el('back-film');
  if (video) {
    let visible=false;
    function sync(){
      if(!visible || document.hidden || !on() || el('intro-dialog').open || navigator.connection?.saveData) return video.pause();
      if(!video.hasAttribute('src')) video.src=video.dataset.src;
      video.muted=true;
      video.play().catch(()=>{ /* Keep the local poster on autoplay-restricted devices. */ });
    }
    new IntersectionObserver(([e])=>{visible=e.isIntersecting; sync()}).observe(video);
    for(const type of ['portfolio-motion','intro-visibility','visibilitychange'])document.addEventListener(type,sync);
  }
  const stage=el('stage'), ring=el('ring'), frames=[...ring.children], n=frames.length;
  let turn=0, autoplay=on(), visible=false, playback=0, samples=0;
  ring.style.setProperty('--step',360/n+'deg');
  function show(next){
    turn=next;
    const index=(turn%n+n)%n;
    const card=frames[index];
    ring.style.setProperty('--rot',(-turn*360/n)+'deg');
    frames.forEach((e,i)=>e.classList.toggle('on',i===index));
    el('pos').textContent=(index+1)+' / '+n;
    el('cap').textContent=card.dataset.title;
    el('caption-text').textContent=card.dataset.copy;
    el('file-tags').replaceChildren(...[card.dataset.file,card.dataset.route].filter(Boolean).map(name=>{
      const tag=document.createElement('span');tag.textContent=name;return tag;
    }));
    clearInterval(samples);
    const counter=card.querySelector('#cn');
    if(counter) {
      let total=on()?0:300;counter.textContent=total;
      if(on())samples=setInterval(()=>{total+=12;counter.textContent=total;if(total>=300)clearInterval(samples)},100);
    }
    if (on()) for(const a of card.getAnimations({subtree:true})) {
      if(a.animationName && a.effect.getTiming().iterations!==Infinity)a.currentTime=0;
    }
  }
  function play(){
    clearInterval(playback);
    el('pp').textContent=autoplay?'Pause':'Play';
    el('cap').setAttribute('aria-live',autoplay?'off':'polite');
    if(visible && autoplay && !document.hidden && !el('carousel').hidden)
      playback=setInterval(()=>show(turn+1),5100);
  }
  function move(by){autoplay=false;play();show(turn+by)}
  el('prev').onclick=()=>move(-1);
  el('next').onclick=()=>move(1);
  el('pp').onclick=()=>{autoplay=!autoplay;play()};
  stage.addEventListener('keydown',e=>{
    if(['ArrowLeft','ArrowRight'].includes(e.key)){e.preventDefault();move(e.key==='ArrowLeft'?-1:1)}
  });
  let start;
  stage.onpointerdown=e=>{start=e.clientX;stage.setPointerCapture(e.pointerId)};
  stage.onpointerup=e=>{
    const d=e.clientX-start;
    if(Math.abs(d)>30)move(-Math.sign(d));
    else if(Math.abs(d)<6){
      const item=document.elementFromPoint(e.clientX,e.clientY)?.closest('.it');
      if(item){
        let diff=frames.indexOf(item)-(turn%n+n)%n;
        if(diff>n/2)diff-=n;if(diff<-n/2)diff+=n;
        if(diff)move(diff);
      }
    }
    start=undefined;
  };
  stage.onpointercancel=()=>{start=undefined};
  stage.ondragstart=()=>false;
  function mode(flat){
    el('mode-tour').setAttribute('aria-pressed',String(!flat));
    el('mode-flat').setAttribute('aria-pressed',String(flat));
    el('carousel').hidden=flat;el('flat').hidden=!flat;
    const select=el('flat').querySelector('select');
    if(select && document.body.classList.contains('attendance')){
      if(flat){select.selectedIndex=(turn%n+n)%n;select.dispatchEvent(new Event('change'))}
      else show(select.selectedIndex);
    }
    play();
  }
  el('mode-tour').onclick=()=>mode(false);
  el('mode-flat').onclick=()=>mode(true);
  new IntersectionObserver(([e])=>{visible=e.isIntersecting;play()},{threshold:.24}).observe(stage);
  document.addEventListener('visibilitychange',play);
  document.addEventListener('portfolio-motion',()=>{autoplay=on();play();if(!on())clearInterval(samples)});
  show(0);play();
  const path=[...document.querySelectorAll('#path .flow .n')];
  const choices=[...document.querySelectorAll('[data-p]')];
  let tick=0, inView=false, sequence=[];
  if(choices.length){
    const notes=['The order ID points to a customer record in MySQL.','The store’s return rules come from policy search.','The refund record and the refund policy both matter here.'];
    function trace(b){
      sequence.forEach(clearTimeout);
      choices.forEach(item=>item.setAttribute('aria-pressed',String(b===item)));
      path.forEach(x=>x.classList.remove('on'));
      el('out').textContent=notes[choices.indexOf(b)];
      sequence=b.dataset.p.split(',').map((i,j)=>setTimeout(()=>path[i].classList.add('on'),on()?330*j:0));
    }
    choices.forEach(b=>b.onclick=()=>trace(b));
    document.querySelectorAll('[data-query]').forEach(b=>b.addEventListener('click',()=>{
      if(b.dataset.query!=='agent')trace(choices[b.dataset.query==='returns'?1:0]);
    }));
    el('clear-chat').addEventListener('click',()=>{
      sequence.forEach(clearTimeout);path.forEach(x=>x.classList.remove('on'));
      choices.forEach(b=>b.setAttribute('aria-pressed','false'));el('out').textContent='Pick a question to light up its path.';
    });
  }else{
    new IntersectionObserver(([e])=>inView=e.isIntersecting).observe(el('path'));
    setInterval(()=>{if(!inView||!on()||document.hidden)return;path.forEach((x,i)=>x.classList.toggle('on',tick%path.length===i));tick++},1350);
  }
  const coin=el('coin');
  if(el('credit-time')){
    const slider=el('credit-time'), time=el('check-time'), entries=el('entries');
    function indicator(){
      const [h,m]=time.value.split(':').map(Number);
      const t=h*60+m;
      const out=+el('distance').value>1200||!Number.isFinite(t)||t<420||t>=1080||entries.value==='2'||(entries.value==='1'&&t<480);
      const value=out?0:entries.value==='0'||t<660?.25:t<840?.5:1;
      coin.textContent=out?'—':value.toFixed(2);
      coin.style.setProperty('--p',100*value+'%');
      el('credit-copy').textContent=(entries.value==='1'?'Check-out at ':'Server time ')+(time.value||'—');
      slider.value=Number.isFinite(t)?t:480;
      slider.disabled=entries.value!=='1';
    }
    slider.oninput=()=>{
      const t=+slider.value;
      time.value=String(Math.floor(t/60)).padStart(2,'0')+':'+String(t%60).padStart(2,'0');
      time.dispatchEvent(new Event('input',{bubbles:true}));
    };
    el('attendance-lab').addEventListener('portfolio-result',indicator);indicator();
  }
  if(el('gap')){
    const gap=el('gap');
    function cooldown(){
      const val=+gap.value;
      coin.style.setProperty('--p',Math.min(100,100*val/15)+'%');
      coin.textContent=val+' s';
      el('cooldown-readout').textContent=val<15?(15-val)+(val===14?' second':' seconds')+' remaining':'Cooldown complete';
    }
    gap.addEventListener('input',cooldown);cooldown();
  }
})();
