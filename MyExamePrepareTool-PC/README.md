# Mac 端 · 视频提取试卷

Mac 应用使用 SwiftUI 提供界面，用 AVFoundation 在后台解码本地视频。每个稳定画面生成一页，导出的 PDF 页面沿用裁剪后的宽高比。

## 启动

需要 macOS 13 或更新版本，以及支持 Swift 5.9 的 Xcode 或 Swift 工具链。

- **Xcode**。打开 [Package.swift](Package.swift)，选择 `ExamPrepare` 方案和 `My Mac`，按 **⌘R**。
- **终端**。在本模块目录运行：

  ```bash
  swift run ExamPrepare
  ```

## 提取与导出

1. 从访达拖入一个本地视频文件。
2. 预览默认选择整个画面。拖动可框选试卷区，同一裁剪范围用于整段视频。
3. 点「开始提取」。应用等画面稳定后选帧，按视频时间排列。隔了一页后再次出现的同一画面也会收录。
4. 检查缩略图。可以删除封面、结束页或误收的画面。漏页时，在视频时间轴上找到稳定画面，点「添加这一帧」，应用会按时间插入。
5. 点「导出 PDF」，一个视频生成一份 PDF。以 `试卷.mp4` 为例，首份是 `试卷.pdf`，重名时依次使用 `试卷1.pdf`、`试卷2.pdf`。如果导出失败，可以选择另一个目录继续导出。

## 命令行验证

在本模块目录运行以下命令。命令行模式使用完整画面，输出目录须已存在。

```bash
swift build
mkdir -p /tmp/exam-pdf-check
swift run ExamPrepare --extract "/路径/试卷视频.mp4" /tmp/exam-pdf-check
```

样例验证时检查题目与答案的排列、短暂出现的答案页，以及重复导出时的文件编号。

## 源码入口

- [ExamPrepareApp.swift](Sources/ExamPrepare/ExamPrepareApp.swift) 管理拖入、裁剪、进度、缩略图和时间轴。
- [VideoExam.swift](Sources/ExamPrepare/VideoExam.swift) 读取视频帧、判断画面是否稳定并生成 PDF。
