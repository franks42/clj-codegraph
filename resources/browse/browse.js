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
