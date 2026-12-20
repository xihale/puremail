# PureMail × HyperBridge 超级岛规则

这组 `.htrans` 规则适配 **HyperBridge v0.6.0+**，按 Android 通知渠道 ID 精准匹配 PureMail 的 5 类实况通知，避免普通新邮件（`new-mail`）和后台保活服务（`push-service`）触发超级岛。

## 文件说明

| 文件 | 匹配渠道 (`channel_id`) | 说明 |
| --- | --- | --- |
| `puremail-otp.htrans` | `otp-live-updates` | 验证码（一键复制、5 分钟过期、锁屏隐藏） |
| `puremail-pickup.htrans` | `pickup-live-updates` | 快递取件码（一键复制、2 小时过期、锁屏隐藏） |
| `puremail-schedule.htrans` | `schedule-live-updates` | 航班 / 高铁 / 会议倒计时（`TIMER`） |
| `puremail-reminder.htrans` | `reminders` | 邮件跟进提醒（30 分钟过期） |
| `puremail-progress.htrans` | `progress-live-updates` | 附件下载 / 后台发信进度（`PROGRESS_BAR`） |

所有规则均同时覆盖正式版 `top.xihale.puremail` 和调试版 `top.xihale.puremail.debug`。

## 安装与设置步骤

1. 打开 **HyperBridge → `设计` → `翻译器` → 右上角 `导入`**，按需导入上述 `.htrans` 文件（已推送到手机 `Download/PureMail-HyperBridge/` 时可直接选择）。
2. 在 **HyperBridge → `已启用` → `PureMail` → `通知类型`** 中，**关闭「`一般提醒`」**（这样普通邮件就不会再触发超级岛）。
3. 如有之前手动创建的测试翻译器，建议删除以免重复匹配。
