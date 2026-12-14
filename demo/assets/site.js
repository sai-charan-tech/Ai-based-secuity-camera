"use strict";

document.documentElement.classList.add("js");

const menu = document.querySelector("#primary-menu");
const menuToggle = document.querySelector(".menu-toggle");

function setMenu(open) {
  menu.classList.toggle("is-open", open);
  menuToggle.setAttribute("aria-expanded", String(open));
  menuToggle.setAttribute("aria-label", open ? "Close navigation" : "Open navigation");
  const glyph = menuToggle.querySelector("use");
  glyph.setAttribute("href", glyph.getAttribute("href").split("#")[0] + (open ? "#x" : "#menu"));
}
menuToggle.addEventListener("click", () => setMenu(!menu.classList.contains("is-open")));
menu.addEventListener("click", event => {
  if (event.target.closest("a")) setMenu(false);
});
document.addEventListener("keydown", event => {
  if (event.key === "Escape" && menu.classList.contains("is-open")) {
    setMenu(false);
    menuToggle.focus();
  }
});
document.addEventListener("pointerdown", event => {
  if (menu.classList.contains("is-open") && !event.target.closest(".site-header")) setMenu(false);
});
window.matchMedia("(max-width: 720px)").addEventListener("change", () => setMenu(false));

const navigationLinks = Array.from(menu.querySelectorAll("[data-section]"));
const navigationSections = navigationLinks
  .map(link => document.getElementById(link.dataset.section))
  .filter(Boolean);
if (navigationSections.length) {
  let queued = false;
  function indicateSection() {
    queued = false;
    const readingLine = window.innerHeight * 0.42;
    let active = navigationSections.filter(section => section.getBoundingClientRect().top <= readingLine).at(-1);
    if (window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 3) {
      active = navigationSections.at(-1);
    }
    for (const link of navigationLinks) {
      if (link.dataset.section === active?.id) link.setAttribute("aria-current", "location");
      else link.removeAttribute("aria-current");
    }
  }
  const queueUpdate = () => {
    if (!queued) {
      queued = true;
      requestAnimationFrame(indicateSection);
    }
  };
  window.addEventListener("scroll", queueUpdate, {passive: true});
  window.addEventListener("resize", queueUpdate);
  indicateSection();
} else {
  menu.querySelector('[data-section="work"]').setAttribute("aria-current", "location");
}

const sceneSwitch = document.querySelector(".scene-switch");
if (sceneSwitch) {
  sceneSwitch.hidden = false;
  const hero = sceneSwitch.closest(".hero");
  const buttons = sceneSwitch.querySelectorAll("[data-view]");
  const workspaceImage = hero.querySelector("[data-src]");
  function loadWorkspace() {
    if (!workspaceImage.hasAttribute("src")) workspaceImage.src = workspaceImage.dataset.src;
  }
  for (const button of buttons) {
    if (button.dataset.view === "workspace") {
      button.addEventListener("pointerenter", loadWorkspace, {once:true});
      button.addEventListener("focus", loadWorkspace, {once:true});
    }
    button.addEventListener("click", () => {
      if (button.dataset.view === "workspace") loadWorkspace();
      hero.dataset.scene = button.dataset.view;
      hero.dispatchEvent(new CustomEvent("scenechange", {detail: button.dataset.view}));
      for (const option of buttons) option.setAttribute("aria-pressed", String(option === button));
    });
  }
}

const filters = document.querySelector(".filters");
if (filters) {
  filters.hidden = false;
  const projects = Array.from(document.querySelectorAll(".project-card"));
  for (const filter of filters.querySelectorAll("[data-filter]")) {
    filter.addEventListener("click", () => {
      for (const button of filters.querySelectorAll("button")) {
        button.setAttribute("aria-pressed", String(button === filter));
      }
      let count = 0;
      for (const project of projects) {
        project.hidden = filter.dataset.filter !== "all" && filter.dataset.filter !== project.dataset.group;
        if (!project.hidden) count++;
      }
      for (const section of document.querySelectorAll("[data-project-list]")) {
        section.hidden = !section.querySelector(".project-card:not([hidden])");
      }
      document.getElementById("filter-status").textContent = count + (count === 1 ? " project shown." : " projects shown.");
    });
  }
}

const copyEmail = document.querySelector(".copy-email");
if (copyEmail) {
  copyEmail.hidden = false;
  const status = document.querySelector(".copy-status");
  const glyph = copyEmail.querySelector("use");
  const original = glyph.getAttribute("href");
  let resetTimer;
  copyEmail.addEventListener("click", async () => {
    clearTimeout(resetTimer);
    try {
      await navigator.clipboard.writeText(copyEmail.dataset.email);
      glyph.setAttribute("href", original.split("#")[0] + "#check");
      status.textContent = "Email address copied.";
    } catch {
      const range = document.createRange();
      range.selectNodeContents(document.querySelector(".email-line a span"));
      const selection = window.getSelection();
      selection.removeAllRanges();
      selection.addRange(range);
      status.textContent = "Email selected. Use your device’s copy command.";
    }
    resetTimer = setTimeout(() => {
      status.textContent = "";
      glyph.setAttribute("href", original);
    }, 4500);
  });
}
