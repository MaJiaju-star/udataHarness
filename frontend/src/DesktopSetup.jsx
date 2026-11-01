import {useEffect, useState} from "react";
import {Check, FolderOpen, RefreshCw, X} from "lucide-react";
import ModelSettings from "./ModelSettings.jsx";
import {desktop} from "./host.js";
import "./desktopSetup.css";

export default function DesktopSetup({api, notify, onRegister, onChanged, onClose}) {
    const [step, setStep] = useState(0);
    const [environment, setEnvironment] = useState(null);
    const [project, setProject] = useState("");
    const [error, setError] = useState("");
    const [busy, setBusy] = useState(false);
    const inspect = () => {
        setEnvironment(null); setError("");
        desktop.diagnostics().then(setEnvironment).catch(err => setError(err.message));
    };
    useEffect(inspect, []);
    useEffect(() => {
        const escape = event => { if (event.key === "Escape" && !busy) onClose(); };
        document.addEventListener("keydown", escape);
        const previous = document.activeElement;
        const dialog = document.querySelector(".desktop-setup");
        dialog?.focus();
        const trap = event => {
            if (event.key !== "Tab") return;
            const controls = [...dialog.querySelectorAll('button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled), a[href], [tabindex="0"]')].filter(item => item.getClientRects().length);
            const first = controls[0], last = controls[controls.length - 1];
            if (event.shiftKey && (document.activeElement === first || document.activeElement === dialog)) { event.preventDefault(); last?.focus(); }
            else if (!event.shiftKey && (document.activeElement === last || document.activeElement === dialog)) { event.preventDefault(); first?.focus(); }
        };
        dialog?.addEventListener("keydown", trap);
        return () => { document.removeEventListener("keydown", escape); dialog?.removeEventListener("keydown", trap); previous?.focus(); };
    }, [onClose, busy]);
    const choose = async () => {
        setBusy(true); setError("");
        try {
            const selected = await desktop.chooseDirectory();
            if (selected) { const registered = await onRegister(selected); if (registered) setProject(selected); }
        } catch (err) { setError(err.message); } finally { setBusy(false); }
    };
    const next = async () => {
        setBusy(true); setError("");
        try {
            if (step === 1) {
                const catalog = await api("/api/models");
                if (!catalog.models?.some(model => model.enabled !== false)) throw new Error("请先新增并启用一个模型，建议使用连接测试确认可用。");
            }
            if (step < 2) setStep(step + 1);
            else {
                if (!project) throw new Error("请先选择一个本地项目目录。");
                await onChanged();
                localStorage.setItem("udataDesktopSetup:v1", "done");
                onClose();
            }
        } catch (err) { setError(err.message); } finally { setBusy(false); }
    };
    return <div className="modal-backdrop desktop-setup-backdrop">
        <section className="desktop-setup" role="dialog" aria-modal="true" aria-labelledby="desktop-setup-title" tabIndex={-1}>
            <header className="desktop-setup-header"><div><span className="eyebrow">UDATA HARNESS · DESKTOP</span><h2 id="desktop-setup-title">准备你的本地编码工作台</h2></div>
                <button className="icon-button" aria-label="关闭初始化引导" disabled={busy} onClick={onClose}><X size={20}/></button></header>
            <nav aria-label="初始化步骤" className="desktop-setup-steps">{["运行环境", "连接模型", "打开项目"].map((label, index) =>
                <span key={label} aria-current={step === index ? "step" : undefined} className={step === index ? "active" : ""}>{index < step ? <Check size={15}/> : index + 1} · {label}</span>)}</nav>
            <div className="desktop-setup-body">
                {step === 0 && <><h3>Java 已随应用内置</h3><p>无需手动启动服务。其他工具按你的项目需要安装，未安装不会阻止打开工作台。</p>
                    {!environment ? <p role="status">正在检查运行环境…</p> : <div className="desktop-environment">
                        <div><b>Java</b><span>{environment.java}</span></div>
                        {Object.entries(environment.tools).map(([name, item]) => <div key={name}><b>{name}</b><span className={item.available ? "available" : ""}>{item.version}</span></div>)}
                    </div>}
                    <button onClick={inspect}><RefreshCw size={15}/>重新检查</button>
                    <p>关闭窗口后，任务和定时调度会在托盘继续运行。退出应用或电脑休眠期间不保证执行定时任务。</p></>}
                {step === 1 && <ModelSettings api={api} notify={notify} onChanged={onChanged}/>}
                {step === 2 && <><h3>选择要协作的项目</h3><p>智能体的文件操作和终端命令将在所选目录执行。现有的工具审批和沙箱规则继续生效。</p>
                    <button className="primary-button" disabled={busy} onClick={choose}><FolderOpen size={17}/>选择本地项目目录</button>
                    {project && <p className="desktop-project-path"><Check size={16}/>{project}</p>}
                    <p>以后可以通过菜单“项目 → 打开项目”或 Ctrl+O 打开其他目录，最近项目会保留在项目选择器中。</p></>}
                {error && <p className="model-banner error" role="alert">{error}</p>}
            </div>
            <footer><button disabled={busy} onClick={onClose}>稍后设置</button><div>{step > 0 && <button disabled={busy} onClick={() => {setError(""); setStep(step - 1);}}>上一步</button>}
                <button className="primary-button" disabled={busy} onClick={next}>{busy ? "正在处理…" : step === 2 ? "进入工作台" : "下一步"}</button></div></footer>
        </section>
    </div>;
}
