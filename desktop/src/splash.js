const status = document.getElementById('status');
const retry = document.getElementById('retry');
window.udataDesktop.onStatus(value => {
    status.textContent = value.message;
    retry.hidden = !value.error;
    document.getElementById('progress').hidden = Boolean(value.error);
});
retry.addEventListener('click', () => {
    retry.hidden = true;
    status.textContent = '正在重新启动本地服务…';
    document.getElementById('progress').hidden = false;
    window.udataDesktop.retry().catch(error => { status.textContent = error.message; retry.hidden = false; });
});
document.getElementById('logs').addEventListener('click', () => window.udataDesktop.openLogs());
