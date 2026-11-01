import {useEffect, useRef, useState} from "react";
import {desktop} from "./host.js";
import {useWorkspaceStore} from "./workspaceStore.js";
import "./desktopTitlebar.css";

const menus = ["项目", "编辑", "视图", "帮助"];

export default function DesktopFrame({children}) {
    const themeMode = useWorkspaceStore(state => state.themeMode);
    const [activeMenu, setActiveMenu] = useState(null);
    const [error, setError] = useState("");
    const buttons = useRef([]);
    useEffect(() => {
        const syncTheme = () => desktop.setChromeTheme(document.documentElement.dataset.mode === "dark" ? "dark" : "light", themeMode).catch(() => {});
        syncTheme();
        const observer = new MutationObserver(syncTheme);
        observer.observe(document.documentElement, {attributes: true, attributeFilter: ["data-mode"]});
        const focusMenu = event => {
            if (event.key === "F10" && !event.shiftKey && !event.ctrlKey && !event.altKey) {
                event.preventDefault(); buttons.current[0]?.focus();
            }
        };
        document.addEventListener("keydown", focusMenu);
        const removeActionListener = desktop.onAction(action => { if (action === "focus-menu") buttons.current[0]?.focus(); });
        return () => { observer.disconnect(); document.removeEventListener("keydown", focusMenu); removeActionListener(); };
    }, [themeMode]);

    const openMenu = async (index, keyboard = false) => {
        const rect = buttons.current[index].getBoundingClientRect();
        setActiveMenu(index); setError("");
        try { await desktop.showMenu(index, {x: rect.left, y: rect.bottom, keyboard}); }
        catch { setError("菜单暂时不可用，请重试。"); }
        finally { setActiveMenu(null); }
    };
    const navigate = (event, index) => {
        let next;
        if (event.key === "ArrowRight") next = (index + 1) % menus.length;
        if (event.key === "ArrowLeft") next = (index + menus.length - 1) % menus.length;
        if (event.key === "Home") next = 0;
        if (event.key === "End") next = menus.length - 1;
        if (next !== undefined) { event.preventDefault(); buttons.current[next]?.focus(); }
        if (event.key === "ArrowDown") { event.preventDefault(); openMenu(index, true); }
        if (event.key === "Escape") { event.preventDefault(); buttons.current[index]?.blur(); }
    };

    return <div className="desktop-layout">
        <header className="desktop-titlebar" aria-label="应用标题栏">
            <div className="desktop-titlebar-inner">
                <div className="desktop-titlebar-brand"><span aria-hidden="true">U</span><b>UData Harness</b></div>
                <nav className="desktop-titlebar-menus" aria-label="应用菜单" role="menubar">
                    {menus.map((label, index) => <button key={label} ref={element => { buttons.current[index] = element; }}
                        type="button" role="menuitem" aria-haspopup="menu" aria-expanded={activeMenu === index}
                        className={activeMenu === index ? "active" : ""}
                        onMouseDown={event => event.preventDefault()}
                        onClick={event => openMenu(index, event.detail === 0)} onKeyDown={event => navigate(event, index)}>{label}</button>)}
                </nav>
                <div className="desktop-titlebar-space"/>
                <span className="desktop-titlebar-caption">本地编码工作台</span>
                {error && <span className="desktop-titlebar-error" role="alert">{error}</span>}
            </div>
        </header>
        <div className="desktop-content">{children}</div>
    </div>;
}
