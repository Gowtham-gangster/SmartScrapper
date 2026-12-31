var calm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

document.addEventListener('click', function (e) {
    var dismiss = e.target.closest('[data-dismiss]');
    if (dismiss) dismiss.closest('.notice').remove();

    var menu = e.target.closest('.menu-btn');
    if (menu) {
        var open = menu.closest('.side').classList.toggle('open');
        menu.setAttribute('aria-expanded', open);
    }

    var opener = e.target.closest('[data-open]');
    if (opener) document.getElementById(opener.dataset.open).showModal();

    var closer = e.target.closest('[data-close]');
    if (closer) closer.closest('dialog').close();
});

// Searches can take a while: show progress and placeholders, and stop double submits.
document.addEventListener('submit', function (e) {
    var form = e.target;
    if (!form.hasAttribute('data-busy') || e.defaultPrevented) return;
    form.classList.add('busy');
    form.querySelector('[type="submit"]').disabled = true;

    var bar = document.createElement('div');
    bar.className = 'progress';
    document.body.appendChild(bar);

    var skeleton = document.createElement('div');
    skeleton.className = 'skeleton';
    skeleton.setAttribute('aria-hidden', 'true');
    skeleton.innerHTML = '<div></div><div></div><div></div>';
    form.after(skeleton);
});

window.addEventListener('pageshow', function () {
    document.querySelectorAll('.progress, .skeleton').forEach(function (el) { el.remove(); });
    document.querySelectorAll('form.busy').forEach(function (form) {
        form.classList.remove('busy');
        form.querySelector('[type="submit"]').disabled = false;
    });
});

// Suggestions under the search box while typing.
document.querySelectorAll('form[data-suggest]').forEach(function (form) {
    var input = form.querySelector('input[type="text"]');
    var bar = input.closest('.searchbar');
    var list = document.createElement('ul');
    list.className = 'suggestions';
    list.setAttribute('role', 'listbox');
    list.hidden = true;
    bar.appendChild(list);
    var active = -1, timer, request, typed = '';

    function close() {
        clearTimeout(timer);
        if (request) request.abort();
        list.hidden = true;
        active = -1;
    }

    function choose(text) {
        input.value = text;
        close();
        form.requestSubmit();
    }

    function show(items) {
        list.textContent = '';
        active = -1;
        items.forEach(function (text) {
            var item = document.createElement('li');
            item.setAttribute('role', 'option');
            item.textContent = text;
            // mousedown, so it runs before the box loses focus
            item.addEventListener('mousedown', function (e) {
                e.preventDefault();
                choose(text);
            });
            list.appendChild(item);
        });
        list.hidden = items.length === 0;
    }

    function highlight(step) {
        var items = list.children;
        if (list.hidden || !items.length) return;
        if (active >= 0) items[active].classList.remove('active');
        active += step;
        if (active >= items.length) active = -1;
        if (active < -1) active = items.length - 1;
        if (active >= 0) items[active].classList.add('active');
        input.value = active >= 0 ? items[active].textContent : typed;
    }

    input.addEventListener('input', function () {
        close();
        typed = input.value;
        // On Home only the Web choice offers suggestions.
        var choice = form.querySelector('input[type="radio"]:checked');
        if (choice && !choice.hasAttribute('data-suggestions')) return;
        if (typed.trim().length < 2) return;
        timer = setTimeout(function () {
            request = new AbortController();
            fetch(form.dataset.suggest + '?q=' + encodeURIComponent(typed.trim()), { signal: request.signal })
                .then(function (response) { return response.ok && !response.redirected ? response.json() : []; })
                .then(show)
                .catch(function () {});
        }, 200);
    });
    input.addEventListener('keydown', function (e) {
        if (e.key === 'ArrowDown') { e.preventDefault(); highlight(1); }
        else if (e.key === 'ArrowUp') { e.preventDefault(); highlight(-1); }
        else if (e.key === 'Escape') close();
    });
    input.addEventListener('blur', close);
    form.addEventListener('submit', close);
    form.querySelectorAll('input[type="radio"]').forEach(function (radio) {
        radio.addEventListener('change', close);
    });
});

// Save or unsave a paper without leaving the results.
document.addEventListener('submit', function (e) {
    var form = e.target;
    if (!form.hasAttribute('data-save')) return;
    e.preventDefault();
    var button = form.querySelector('button');
    var saving = !button.classList.contains('saved');
    button.disabled = true;
    // The server answers with a redirect, which is all we need to know it worked.
    fetch(form.action, { method: 'POST', body: new FormData(form), redirect: 'manual' })
        .then(function (response) {
            if (response.type !== 'opaqueredirect') throw new Error('failed');
            button.classList.toggle('saved', saving);
            button.textContent = saving ? '★ Saved' : '☆ Save';
            form.action = form.action.replace(saving ? /\/save$/ : /\/unsave$/, saving ? '/unsave' : '/save');
        })
        .catch(function () { alert('That did not work. Reload the page and try again.'); })
        .finally(function () { button.disabled = false; });
});

// Rows slide in as they come into view.
if (!calm && 'IntersectionObserver' in window) {
    var observer = new IntersectionObserver(function (entries) {
        entries.filter(function (entry) { return entry.isIntersecting; }).forEach(function (entry, i) {
            var row = entry.target;
            observer.unobserve(row);
            setTimeout(function () {
                row.classList.add('in');
                // Drop the classes afterwards so hover effects respond without delay.
                setTimeout(function () { row.classList.remove('reveal', 'in'); }, 600);
            }, i * 60);
        });
    });
    document.querySelectorAll('.rows > li').forEach(function (row) {
        row.classList.add('reveal');
        observer.observe(row);
    });
}

// Count the home page figures up from zero.
if (!calm) {
    document.querySelectorAll('[data-count]').forEach(function (el) {
        var target = parseInt(el.textContent, 10);
        if (!target) return;
        var start = null;
        requestAnimationFrame(function step(now) {
            if (start === null) start = now;
            var done = Math.min((now - start) / 800, 1);
            el.textContent = Math.round(target * (1 - Math.pow(1 - done, 3)));
            if (done < 1) requestAnimationFrame(step);
        });
    });
}

// Type example searches into the landing page illustration.
var demo = document.querySelector('[data-type]');
if (demo && !calm) {
    var words = demo.dataset.type.split('|');
    var word = 0, length = 0, deleting = false;
    (function tick() {
        length += deleting ? -1 : 1;
        demo.textContent = words[word].slice(0, length);
        var wait = deleting ? 35 : 75;
        if (!deleting && length === words[word].length) { deleting = true; wait = 1800; }
        else if (deleting && length === 0) { deleting = false; word = (word + 1) % words.length; wait = 300; }
        setTimeout(tick, wait);
    })();
}

// Sections of the landing page fade in as they are scrolled to.
if (!calm && 'IntersectionObserver' in window) {
    var sections = new IntersectionObserver(function (entries) {
        entries.forEach(function (entry) {
            if (!entry.isIntersecting) return;
            sections.unobserve(entry.target);
            entry.target.classList.add('in');
        });
    }, { threshold: 0.15 });
    document.querySelectorAll('[data-reveal]').forEach(function (el) {
        el.classList.add('reveal');
        sections.observe(el);
    });
}
