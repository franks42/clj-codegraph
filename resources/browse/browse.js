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
