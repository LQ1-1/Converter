# Converter

把社交平台上以视频形式展示的试卷制作成 PDF，再在三星手机上用 S Pen 作答。

| 模块 | 用途 |
| --- | --- |
| [Mac 端 · Swift](Converter-PC/README.md) | 从本地视频提取稳定画面，预览、整理并导出 PDF。 |
| [安卓端 · Kotlin](Converter-Android/README.md) | 浏览 PDF，手写作答并手动保存笔迹。 |

## 使用流程

1. 在 Mac 上把本地视频拖进应用，确认裁剪范围，开始提取。建议使用试卷在画面中的位置和大小固定、每页能完整显示的视频。
2. 在缩略图中检查顺序，删除多余页面，必要时从时间轴补帧。导出的 PDF 默认保存在视频旁边，题目页和答案页按原顺序排列。
3. 手动把 PDF 传到手机，在 Converter 首页点「浏览 PDF 文件」打开。用 S Pen 写字，用手指翻阅或双指缩放，完成后在工具抽屉中点「保存」。如需做听力题，单独播放音频。

## 验证情况

Mac 端已经用本地 `Example Exam Material/` 中的两段视频验证提取与 PDF 输出。歌德 A1 样例导出 28 页，B1 样例导出 11 页。该素材目录由 Git 忽略。

安卓端已经通过构建和本地 PDF 笔迹回读检查。Galaxy S24 Ultra 上的 S Pen 交互和「我的文件」写回权限还需实机验证。

## 项目记录

- [设计决策](docs/design/DESIGN_DECISIONS.md)
- [项目交接](docs/handoff/HANDOFF.md)
