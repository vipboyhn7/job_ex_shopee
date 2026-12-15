const byId = id => document.getElementById(id);
const editor = byId('editor'), form = byId('schedule'), fields = form.elements;
const mode = byId('mode'), days = [...document.querySelectorAll('#week input')];
function updateMode() {
    byId('times').hidden = mode.value !== 'daily';
    byId('time').required = mode.value === 'daily';
    byId('week').hidden = mode.value === 'cron';
    byId('advanced').hidden = mode.value !== 'cron';
    fields.cron.required = mode.value === 'cron';
    byId('validation').textContent = '';
}
mode.addEventListener('change',updateMode);
function openEditor(data) {
    form.reset();
    fields.name.readOnly = !!data;
    fields.editing.value = String(!!data);
    byId('title').textContent = data ? 'Sửa lịch' : 'Thêm lịch';
    if (data) {
        for (const key of ['name','cron','zone','jitter','lookbackDays']) fields[key].value = data[key];
        const cron = data.cron.trim().split(/\s+/);
        if (cron.length === 5) cron.unshift('0');
        const [s,m,h,dom,month,week] = cron;
        mode.value = 'cron';
        if (s === '0' && dom === '*' && month === '*' && /^(\*|[0-6](,[0-6])*)$/.test(week)) {
            days.forEach(day => day.checked = week === '*' || week.split(',').includes(day.value));
            if (h === '*' && ['*/15','*/30','0'].includes(m)) mode.value = m === '0' ? '60' : m.slice(2);
            if (/^\d+(,\d+)*$/.test(h) && /^\d+$/.test(m)) {
                mode.value = 'daily';
                const [hour,...rest] = h.split(',');
                byId('time').value = hour.padStart(2,'0')+':'+m.padStart(2,'0');
                byId('extra').value = rest.join(',');
            }
        }
    }
    byId('schedule-options').open = false;
    updateZoneLabel();
    updateMode();
    editor.showModal();
}
function updateZoneLabel() {
    byId('schedule-zone-label').textContent = fields.zone.value.trim() || fields.zone.defaultValue;
}
fields.zone.addEventListener('input',updateZoneLabel);
byId('add').onclick = () => openEditor();
document.querySelectorAll('.edit').forEach(btn => btn.onclick = () => openEditor(btn.dataset));
document.querySelectorAll('[data-close]').forEach(btn => btn.onclick = () => editor.close());
form.onsubmit = event => {
    if (mode.value === 'cron') return;
    const fail = msg => {event.preventDefault(); byId('validation').textContent = msg;};
    const week = days.filter(day => day.checked).map(day => day.value);
    if (!week.length) return fail('Chọn ít nhất một ngày.');
    let time = mode.value === '60' ? '0 *' : '*/'+mode.value+' *';
    if (mode.value === 'daily') {
        const [h,m] = byId('time').value.split(':').map(Number);
        const extra = byId('extra').value.trim().split(',').map(s => s.trim()).filter(Boolean);
        if (extra.some(v => !/^\d{1,2}$/.test(v) || Number(v)>23)) return fail('Nhập giờ từ 0 đến 23, ngăn bằng dấu phẩy.');
        const hours = [...new Set([h,...extra.map(Number)])].sort((a,b) => a-b);
        time = m+' '+hours.join(',');
    }
    fields.cron.value = time+' * * '+(week.length === 7 ? '*' : week.join(','));
};
const removeDialog = byId('remove');
document.querySelectorAll('button[value=delete][name=action]').forEach(btn => btn.onclick = event => {
    event.preventDefault();
    removeDialog.returnValue = '';
    byId('remove-name').textContent = 'Lịch “'+btn.form.elements.name.value+'” sẽ ngừng chạy. Lịch sử vẫn được giữ lại.';
    removeDialog.onclose = () => { if (removeDialog.returnValue === 'delete') btn.form.requestSubmit(btn); };
    removeDialog.showModal();
});
const historyRows = byId('history-rows'), historyStatus = byId('history-status');
let historyBrowsing = false;
const historyObserver = 'IntersectionObserver' in window ? new IntersectionObserver(entries => {
    for (const entry of entries) if (entry.isIntersecting) loadHistory(entry.target);
}, {rootMargin: '120px'}) : null;

function watchHistory() {
    const next = historyRows.querySelector('[data-history-next]');
    if (next) historyObserver?.observe(next);
}

