// Everything about the visitor lives in this browser's local storage: a made-up name,
// search history, saved items and the list of exports. The server keeps none of it.
(function () {
    var KINDS = ['Web', 'News', 'Research', 'Products'];
    var PATHS = { Web: '/search', News: '/news/results', Research: '/research/results', Products: '/ecommerce/results' };

    function read(key, fallback) {
        try {
            var value = JSON.parse(localStorage.getItem('ss.' + key));
            return value === null ? fallback : value;
        } catch (e) {
            return fallback;
        }
    }

    function write(key, value) {
        try {
            localStorage.setItem('ss.' + key, JSON.stringify(value));
        } catch (e) {
            alert('This browser is out of storage space, or is blocking it. Delete some saved items and try again.');
        }
    }

    function el(tag, attributes, children) {
        var node = document.createElement(tag);
        Object.keys(attributes || {}).forEach(function (name) {
            if (name === 'text') node.textContent = attributes[name];
            else node.setAttribute(name, attributes[name]);
        });
        (children || []).forEach(function (child) { if (child) node.append(child); });
        return node;
    }

    function all(selector, root) {
        return Array.from((root || document).querySelectorAll(selector));
    }

    function when(time) {
        return new Date(time).toLocaleString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
    }

    // Only web addresses are ever turned into links, whatever is in storage.
    function safe(url) {
        return /^https?:\/\//i.test(url || '') ? url : '#';
    }

    function address(kind, query) {
        return PATHS[kind] + '?q=' + encodeURIComponent(query);
    }

    // ---------- Name ----------
    function randomName() {
        var first = ['Curious', 'Bright', 'Quiet', 'Lucky', 'Clever', 'Sunny', 'Brave', 'Gentle', 'Swift', 'Jolly'];
        var second = ['Otter', 'Falcon', 'Panda', 'Tiger', 'Koala', 'Parrot', 'Dolphin', 'Fox', 'Peacock', 'Turtle'];
        var pick = function (list) { return list[Math.floor(Math.random() * list.length)]; };
        return pick(first) + ' ' + pick(second);
    }

    function showName() {
        // The landing page has no place for a name, so one is chosen on first arrival in the app.
        if (!document.querySelector('[data-who]')) return;
        var name = read('name', null);
        if (!name) {
            name = randomName();
            write('name', name);
        }
        all('[data-who]').forEach(function (node) { node.textContent = name; });
        var hour = new Date().getHours();
        all('[data-greeting]').forEach(function (node) {
            node.textContent = hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening';
        });
    }

    function showTotals() {
        all('[data-total]').forEach(function (node) {
            node.textContent = read(node.dataset.total, []).length;
        });
    }

    // ---------- History ----------
    function record(kind, query) {
        var history = read('history', []).filter(function (item) {
            return !(item.kind === kind && item.query.toLowerCase() === query.toLowerCase());
        });
        history.unshift({ kind: kind, query: query, at: Date.now() });
        write('history', history.slice(0, 200));
    }

    function historyRow(item, removable) {
        var remove = removable ? el('button', { type: 'button', class: 'btn sm danger', text: 'Delete' }) : null;
        if (remove) {
            remove.addEventListener('click', function () {
                write('history', read('history', []).filter(function (other) { return other.at !== item.at; }));
                showHistory();
            });
        }
        return el('li', { class: 'entry ' + (item.kind === 'Products' ? 'ecommerce' : item.kind.toLowerCase()) }, [
            el('span', { class: 'kind', text: item.kind.charAt(0) }),
            el('a', { class: 'what', href: address(item.kind, item.query) }, [
                el('strong', { text: item.query }),
                el('span', { text: item.kind + ' · ' + when(item.at) })
            ]),
            remove
        ]);
    }

    var historyKind = 'All';

    function showHistory() {
        var list = document.getElementById('recent');
        if (!list) return;
        var full = list.hasAttribute('data-full');
        var history = read('history', []);
        var filter = document.getElementById('filterText');
        var words = filter ? filter.value.toLowerCase() : '';
        var shown = history.filter(function (item) {
            return (historyKind === 'All' || item.kind === historyKind) && item.query.toLowerCase().indexOf(words) !== -1;
        });
        if (!full) shown = shown.slice(0, +list.dataset.limit);
        list.replaceChildren.apply(list, shown.map(function (item) { return historyRow(item, full); }));
        document.getElementById('noRecent').hidden = shown.length > 0;

        var tabs = document.getElementById('historyTabs');
        if (!tabs) return;
        tabs.replaceChildren.apply(tabs, ['All'].concat(KINDS).map(function (kind) {
            var count = history.filter(function (item) { return kind === 'All' || item.kind === kind; }).length;
            var button = el('button', { type: 'button', class: kind === historyKind ? 'active' : '' }, [
                el('strong', { text: count }), kind === 'All' ? 'All searches' : kind
            ]);
            button.addEventListener('click', function () {
                historyKind = kind;
                showHistory();
            });
            return el('li', {}, [button]);
        }));
    }

    function showRecentChips() {
        all('[data-recent]').forEach(function (box) {
            var recent = read('history', []).filter(function (item) { return item.kind === box.dataset.recent; }).slice(0, 6);
            if (!recent.length) return;
            box.replaceChildren.apply(box, [el('span', { text: 'Recent' })].concat(recent.map(function (item) {
                return el('a', { href: address(item.kind, item.query), text: item.query });
            })));
            box.hidden = false;
        });
    }

    // ---------- Saved ----------
    function cardData(card, kind) {
        var title = card.querySelector('h3');
        var link = card.dataset.url;
        var image = card.querySelector('.result-image img, .open img');
        var details = all('.byline, .store, .amount, .result-text p', card).map(function (node) {
            return node.textContent.replace(/\s+/g, ' ').trim();
        }).filter(Boolean);
        return {
            kind: kind,
            title: title ? title.textContent.trim() : link,
            url: link,
            text: details.join('\n\n').slice(0, 2000),
            image: image && /^https?:/.test(image.src) ? image.src : ''
        };
    }

    function isSaved(url) {
        return read('saved', []).some(function (item) { return item.url === url; });
    }

    function markSave(button, saved) {
        button.classList.toggle('saved', saved);
        button.textContent = saved ? '★ Saved' : '☆ Save';
    }

    function keep(item) {
        var saved = read('saved', []).filter(function (other) { return other.url !== item.url; });
        item.at = Date.now();
        saved.unshift(item);
        write('saved', saved.slice(0, 500));
    }

    var savedKind = 'All';

    function tabs(box, names, current, choose) {
        box.replaceChildren.apply(box, names.map(function (entry) {
            var button = el('button', { type: 'button', class: entry[0] === current ? 'active' : '', text: entry[1] });
            button.addEventListener('click', function () { choose(entry[0]); });
            return button;
        }));
    }

    function savedShown() {
        var words = document.getElementById('filterText').value.toLowerCase();
        return read('saved', []).filter(function (item) {
            return (savedKind === 'All' || item.kind === savedKind)
                && (item.title + ' ' + item.text).toLowerCase().indexOf(words) !== -1;
        });
    }

    function showSaved() {
        var list = document.getElementById('savedList');
        if (!list) return;
        var saved = read('saved', []);
        var kinds = KINDS.filter(function (kind) { return saved.some(function (item) { return item.kind === kind; }); });
        tabs(document.getElementById('types'), [['All', 'All']].concat(kinds.map(function (kind) {
            return [kind, kind + ' ' + saved.filter(function (item) { return item.kind === kind; }).length];
        })), savedKind, function (kind) {
            savedKind = kind;
            showSaved();
        });

        var shown = savedShown();
        list.replaceChildren.apply(list, shown.map(function (item) {
            var remove = el('button', { type: 'button', class: 'btn sm danger', text: 'Delete' });
            remove.addEventListener('click', function () {
                write('saved', read('saved', []).filter(function (other) { return other.url !== item.url; }));
                showSaved();
                showTotals();
            });
            var image = item.image ? el('img', { src: safe(item.image), alt: '', referrerpolicy: 'no-referrer' }) : null;
            if (image) image.addEventListener('error', function () { image.parentNode.hidden = true; });
            return el('li', { class: 'result' }, [
                el('div', { class: 'result-main' }, [
                    el('div', { class: 'meta', text: item.kind + ' · saved ' + when(item.at) }),
                    el('h3', {}, [el('a', { href: safe(item.url), target: '_blank', rel: 'noopener noreferrer', text: item.title })]),
                    el('div', { class: 'result-text' }, [el('p', { text: item.text })])
                ]),
                image ? el('div', { class: 'result-image' }, [image]) : null,
                el('div', { class: 'result-foot' }, [
                    remove,
                    el('a', { href: safe(item.url), target: '_blank', rel: 'noopener noreferrer', text: 'Open ↗' })
                ])
            ]);
        }));
        document.getElementById('noSaved').hidden = shown.length > 0;
        document.getElementById('exportSaved').disabled = shown.length === 0;
    }

    // ---------- Exports ----------
    function save(file, name) {
        var link = el('a', { href: URL.createObjectURL(file), download: name });
        link.click();
        setTimeout(function () { URL.revokeObjectURL(link.href); }, 10000);
    }

    function fileName(title, format) {
        return (title.replace(/[^\p{L}\p{N}]+/gu, '-') || 'export') + '.' + format.toLowerCase();
    }

    // An export is remembered as the request that made it, so it can be made again.
    function makeFile(entry) {
        if (entry.format === 'CSV') {
            return Promise.resolve(new Blob(['\ufeff' + entry.csv], { type: 'text/csv;charset=utf-8' }));
        }
        var options = { method: 'POST' };
        if (entry.body) {
            options.headers = { 'Content-Type': 'application/json' };
            options.body = JSON.stringify(entry.body);
        }
        return fetch(entry.url, options).then(function (response) {
            if (!response.ok) throw new Error('failed');
            return response.blob();
        });
    }

    function exportFile(entry, button) {
        var label = button.textContent;
        button.disabled = true;
        button.textContent = 'Preparing…';
        return makeFile(entry)
            .then(function (file) {
                save(file, fileName(entry.title, entry.format));
                if (!entry.at) {
                    entry.at = Date.now();
                    entry.size = file.size;
                    var exports = read('exports', []);
                    exports.unshift(entry);
                    write('exports', exports.slice(0, 30));
                }
            })
            .catch(function () { alert('The file could not be made. Please try again.'); })
            .finally(function () {
                button.disabled = false;
                button.textContent = label;
            });
    }

    function listExport(kind, title, items) {
        return {
            kind: kind, title: title, format: 'PDF', url: '/export/pdf',
            body: { title: title, items: items.map(function (item) {
                return { title: item.title, url: item.url, text: item.text, image: item.image };
            }) }
        };
    }

    var exportKind = 'All';

    function showExports() {
        var list = document.getElementById('exportList');
        if (!list) return;
        var exports = read('exports', []);
        var words = document.getElementById('filterText').value.toLowerCase();
        tabs(document.getElementById('kinds'), [['All', 'All'], ['PDF', 'PDF'], ['CSV', 'CSV']], exportKind, function (kind) {
            exportKind = kind;
            showExports();
        });
        var shown = exports.filter(function (entry) {
            return (exportKind === 'All' || entry.format === exportKind) && entry.title.toLowerCase().indexOf(words) !== -1;
        });
        list.replaceChildren.apply(list, shown.map(function (entry) {
            var download = el('button', { type: 'button', class: 'btn sm primary', text: 'Download' });
            download.addEventListener('click', function () { exportFile(entry, download); });
            var remove = el('button', { type: 'button', class: 'btn sm danger', text: 'Delete' });
            remove.addEventListener('click', function () {
                write('exports', read('exports', []).filter(function (other) { return other.at !== entry.at; }));
                showExports();
                showTotals();
            });
            return el('li', { class: 'row' }, [
                el('span', { class: 'filetype ' + entry.format.toLowerCase(), text: entry.format }),
                el('div', { class: 'grow' }, [
                    el('h3', { text: entry.title }),
                    el('div', { class: 'meta', text: entry.kind + ' · ' + when(entry.at) + ' · ' + Math.max(1, Math.round(entry.size / 1024)) + ' KB' })
                ]),
                el('div', { class: 'actions' }, [download, remove])
            ]);
        }));
        document.getElementById('noExports').hidden = shown.length > 0;
    }

    // ---------- Result pages ----------
    var results = document.querySelector('[data-results]');
    var kind = results && results.dataset.record;
    var query = results && results.dataset.query;

    if (results) {
        if (results.querySelector('.result')) record(kind, query);

        all('.save', results).forEach(function (button) {
            markSave(button, isSaved(button.closest('.result').dataset.url));
            button.addEventListener('click', function () {
                var card = button.closest('.result');
                var saving = !isSaved(card.dataset.url);
                if (saving) keep(cardData(card, kind));
                else write('saved', read('saved', []).filter(function (item) { return item.url !== card.dataset.url; }));
                markSave(button, saving);
            });
        });
    }

    var form = document.getElementById('exportForm');
    if (form) {
        form.addEventListener('submit', function (e) {
            e.preventDefault();
            var entry;
            if (form.dataset.export === 'server') {
                entry = { kind: kind, title: query, format: 'PDF', url: form.getAttribute('action') };
            } else {
                // What the filters and sorting currently show, in that order.
                entry = listExport(kind, query, all('.result:not([hidden])', results).map(function (card) {
                    return cardData(card, kind);
                }));
            }
            exportFile(entry, form.querySelector('button'));
        });
    }

    // Selecting several papers to save or export together.
    var selectAll = document.getElementById('selectAll');
    if (selectAll) {
        var boxes = all('.content-checkbox');
        var chosen = function () {
            return boxes.filter(function (box) { return box.checked; }).map(function (box) {
                return cardData(box.closest('.result'), kind);
            });
        };
        var update = function () {
            var count = chosen().length;
            document.getElementById('selectedCount').textContent = count;
            all('.needs-selection').forEach(function (button) { button.disabled = count === 0; });
            selectAll.checked = count === boxes.length;
            selectAll.indeterminate = count > 0 && count < boxes.length;
        };
        selectAll.addEventListener('change', function () {
            boxes.forEach(function (box) { box.checked = selectAll.checked; });
            update();
        });
        boxes.forEach(function (box) { box.addEventListener('change', update); });
        document.getElementById('saveSelected').addEventListener('click', function () {
            chosen().forEach(keep);
            all('.save', results).forEach(function (button) {
                markSave(button, isSaved(button.closest('.result').dataset.url));
            });
        });
        document.getElementById('pdfSelected').addEventListener('click', function (e) {
            exportFile(listExport(kind, query + ' (selected)', chosen()), e.currentTarget);
        });
        document.getElementById('csvSelected').addEventListener('click', function (e) {
            var cell = function (value) {
                // A leading = + - @ would be run as a formula by a spreadsheet.
                return '"' + value.replace(/^[=+\-@]/, "'$&").replace(/"/g, '""') + '"';
            };
            var rows = [['Title', 'Link', 'Details']].concat(chosen().map(function (item) {
                return [item.title, item.url, item.text];
            }));
            exportFile({
                kind: kind, title: query + ' (selected)', format: 'CSV',
                csv: rows.map(function (row) { return row.map(cell).join(','); }).join('\r\n')
            }, e.currentTarget);
        });
        update();
    }

    // ---------- Buttons on the dashboard, Saved and History ----------
    function on(id, event, handler) {
        var node = document.getElementById(id);
        if (node) node.addEventListener(event, handler);
    }

    on('newName', 'click', function () {
        write('name', randomName());
        showName();
    });
    on('clearData', 'click', function () {
        if (!confirm('Delete your name, history, saved items and exports from this browser?')) return;
        ['name', 'history', 'saved', 'exports'].forEach(function (key) { localStorage.removeItem('ss.' + key); });
        location.reload();
    });
    on('clearHistory', 'click', function () {
        if (!confirm('Delete your whole search history?')) return;
        write('history', []);
        showHistory();
    });
    on('clearSaved', 'click', function () {
        if (!confirm('Delete all saved items?')) return;
        write('saved', []);
        showSaved();
        showTotals();
    });
    on('exportSaved', 'click', function (e) {
        exportFile(listExport('Saved', 'Saved items', savedShown()), e.currentTarget);
    });
    on('filterText', 'input', function () {
        showHistory();
        showSaved();
        showExports();
    });

    showName();
    showTotals();
    showHistory();
    showRecentChips();
    showSaved();
    showExports();
})();
