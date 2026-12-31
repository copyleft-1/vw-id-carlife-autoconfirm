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
- 纯事件监听，无轮询；进程退出或页面重建后自动重新挂载。
- 作为独立 Java agent 注入车机 HMI，不依赖 VW Suite / VW Lite。
- 已注册为独立 VW Hub 插件 `/data/vwhub/plugins/10-carlife-autoconfirm/`，开机由 `/data/carlife-autoconfirm/boot.sh` 自动注入。

## 目录结构

- `agent/src/carlifeautoconfirm/`：Java 源码。
- `agent/build/`：编译 class 与 agent jar。
- `deploy/`：独立 VW Hub 插件的启动脚本和 manifest。
