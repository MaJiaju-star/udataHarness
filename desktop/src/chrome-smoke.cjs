const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {nativeTheme} = require('electron');

module.exports = async (window, userData) => {
    const {webContents} = window;
    const inspect = () => webContents.executeJavaScript(`(() => {
        const header = document.querySelector('.desktop-titlebar');
        const content = document.querySelector('.desktop-content');
        const buttons = [...document.querySelectorAll('.desktop-titlebar-menus button')];
        const overlay = navigator.windowControlsOverlay?.getTitlebarAreaRect();
        return {header: header?.getBoundingClientRect().toJSON(), content: content?.getBoundingClientRect().toJSON(),
            labels: buttons.map(button => button.textContent), drag: header && getComputedStyle(header).getPropertyValue('-webkit-app-region'),
            buttonDrag: buttons[0] && getComputedStyle(buttons[0]).getPropertyValue('-webkit-app-region'),
            overlay: overlay?.toJSON(), viewportHeight: innerHeight};
    })()`);
    const layout = await inspect();
    assert.deepEqual(layout.labels, ['项目', '编辑', '视图', '帮助']);
    assert.equal(layout.drag, 'drag'); assert.equal(layout.buttonDrag, 'no-drag');
    assert.ok(Math.abs(layout.header.bottom - layout.content.top) < 1, 'Content must follow the integrated title bar');
    assert.ok(Math.abs(layout.content.bottom - layout.viewportHeight) < 1, 'Workbench must fit the remaining height');
    assert.equal(window.isMenuBarVisible(), false, 'Native menu row must stay hidden');
    const outer = window.getBounds(), inner = window.getContentBounds();
    assert.ok(outer.height - inner.height < 12, 'No extra system title bar above the content');
    const invalidMenuRejected = await webContents.executeJavaScript(`window.udataDesktop.showMenu(99, {x: 0, y: 40}).then(() => false, () => true)`);
    assert.equal(invalidMenuRejected, true);
    await webContents.executeJavaScript(`document.querySelector('.desktop-setup-header button')?.click()`);
    // Smoke windows are hidden: exercise DOM keyboard navigation without stealing
    // focus from the user's active window.
    await webContents.executeJavaScript(`document.dispatchEvent(new KeyboardEvent('keydown', {key: 'F10', bubbles: true, cancelable: true}))`);
    assert.equal(await webContents.executeJavaScript('document.activeElement?.textContent'), '项目');
    await webContents.executeJavaScript(`document.activeElement.dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowRight', bubbles: true, cancelable: true}))`);
    assert.equal(await webContents.executeJavaScript('document.activeElement?.textContent'), '编辑');
    assert.equal(window.isMenuBarVisible(), false);
    for (const mode of ['light', 'dark']) {
        await webContents.executeJavaScript(`document.documentElement.dataset.mode = '${mode}'; window.udataDesktop.setChromeTheme('${mode}')`);
        await new Promise(resolve => setTimeout(resolve, 150));
        const screenshot = await webContents.capturePage();
        fs.writeFileSync(path.join(userData, `desktop-window-${mode}.png`), screenshot.toPNG());
    }
    window.webContents.setZoomFactor(1.25);
    await new Promise(resolve => setTimeout(resolve, 150));
    const zoomed = await inspect();
    assert.ok(Math.abs(zoomed.header.bottom - zoomed.content.top) < 1);
    if (zoomed.overlay?.height) assert.ok(Math.abs(zoomed.header.height - zoomed.overlay.height) < 1, 'Titlebar must follow the native overlay at 125% zoom');
    window.webContents.setZoomFactor(1);
    await webContents.executeJavaScript(`document.documentElement.dataset.mode = 'light'; window.udataDesktop.setChromeTheme('light')`);
    await webContents.executeJavaScript(`window.udataDesktop.setChromeTheme('light', 'system')`);
    assert.equal(nativeTheme.themeSource, 'system', 'System appearance must keep following OS changes');
    return {integrated: true, nativeMenuHidden: true, keyboard: true, themes: ['light', 'dark'], zoom: 1.25};
};
