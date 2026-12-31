// Sorting and filtering for the product grid; everything happens in the page.
(function () {
    var grid = document.getElementById('grid');
    if (!grid) return;
    var cards = Array.from(grid.children);
    var value = function (id) { return document.getElementById(id).value; };

    // Checkbox lists are built from what the search actually returned.
    function choices(id, key) {
        var box = document.getElementById(id);
        var counts = {};
        cards.forEach(function (card) {
            var name = card.dataset[key];
            if (name) counts[name] = (counts[name] || 0) + 1;
        });
        Object.keys(counts).sort().forEach(function (name) {
            var label = document.createElement('label');
            label.className = 'check';
            var input = document.createElement('input');
            input.type = 'checkbox';
            input.value = name;
            label.append(input, ' ' + name + ' (' + counts[name] + ')');
            box.appendChild(label);
        });
        box.hidden = Object.keys(counts).length === 0;
        return counts;
    }

    // List or grid, remembered for next time.
    var views = document.querySelectorAll('[data-view]');
    function show(view) {
        grid.classList.toggle('list-view', view === 'list');
        views.forEach(function (b) { b.classList.toggle('active', b.dataset.view === view); });
    }
    views.forEach(function (button) {
        button.addEventListener('click', function () {
            localStorage.setItem('productView', button.dataset.view);
            show(button.dataset.view);
        });
    });
    show(localStorage.getItem('productView') || 'list');

    var found = choices('storeFilter', 'store');
    choices('brandFilter', 'brand');

    var missing = document.getElementById('missing');
    var silent = missing.dataset.stores.split('|').filter(function (name) { return !found[name]; });
    if (silent.length) missing.textContent = 'Nothing from: ' + silent.join(', ') + '.';

    var marketplaces = ['Amazon', 'Flipkart', 'Myntra', 'Meesho', 'Ajio', 'Croma', 'Reliance Digital', 'JioMart',
        'Tata CLiQ', 'Nykaa', 'Vijay Sales', 'eBay'];
    if (!marketplaces.some(function (name) { return found[name]; })) {
        missing.textContent += ' No Amazon, Flipkart, Myntra or Meesho pages this time: web search, which finds them, '
            + 'gave none and may be limiting requests. Try again later, or use the buttons above.';
    }

    // Which cards are really what was asked for, and which are add-ons for it.
    var filler = /^(mobiles?|phones?|smartphones?|buy|prices?|online|india|new|latest|[45]g|for|with|the|and)$/;
    var accessory = /\b(case|cases|cover|covers|cable|cables|charger|adapter|adaptor|protector|tempered|glass|skin|holder|stand|mount|strap|sleeve|sleeves|pouch|bag|bags|backpack|dock|stylus|lens|remote|guard|film|earphone|earbuds)\b/;
    var query = document.querySelector('.shop-layout').dataset.query.toLowerCase();
    var terms = query.split(/\s+/).filter(function (w) { return w && !filler.test(w); });
    var wantsAccessory = accessory.test(query);

    function wholeWord(term) {
        var stem = term.length > 3 ? term.replace(/s$/, '') : term;
        stem = stem.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        // "18" must not match "181", and "phone" must not match "headphone".
        return new RegExp('(^|[^a-z0-9])' + stem + '(s|es)?($|[^a-z0-9])');
    }
    var patterns = terms.map(wholeWord);

    cards.forEach(function (card) {
        var name = card.dataset.name.toLowerCase();
        var match = patterns.every(function (p) { return p.test(name); });
        // Earbuds come "with charging case"; that does not make them a case.
        var main = name.replace(/charging case/g, '').split(' with ')[0];
        var isAccessory = !wantsAccessory && (accessory.test(main)
            || /\b(for|compatible with)\s+(apple\s+)?(iphone|ipad|macbook|samsung|galaxy|laptop)/.test(name));
        // "Cover for realme C25" or "remote compatible with realme TV".
        if (!wantsAccessory && terms.length
                && new RegExp('(\\bfor|compatible( with)?)\\s+(.*\\s)?' + terms[0].replace(/[^a-z0-9]/g, '') + '\\b').test(name)) {
            isAccessory = true;
        }
        card.dataset.kind = !match ? 'related' : isAccessory ? 'accessory' : 'match';
        card.dataset.close = !match && !isAccessory && patterns.length > 1 && patterns[0].test(name) ? '1' : '';
    });

    // Nothing matches exactly: show the nearest things (same first word, such as the brand).
    var notice = document.getElementById('closest');
    if (!cards.some(function (c) { return c.dataset.kind === 'match'; })) {
        var near = cards.filter(function (c) { return c.dataset.close; });
        near.forEach(function (c) { c.dataset.kind = 'match'; });
        notice.textContent = 'None of the stores searched here has “' + terms.join(' ') + '” right now.'
            + (near.length ? ' Showing other ' + terms[0] + ' products instead.' : '')
            + ' Try the other stores above.';
        notice.hidden = false;
    }

    ['accessory', 'related'].forEach(function (kind) {
        var count = cards.filter(function (c) { return c.dataset.kind === kind; }).length;
        document.getElementById(kind + 'Count').textContent = count;
        document.getElementById(kind + 'Row').hidden = count === 0;
    });

    function ticked(id) {
        return Array.from(document.querySelectorAll('#' + id + ' input:checked'), function (i) { return i.value; });
    }

    var sorters = {
        relevance: function (a, b) { return a.dataset.order - b.dataset.order; },
        // Cards without a price go last either way.
        low: function (a, b) { return (a.dataset.price || Infinity) - (b.dataset.price || Infinity) || 0; },
        high: function (a, b) { return (b.dataset.price || -1) - (a.dataset.price || -1); },
        discount: function (a, b) { return b.dataset.discount - a.dataset.discount; },
        rating: function (a, b) { return (b.dataset.rating || 0) - (a.dataset.rating || 0); }
    };

    function apply() {
        var words = value('within').toLowerCase().split(/\s+/).filter(Boolean);
        var min = parseFloat(value('minPrice')) || 0;
        var max = parseFloat(value('maxPrice')) || Infinity;
        var stores = ticked('storeFilter');
        var brands = ticked('brandFilter');
        var rating = parseFloat(value('minRating'));
        var onSale = document.getElementById('onSale').checked;
        var shown = 0;
        var allow = {
            match: true,
            accessory: document.getElementById('showAccessories').checked,
            related: document.getElementById('showRelated').checked
        };

        cards.forEach(function (card) {
            var d = card.dataset;
            var name = d.name.toLowerCase();
            var keep = allow[d.kind] && words.every(function (w) { return name.indexOf(w) !== -1; })
                && (d.price ? +d.price >= min && +d.price <= max : !value('minPrice') && !value('maxPrice'))
                && (!stores.length || stores.indexOf(d.store) !== -1)
                && (!brands.length || brands.indexOf(d.brand) !== -1)
                && (!rating || +(d.rating || 0) >= rating)
                && (!onSale || +d.discount > 0);
            card.hidden = !keep;
            if (keep) shown++;
        });
        // Store and brand counts cover only the kinds of item currently allowed.
        [['storeFilter', 'store'], ['brandFilter', 'brand']].forEach(function (pair) {
            document.querySelectorAll('#' + pair[0] + ' label').forEach(function (label) {
                var input = label.querySelector('input');
                var count = cards.filter(function (c) { return allow[c.dataset.kind] && c.dataset[pair[1]] === input.value; }).length;
                label.lastChild.textContent = ' ' + input.value + ' (' + count + ')';
                label.hidden = count === 0 && !input.checked;
            });
        });
        cards.slice().sort(sorters[value('sort')]).forEach(function (card) { grid.appendChild(card); });
        document.getElementById('shown').textContent = shown;
        document.getElementById('noneShown').hidden = shown > 0;
    }

    document.getElementById('filters').addEventListener('input', apply);
    document.getElementById('sort').addEventListener('change', apply);
    document.getElementById('clearFilters').addEventListener('click', function () {
        document.querySelectorAll('#filters input').forEach(function (input) {
            if (input.type === 'checkbox') input.checked = false;
            else input.value = '';
        });
        document.getElementById('minRating').value = '0';
        apply();
    });
    apply();
})();
