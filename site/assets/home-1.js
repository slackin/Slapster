// The recording and the shelf on the home page. Everything else works without this.
(() => {
  document.documentElement.classList.add("js");
  const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;

  const video = document.querySelector("video");
  const pause = document.querySelector(".hero .phone button");
  if (video && pause) {
    const label = () => { pause.textContent = video.paused ? "Play" : "Pause"; };
    pause.hidden = false;
    pause.addEventListener("click", () => (video.paused ? video.play() : video.pause()));
    video.addEventListener("play", label);
    video.addEventListener("pause", label);
    label();
    if (!calm) video.play().catch(() => {});
  }

  const buttons = [...document.querySelectorAll(".server button")];
  const slots = [...document.querySelectorAll(".player li")];
  const said = document.querySelector(".said");
  const count = document.querySelector(".player h3 span");

  /** Shows what is on the player, and how a record gets there or leaves. */
  function toggle(button) {
    const cover = button.querySelector("img");
    const name = cover.alt;
    const isThere = button.getAttribute("aria-pressed") === "true";
    if (isThere) {
      const slot = slots.find((s) => s.dataset.name === name);
      slot.replaceChildren();
      slot.classList.remove("full");
      delete slot.dataset.name;
    } else {
      const slot = slots.find((s) => !s.dataset.name);
      const copy = cover.cloneNode();
      slot.dataset.name = name;
      slot.append(copy);
      slot.classList.add("full");
      if (!calm && copy.animate) {
        const from = cover.getBoundingClientRect();
        const to = copy.getBoundingClientRect();
        const x = from.left - to.left;
        const y = from.top - to.top;
        copy.animate(
          [
            { transform: `translate(${x}px, ${y}px)` },
            { transform: `translate(${x / 2}px, ${y / 2 - 40}px) rotate(8deg)`, offset: 0.5 },
            { transform: "none" },
          ],
          { duration: 520, easing: "cubic-bezier(.3,.1,.2,1)" },
        );
      }
    }
    button.setAttribute("aria-pressed", String(!isThere));
    const total = slots.filter((s) => s.dataset.name).length;
    count.textContent = total === 1 ? "1 album" : `${total} albums`;
    said.textContent = isThere
      ? `${name} is off the player again. The original never left your server.`
      : total === slots.length
        ? "That’s the whole shelf. Slapster can do that in one tap too: “Download this folder”."
        : `Got it. ${name} now plays without Wi-Fi, and has a check mark so you won’t download it twice.`;
  }
  buttons.forEach((button) => button.addEventListener("click", () => toggle(button)));
})();
