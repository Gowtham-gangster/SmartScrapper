// Result cards: fill in previews, save results, and download the PDF.
(function () {
    var list = document.querySelector('[data-results]');

    function fill(card) {
        var join = list.dataset.preview.indexOf('?') === -1 ? '?' : '&';
        fetch(list.dataset.preview + join + 'q=' + encodeURIComponent(list.dataset.query) + '&i=' + card.dataset.index)
            .then(function (response) { return response.ok && !response.redirected ? response.json() : null; })
            .then(function (preview) {
                if (!preview) return;
                if (preview.paragraphs.length) {
                    var box = card.querySelector('.result-text');
                    box.textContent = '';
                    preview.paragraphs.forEach(function (text) {
                        var p = document.createElement('p');
                        p.textContent = text;
                        box.appendChild(p);
                    });
                }
                // Keep an image the page already has.
                if (preview.image && !card.querySelector('.result-image img')) {
                    var frame = card.querySelector('.result-image');
                    var img = document.createElement('img');
                    img.alt = '';
                    img.referrerPolicy = 'no-referrer';
                    img.onload = function () { frame.hidden = false; };
                    img.src = preview.image;
                    frame.appendChild(img);
                }
            })
            .catch(function () {});
    }

    var cards = list.querySelectorAll('.result');
    if (list.hasAttribute('data-lazy') && 'IntersectionObserver' in window) {
        // Long lists of shop pages: only read the ones the user actually looks at.
        var seen = new IntersectionObserver(function (entries) {
            entries.forEach(function (entry) {
                if (!entry.isIntersecting) return;
                seen.unobserve(entry.target);
                fill(entry.target);
            });
        }, { rootMargin: '200px' });
        cards.forEach(function (card) { seen.observe(card); });
    } else {
        cards.forEach(fill);
    }

    var aside = document.getElementById('aside');
    if (aside) fetch(aside.dataset.src)
        .then(function (response) { return response.ok && !response.redirected ? response.text() : ''; })
        .then(function (html) { aside.innerHTML = html; })
        .catch(function () { aside.innerHTML = ''; });
})();
