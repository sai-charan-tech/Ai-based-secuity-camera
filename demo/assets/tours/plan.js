"use strict";
// Orthographic canvas option for devices without hardware WebGL.
window.projectPlan=(box,kind,ready)=>{
  const map=kind==='nirman', c=document.createElement('canvas'), g=c.getContext('2d'), $=id=>document.getElementById(id);
  box.append(c);
  let az=-.36, tilt=.5, start, last=-1e6, event=null, clock=0, tint='#fc575e', mx=10, floors=4;
  const pt=([x,y,z])=>[(x*Math.cos(az)-z*Math.sin(az)),(x*Math.sin(az)+z*Math.cos(az))*tilt-y];
  function path(points,color,stroke){
    g.beginPath();points.map(pt).forEach(([x,y],i)=>i?g.lineTo(x,y):g.moveTo(x,y));g.closePath();
    g.fillStyle=color;g.fill();if(stroke){g.strokeStyle=stroke;g.lineWidth=.06;g.stroke()}
  }
  function disc(x,y,z,r,color,stroke){
    path(Array.from({length:80},(_,i)=>[x+r*Math.sin(i*Math.PI/40),y,z+r*Math.cos(i*Math.PI/40)]),color,stroke);
  }
  function block(x,y,z,w,h,l,top,side,front){
    const a=[x,y,z],b=[x+w,y,z],d=[x,y,z+l],e=[x+w,y,z+l];
    const lift=([xx,yy,zz])=>[xx,yy+h,zz];
    const [p,q,r,s]=[a,b,d,e].map(lift);
    path(az>0?[b,e,s,q]:[a,d,r,p],side);
    path(Math.cos(az)>0?[d,e,s,r]:[a,b,q,p],front);
    path([p,q,s,r],top,'#fff5');
  }
  function paint(){
    const scale=Math.min(c.width/39,c.height/28);
    g.setTransform(scale,0,0,scale,c.width/2,c.height*.56);g.clearRect(-150,-150,300,300);
    if(map){
      block(-15,-1,-11,30,.85,22,'#32644e','#1b3b39','#245141');
      for(let i=0;i<30;i+=2)path([[i-15,0,-11],[i-15,0,11]],'transparent','#abd9bb55');
      for(let i=0;i<22;i+=2)path([[-15,0,i-11],[15,0,i-11]],'transparent','#abd9bb55');
      disc(-5,0,0,10,'#e9bd454f','#efcb80');disc(-5,0,0,7,'#f77c6287','#ff8f83');disc(-5,0,0,4,'#268abc','#65d1ff');
      for(let j=1;j<4;j++)disc(-5,0,0,j,'#2382aa28','#b9f8ff60');
      block(mx-1.9,0,-1.9,3.8,.16,3.8,tint,'#183c30','#19352d');
      for(let i=0;i<floors;i++)block(mx-1,.25+i*.55,-1,2,.5,2,'#f6faff','#8e9dbe','#c5d8e6');
    }else{
      block(-14,-.3,-9,28,.25,18,'#36171d','#190b10','#41151f');
      for(let x=-14;x<=14;x+=2)path([[x,0,-9],[x,0,9]],'transparent','#95363d');
      for(let z=-9;z<=9;z+=2)path([[-14,0,z],[14,0,z]],'transparent','#95363d');
      path([[-14,0,-9],[14,0,-9],[14,8,-9],[-14,8,-9]],'#230e19','#663142');
      block(-10,0,-8.9,3,5.8,.3,'#955050','#552730','#682936');
      block(-6,5.9,-7.5,2.5,1.6,1.65,'#f0f3ff','#8c9ba7','#ced0da');
      block(-5.2,6.1,-5.85,1.15,1,1.1,'#678','#212635','#081825');
      disc(1,.1,1,4,tint+'38',tint);path([[-4.65,6.6,-5],[-3,0,1],[5,0,1]],tint+'35');
      if(event){
        const x=event.x;
        disc(x,0,1,.94,'#110c18b0');
        block(x-.52,0,1,.95,1.35,.5,'#242438','#1d1e31','#292c4b');
        block(x-.69,1.24,.88,1.3,1.57,.76,'#7496c3','#203789',event.owner?'#548dff':'#717380');
        const [u,v]=pt([x,3.47,1.15]);g.fillStyle='#f0be99';g.beginPath();g.arc(u,v,.58,0,7);g.fill();
        if(event.result){g.strokeStyle=tint;g.lineWidth=.15;g.strokeRect(u-1,v-1,2,2)}
      }
    }
  }
  function resize(){
    const d=Math.min(devicePixelRatio,2);c.width=box.clientWidth*d;c.height=box.clientHeight*d;c.style.width='100%';c.style.height='100%';paint()
  }
  new ResizeObserver(resize).observe(box);resize();
  box.onpointerdown=e=>{start=[e.clientX,e.clientY,az,tilt];box.setPointerCapture(e.pointerId)};
  box.onpointermove=e=>{if(!start)return;az=start[2]+(e.clientX-start[0])*.008;tilt=Math.max(.23,Math.min(.8,start[3]+(e.clientY-start[1])*.003));paint()};
  box.onlostpointercapture=()=>start=null;
  box.onkeydown=e=>{if(!e.key.startsWith('Arrow'))return;e.preventDefault();az+=e.key==='ArrowLeft'?-.12:e.key==='ArrowRight'?.12:0;tilt=Math.max(.25,Math.min(.8,tilt+(e.key==='ArrowDown'?-.04:e.key==='ArrowUp'?.04:0)));paint()};
  const steps=[...document.querySelectorAll('.stp span')];
  function reset(){
    az=-.36;tilt=.5;tint='#fc575e';event=null;last=-1e6;cancelAnimationFrame(clock);
    if(!map){
      $('bo').disabled=$('bs').disabled=false;$('log').innerHTML='<li>Waiting for someone to walk in…</li>';$('hud').textContent='';
      $('cdb').style.width='0%';$('cdt').textContent='Alerts are ready.';steps.forEach(x=>x.classList.remove('on'));
    }
    paint();
  }
  box.addEventListener('reset-orbit',reset);
  if(map)return ready({place(d,f,hex){mx=-1+d*.03;floors=f;tint='#'+hex.toString(16).padStart(6,'0');paint()}});
  const note=message=>{const li=document.createElement('li');li.textContent=message;$('log').prepend(li);if($('log').children.length>16)$('log').lastElementChild.remove();$('log').scrollTop=0};
  function tick(t){
    if(event){
      const ms=Math.max(0,t-event.begin),k=event.owner;
      event.x=1+10*Math.max(0,1-ms/2550);
      if(ms>2500 && ms<3800)$('hud').textContent='Face seen '+Math.min(3,Math.floor((ms-2500)/430)+1)+' of 3';
      if(ms>=3800&&!event.sent){event.sent=true;tint='#ffd563';note('Frame acknowledged. Checking the sample via /api/alert.');$('hud').textContent='Checking…'}
      if(ms>=4700&&!event.result){
        event.result=true;tint=k?'#61e793':'#ff5050';
        $('hud').textContent=k?'Owner · known':'Unknown visitor';
        if(k)note('Known face. No alarm.');
        else if(t-last>=15000){last=t;note('Unknown face. The app would trigger an alarm and save a clip.')}
        else note('The 15 s cooldown is still active.');
      }
      steps.forEach((x,i)=>{x.classList.toggle('on',ms>=[2500,3800,4400,4700][i]);x.style.setProperty('--c',tint)});
      if(ms>8300){event=null;$('bo').disabled=$('bs').disabled=false}
      paint();
    }
    const remaining=Math.max(0,15000-(t-last));
    $('cdb').style.width=remaining/150+'%';$('cdt').textContent=remaining?'Next alert allowed in '+Math.ceil(remaining/1000)+' s.':'Alerts are ready.';
    if(event||remaining)clock=requestAnimationFrame(tick);
  }
  ready(k=>{
    if(event)return;
    cancelAnimationFrame(clock);az=-.36;tilt=.50;event={owner:k==='o',x:11,begin:performance.now()};tint='#ffcc70';
    $('bo').disabled=$('bs').disabled=true;$('hud').textContent='';
    if($('log').textContent.includes('Waiting for'))$('log').replaceChildren();
    note((event.owner?'Owner':'Stranger')+' walks into view.');clock=requestAnimationFrame(tick);
  });
};
