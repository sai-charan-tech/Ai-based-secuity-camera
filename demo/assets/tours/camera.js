"use strict";
(()=>{
const $=s=>document.querySelector(s);
let RM=false;function motion(){RM=document.documentElement.dataset.motion==='off'}motion();document.addEventListener('portfolio-motion',motion);
const box=$('#gl'),fb=$('#fb'),fbl=$('#fbl'),fl=$('#fl'),bo=$('#bo'),bs=$('#bs');
let sim=null,lastAlert=-1e9,alarm=0,coneM=null;
const lg=h=>{const li=document.createElement('li');li.innerHTML='<b>'+new Date().toLocaleTimeString([],{hour:'2-digit',minute:'2-digit',second:'2-digit'})+'</b> '+h;const l=$('#log');if(l.firstChild&&l.firstChild.textContent.startsWith('Waiting'))l.innerHTML='';l.prepend(li);if(l.children.length>15)l.lastElementChild.remove();l.scrollTop=0};
const stp=n=>[...document.querySelectorAll('.stp span')].forEach((s,i)=>{s.classList.toggle('on',i<=n);s.style.setProperty('--c',n==3&&sim&&sim.k=='s'?'#ff3c3c':n==3?'#43a047':'#ffc107')});
const cone=(c,o)=>{if(coneM){coneM.color.setHex(c);coneM.opacity=o}};
const setFb=(c,t)=>{if(c){fb.style.setProperty('--c',c);fbl.textContent=t}};
let spawn=()=>{};
(function(){let R;try{const canvas=document.createElement('canvas');const context=canvas.getContext('webgl2',{antialias:true,alpha:true}) || canvas.getContext('webgl',{antialias:true,alpha:true});if(!context)throw Error('Use the canvas renderer');R=new THREE.WebGLRenderer({canvas,context,antialias:true,alpha:true})}catch(e){return renderPlan(box)}
R.setPixelRatio(Math.min(devicePixelRatio,1.7));box.appendChild(R.domElement);
const S=new THREE.Scene(),C=new THREE.PerspectiveCamera(38,1,.1,200),T=new THREE.Vector3(0,2.5,0),M=(c,r=.9)=>new THREE.MeshStandardMaterial({color:c,roughness:r});
S.add(new THREE.HemisphereLight(0xffd6d6,0x1a0808,.85));const D=new THREE.DirectionalLight(0xffffff,.6);D.position.set(6,14,10);S.add(D);const AL=new THREE.PointLight(0xff2020,0,40);AL.position.set(-7,6,-6);S.add(AL);
const fl0=new THREE.Mesh(new THREE.PlaneGeometry(30,20).rotateX(-Math.PI/2),M(0x1c0e0e));S.add(fl0);const gr=new THREE.GridHelper(30,30,0x7a1010,0x2d1212);gr.position.y=.01;S.add(gr);
const wall=new THREE.Mesh(new THREE.BoxGeometry(30,8,.3),M(0x170808));wall.position.set(0,4,-8);S.add(wall);const door=new THREE.Mesh(new THREE.BoxGeometry(3,5.2,.2),M(0x3a1818));door.position.set(-10,2.6,-7.8);S.add(door);
const P=new THREE.Vector3(-7,6.5,-7.2),tg=new THREE.Vector3(2,0,2),cg=new THREE.Group();cg.position.copy(P);
cg.add(new THREE.Mesh(new THREE.BoxGeometry(1.4,1,2.2),M(0xdddddd,.4)));const ln=new THREE.Mesh(new THREE.CylinderGeometry(.42,.42,.5,24).rotateX(Math.PI/2),M(0x111111,.3));ln.position.z=1.3;cg.add(ln);
const led=new THREE.Mesh(new THREE.SphereGeometry(.12,12,8),new THREE.MeshBasicMaterial({color:0xff2020}));led.position.set(.45,.58,-.4);cg.add(led);cg.lookAt(tg);S.add(cg);
const dir=tg.clone().sub(P),h=dir.length(),cg2=new THREE.ConeGeometry(4.6,h,40,1,true).translate(0,-h/2,0);coneM=new THREE.MeshBasicMaterial({color:0xff3c3c,transparent:true,opacity:.13,side:2,depthWrite:false});
const cm=new THREE.Mesh(cg2,coneM);cm.position.copy(P);cm.quaternion.setFromUnitVectors(new THREE.Vector3(0,-1,0),dir.normalize());S.add(cm);
spawn=k=>{if(sim)return;az=-.35;ca=.38;const g=new THREE.Group(),b=new THREE.Mesh(new THREE.CylinderGeometry(.45,.5,1.7,16),M(k=='o'?0x3a7bd5:0x2b2b2b)),hd=new THREE.Mesh(new THREE.SphereGeometry(.4,20,16),M(0xd9b08c,.7));b.position.y=1.5;hd.position.y=2.75;g.add(b,hd);g.position.set(12,0,6);S.add(g);
sim={k,g,hd,st:'walk',t0:performance.now(),n:0};bo.disabled=bs.disabled=true;stp(-1);lg('<b>'+(k=='o'?'Owner':'Stranger')+'</b> walks into view.')};
box.addEventListener('reset-orbit',()=>{
    if(sim){S.remove(sim.g);sim.g.children.forEach(child=>{child.geometry.dispose();child.material.dispose()});sim=null}
    lastAlert=-1e9;alarm=0;cone(0xff3c3c,.13);fb.style.display='none';fl.classList.remove('on');
    $('#hud').textContent='';bo.disabled=bs.disabled=false;stp(-1);
    $('#log').innerHTML='<li>Waiting for someone to walk in…</li>';
  });
function step(t){if(!sim)return;const s=sim,g=s.g,e=t-s.t0;
if(s.st=='walk'){const u=Math.min(1,e/2800);g.position.set(12-10*u,Math.abs(Math.sin(e/140))*.08,6-4*u);g.rotation.y=-1.3;if(u>=1){s.st='det';s.t0=t;cone(0xffc107,.18)}}
else if(s.st=='det'){const n=Math.min(3,1+Math.floor(e/450));if(n!=s.n){s.n=n;stp(0);$('#hud').textContent='Face seen '+n+' of 3'}if(e>1350){s.st='chk';s.t0=t;stp(1);$('#hud').textContent='';lg('Stream frame acknowledged. Checking the face via <b>/api/alert</b>.');setFb('#ffc107','Checking…')}}
else if(s.st=='chk'){if(e>900){stp(2);s.t0=t;s.st='res';if(s.k=='o'){setFb('#43a047','Owner · known');cone(0x43a047,.2);lg('Server says <b>known</b>. No alarm.')}else{setFb('#ff3c3c','UNKNOWN');cone(0xff3c3c,.32);if(t-lastAlert>=15000){lastAlert=t;alarm=t;lg('Server says <b>unknown</b>. The app would trigger an alarm.');lg('The clip would include 4 s before and 10 s after the event.')}else lg('Server says unknown. The 15 s cooldown is active.')}stp(3)}}
else if(s.st=='res'){if(e>5000){s.st='out';s.t0=t;cone(0xff3c3c,.13);alarm=0}}
else if(s.st=='out'){const u=Math.min(1,e/2200);g.position.set(2-14*u,0,2-5*u);if(u>=1){S.remove(g);g.children.forEach(o=>{o.geometry.dispose();o.material.dispose()});sim=null;bo.disabled=bs.disabled=false;stp(-1)}}}
let drift=1,az=-.36,ca=.36,rad=30,drag=0,lx=0,ly=0,vis=true;const V=new THREE.Vector3();
function size(){const w=box.clientWidth,hh=box.clientHeight;R.setSize(w,hh);C.aspect=w/hh;C.updateProjectionMatrix();rad=30/Math.min(1,w/hh*1.2)}new ResizeObserver(size).observe(box);size();
box.addEventListener('reset-orbit',()=>{az=-.36;ca=.36;drag=0});
box.onpointerdown=e=>{drag=1;lx=e.clientX;ly=e.clientY;box.setPointerCapture(e.pointerId)};box.onlostpointercapture=box.onpointercancel=box.onpointerup=()=>drag=0;
box.onkeydown=e=>{if(!e.key.startsWith('Arrow'))return;e.preventDefault();az+=e.key==='ArrowLeft'?-.16:e.key==='ArrowRight'?.16:0;ca=Math.min(1.2,Math.max(.18,ca+(e.key==='ArrowDown'?-.1:e.key==='ArrowUp'?.1:0)))};
box.onpointermove=e=>{if(!drag)return;az-=(e.clientX-lx)*.006;ca=Math.min(1.2,Math.max(.1,ca+(e.clientY-ly)*.004));lx=e.clientX;ly=e.clientY};
new IntersectionObserver(e=>vis=e[0].isIntersecting).observe(box);
(function loop(t){requestAnimationFrame(loop);if(!vis)return;if(!drag&&!RM&&!sim){az+=.001*drift;if(Math.abs(az)>=1.1)drift=az>0?-1:1;}if(az>1.13||az< -1.13)az=Math.max(-1.13,Math.min(1.13,az));C.position.set(T.x+rad*Math.cos(ca)*Math.sin(az),T.y+rad*Math.sin(ca),T.z+rad*Math.cos(ca)*Math.cos(az));C.lookAt(T);
step(t);const on=alarm&&t-alarm<5000;fl.classList.toggle('on',!!on&&!RM);AL.intensity=on&&!RM?(Math.sin(t/90)>0?1.6:.6):0;led.visible=RM||Math.sin(t/400)>-.3;
if(sim&&(sim.st=='chk'||sim.st=='res')){sim.hd.getWorldPosition(V);const d=C.position.distanceTo(V);V.project(C);const z=Math.max(40,2300/d);fb.style.display='block';fb.style.width=fb.style.height=z+'px';fb.style.transform='translate('+((V.x*.5+.5)*box.clientWidth-z/2)+'px,'+((-V.y*.5+.5)*box.clientHeight-z/2)+'px)'}else fb.style.display='none';
const rem=Math.max(0,15000-(t-lastAlert));$('#cdb').style.width=(rem/150)+'%';$('#cdt').textContent=rem>0&&lastAlert>0?'Next alert allowed in '+Math.ceil(rem/1000)+' s.':'Alerts are ready.';R.render(S,C)})(0)})();
$('#reset-scene').onclick=()=>box.dispatchEvent(new Event('reset-orbit'));bo.onclick=()=>spawn('o');bs.onclick=()=>spawn('s');


function renderPlan(box){window.projectPlan(box,"camera",controller=>{spawn=controller})}
})();
