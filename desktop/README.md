# UData Harness Desktop（Windows x64）

Electron 负责窗口、托盘、原生目录选择和本机后端生命周期；复用 React 工作台与 Solon REST/SSE。网页与 IDEA 插件的启动方式不变。

## 开发与打包

0.1.1 使用一体化标题栏：项目、编辑、视图、帮助菜单直接放在应用顶部，窗口按钮使用 Windows 原生覆盖层。空白处可拖动窗口、双击最大化；菜单按钮不参与拖动，支持键盘焦点与方向键导航。标题栏和原生菜单跟随工作台的浅色／深色模式，启动页也使用相同窗口结构。业务页面不再叠加系统标题栏和单独的原生菜单行。

构建机需要 Node.js 22.12 或更高版本、Maven 和支持编译本项目的 JDK。当前项目使用 JDK 8 编译；桌面资源准备默认复制 PATH 中 Java 的运行时，也可以用 `UDATA_JAVA_HOME` 指定 Windows x64 Java 目录。复制运行时时保留许可证，分发前应核对所选发行版的再分发条款。

在仓库根目录运行：

```powershell
npm.cmd --prefix desktop ci
npm.cmd --prefix desktop run prepare:resources
npm.cmd --prefix desktop start
```

生成安装包：

```powershell
npm.cmd --prefix desktop run dist
```

输出：`desktop/release/UData-Harness-0.1.1-x64-Setup.exe`。`npm.cmd --prefix desktop run pack` 只生成解包目录。安装与卸载不删除用户数据。当前为未签名的内部试用版本，未配置自动更新；正式签名需要调整构建签名流程。`after-pack.cjs` 为应用写入图标及版本信息，并通过原子替换与有限重试处理 Windows 文件扫描造成的短暂锁定。

前后端已经构建时，可跳过重复构建，只准备资源：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File desktop/build/prepare.ps1 -SkipBuild
```

资源准备只复制后端 JAR 和 Java，不复制源代码、会话、数据或本地模型配置。发布 JAR 中所有 `model.yml` 及其备份会被删除，替换为空白模型配置。开发用原始 JAR 与配置不修改。

## 首次使用

1. 打开应用，查看运行环境检查结果。
2. 在引导中新增模型，保存并使用已有“测试连接”功能验证。应用不附带开发者的模型连接。
3. 使用系统目录选择器打开项目，进入工作台开始对话。

Java 已内置。Windows 桌面默认使用系统 Windows PowerShell；Git、Node、Python 依照项目需要安装。当前不捆绑 LSP 服务，需在设置中配置，Java LSP 对运行时的要求与应用后端不同。

菜单 `Ctrl+O` 打开项目，`Ctrl+,` 打开设置。帮助菜单可以重新打开引导或查看日志。关闭窗口隐藏到托盘，双击托盘图标恢复；菜单或托盘的“退出”会提示任务及未保存编辑将停止，并终止本应用拥有的后端进程树。进程异常退出后显示错误页，可查看日志和重试。桌面进程意外退出时，后端通过父进程管道关闭检测退出。

## 数据及本地服务

默认数据位置为 Electron `userData`，Windows 通常为 `%APPDATA%/udata-harness-desktop/`：

```text
desktop-state.json   窗口尺寸、最大化状态、本地端口
data/                模型配置、会话、记忆、工作区注册表等
workspace/           默认工作区
service/             后端工作目录（与安装目录分离）
logs/backend.log     后端启动与运行日志（启动时超过 5 MiB 轮换一次）
```

既有网页数据不自动迁移，避免改变原有环境或重复运行定时任务。需要迁移时，退出两个服务后备份数据，再按实际 userId 合并相应目录；桌面默认 userId 为 `local`。模型密钥存储方式沿用现有后端实现。

服务只绑定 `127.0.0.1`。首次选择空闲端口，后续沿用该端口以保留浏览器存储；若端口被其他进程占用会显示错误，不会连接该服务。每次进程启动生成随机令牌，由主进程为工作台主框架的请求注入，不通过 URL、渲染进程或命令行传递。桌面模式的所有 `/api` 路径需要令牌；网页与 IDEA 单独启动的后端不受影响。

关闭窗口时后台调度继续；退出、休眠或关机期间不能保证准点运行，也不承诺自动补跑。应用退出会强制终止本机进程树，请先保存文件并等待重要任务完成。

## 验证

```powershell
npm.cmd --prefix desktop test
npm.cmd --prefix desktop run test:runtime
npm.cmd --prefix frontend run check
mvn.cmd test
```

真实 Electron + 内置 Java + 已构建 React 的冒烟检查使用独立数据目录，不调用模型：

```powershell
$env:UDATA_DESKTOP_SMOKE = '1'
$env:UDATA_DESKTOP_SMOKE_DATA = Join-Path $env:TEMP 'udata-harness-desktop-smoke'
npm.cmd --prefix desktop start
Remove-Item Env:UDATA_DESKTOP_SMOKE
Remove-Item Env:UDATA_DESKTOP_SMOKE_DATA
```

成功输出 `DESKTOP_SMOKE_OK` 并退出，验证实际工作台能访问受保护 API、未授权访问返回 401、原生桥接可用、页面无法使用 Node、发布配置无预置模型以及元数据可读取。另用临时测试用户和本机假模型验证真实 SSE 回复链路，不调用外部模型。数据目录下输出 `smoke-result.json` 和界面截图 `desktop-smoke.png`。运行时集成测试另验证仅监听回环地址、退出后停止服务，以及父进程管道关闭时 Java 自动退出。真实模型回复、工具审批和休眠后的调度行为需使用你自己的模型进行验收。
