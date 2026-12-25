(() => {
 const root = document.documentElement;
 const reduced = matchMedia('(prefers-reduced-motion: reduce)');
 const clamp = value => Math.max(0, Math.min(1, value));
 const watch = (list, options, seen) => {
   const observer = new IntersectionObserver(entries => entries.forEach(entry => seen(entry, observer)), options);
   list.forEach(item => observer.observe(item));
   return observer;
 };

 // Headings are sung once, when they come into view.
 watch([...document.querySelectorAll('.sing')], {threshold: .35, rootMargin: '0px 0px -10% 0px'}, (entry, observer) => {
   if (!entry.isIntersecting) return;
   entry.target.classList.add('sung');
   observer.unobserve(entry.target);
 });

 // Clips play only while they are on screen, wanted by their section, and nobody asked for stillness.
 const clips = [...document.querySelectorAll('video[data-clip]')];
 const facts = new WeakMap();
 let still = reduced.matches;
 function settle(clip) {
   const fact = facts.get(clip);
   if (!still && fact.seen && fact.wanted && !document.hidden) {
     if (clip.paused) { const started = clip.play(); if (started && started.catch) started.catch(() => {}); }
   } else if (!clip.paused) clip.pause();
 }
 function want(clip, wanted) {
   const fact = facts.get(clip);
   if (fact.wanted === wanted) return;
   fact.wanted = wanted;
   settle(clip);
 }
 clips.forEach(clip => { clip.muted = true; facts.set(clip, {seen: false, wanted: !clip.hasAttribute('data-clip-gate')}); });
 watch(clips, {threshold: .2}, entry => { facts.get(entry.target).seen = entry.isIntersecting; settle(entry.target); });
 document.addEventListener('visibilitychange', () => clips.forEach(settle));

 // One switch on every screen stops and starts all of them.
 const switches = [...document.querySelectorAll('[data-clip-host]')].map(host => {
   const button = document.createElement('button');
   button.type = 'button';
   button.className = 'clip-toggle';
   button.addEventListener('click', () => { still = !still; label(); clips.forEach(settle); });
   host.appendChild(button);
   return button;
 });
 function label() {
   switches.forEach(button => {
     button.setAttribute('aria-pressed', String(still));
     button.setAttribute('aria-label', still ? '화면 영상 재생' : '화면 영상 멈춤');
   });
 }
 label();
 reduced.addEventListener('change', () => { still = reduced.matches; label(); clips.forEach(settle); paint(); });

 // Tours: on a wide window every chapter's screen moves into one device that stays in place.
 document.querySelectorAll('[data-tour]').forEach(tour => {
   const stage = tour.querySelector('[data-tour-stage]');
   const chapters = [...tour.querySelectorAll('[data-chapter]')];
   const screens = chapters.map(chapter => chapter.querySelector('[data-media]'));
   const homes = screens.map(screen => screen.parentNode);
   const marks = [...tour.querySelectorAll('[data-tracklist] li')];
   const wide = matchMedia('(min-width: 900px)');
   let current = 0;
   function show(index) {
     current = index;
     const pinned = tour.classList.contains('is-pinned');
     chapters.forEach((chapter, n) => chapter.classList.toggle('is-current', n === index));
     marks.forEach((mark, n) => mark.classList.toggle('is-current', n === index));
     screens.forEach((screen, n) => {
       screen.classList.toggle('is-on', n === index);
       if (facts.has(screen)) { want(screen, !pinned || n === index); settle(screen); }
     });
   }
   function place() {
     tour.classList.toggle('is-pinned', wide.matches);
     screens.forEach((screen, n) => (wide.matches ? stage : homes[n]).appendChild(screen));
     show(current);
   }
   watch(chapters, {rootMargin: '-46% 0px -46% 0px'}, entry => { if (entry.isIntersecting) show(chapters.indexOf(entry.target)); });
   wide.addEventListener('change', place);
   place();
 });

 // The equalizer takes the shape of the tone that is pressed.
 document.querySelectorAll('[data-eq]').forEach(eq => {
   const bars = [...eq.querySelectorAll('.eq-bars i')];
   const tones = [...eq.querySelectorAll('[data-shape]')];
   let touched = false;
   bars.forEach((bar, n) => bar.style.setProperty('--i', n));
   function shape(tone) {
     const heights = tone.dataset.shape.split(',');
     bars.forEach((bar, n) => bar.style.setProperty('--h', heights[n]));
     tones.forEach(other => other.setAttribute('aria-pressed', String(other === tone)));
   }
   tones.forEach(tone => tone.addEventListener('click', () => { touched = true; shape(tone); }));
   watch([eq], {threshold: .6}, entry => {
     eq.classList.toggle('is-live', entry.isIntersecting);
     if (entry.isIntersecting && !touched && !reduced.matches) { touched = true; setTimeout(() => shape(tones[1]), 450); }
   });
 });

 // Steps that happen in order light up in order.
 watch([...document.querySelectorAll('[data-sequence]')], {threshold: .3}, (entry, observer) => {
   if (!entry.isIntersecting) return;
   entry.target.classList.add('is-seen');
   observer.unobserve(entry.target);
 });
 watch([...document.querySelectorAll('.link-graphic')], {threshold: .3}, entry => entry.target.classList.toggle('is-live', entry.isIntersecting));

 // Feature finder: every word typed must appear in a feature's name, description or search words.
 const finder = document.querySelector('[data-finder]');
 if (finder) {
   const groups = [...document.querySelectorAll('[data-groups] .group')];
   const rows = groups.map(group => [...group.querySelectorAll('dl > div')]);
   const words = rows.map(list => list.map(row => (row.textContent + ' ' + (row.dataset.k || '')).toLowerCase()));
   const count = document.querySelector('[data-finder-count]');
   const empty = document.querySelector('[data-finder-empty]');
   const total = rows.reduce((sum, list) => sum + list.length, 0);
   const find = () => {
     const typed = finder.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
     let shown = 0;
     groups.forEach((group, g) => {
       let hits = 0;
       rows[g].forEach((row, r) => { const hit = typed.every(word => words[g][r].includes(word)); row.hidden = !hit; if (hit) hits++; });
       group.hidden = !hits;
       shown += hits;
     });
     count.textContent = typed.length ? `${total}가지 중 ${shown}가지` : `모두 ${total}가지`;
     empty.hidden = shown > 0;
   };
   finder.addEventListener('input', find);
   find();
 }

 // Everything that follows the scroll position is painted in one frame.
 const seek = document.querySelector('.seek i');
 const unfold = document.querySelector('[data-unfold]');
 const track = unfold && unfold.querySelector('.unfold-track');
 const gate = unfold && unfold.querySelector('[data-clip-gate]');
 const drifting = [...document.querySelectorAll('[data-drift]')];
 let pending = 0;
 function paint() {
   pending = 0;
   const height = innerHeight;
   const reach = root.scrollHeight - height;
   if (seek) seek.style.setProperty('--p', reach > 0 ? clamp(scrollY / reach).toFixed(4) : '0');
   if (track) {
     const top = parseFloat(getComputedStyle(root).getPropertyValue('--nav')) || 62;
     const box = track.getBoundingClientRect();
     const travelled = clamp((top - box.top) / Math.max(1, box.height - (height - top)));
     // The device rests closed at the start and open at the end, and turns in between.
     const turn = reduced.matches ? 1 : clamp((travelled - .1) / .62);
     const open = turn * turn * (3 - 2 * turn);
     unfold.style.setProperty('--open', open.toFixed(4));
     if (gate) want(gate, open > .985);
   }
   drifting.forEach(figure => {
     if (reduced.matches) { figure.style.removeProperty('--dy'); return; }
     const box = figure.parentNode.getBoundingClientRect();
     const offset = clamp(((box.top + box.height / 2) / height + .5) / 2) * 2 - 1;
     figure.style.setProperty('--dy', (offset * Number(figure.dataset.drift)).toFixed(1) + 'px');
   });
 }
 const ask = () => { if (!pending) pending = requestAnimationFrame(paint); };
 addEventListener('scroll', ask, {passive: true});
 addEventListener('resize', ask, {passive: true});
 addEventListener('pageshow', ask);
 paint();
})();
