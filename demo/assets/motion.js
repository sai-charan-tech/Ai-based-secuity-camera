"use strict";

(() => {
  const root=document.documentElement;
  const media=matchMedia("(prefers-reduced-motion: reduce)");
  const finePointer=matchMedia("(hover: hover) and (pointer: fine)");
  const switcher=document.querySelector(".motion-switch");
  const key="charan-portfolio-motion";
  let preference=null;
  try{preference=localStorage.getItem(key);}catch{}
  function allowsMotion(){return root.dataset.motion==="on";}
  function applyMotion(){
    const enabled=preference==="on" || (preference!=="off" && !media.matches);
    root.dataset.motion=enabled?"on":"off";
    const label=enabled?"Pause animations":"Play animations";
    switcher.setAttribute("aria-label",label);
    switcher.title=label;
    const glyph=switcher.querySelector("use");
    glyph.setAttribute("href",glyph.getAttribute("href").split("#")[0]+(enabled?"#pause":"#play"));
    if(!enabled && typeof document.getAnimations==="function"){
      document.getAnimations().forEach(a=>{if(a.id==="portfolio-motion")a.cancel();});
    }
    document.dispatchEvent(new Event("portfolio-motion"));
  }
  switcher.hidden=false;
  switcher.addEventListener("click",()=>{
    preference=allowsMotion()?"off":"on";
    try{localStorage.setItem(key,preference);}catch{}
    applyMotion();
  });
  media.addEventListener("change",applyMotion);
  window.addEventListener("storage",event=>{if(event.key===key){preference=event.newValue;applyMotion();}});
  applyMotion();

  function reveal(el,delay=0) {
    if(!allowsMotion() || !el.animate)return;
    const frames = el.classList.contains("card-link") ? [{opacity:.58}, {opacity:1}] : [
      {opacity:.58,transform:"perspective(1100px) translate3d(0,24px,-18px) rotateX(4deg)"},
      {opacity:1,transform:"perspective(1100px) translate3d(0,0,0) rotateX(0deg)"}
    ];
    const a=el.animate(frames,{duration:660,delay,easing:"cubic-bezier(.19,.75,.17,1)",fill:"backwards"});
    a.id="portfolio-motion";
  }
  if("IntersectionObserver" in window){
    const elements=document.querySelectorAll(".section-head, .card-link, .coding-copy, .coding-panel, .about-top>div, .toolkit-label, .contact-grid>div, .case-hero>div, .flow-list li, .case-demo>div");
    const observer=new IntersectionObserver(entries=>{
      for(const e of entries){
        if(!e.isIntersecting)continue;
        observer.unobserve(e.target);
        const parent=e.target.closest(".project-card") || (e.target.matches(".flow-list li")?e.target:null);
        const delay=parent?Math.min(2,Array.from(parent.parentElement.children).indexOf(parent))*75:0;
        reveal(e.target,delay);
      }
    },{threshold:.07});
    elements.forEach(el=>observer.observe(el));

    const bar=document.querySelector(".difficulty-bar");
    if(bar)new IntersectionObserver(([entry],obs)=>{
      if(!entry.isIntersecting)return;
      obs.disconnect();
      if(allowsMotion()&&bar.animate){
        const a=bar.animate([{transform:"scaleX(.1)",opacity:.48},{transform:"scaleX(1)",opacity:1}],{duration:850,easing:"cubic-bezier(.2,.7,.25,1)"});
        a.id="portfolio-motion";
      }
    }).observe(bar);
  }
  const filters=document.querySelector(".filters");
  filters?.addEventListener("click",event=>{
    if(!event.target.closest("button"))return;
    requestAnimationFrame(()=>document.querySelectorAll(".project-card:not([hidden]) .card-link").forEach((el,i)=>reveal(el,i*65)));
  });
  const motionCards=document.querySelectorAll(".project-card,.portrait,.case-hero figure");
  motionCards.forEach(card=>{
    let rect=null,frame=0,x=0,y=0;
    function unset(){
      if(frame)cancelAnimationFrame(frame);
      frame=0;rect=null;card.classList.remove("tilting");
      for(const name of ["--tilt-x","--tilt-y","--light-x","--light-y","--art-x","--art-y"])card.style.removeProperty(name);
    }
    function paint(){
      frame=0;
      if(!rect||!allowsMotion()||!finePointer.matches)return;
      const nx=Math.max(-1,Math.min(1,(x-rect.left)/rect.width*2-1));
      const ny=Math.max(-1,Math.min(1,(y-rect.top)/rect.height*2-1));
      card.style.setProperty("--tilt-x",(ny*-5.5).toFixed(2)+"deg");
      card.style.setProperty("--tilt-y",(nx*7).toFixed(2)+"deg");
      card.style.setProperty("--light-x",(50+nx*50)+"%");
      card.style.setProperty("--light-y",(50+ny*50)+"%");
      card.style.setProperty("--art-x",(nx*4).toFixed(2)+"px");
      card.style.setProperty("--art-y",(ny*3).toFixed(2)+"px");
      card.classList.add("tilting");
    }
    card.addEventListener("pointermove",event=>{
      if(!allowsMotion()||!finePointer.matches||event.pointerType==="touch")return;
      rect ||= card.getBoundingClientRect();
      x=event.clientX;y=event.clientY;
      if(!frame)frame=requestAnimationFrame(paint);
    });
    card.addEventListener("pointerleave",unset);
    card.addEventListener("pointercancel",unset);
    document.addEventListener("portfolio-motion",unset);
  });

  const dialog=document.getElementById("intro-dialog");
  if(dialog && typeof dialog.showModal==="function"){
    const open=document.querySelector(".watch-intro");
    const video=dialog.querySelector("video");
    const close=dialog.querySelector(".close-intro");
    open.addEventListener("click",event=>{
      if(event.button!==0||event.metaKey||event.ctrlKey||event.shiftKey||event.altKey)return;
      event.preventDefault();
      dialog.showModal();
      root.classList.add("intro-open");
      if(video.readyState>0)video.currentTime=0;
      video.play().catch(()=>{ /* The native play control stays available. */ });
      close.focus({preventScroll:true});
      document.dispatchEvent(new Event("intro-visibility"));
    });
    close.addEventListener("click",()=>dialog.close());
    dialog.addEventListener("click",event=>{
      if(event.target!==dialog)return;
      const b=dialog.getBoundingClientRect();
      if(event.clientX<b.left||event.clientX>b.right||event.clientY<b.top||event.clientY>b.bottom)dialog.close();
    });
    dialog.addEventListener("close",()=>{
      video.pause();root.classList.remove("intro-open");
      dialog.querySelector("details").open=false;
      open.focus({preventScroll:true});
      document.dispatchEvent(new Event("intro-visibility"));
    });
    window.addEventListener("pagehide",()=>video.pause());
  }

  document.addEventListener("portfolio-result",event=>{
    if(!allowsMotion()||!event.target.animate)return;
    const a=event.target.animate([{transform:"perspective(600px) rotateX(-8deg) translateY(6px)",opacity:.7},{transform:"perspective(600px) rotateX(0deg)",opacity:1}],{duration:330,easing:"ease-out"});
    a.id="portfolio-motion";
  });
})();
