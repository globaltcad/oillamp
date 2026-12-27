// The page works without this file: every part is then listed under the drawing. With it, a part
// opens in the drawing's place, and the lamp can be lit and put out.
{
    const root = document.documentElement;
    const stage = document.querySelector('.stage');
    const map = document.getElementById('map');
    const parts = new Map([...document.querySelectorAll('.parts > article')].map(part => [part.id, part]));
    const calm = matchMedia('(prefers-reduced-motion: reduce)');

    // Each part gets a bar with the way back out, along the parts it lies in.
    for (const part of parts.values()) {
        const bar = document.createElement('nav');
        bar.setAttribute('aria-label', 'Where you are');
        const out = document.createElement('a');
        out.href = '#map';
        out.className = 'button';
        out.innerHTML = '<svg><use href="#s-back"/></svg>Back to overview';
        const path = document.createElement('p');
        const around = { 'The sandbox': 'sandbox', 'Read-only system': 'system', 'Home directory': 'home' };
        for (const step of part.dataset.in.split(' / ')) {
            const link = document.createElement(around[step] ? 'a' : 'span');
            if (around[step]) link.href = '#' + around[step];
            link.textContent = step;
            path.append(link);
        }
        bar.append(out, path);
        part.prepend(bar);
        part.querySelector('h3').tabIndex = -1;
    }

    let open = null;       // the part shown now, or null for the whole drawing
    let scrolledTo = null; // where the page was when the drawing was left

    const placeOf = id => map.querySelector(`a[href="#${id}"]`);

    // Zooming moves a camera: the drawing and the opened part are both drawn as it sees them, so
    // that the pressed part grows into the opened one. The page has its new layout from the
    // first moment on. Whatever stood elsewhere before glides to its new place at the same pace.
    // Only `transform` and `opacity` change, which the browser does without laying out or
    // painting again.
    const ZOOM = { duration: 620, easing: 'linear', fill: 'both' };
    const STEPS = 40;
    const pace = t => t * t * t * (t * (6 * t - 15) + 10);
    let endZoom = () => {};

    function zoom(part, small, opening, change) {
        const others = [...document.querySelectorAll('.hero, .intro, main > section:not(.how), footer')];
        const topOf = element => element.getBoundingClientRect().top;
        const tops = others.map(topOf);
        const leaving = opening ? map : part, coming = opening ? part : map;
        const left = topOf(leaving);
        change();
        leaving.classList.add('leaving');
        const stageAt = stage.getBoundingClientRect();
        const shift = left - topOf(leaving); // where the leaving side was, seen from where it is now
        const from = small.getBoundingClientRect();
        const start = { x: from.left - stageAt.left, y: from.top - stageAt.top };
        const small0 = { x: start.x, y: start.y + (opening ? shift : 0) };
        const large0 = { x: 0, y: opening ? 0 : shift };
        const width = part.offsetWidth, most = width / from.width;

        const ofMap = [], ofPart = [];
        for (let i = 0; i <= STEPS; i++) {
            const t = pace(i / STEPS), into = opening ? t : 1 - t;
            // The drawing fades out by half-way, and grows no more once it cannot be seen.
            const seen = Math.min(into, 0.55);
            const at = into => {
                const scale = most ** into, way = (scale - 1) / (most - 1);
                return { scale, x: small0.x + (large0.x - small0.x) * way, y: small0.y + (large0.y - small0.y) * way };
            };
            const m = at(seen), p = at(into);
            ofMap.push({ transform: `translate(${m.x - m.scale * start.x}px, ${m.y - m.scale * start.y}px) scale(${m.scale})`, opacity: Math.max(0, 1 - into / 0.5) });
            ofPart.push({ transform: `translate(${p.x}px, ${p.y}px) scale(${p.scale / most})`, opacity: Math.min(1, into / 0.16) });
        }
        const moves = [];
        const move = (element, frames) => { element.classList.add('moving'); moves.push(element.animate(frames, ZOOM)); };
        move(map, ofMap);
        move(part, ofPart);
        others.forEach((element, i) => {
            const now = element.getBoundingClientRect(), by = tops[i] - now.top;
            const inView = top => top < innerHeight && top + now.height > 0;
            if (Math.abs(by) < 1 || !(inView(now.top) || inView(tops[i]))) return;
            move(element, Array.from({ length: STEPS + 1 }, (_, i) => ({ transform: `translateY(${by * (1 - pace(i / STEPS))}px)` })));
        });

        endZoom = () => {
            endZoom = () => {};
            leaving.classList.remove('leaving');
            for (const it of moves) { it.effect.target.classList.remove('moving'); it.cancel(); }
        };
        const mine = endZoom;
        Promise.all(moves.map(it => it.finished)).then(() => { if (endZoom === mine) endZoom(); }, () => {});
    }

    function show(wanted, zooming) {
        const next = parts.get(wanted) ?? null;
        if (next === open) return;
        endZoom();
        const before = open;
        if (!before) scrolledTo = scrollY;
        const id = (next ?? before).id;
        const link = placeOf(id);
        const small = link.closest(`[data-open="${id}"]`) ?? link;

        const change = () => {
            before?.classList.remove('open');
            next?.classList.add('open');
            stage.classList.toggle('zoomed', next !== null);
            open = next;
            const top = stage.getBoundingClientRect().top;
            if (next && (top < 0 || top > innerHeight * 0.4)) scrollBy({ top: top - 16, behavior: 'instant' });
            if (!next && scrolledTo !== null) scrollTo({ top: scrolledTo, behavior: 'instant' });
            (next ? next.querySelector('h3') : link).focus({ preventScroll: true });
        };

        if (!zooming || calm.matches) return change();
        if (!before || !next) return zoom(next ?? before, small, next !== null, change);
        change();
        next.animate({ opacity: [0, 1] }, { duration: 260, easing: 'ease-out' });
    }

    const follow = () => {
        const id = location.hash.slice(1);
        const elsewhere = open && !parts.has(id) && id !== 'map';
        if (elsewhere) scrolledTo = null;
        if (parts.has(id) || open) show(id, !elsewhere);
        if (elsewhere) document.getElementById(id)?.scrollIntoView();
    };
    addEventListener('hashchange', follow);
    follow();

    // A click beside the name of a part, but in it, opens it too.
    map.addEventListener('click', event => {
        if (event.target.closest('a, button')) return;
        const part = event.target.closest('[data-open]');
        if (part) location.hash = part.dataset.open;
    });
    addEventListener('keydown', event => {
        if (event.key === 'Escape' && open) location.hash = 'map';
    });

    // Lighting the lamp and putting it out.
    const texts = {
        lit: ['oillamp stop ~/lamps/first', 'The lamp is lit, so the sandbox is running.'],
        out: ['oillamp at ~/lamps/first', 'The lamp is out, so the sandbox is not running. All its files are still in ~/lamps/first.'],
    };
    for (const button of document.querySelectorAll('[data-switch]')) {
        button.addEventListener('click', () => {
            const now = root.dataset.lamp === 'lit' ? 'out' : 'lit';
            root.dataset.lamp = now;
            document.querySelector('[data-command]').textContent = texts[now][0];
            document.querySelector('[data-state]').textContent = texts[now][1];
        });
    }

    // The light: tells whatever stands in it where it comes from, for style.css to shade it.
    const hero = document.querySelector('.hero');
    const fire = hero.querySelector('.lamp svg');
    const sandbox = map.querySelector('.sandbox');
    const title = hero.querySelector('h1 svg');
    const catchers = (selector, kind) => [...document.querySelectorAll(selector)].map(element => {
        element.classList.add('catches', kind);
        return element;
    });
    const byFlame = [...catchers('.hero > nav a, .tagline', 'letters'), ...catchers('.scene .button', 'metal')];
    const bySandbox = catchers('.lamp-plate .key', 'metal');

    // `light` is a rectangle that shines: a flame is a small one, a lit sandbox a large one.
    function shineOn(elements, light, reach) {
        const boxes = elements.map(element => element.getBoundingClientRect());
        elements.forEach((element, i) => {
            const box = boxes[i];
            const between = (value, from, to) => Math.min(Math.max(value, from), to);
            const middle = { x: box.left + box.width / 2, y: box.top + box.height / 2 };
            const x = between(middle.x, light.left, light.right), y = between(middle.y, light.top, light.bottom);
            const far = Math.hypot(x - between(x, box.left, box.right), y - between(y, box.top, box.bottom));
            const away = Math.hypot(x - middle.x, y - middle.y) || 1;
            const values = { x: x - box.left, y: y - box.top, far, lx: (x - middle.x) / away, ly: (y - middle.y) / away, near: 1 / (1 + (far / reach) ** 2) };
            for (const [name, value] of Object.entries(values)) element.style.setProperty('--' + name, value.toFixed(3));
        });
    }

    function shine() {
        // Without a size, the styles are not there yet; the observer below calls again when they are.
        if (stage.classList.contains('zoomed') || !title.getBoundingClientRect().width) return;
        const lamp = fire.getBoundingClientRect(), ground = hero.getBoundingClientRect();
        // The middle of the flame, in the lamp's drawing: 33, 14 in a view from -8, -10 of 82 by 72.
        const x = lamp.left + lamp.width * 41 / 82, y = lamp.top + lamp.height * 24 / 72;
        hero.style.setProperty('--flame-x', x - ground.left + 'px');
        hero.style.setProperty('--flame-y', y - ground.top + 'px');
        document.querySelector('#shine stop:nth-child(2)').setAttribute('offset', (x - ground.left) / ground.width);
        shineOn(byFlame, { left: x, right: x, top: y, bottom: y }, 260);

        const name = title.getBoundingClientRect(), unit = 470 / name.width;
        const at = { x: (x - name.left) * unit, y: (y - name.top) * unit };
        const away = Math.hypot(at.x - 215, at.y - 52), lx = (at.x - 215) / away, ly = (at.y - 52) / away;
        const point = (selector, by) => {
            const offset = title.querySelector(selector);
            offset.setAttribute('dx', lx * by);
            offset.setAttribute('dy', ly * by);
        };
        point('.shade', -4);
        point('.slope', 5.5);
        point('.rim', 1.5);
        const light = title.querySelector('#inlay');
        // From the letter nearest to the flame to the one farthest from it.
        const nearest = Math.hypot(at.x - Math.min(Math.max(at.x, 0), 430), at.y - 52);
        const farthest = Math.hypot(Math.max(at.x, 430 - at.x), at.y - 52);
        [0, 0.4, 1].forEach((part, i) => light.children[i].setAttribute('offset', (nearest + (farthest - nearest) * part) / farthest));
        light.setAttribute('cx', at.x);
        light.setAttribute('cy', at.y);
        light.setAttribute('r', farthest);

        const lit = sandbox.getBoundingClientRect(), inside = bySandbox.filter(key => sandbox.contains(key));
        shineOn(bySandbox.filter(key => !inside.includes(key)), lit, 60);
        // The light in the sandbox comes from the middle of its upper edge.
        shineOn(inside, { left: lit.left + lit.width * 0.4, right: lit.left + lit.width * 0.6, top: lit.top, bottom: lit.top }, 170);
    }
    new ResizeObserver(shine).observe(document.body);
    document.fonts.ready.then(shine);

    // The pictures of the GUI.
    const gallery = document.querySelector('.gallery');
    const large = gallery.querySelector('figure img');
    gallery.querySelector('.shots').addEventListener('click', event => {
        const shot = event.target.closest('a');
        if (!shot || event.ctrlKey || event.metaKey || event.shiftKey) return;
        event.preventDefault();
        const small = shot.querySelector('img');
        large.src = shot.href;
        large.width = small.width;
        large.height = small.height;
        large.alt = shot.dataset.caption;
        gallery.querySelector('figcaption').textContent = shot.dataset.caption;
        gallery.querySelector('[aria-current]').removeAttribute('aria-current');
        shot.setAttribute('aria-current', 'true');
    });
}
