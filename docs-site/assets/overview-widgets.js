// Tabs, repository-tree filter and code-copy buttons used by the technical overview pages.
document.querySelectorAll('.tab-bar').forEach(bar => {
  const group = bar.getAttribute('data-tabs');
  bar.querySelectorAll('.tab-btn').forEach(btn => {
    btn.addEventListener('click', () => {
      const target = btn.getAttribute('data-tab');
      bar.querySelectorAll('.tab-btn').forEach(b => b.classList.remove('active'));
      btn.classList.add('active');
      document.querySelectorAll(`.tab-panel[data-tab-group="${group}"]`).forEach(p => {
        p.classList.toggle('active', p.id === target);
      });
    });
  });
});

// Repository Tree Search & Expand/Collapse
const treeFilterInput = document.getElementById('treeFilterInput');
if (treeFilterInput) {
  treeFilterInput.addEventListener('input', () => {
    const q = treeFilterInput.value.trim().toLowerCase();
    const container = document.getElementById('repoTreeContainer');
    const items = container.querySelectorAll('.class-item');
    const detailsNodes = container.querySelectorAll('details.tree-node');

    if (!q) {
      items.forEach(el => { el.style.display = ''; });
      detailsNodes.forEach(d => { d.style.display = ''; });
      return;
    }

    items.forEach(item => {
      const match = item.textContent.toLowerCase().includes(q);
      item.style.display = match ? '' : 'none';
    });

    // Show parent details if summary matches or any descendant class-item is visible
    Array.from(detailsNodes).reverse().forEach(d => {
      const summaryText = d.querySelector(':scope > summary').textContent.toLowerCase();
      const hasVisibleItem = Array.from(d.querySelectorAll('.class-item')).some(i => i.style.display !== 'none');
      const hasVisibleChildDetails = Array.from(d.querySelectorAll(':scope > details.tree-node')).some(cd => cd.style.display !== 'none');
      const visible = summaryText.includes(q) || hasVisibleItem || hasVisibleChildDetails;
      d.style.display = visible ? '' : 'none';
      if (visible) d.open = true;
    });
  });
}

function toggleAllTree(openState) {
  document.querySelectorAll('#repoTreeContainer details.tree-node').forEach(d => {
    d.open = openState;
  });
}

function copyCode(btn) {
  const code = btn.closest('.code-wrap').querySelector('pre').innerText;
  navigator.clipboard.writeText(code).then(() => {
    const orig = btn.textContent;
    btn.textContent = 'Copied';
    setTimeout(() => { btn.textContent = orig; }, 1400);
  });
}
