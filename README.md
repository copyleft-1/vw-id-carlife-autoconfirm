# VW ID CarLife AutoConfirm

CarLife 连接确认弹窗自动点击代理，独立事件驱动，不依赖 VW Suite / VW Lite。

## 当前版本

- 源码：`agent/src/carlifeautoconfirm/CarlifeAutoConfirmAgent.java`
- 构建产物：`agent/build/carlife-autoconfirm-agent.jar`
- 车机部署路径：`/data/carlife-autoconfirm/carlife-autoconfirm-agent.jar`
- 日志：`/tmp/carlife-autoconfirm.log`

## 功能

- 仅监听并处理 CarLife 连接确认弹窗 `PO_PHONE_CONNECTION_MANAGER_CONFIRM_AC_DATATRANSFER`。
- 自动点击确认按钮 `Button_Connect`，不触碰取消按钮或其他弹窗。
- 事件驱动优先：挂载桌面 `View` 监听；页面未就绪时在低优先级弹窗层做 500ms 兜底扫描，不扫描整棵控件树。
- 进程退出或页面重建后自动重新挂载；`boot.sh` 会等待 UI 就绪，避免过早注入。
- 作为独立 Java agent 注入车机 HMI，不依赖 VW Suite / VW Lite。
- 启动由 `/vw/hmiroot.sh` 直接后台调用 `/data/carlife-autoconfirm/boot.sh`，不再依赖 VW Hub bootstrap 拉起。
- VW Hub 插件目录可保留注册展示，但 `manifest` 为 `ENABLED=0`，不参与自动启动。

## 目录结构

- `agent/src/carlifeautoconfirm/`：Java 源码。
- `agent/build/`：编译 class 与 agent jar。
- `deploy/`：独立 VW Hub 插件的启动脚本和 manifest。
