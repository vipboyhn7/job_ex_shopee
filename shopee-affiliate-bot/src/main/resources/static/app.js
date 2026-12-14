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
        for (const key of ['name','cron','zone','jitter']) fields[key].value = data[key];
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
    updateMode();
    editor.showModal();
}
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
if (byId('history').dataset.busy === 'true') setInterval(() => {
    if (!document.querySelector('dialog[open]')) location.reload();
},5000);