async function loadHistory(button) {
    if (button.disabled || !button.isConnected) return;
    const restoreFocus = document.activeElement === button;
    historyBrowsing = true;
    historyObserver?.unobserve(button);
    button.disabled = true;
    historyStatus.textContent = 'Đang tải lịch sử…';
    try {
        const response = await fetch(button.dataset.historyNext);
        if (response.redirected) {
            location.assign(response.url);
            return;
        }
        if (!response.ok) throw new Error('History request failed');
        const page = document.createElement('template');
        page.innerHTML = await response.text();
        button.closest('.history-more').remove();
        historyRows.append(page.content);
        if (restoreFocus) historyRows.querySelector('[data-history-next]')?.focus({preventScroll: true});
        historyStatus.textContent = '';
        watchHistory();
    } catch (error) {
        button.disabled = false;
        historyStatus.textContent = 'Chưa tải được lịch sử. Bấm Tải thêm để thử lại.';
    }
}

historyRows.addEventListener('click',event => {
    const button = event.target.closest('[data-history-next]');
    if (button) loadHistory(button);
});
watchHistory();
const manualForm = byId('manual-run'), manualButton = byId('manual-run-button');
const manualProgress = byId('manual-progress'), manualSpinner = byId('manual-spinner');
const manualLabel = byId('manual-label'), manualDetail = byId('manual-detail'), downloads = byId('manual-downloads');
const runStatusUrl = manualForm.dataset.runStatus;
const autoDownload = manualForm.dataset.autoDownload === 'true';

function showRunProgress(label, detail, active, failed = false) {
    manualProgress.hidden = false;
    manualProgress.classList.toggle('error', failed);
    manualLabel.textContent = label;
    manualDetail.textContent = detail ?? '';
    manualSpinner.hidden = !active;
    manualButton.disabled = active || manualForm.dataset.ready !== 'true';
    manualButton.textContent = active ? 'Đang xuất…' : 'Chạy ngay';
}

manualForm.addEventListener('submit', () => showRunProgress('Đang xuất báo cáo…', '', true));

function reportLink(file) {
    const link = document.createElement('a');
    link.href = '/reports/' + encodeURIComponent(file);
    link.download = file;
    link.className = 'btn outline';
    link.textContent = file.endsWith('.csv') ? 'Tải CSV' : 'Tải Excel';
    return link;
}

function clearRunParams(...names) {
    const url = new URL(location.href);
    for (const name of names) url.searchParams.delete(name);
    window.history.replaceState(window.history.state, '', url);
}

async function refreshFirstHistoryPage() {
    if (historyBrowsing) return;
    try {
        const response = await fetch('/history', {cache: 'no-store'});
        if (response.redirected || !response.ok || historyBrowsing) return;
        const page = document.createElement('template');
        page.innerHTML = await response.text();
        if (historyBrowsing) return;
        historyObserver?.disconnect();
        historyRows.replaceChildren(page.content);
        watchHistory();
    } catch {
        // The manual run status and its download links remain available.
    }
}

let downloadsShown = false;
async function pollManualRun() {
    try {
        const response = await fetch(runStatusUrl, {cache: 'no-store'});
        if (response.redirected) {
            location.assign(response.url);
            return;
        }
        if (!response.ok) throw new Error('Run status request failed');
        const result = await response.json();
        const failed = ['failed', 'cancelled', 'abandoned'].includes(result.status);
        showRunProgress(result.label, result.detail, result.active, failed);
        let downloadUrl;
        if (!downloadsShown && result.files.length) {
            downloadsShown = true;
            const links = result.files.map(reportLink);
            downloads.replaceChildren(...links);
            if (autoDownload) downloadUrl = (links.find(link => link.download.endsWith('.csv')) ?? links[0]).href;
        }
        if (!result.active) {
            clearRunParams('runId', 'download');
            refreshFirstHistoryPage();
        } else if (downloadUrl) {
            clearRunParams('download');
        }
        if (downloadUrl) location.assign(downloadUrl);
        if (!result.active) return;
    } catch {
        showRunProgress('Đang kiểm tra tiến độ…', 'Sẽ thử kết nối lại.', true);
    }
    setTimeout(pollManualRun, 2000);
}

if (runStatusUrl) pollManualRun();
else if (byId('history').dataset.busy === 'true') setInterval(() => {
    if (!historyBrowsing && !document.querySelector('dialog[open]')) location.reload();
},5000);
