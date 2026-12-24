(() => {
  'use strict';

  // ---- Logo: back to top of the homepage ----
  // The sticky header is always at the viewport top, so a "#top" anchor on it never scrolls.
  // Link to "/" (works from any page) and, when already on the homepage, scroll smoothly and drop the hash.
  document.querySelectorAll('.js-home').forEach((a) => {
    a.addEventListener('click', (e) => {
      if (location.pathname !== '/' && location.pathname !== '/index.html') return;
      if (e.metaKey || e.ctrlKey || e.shiftKey || e.button === 1) return;
      e.preventDefault();
      const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      window.scrollTo({ top: 0, behavior: reduce ? 'auto' : 'smooth' });
      if (location.hash) history.replaceState(null, '', '/' + location.search);
    });
  });

  // ---- Screenshot lightbox ----
  const box = document.getElementById('lightbox');
  if (box && typeof box.showModal === 'function') {
    const img = box.querySelector('img');
    document.querySelectorAll('.zoom').forEach((btn) => {
      btn.addEventListener('click', () => {
        const inner = btn.querySelector('img');
        img.src = btn.dataset.src;
        img.alt = inner ? inner.alt : '';
        box.showModal();
      });
    });
    box.addEventListener('click', (e) => {
      if (e.target === box || e.target === img) box.close();
    });
  }

  // ---- Copy to clipboard ----
  const copyText = (text) => {
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(text).then(() => true, () => false);
    }
    return new Promise((resolve) => {
      try {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.setAttribute('readonly', '');
        ta.style.position = 'fixed';
        ta.style.top = '-9999px';
        ta.style.left = '-9999px';
        document.body.appendChild(ta);
        ta.select();
        ta.setSelectionRange(0, ta.value.length);
        const ok = document.execCommand('copy');
        document.body.removeChild(ta);
        resolve(ok);
      } catch {
        resolve(false);
      }
    });
  };

  document.querySelectorAll('.js-copy').forEach((btn) => {
    btn.addEventListener('click', () => {
      const text = btn.dataset.copy;
      if (!text) return;
      const label = btn.dataset.label || btn.textContent;
      if (btn._copyTimer) clearTimeout(btn._copyTimer);
      copyText(text).then((ok) => {
        if (ok) {
          btn.textContent = btn.dataset.copiedLabel || ('已复制 ' + text);
          btn.classList.add('is-copied');
          btn._copyTimer = setTimeout(() => {
            btn.textContent = label;
            btn.classList.remove('is-copied');
          }, 2200);
        } else {
          btn.textContent = '请手动复制：' + text;
          btn.classList.remove('is-copied');
          btn._copyTimer = setTimeout(() => {
            btn.textContent = label;
          }, 3000);
        }
      });
    });
  });

  // ---- Configuration manual tabs ----
  const manualTabs = Array.from(document.querySelectorAll('.manual-tab[data-manual]'));
  const manualPanels = Array.from(document.querySelectorAll('.manual-panel[data-manual-panel]'));
  const manualSection = document.getElementById('manual');
  const manualIdFromHash = (hash) => {
    const m = String(hash || '').match(/^#manual-([a-z0-9-]+)$/i);
    return m ? m[1] : '';
  };
  const activateManual = (id, { focus = false, scroll = false } = {}) => {
    const targetTab = manualTabs.find((t) => t.dataset.manual === id);
    const targetPanel = manualPanels.find((p) => p.dataset.manualPanel === id);
    if (!targetTab || !targetPanel) return false;
    manualTabs.forEach((tab) => {
      const selected = tab === targetTab;
      tab.setAttribute('aria-selected', selected ? 'true' : 'false');
      tab.setAttribute('tabindex', selected ? '0' : '-1');
    });
    manualPanels.forEach((panel) => {
      panel.hidden = panel !== targetPanel;
    });
    if (focus) targetTab.focus();
    if (scroll && manualSection) {
      const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      manualSection.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'start' });
    }
    return true;
  };
  if (manualTabs.length && manualPanels.length) {
    manualTabs.forEach((tab) => {
      tab.addEventListener('click', () => activateManual(tab.dataset.manual));
    });
    const tablist = document.querySelector('.manual-tabs');
    if (tablist) {
      tablist.addEventListener('keydown', (e) => {
        const idx = manualTabs.indexOf(document.activeElement);
        if (idx < 0) return;
        let next = -1;
        if (e.key === 'ArrowRight') next = (idx + 1) % manualTabs.length;
        else if (e.key === 'ArrowLeft') next = (idx - 1 + manualTabs.length) % manualTabs.length;
        else if (e.key === 'Home') next = 0;
        else if (e.key === 'End') next = manualTabs.length - 1;
        if (next >= 0) {
          e.preventDefault();
          activateManual(manualTabs[next].dataset.manual, { focus: true });
        }
      });
    }
    document.querySelectorAll('a[href^="#manual-"]').forEach((link) => {
      link.addEventListener('click', (e) => {
        const id = manualIdFromHash(link.getAttribute('href'));
        if (!id || !activateManual(id, { scroll: true })) return;
        e.preventDefault();
        history.replaceState(null, '', '#manual-' + id);
      });
    });
    const syncManualFromHash = () => {
      const id = manualIdFromHash(location.hash);
      if (id) activateManual(id, { scroll: true });
    };
    syncManualFromHash();
    window.addEventListener('hashchange', syncManualFromHash);
  }

  // ---- Latest release (same-origin Pages Function, falls back to GitHub links) ----
  const fmtSize = (bytes) => (bytes > 0 ? (bytes / 1048576).toFixed(0) + ' MB' : '');
  const fmtDate = (iso) => {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '';
    const p = (n) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
  };

  fetch('/api/latest', { headers: { Accept: 'application/json' } })
    .then((r) => (r.ok ? r.json() : Promise.reject(r.status)))
    .then((rel) => {
      if (!rel || !rel.version) return;
      if (rel.apkUrl) {
        document.querySelectorAll('.js-dl').forEach((a) => {
          a.href = rel.apkUrl;
          a.setAttribute('download', '');
        });
      }
      document.querySelectorAll('.js-ver').forEach((s) => { s.textContent = ' · ' + rel.version; });
      const desc = document.querySelector('.js-dl-desc');
      if (desc) {
        const parts = ['稳定版 ' + rel.version];
        const date = fmtDate(rel.publishedAt);
        if (date) parts.push(date + ' 发布');
        const size = fmtSize(rel.apkSize);
        if (size) parts.push(size);
        parts.push('国内加速下载');
        desc.textContent = parts.join(' · ');
      }
      const note = document.querySelector('.js-dl-note');
      if (note && rel.title) note.textContent = '本次更新：' + rel.title;
    })
    .catch(() => { /* keep static GitHub fallback links */ });
})();
