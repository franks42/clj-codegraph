// Map: point at (or tab to) a namespace to see its neighbours. "/" jumps to the search.
const map = document.querySelector(".map");
if (map) {
  const chips = [...map.querySelectorAll(".chip")];
  const names = (chip, key) => new Set(chip.dataset[key].split(" "));
  const clear = () => {
    map.classList.remove("active");
    chips.forEach((c) => c.classList.remove("self", "uses", "used"));
  };
  const show = (chip) => {
    clear();
    const uses = names(chip, "uses"), usedBy = names(chip, "usedBy");
    map.classList.add("active");
    chips.forEach((c) => {
      if (c === chip) c.classList.add("self");
      else if (uses.has(c.dataset.ns)) c.classList.add("uses");
      else if (usedBy.has(c.dataset.ns)) c.classList.add("used");
    });
  };
  chips.forEach((c) => {
    c.addEventListener("mouseenter", () => show(c));
    c.addEventListener("focus", () => show(c));
    c.addEventListener("mouseleave", clear);
    c.addEventListener("blur", clear);
  });
}
document.addEventListener("keydown", (e) => {
  if (e.key === "/" && !e.metaKey && !e.ctrlKey && document.activeElement.tagName !== "INPUT") {
    e.preventDefault();
    document.querySelector("input[type=search]").select();
  }
});
// Reading level: one choice for every explanation, kept across pages. A block
// that lacks the chosen level shows the nearest one it has.
document.documentElement.classList.add("js");
const order = ["101", "201", "301", "ai"];
const nearest = (have, want) =>
  [...order].sort((a, b) => Math.abs(order.indexOf(a) - order.indexOf(want)) - Math.abs(order.indexOf(b) - order.indexOf(want))
                            || order.indexOf(b) - order.indexOf(a))
            .find((l) => have.includes(l));
const showLevel = (want) => {
  document.querySelectorAll(".explain").forEach((block) => {
    const level = nearest(block.dataset.levels.split(" "), want);
    block.dataset.shown = level;
    block.querySelectorAll(".level").forEach((p) => p.classList.toggle("shown", p.dataset.level === level));
    block.querySelectorAll(".levels button").forEach((b) => b.setAttribute("aria-pressed", String(b.dataset.level === level)));
  });
};
let level = "201";
try { level = localStorage.getItem("cg-level") || level; } catch (_) {}
showLevel(level);
document.querySelectorAll(".levels button").forEach((b) =>
  b.addEventListener("click", () => {
    try { localStorage.setItem("cg-level", b.dataset.level); } catch (_) {}
    showLevel(b.dataset.level);
  }));
// A walk: one step at a time, with the picture, the code and the parts in step.
const walk = document.querySelector(".walk");
if (walk) {
  const steps = [...walk.querySelectorAll(".step")];
  steps.forEach((s) => s.removeAttribute("id")); // so that #step-3 selects a step without scrolling the page
  const [back, next] = walk.querySelectorAll(".walk-nav button");
  let at = 0;
  const centre = () => {
    const box = steps[at].querySelector(".scroll"), focus = steps[at].querySelector(".at-focus");
    if (box && focus) {
      box.scrollTop += focus.getBoundingClientRect().top - box.getBoundingClientRect().top - box.clientHeight / 3;
    }
  };
  const go = (i) => {
    at = Math.max(0, Math.min(steps.length - 1, i));
    steps.forEach((s, j) => s.classList.toggle("now", j === at));
    walk.querySelectorAll(".stop").forEach((s, j) => {
      s.classList.toggle("now", j === at);
      s.classList.toggle("done", j < at);
      if (j === at) s.setAttribute("aria-current", "step"); else s.removeAttribute("aria-current");
    });
    walk.querySelectorAll(".hop").forEach((h) => {
      const to = Number(h.dataset.to);
      h.classList.toggle("now", to === at);
      h.classList.toggle("done", to < at);
    });
    walk.querySelectorAll("[data-part]").forEach((c) => c.classList.toggle("here", c.dataset.part === steps[at].dataset.ns));
    walk.querySelector(".walk-count").textContent = `Step ${at + 1} of ${steps.length}`;
    back.disabled = at === 0;
    next.disabled = at === steps.length - 1;
    history.replaceState(null, "", `#step-${at + 1}`);
    centre();
    const map = walk.querySelector(".walk-map"), stop = map.querySelector(".stop.now circle");
    if (stop) map.scrollLeft += stop.getBoundingClientRect().left - map.getBoundingClientRect().left - map.clientWidth / 2;
  };
  const fromHash = () => (Number((location.hash.match(/^#step-(\d+)$/) || [])[1]) || 1) - 1;
  walk.querySelectorAll("[data-go]").forEach((b) => b.addEventListener("click", () => go(at + Number(b.dataset.go))));
  walk.querySelectorAll(".stop").forEach((s) =>
    s.addEventListener("click", (e) => { e.preventDefault(); go(Number(s.dataset.step)); }));
  walk.querySelectorAll(".levels button").forEach((b) => b.addEventListener("click", centre));
  window.addEventListener("hashchange", () => go(fromHash()));
  document.addEventListener("keydown", (e) => {
    if (e.metaKey || e.ctrlKey || e.altKey || document.activeElement.tagName === "INPUT") return;
    if (e.key === "ArrowRight") { e.preventDefault(); go(at + 1); }
    if (e.key === "ArrowLeft") { e.preventDefault(); go(at - 1); }
  });
  go(fromHash());
}
// Labels: the definition in a box of our own, at once, for the mouse and the keyboard.
const labelled = document.querySelectorAll(".label[title], .key[title]");
if (labelled.length) {
  const box = document.createElement("div");
  box.id = "label-tip";
  box.setAttribute("role", "tooltip");
  box.hidden = true;
  document.body.append(box);
  const hide = () => { box.hidden = true; };
  labelled.forEach((el) => {
    const text = el.title;
    el.removeAttribute("title");
    el.setAttribute("aria-describedby", "label-tip");
    const show = () => {
      box.textContent = text;
      box.hidden = false;
      const at = el.getBoundingClientRect(), own = box.getBoundingClientRect();
      const below = at.bottom + 6;
      box.style.left = `${Math.max(8, Math.min(at.left, document.documentElement.clientWidth - own.width - 8))}px`;
      box.style.top = `${below + own.height > window.innerHeight ? at.top - own.height - 6 : below}px`;
    };
    el.addEventListener("mouseenter", show);
    el.addEventListener("focus", () => { if (el.matches(":focus-visible")) show(); });
    el.addEventListener("mouseleave", hide);
    el.addEventListener("blur", hide);
  });
  document.addEventListener("keydown", (e) => { if (e.key === "Escape") hide(); });
  window.addEventListener("scroll", hide, true);
}
